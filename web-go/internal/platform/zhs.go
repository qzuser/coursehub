package platform

import (
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"coursehub/internal/core"
)

// 智慧树服务：四条课程线（知到 / Hike / AI / polymas）+ 作业 + 扫码登录。
const (
	zhsBASE     = "https://onlineservice-api.zhihuishu.com"
	zhsSTUDY    = "https://studyservice-api.zhihuishu.com"
	zhsHIKE     = "https://hikeservice.zhihuishu.com"
	zhsPASSPORT = "https://passport.zhihuishu.com"
	zhsHOMEWORK = "https://studentexam-api.zhihuishu.com"
	polymasHost = "https://cloudapi.polymas.com"
	polymasAPI  = polymasHost + "/student-course/student/index/teacherQueryStudentCourse"

	zhsIV       = "1g3qqdh4jvbskb9x"
	zhsHOMEKEY  = "7q9oko0vqb3la20r"
	zhsVIDEOKEY = "azp53h0kft7qi78q"
	zhsAIKEY    = "hw2fdlwcj4cs1mx7"
	zhsEXAMKEY  = "onbfhdyvz8x7otrp"
)

var zhsHeaders = map[string]string{
	"Origin":          "https://studyh5.zhihuishu.com",
	"Referer":         "https://studyh5.zhihuishu.com/",
	"Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
}

// Zhs 是智慧树平台服务对象。
type Zhs struct {
	http                                          *core.Http
	homeCipher, videoCipher, aiCipher, examCipher *AesCipher
	ssoDone                                       bool
	stateDir                                      string // 存放 cookies.json / question-bank.json / qrcode.png
	root                                          string // 数据根（exe 目录）
	token                                         string // 题库 token
	log                                           func(level, msg string)
}

func NewZhs(root, stateDir, token string, log func(level, msg string)) *Zhs {
	if log == nil {
		log = func(string, string) {}
	}
	s := &Zhs{
		http:        core.NewHttp(),
		homeCipher:  NewAes(zhsHOMEKEY, zhsIV),
		videoCipher: NewAes(zhsVIDEOKEY, zhsIV),
		aiCipher:    NewAes(zhsAIKEY, zhsIV),
		examCipher:  NewAes(zhsEXAMKEY, zhsIV),
		stateDir:    stateDir, root: root, token: token, log: log,
	}
	s.reloadCookies()
	return s
}

func (s *Zhs) debug(level, msg string) { s.log(level, msg) }

func (s *Zhs) cookiePath() string { return filepath.Join(s.stateDir, "cookies.json") }

func (s *Zhs) reloadCookies() {
	b, err := os.ReadFile(s.cookiePath())
	if err != nil {
		return
	}
	s.http.LoadCookies(string(b))
	uuid := s.parseUUID()
	if uuid != "" {
		s.http.SetCookie("exitRecod_"+uuid, "2")
	}
}

// CASLOGC 是 URL 编码的 JSON，取 uuid。
func (s *Zhs) parseUUID() string {
	v := s.http.Cookie("CASLOGC")
	if v == "" {
		return ""
	}
	decoded, err := url.QueryUnescape(v)
	if err != nil {
		decoded = v
	}
	return core.JStr(core.JObj(core.Parse(decoded)), "uuid")
}

// 加密 form：payload + dateFormate(ms) → AES(cipher) → secretStr&dateFormate。
func (s *Zhs) encryptedForm(jsonData string, cipher *AesCipher) (string, error) {
	ts := time.Now().UnixMilli()
	// Python json.dumps 默认带空格：{"status": 0, "pageNo": 1}
	spaced := strings.ReplaceAll(jsonData, ",", ", ")
	spaced = strings.ReplaceAll(spaced, ":", ": ")
	payload := strings.TrimSuffix(spaced, "}") + ", \"dateFormate\": " + strconv.FormatInt(ts, 10) + "}"
	secret, err := cipher.Encrypt(payload)
	if err != nil {
		return "", err
	}
	return "secretStr=" + url.QueryEscape(secret) + "&dateFormate=" + strconv.FormatInt(ts, 10), nil
}

// encryptedQuery 加密 form（无 dateFormate，作业域用）。
func (s *Zhs) encryptedQuery(payload string, cipher *AesCipher) (string, error) {
	secret, err := cipher.Encrypt(payload)
	if err != nil {
		return "", err
	}
	return "secretStr=" + url.QueryEscape(secret), nil
}

func esc(s2 string) string { return url.QueryEscape(s2) }

// ─────────────────────────── 课程列表 ───────────────────────────

// Courses 四条课程线；deep=true 时逐门统计章节/视频进度。
func (s *Zhs) Courses(deep bool) ([]core.CourseRow, error) {
	s.reloadCookies()
	rows := []core.CourseRow{}
	if r, err := s.listZhidao(); err != nil {
		s.debug("warn", "知到课程读取失败："+err.Error())
	} else {
		rows = append(rows, r...)
	}
	if r, err := s.listHike(); err != nil {
		s.debug("warn", "Hike 课程读取失败："+err.Error())
	} else {
		rows = append(rows, r...)
	}
	if r, err := s.listAi(); err != nil {
		s.debug("warn", "AI 课程读取失败："+err.Error())
	} else {
		rows = append(rows, r...)
	}
	if r, err := s.listPolymas(); err != nil {
		s.debug("warn", "polymas 课程读取失败："+err.Error())
	} else {
		rows = append(rows, r...)
	}
	if deep {
		for i := range rows {
			row := &rows[i]
			var total, done int
			var err error
			switch row.Extra["kind"] {
			case "zhidao":
				total, done, err = s.statZhidao(*row)
			case "hike":
				total, done, err = s.statHike(*row)
			case "polymas":
				total, done, err = s.statPolymas(*row)
			default:
				continue
			}
			if err != nil {
				row.Status = "统计失败：" + err.Error()
				s.debug("warn", row.Name+" 统计失败："+err.Error())
				continue
			}
			row.Total, row.Done = total, done
			if total > 0 && done >= total {
				row.Status = "已完成"
			} else if total > 0 {
				row.Status = fmt.Sprintf("待刷 %d", total-done)
			} else {
				row.Status = "无视频"
			}
		}
	}
	return rows, nil
}

// VideoInfo 单个视频任务（entryId 是 small lesson 的 id）。
type VideoInfo struct {
	VideoID, EntryID, LessonID, ChapterID string
	VideoSec                              int
	Done                                  bool
	RacID                                 string
}

func isRealVideo(id string) bool { return id != "" && id != "0" }

// collectVideos 展开 videolist 的 videoChapterDtos。单视频课 small.id=0，lessonVideoIds 传空。
func collectVideos(chapters interface{}, rac string) []VideoInfo {
	out := []VideoInfo{}
	for _, chObj := range core.JArr(chapters) {
		ch := core.JObj(chObj)
		chapterID := core.JStr(ch, "id")
		for _, lessonObj := range core.JArr(ch["videoLessons"]) {
			lesson := core.JObj(lessonObj)
			lessonID := core.JStr(lesson, "id")
			smalls := core.JArr(lesson["videoSmallLessons"])
			if len(smalls) == 0 {
				vid := core.JStr(lesson, "videoId")
				if !isRealVideo(vid) {
					continue
				}
				out = append(out, VideoInfo{
					VideoID: vid, EntryID: "0", LessonID: lessonID, ChapterID: chapterID,
					VideoSec: core.JNum(lesson, "videoSec", 0),
					Done:     core.JNum(lesson, "watchState", 0) == 1 || core.JNum(lesson, "isStudiedLesson", 0) == 1,
					RacID:    rac,
				})
				continue
			}
			for _, smallObj := range smalls {
				small := core.JObj(smallObj)
				vid := core.JStr(small, "videoId")
				if !isRealVideo(vid) {
					continue
				}
				entryID := core.JStr(small, "id")
				if entryID == "" {
					entryID = lessonID
				}
				sLessonID := core.JStr(small, "lessonId")
				if sLessonID == "" {
					sLessonID = lessonID
				}
				sChapterID := core.JStr(small, "chapterId")
				if sChapterID == "" {
					sChapterID = chapterID
				}
				out = append(out, VideoInfo{
					VideoID: vid, EntryID: entryID, LessonID: sLessonID, ChapterID: sChapterID,
					VideoSec: core.JNum(small, "videoSec", 0),
					Done:     core.JNum(small, "watchState", 0) == 1,
					RacID:    rac,
				})
			}
		}
	}
	return out
}

// queryWatchState 调 queryStuyInfo 拿真实 watchState：优先 lv 维度（entryId），否则 lesson 维度。
func (s *Zhs) queryWatchState(videos []VideoInfo, recruitID string) map[string]bool {
	out := map[string]bool{}
	if len(videos) == 0 {
		return out
	}
	lessonSet := map[string]bool{}
	lessonIDs, videoIDs := []string{}, []string{}
	for _, v := range videos {
		if isRealVideo(v.LessonID) && !lessonSet[v.LessonID] {
			lessonIDs = append(lessonIDs, v.LessonID)
			lessonSet[v.LessonID] = true
		}
	}
	for _, v := range videos {
		if isRealVideo(v.EntryID) {
			videoIDs = append(videoIDs, v.EntryID)
		}
	}
	joined := func(a []string) string { return "[" + strings.Join(a, ", ") + "]" }
	rID := recruitID
	if rID == "" {
		rID = "0"
	}
	payload := fmt.Sprintf(`{"lessonIds": %s, "lessonVideoIds": %s, "recruitId": %s}`,
		joined(lessonIDs), joined(videoIDs), rID)
	o, err := s.zhidaoQuery(zhsSTUDY+"/gateway/t/v1/learning/queryStuyInfo", payload)
	if err != nil {
		s.debug("warn", "queryStuyInfo 失败："+err.Error())
		return out
	}
	d := core.JObj(o["data"])
	lv, ls := core.JObj(d["lv"]), core.JObj(d["lesson"])
	for _, v := range videos {
		st := core.JObj(lv[v.EntryID])
		if len(st) == 0 {
			st = core.JObj(ls[v.LessonID])
		}
		out[v.VideoID] = core.JNum(st, "watchState", 0) == 1
	}
	return out
}

// statZhidao: videolist 拿全部视频 + queryStuyInfo 拿真实 watchState。
func (s *Zhs) statZhidao(row core.CourseRow) (int, int, error) {
	rac := row.Extra["rac"]
	if rac == "" {
		return 0, 0, nil
	}
	body, err := s.encryptedForm(`{"recruitAndCourseId":"`+rac+`"}`, s.videoCipher)
	if err != nil {
		return 0, 0, err
	}
	r, err := s.http.PostForm(zhsSTUDY+"/gateway/t/v1/learning/videolist", body, zhsHeaders)
	if err != nil {
		return 0, 0, err
	}
	vd := core.JObj(core.JObj(core.Parse(r.Body))["data"])
	videos := collectVideos(vd["videoChapterDtos"], rac)
	if len(videos) == 0 {
		return 0, 0, nil
	}
	states := s.queryWatchState(videos, row.Extra["recruitId"])
	done := 0
	for _, v := range videos {
		if st, ok := states[v.VideoID]; ok {
			if st {
				done++
			}
		} else if v.Done {
			done++
		}
	}
	return len(videos), done, nil
}

// statHike 递归统计资源树里 studyTime >= totalTime*0.91 的节点。
func (s *Zhs) statHike(row core.CourseRow) (int, int, error) {
	cid := row.Extra["courseId"]
	if cid == "" {
		return 0, 0, nil
	}
	u := "https://studyresources.zhihuishu.com/studyResources/stuResouce/queryResourceMenuTree?courseId=" + cid + "&_=" + strconv.FormatInt(time.Now().UnixMilli(), 10)
	r, err := s.http.Get(u, zhsHeaders)
	if err != nil {
		return 0, 0, err
	}
	acc := []int{0, 0}
	countHikeNodes(core.Parse(r.Body), acc)
	return acc[0], acc[1], nil
}

func countHikeNodes(node interface{}, acc []int) {
	switch x := node.(type) {
	case map[string]interface{}:
		total := core.JFloat(x, "totalTime", 0)
		if total > 0 {
			acc[0]++
			if core.JFloat(x, "studyTime", 0) >= total*0.91 {
				acc[1]++
			}
		}
		for _, v := range x {
			countHikeNodes(v, acc)
		}
	case []interface{}:
		for _, v := range x {
			countHikeNodes(v, acc)
		}
	}
}

// listZhidao 知到：POST share/queryShareCourseInfo，AES(home_key) 加密，分页。
func (s *Zhs) listZhidao() ([]core.CourseRow, error) {
	out := []core.CourseRow{}
	page, total := 1, 0
	for {
		body, err := s.encryptedForm(fmt.Sprintf(`{"status":0,"pageNo":%d,"pageSize":5}`, page), s.homeCipher)
		if err != nil {
			return out, err
		}
		r, err := s.http.PostForm(zhsBASE+"/gateway/t/v1/student/course/share/queryShareCourseInfo", body, zhsHeaders)
		if err != nil {
			return out, err
		}
		o := core.JObj(core.Parse(r.Body))
		code := core.JNum(o, "code", -1)
		if code == -12 {
			return out, errors.New("需要验证码（-12）")
		}
		if code != 200 {
			return out, fmt.Errorf("接口 code=%d", code)
		}
		result := core.JObj(o["result"])
		if page == 1 {
			total = core.JNum(result, "totalCount", 0)
		}
		for _, item := range core.JArr(result["courseOpenDtos"]) {
			c := core.JObj(item)
			name := core.JStr(c, "courseName")
			rac := core.JStr(c, "secret")
			if rac == "" {
				rac = core.JStr(c, "recruitAndCourseId")
			}
			cid := extractCourseID(c)
			recruitID := strconv.Itoa(core.JNum(c, "recruitId", 0))
			extra := map[string]string{"kind": "zhidao", "rac": rac, "recruitId": recruitID, "courseId": cid}
			key := cid
			if rac != "" {
				key = rac
			}
			out = append(out, core.CourseRow{Platform: "zhs", Key: key, Name: "[知到] " + name, Status: "待统计", Extra: extra})
		}
		page++
		if !(total > 0 && (page-1)*5 < total) {
			break
		}
	}
	return out, nil
}

func extractCourseID(c map[string]interface{}) string {
	if top := core.JNum(c, "courseId", 0); top > 0 {
		return strconv.Itoa(top)
	}
	return strconv.Itoa(core.JNum(core.JObj(c["courseInfo"]), "courseId", 0))
}

// listHike Hike：GET getMyCourseList，明文，带 uuid + data 时间。
func (s *Zhs) listHike() ([]core.CourseRow, error) {
	out := []core.CourseRow{}
	uuid := s.parseUUID()
	now := time.Now().UTC().Format("2006-01-02T15:04:05.000Z")
	u := fmt.Sprintf("%s/student/course/aided/getMyCourseList?uuid=%s&data=%s&_=%d",
		zhsHIKE, esc(uuid), esc(now), time.Now().UnixMilli())
	r, err := s.http.Get(u, zhsHeaders)
	if err != nil {
		return out, err
	}
	o := core.JObj(core.Parse(r.Body))
	if _, ok := o["code"]; ok {
		if c := core.JNum(o, "code", -1); c != 200 {
			return out, fmt.Errorf("Hike code=%d", c)
		}
	}
	for _, item := range core.JArr(core.JObj(o["result"])["startInngcourseList"]) {
		c := core.JObj(item)
		cid := strconv.Itoa(core.JNum(c, "courseId", 0))
		out = append(out, core.CourseRow{
			Platform: "zhs", Key: cid, Name: "[Hike] " + core.JStr(c, "courseName"), Status: "待统计",
			Extra: map[string]string{"kind": "hike", "courseId": cid},
		})
	}
	return out, nil
}

// listAi AI 智慧课程：POST queryStudentAICourseList，AES(home_key)，code==0。
func (s *Zhs) listAi() ([]core.CourseRow, error) {
	out := []core.CourseRow{}
	body, err := s.encryptedForm(`{"status":3}`, s.homeCipher)
	if err != nil {
		return out, err
	}
	r, err := s.http.PostForm(zhsBASE+"/gateway/t/v1/student/queryStudentAICourseList", body, zhsHeaders)
	if err != nil {
		return out, err
	}
	o := core.JObj(core.Parse(r.Body))
	if c := core.JNum(o, "code", -1); c != 0 {
		return out, fmt.Errorf("AI code=%d", c)
	}
	for _, item := range core.JArr(o["rt"]) {
		c := core.JObj(item)
		name := core.JStr(c, "courseName")
		if name == "" {
			name = "(未命名)"
		}
		cid := strconv.Itoa(core.JNum(c, "courseId", 0))
		out = append(out, core.CourseRow{Platform: "zhs", Key: cid, Name: "[AI] " + name, Status: "AI 智课，暂不统计"})
	}
	return out, nil
}

// listPolymas polymas：POST 明文 JSON，全量 cookie 跨域发送。
func (s *Zhs) listPolymas() ([]core.CourseRow, error) {
	out := []core.CourseRow{}
	uuid := s.parseUUID()
	if uuid == "" {
		return out, nil
	}
	now := time.Now().UTC().Format("2006-01-02T15:04:05.000Z")
	body := fmt.Sprintf(`{"term":"","status":0,"keyword":"","crateCourseType":"","page":1,"size":50,"allCourse":true,"uuid":"%s","date":"%s"}`, uuid, now)
	h := map[string]string{
		"Content-Type": "application/json;charset=UTF-8",
		"Origin":       "https://hike-teaching-center.polymas.com",
		"Referer":      "https://hike-teaching-center.polymas.com/",
		"uuid":         uuid,
	}
	r, err := s.http.PostJSON(polymasAPI, body, h)
	if err != nil {
		return out, err
	}
	o := core.JObj(core.Parse(r.Body))
	if o["success"] != true {
		return out, nil
	}
	for _, item := range core.JArr(core.JObj(o["data"])["list"]) {
		c := core.JObj(item)
		name := core.JStr(c, "courseName")
		if name == "" {
			name = "(未命名)"
		}
		cid := core.JStr(c, "courseId") // polymas 的 courseId 是字符串
		term := 0
		if terms := core.JArr(c["terms"]); len(terms) > 0 {
			term, _ = strconv.Atoi(fmt.Sprint(terms[0]))
		}
		extra := map[string]string{"kind": "polymas", "courseId": cid, "term": strconv.Itoa(term), "classId": core.JStr(c, "classId")}
		out = append(out, core.CourseRow{Platform: "zhs", Key: cid, Name: "[AI智课] " + name, Status: "待统计", Extra: extra})
	}
	return out, nil
}

// zhidaoQuery 知到加密查询（video_key + dateFormate，code==0，-12 要验证码）。
func (s *Zhs) zhidaoQuery(endpoint, jsonData string) (map[string]interface{}, error) {
	body, err := s.encryptedForm(jsonData, s.videoCipher)
	if err != nil {
		return nil, err
	}
	r, err := s.http.PostForm(endpoint, body, zhsHeaders)
	if err != nil {
		return nil, err
	}
	o := core.JObj(core.Parse(r.Body))
	code := core.JNum(o, "code", -999)
	if code == -12 {
		return nil, errors.New("CAPTCHA:需要验证码")
	}
	if code != 0 {
		return nil, fmt.Errorf("API code=%d %s", code, core.JStr(o, "message"))
	}
	return o, nil
}
