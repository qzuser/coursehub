package platform

// 学习通（chaoxing）协议 Go 移植：课程列表、章节进度、刷课、作业扫描、账密/二维码登录。
// 对应 Java: ChaoxingService.java + core/CxLogin.java。

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/md5"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"html"
	"io"
	mathrand "math/rand"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"coursehub/internal/core"
)

const (
	passHost       = "https://passport2.chaoxing.com"
	aesKey         = "u2oh6Vu^HWe4_AES"
	listURL        = "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata"
	listReferer    = "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/interaction?moocDomain=https://mooc1-1.chaoxing.com/mooc-ans"
	interactionURL = "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/interaction"
	studentURL     = "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse"
	cardsURL       = "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards"
	listBody       = "courseType=1&courseFolderId=0&query=&superstarClass=0"
)

// Chaoxing 学习通服务。
type Chaoxing struct {
	slug    string
	stateDir string // 若由 web 适配层传绝对路径，直接写到该目录
	http    *core.Http
}

// NewChaoxing 创建服务并加载档案 cookie。
// slug 兼容：调用方可能传档案 slug 或 state 目录绝对路径。
func NewChaoxing(slug string) *Chaoxing {
	dir := ""
	if filepath.IsAbs(slug) && (filepath.Base(slug) == "state" || strings.HasSuffix(slug, string(filepath.Separator)+"state")) {
		dir = slug
		slug = filepath.Base(filepath.Dir(slug))
	}
	s := &Chaoxing{slug: slug, stateDir: dir, http: core.NewHttp()}
	s.reloadCookies()
	return s
}

// ---------- 内部数据结构 ----------

type courseInfo struct {
	CourseID string
	ClazzID  string
	CPI      string
	Title    string
}

type cxPoint struct {
	ID       string
	Title    string
	Finished bool
}

type cxJob struct {
	Type      string
	JobID     string
	ObjectID  string
	OtherInfo string
	JToken    string
	MID       string
	AID       string
	PlayTime  int64
}

// ---------- 正则（包级复用） ----------

var (
	reDivAny      = regexp.MustCompile(`(?i)<div\b[^>]*class\s*=\s*["'][^"']*["'][^>]*>`)
	reInputTag    = regexp.MustCompile(`(?i)<input\b[^>]*>`)
	reAnchor      = regexp.MustCompile(`(?i)<a\b[^>]*href\s*=\s*["']([^"']*)["'][^>]*>`)
	reCourseName  = regexp.MustCompile(`(?is)<span\b[^>]*class\s*=\s*["'][^"']*course-name[^"']*["'][^>]*>(.*?)</span>`)
	reNameTag     = regexp.MustCompile(`(?is)<span\b[^>]*class\s*=\s*["'][^"']*course-name[^"']*["'][^>]*>`)
	reTag         = regexp.MustCompile(`<[^>]+>`)
	reCPI         = regexp.MustCompile(`cpi=([^&]*)`)
	reCurID       = regexp.MustCompile(`(?i)\bid\s*=\s*["']cur(\d{1,20})["']`)
	reLiBlock     = regexp.MustCompile(`(?is)<li\b[^>]*>.*?</li>`)
	reFileList    = regexp.MustCompile(`(?is)<ul\b[^>]*class\s*=\s*["'][^"']*file-list[^"']*["'][^>]*>.*?</ul>`)
	reLiFileID    = regexp.MustCompile(`(?i)<li\b[^>]*\bfileid\s*=\s*["']([^"']*)["'][^>]*>`)
	reClickTitle  = regexp.MustCompile(`(?is)<a\b[^>]*class\s*=\s*["'][^"']*clicktitle[^"']*["'][^>]*>(.*?)</a>`)
	reMAArg       = regexp.MustCompile(`(?s)mArg\s*=\s*(\{.*?\});`)
	reRT          = regexp.MustCompile(`-rt_([1d])`)
	reNodeID      = regexp.MustCompile(`nodeId_(.*?)-`)
	reAttrClass   = regexp.MustCompile(`(?i)\bclass\s*=\s*["']([^"']*)["']`)
	reAttrValue   = regexp.MustCompile(`(?i)\bvalue\s*=\s*["']([^"']*)["']`)
	reAttrType    = regexp.MustCompile(`(?i)\btype\s*=\s*["']([^"']*)["']`)
	reAttrID      = regexp.MustCompile(`(?i)\bid\s*=\s*["']([^"']*)["']`)
	reAttrTitle   = regexp.MustCompile(`(?i)\btitle\s*=\s*["']([^"']*)["']`)
)

// attr 从 HTML 标签里取属性值（兼容属性顺序）。
func attr(tag, name string) string {
	var re *regexp.Regexp
	switch strings.ToLower(name) {
	case "class":
		re = reAttrClass
	case "value":
		re = reAttrValue
	case "type":
		re = reAttrType
	case "id":
		re = reAttrID
	case "title":
		re = reAttrTitle
	case "href":
		re = reAnchor
	default:
		re = regexp.MustCompile(`(?i)\b` + regexp.QuoteMeta(name) + `\s*=\s*["']([^"']*)["']`)
	}
	if m := re.FindStringSubmatch(tag); len(m) >= 2 {
		return m[1]
	}
	return ""
}

func cleanText(s string) string {
	return strings.TrimSpace(html.UnescapeString(reTag.ReplaceAllString(s, "")))
}

func cxPctDenom(a, b int) int {
	if a > b {
		return a
	}
	return b
}

// ---------- Cookie 持久化 ----------

// cookiePath 保留为 profiles/<slug>/state 约定路径，供外部参考。
func cookiePath(slug string) string {
	return stateCookiePath(slug, "")
}

func qrPath(slug string) string {
	return filepath.Join("profiles", slug, "state", "qrcode_cx.png")
}

// stateCookiePath 优先用构造时传入的 state 目录，否则按 profiles/<slug>/state 约定。
func stateCookiePath(slug, stateDir string) string {
	if stateDir != "" {
		return filepath.Join(stateDir, "chaoxing_cookies.txt")
	}
	return filepath.Join("profiles", slug, "state", "chaoxing_cookies.txt")
}

// reloadCookies 读取 profiles/<slug>/state/chaoxing_cookies.txt（k=v;k=v）。
func (s *Chaoxing) reloadCookies() {
	b, err := os.ReadFile(stateCookiePath(s.slug, s.stateDir))
	if err != nil {
		return
	}
	for _, part := range strings.Split(strings.TrimSpace(string(b)), ";") {
		part = strings.TrimSpace(part)
		if part == "" {
			continue
		}
		kv := strings.SplitN(part, "=", 2)
		if len(kv) == 2 {
			s.http.SetCookie(strings.TrimSpace(kv[0]), strings.TrimSpace(kv[1]))
		}
	}
}

// saveCookiesFor 写出 cookie 到档案目录。
func saveCookiesFor(slug string, h *core.Http) error {
	path := stateCookiePath(slug, "")
	if err := os.MkdirAll(filepath.Dir(path), 0755); err != nil {
		return err
	}
	c := h.Cookies()
	keys := make([]string, 0, len(c))
	for k := range c {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	parts := make([]string, 0, len(keys))
	for _, k := range keys {
		parts = append(parts, k+"="+c[k])
	}
	return os.WriteFile(path, []byte(strings.Join(parts, ";")), 0644)
}

// ---------- HTML 解析 ----------

// decodeCourseList 解析 courselistdata 返回的 div.course 列表。
func decodeCourseList(page string) []courseInfo {
	out := []courseInfo{}
	starts := []int{}
	for _, loc := range reDivAny.FindAllStringIndex(page, -1) {
		for _, tok := range strings.Fields(attr(page[loc[0]:loc[1]], "class")) {
			if strings.EqualFold(tok, "course") {
				starts = append(starts, loc[0])
				break
			}
		}
	}
	for i, st := range starts {
		en := len(page)
		if i+1 < len(starts) {
			en = starts[i+1]
		}
		seg := page[st:en]
		if strings.Contains(seg, "not-open-tip") {
			continue
		}
		var clazzID, courseID string
		for _, tag := range reInputTag.FindAllString(seg, -1) {
			cls := strings.ToLower(attr(tag, "class") + " " + attr(tag, "id"))
			if strings.Contains(cls, "clazzid") && clazzID == "" {
				clazzID = attr(tag, "value")
			} else if strings.Contains(cls, "courseid") && courseID == "" {
				courseID = attr(tag, "value")
			}
		}
		href, cpi := "", ""
		if m := reAnchor.FindStringSubmatch(seg); len(m) >= 2 {
			href = m[1]
		}
		if m := reCPI.FindStringSubmatch(href); len(m) >= 2 {
			cpi = m[1]
		}
		title := ""
		if tag := reNameTag.FindString(seg); tag != "" {
			title = attr(tag, "title")
		}
		if title == "" {
			if m := reCourseName.FindStringSubmatch(seg); len(m) >= 2 {
				title = cleanText(m[1])
			}
		}
		if clazzID != "" && courseID != "" {
			out = append(out, courseInfo{courseID, clazzID, cpi, title})
		}
	}
	return out
}

// decodeFolders 解析 interaction 页里的课程文件夹 id。
func decodeFolders(page string) []string {
	out := []string{}
	for _, ul := range reFileList.FindAllString(page, -1) {
		for _, m := range reLiFileID.FindAllStringSubmatch(ul, -1) {
			if m[1] != "" {
				out = append(out, m[1])
			}
		}
	}
	return out
}

// extractMArg 提取 knowledge/cards 页面里的 mArg JSON。
func extractMArg(page string) map[string]interface{} {
	if m := reMAArg.FindStringSubmatch(page); len(m) >= 2 {
		return core.JObj(core.Parse(m[1]))
	}
	return map[string]interface{}{}
}

// checkboxValue 取章节 li 里 checkbox 的 value（knowledgeid）。
func checkboxValue(li string) string {
	for _, tag := range reInputTag.FindAllString(li, -1) {
		if strings.EqualFold(attr(tag, "type"), "checkbox") {
			if v := attr(tag, "value"); v != "" {
				return v
			}
		}
	}
	return ""
}

// pointTitle 取章节标题。
func pointTitle(li, fallback string) string {
	if m := reClickTitle.FindStringSubmatch(li); len(m) >= 2 {
		if t := cleanText(m[1]); t != "" {
			return t
		}
	}
	return fallback
}

// videosAllPassed cards 里 video/document/live 是否全部完成（workid 不计）。
func videosAllPassed(cardsHTML string) bool {
	vt, vp := 0, 0
	for _, o := range core.JArr(extractMArg(cardsHTML)["attachments"]) {
		card := core.JObj(o)
		switch strings.ToLower(core.JStr(card, "type")) {
		case "video", "document", "live":
			vt++
			if core.JBool(card["isPassed"]) {
				vp++
			}
		}
	}
	return vt > 0 && vp >= vt
}

// pendingWorks 从 cards mArg 中列出未完成的 workid 作业标题。
func pendingWorks(cardsHTML string) []string {
	out := []string{}
	for _, o := range core.JArr(extractMArg(cardsHTML)["attachments"]) {
		card := core.JObj(o)
		if strings.ToLower(core.JStr(card, "type")) != "workid" || core.JBool(card["isPassed"]) {
			continue
		}
		prop := core.JObj(card["property"])
		title := core.JStr(prop, "title")
		if title == "" {
			title = core.JStr(prop, "name")
		}
		if title == "" {
			title = "测验"
		}
		if wid := core.JStr(prop, "workid"); wid != "" {
			n := 8
			if len(wid) < n {
				n = len(wid)
			}
			title += " [" + wid[:n] + "]"
		}
		out = append(out, title)
	}
	return out
}

func isLoginPage(page string) bool {
	lower := strings.ToLower(page)
	return strings.Contains(page, "passport2.chaoxing.com") || strings.Contains(lower, "login")
}

// ---------- 课程列表 / 进度 ----------

func studentCourseURL(courseID, clazzID, cpi string) string {
	return studentURL + "?courseid=" + courseID + "&clazzid=" + clazzID + "&cpi=" + cpi + "&ut=s"
}

func cardsPageURL(clazzID, courseID, knowID, cpi, num string) string {
	return cardsURL + "?clazzid=" + clazzID + "&courseid=" + courseID + "&knowledgeid=" + knowID +
		"&ut=s&cpi=" + cpi + "&v=2025-0424-1038-3&mooc2=1&num=" + num
}

// findInfo 优先用 CourseRow.Extra 里的 clazzId/cpi，缺失时回源列表查询。
func (s *Chaoxing) findInfo(key string, extra map[string]string) *courseInfo {
	if extra != nil {
		if cl := extra["clazzId"]; cl != "" {
			return &courseInfo{CourseID: key, ClazzID: cl, CPI: extra["cpi"]}
		}
	}
	r, err := s.http.PostForm(listURL, listBody, map[string]string{"Referer": listReferer})
	if err != nil {
		return nil
	}
	for _, c := range decodeCourseList(r.Body) {
		if c.CourseID == key {
			cp := c
			return &cp
		}
	}
	return nil
}

// VerifyLogin 登录态探测：courselistdata 一次，返回 VALID/EXPIRED/NONE。
func (s *Chaoxing) VerifyLogin() string {
	s.reloadCookies()
	if s.http.Cookie("_uid") == "" && s.http.Cookie("UID") == "" {
		return "NONE"
	}
	r, err := s.http.PostForm(listURL, listBody, map[string]string{"Referer": listReferer})
	if err == nil && r.OK() && !isLoginPage(r.Body) {
		return "VALID"
	}
	return "EXPIRED"
}

// Courses 列课程；deep=true 时额外统计章节视频进度。
func (s *Chaoxing) Courses(deep bool) ([]core.CourseRow, error) {
	s.reloadCookies()
	if s.http.Cookie("_uid") == "" && s.http.Cookie("UID") == "" {
		return nil, fmt.Errorf("学习通还没登录（缺少 _uid）")
	}
	r, err := s.http.PostForm(listURL, listBody, map[string]string{"Referer": listReferer})
	if err != nil {
		return nil, err
	}
	if !r.OK() || isLoginPage(r.Body) {
		return nil, fmt.Errorf("学习通 cookie 已失效（返回登录页）")
	}
	infos := decodeCourseList(r.Body)

	// 文件夹里的课程（不带 Referer）
	if inter, err := s.http.Get(interactionURL, nil); err == nil {
		for _, fid := range decodeFolders(inter.Body) {
			fb := "courseType=1&courseFolderId=" + fid + "&query=&superstarClass=0"
			if fr, err := s.http.PostForm(listURL, fb, nil); err == nil {
				infos = append(infos, decodeCourseList(fr.Body)...)
			}
		}
	}

	rows := make([]core.CourseRow, 0, len(infos))
	for _, c := range infos {
		total, done, status := 0, 0, "待统计"
		if deep {
			t, d, e := s.decodeVideoProgress(c.CourseID, c.ClazzID, c.CPI)
			if e != nil {
				status = "统计失败：" + e.Error()
			} else {
				total, done = t, d
				if total > 0 && done >= total {
					status = "视频已完成"
				} else if total > 0 {
					status = fmt.Sprintf("待刷视频 %d", total-done)
				} else {
					status = "无视频任务"
				}
			}
		}
		rows = append(rows, core.CourseRow{
			Platform: "chaoxing", Key: c.CourseID, Name: c.Title,
			Total: total, Done: done, Status: status,
			Extra: map[string]string{"clazzId": c.ClazzID, "cpi": c.CPI},
		})
	}
	return rows, nil
}

// decodeVideoProgress 统计章节视频口径进度（workid 不计）。
func (s *Chaoxing) decodeVideoProgress(courseID, clazzID, cpi string) (int, int, error) {
	r, err := s.http.Get(studentCourseURL(courseID, clazzID, cpi), nil)
	if err != nil {
		return 0, 0, err
	}
	total, done := 0, 0
	for _, li := range reLiBlock.FindAllString(r.Body, -1) {
		if !reCurID.MatchString(li) {
			continue
		}
		total++
		if strings.Contains(li, "catalog_state") && strings.Contains(li, "icon_yiwanc") {
			done++
			continue
		}
		if !strings.Contains(li, "knowledgeJobCount") {
			continue
		}
		knowID := checkboxValue(li)
		if knowID == "" {
			continue
		}
		cr, err := s.http.Get(cardsPageURL(clazzID, courseID, knowID, cpi, "0"), nil)
		if err == nil && videosAllPassed(cr.Body) {
			done++
		}
	}
	return total, done, nil
}

// ---------- 刷课 ----------

func (s *Chaoxing) cxPoints(courseID, clazzID, cpi string) ([]cxPoint, error) {
	r, err := s.http.Get(studentCourseURL(courseID, clazzID, cpi), nil)
	if err != nil {
		return nil, err
	}
	out := []cxPoint{}
	for _, li := range reLiBlock.FindAllString(r.Body, -1) {
		m := reCurID.FindStringSubmatch(li)
		if len(m) < 2 {
			continue
		}
		id := m[1]
		finished := strings.Contains(li, "bntHoverTips") && strings.Contains(li, "已完成")
		out = append(out, cxPoint{ID: id, Title: pointTitle(li, id), Finished: finished})
	}
	return out, nil
}

// getJobs 展开章节 cards（num=0..6）里的未完成任务点。
func (s *Chaoxing) getJobs(courseID, clazzID, cpi, pointID string) []cxJob {
	out := []cxJob{}
	for _, num := range []string{"0", "1", "2", "3", "4", "5", "6"} {
		r, err := s.http.Get(cardsPageURL(clazzID, courseID, pointID, cpi, num), nil)
		if err != nil {
			continue
		}
		body := strings.ReplaceAll(r.Body, " ", "")
		for _, o := range core.JArr(extractMArg(body)["attachments"]) {
			card := core.JObj(o)
			if core.JBool(card["isPassed"]) {
				continue
			}
			prop := core.JObj(card["property"])
			typ := strings.ToLower(core.JStr(card, "type"))
			jobID := core.JStr(card, "jobid")
			if jobID == "" {
				jobID = core.JStr(prop, "jobid")
			}
			objectID := core.JStr(prop, "objectid")
			if objectID == "" {
				objectID = core.JStr(card, "objectId")
			}
			play, _ := strconv.ParseInt(core.JStr(card, "playTime"), 10, 64)
			if typ != "" {
				out = append(out, cxJob{
					Type: typ, JobID: jobID, ObjectID: objectID,
					OtherInfo: core.JStr(card, "otherInfo"), JToken: core.JStr(prop, "jtoken"),
					MID: core.JStr(prop, "mid"), AID: core.JStr(card, "aid"), PlayTime: play,
				})
			}
		}
	}
	return out
}

// cxEnc 学习通视频签名（get_enc）。
func cxEnc(clazzID, userid, jobID, objectID string, playingSec, durationSec int64) string {
	raw := fmt.Sprintf("[%s][%s][%s][%s][%d][d_yHJ!$pdA~5][%d][0_%d]",
		clazzID, userid, jobID, objectID, playingSec*1000, durationSec*1000, durationSec)
	sum := md5.Sum([]byte(raw))
	return hex.EncodeToString(sum[:])
}

// studyVideo ananas/status 拿 dtoken → multimedia/log 上报到 duration。
func (s *Chaoxing) studyVideo(job cxJob, courseID, clazzID, cpi string) bool {
	fid := s.http.Cookie("fid")
	if fid == "" {
		fid = "1024"
	}
	st, err := s.http.Get("https://mooc1.chaoxing.com/ananas/status/"+job.ObjectID+"?k="+fid+"&flag=normal", nil)
	if err != nil {
		return false
	}
	so := core.JObj(core.Parse(st.Body))
	dtoken := core.JStr(so, "dtoken")
	duration := int64(core.JNum(so, "duration", 0))
	if dtoken == "" || duration <= 0 {
		return false
	}
	userid := s.http.Cookie("_uid")
	if userid == "" {
		userid = s.http.Cookie("UID")
	}
	enc := cxEnc(clazzID, userid, job.JobID, job.ObjectID, duration, duration)
	rt := "0.9"
	if m := reRT.FindStringSubmatch(job.OtherInfo); len(m) >= 2 && m[1] == "1" {
		rt = "1"
	}
	u := fmt.Sprintf("https://mooc1.chaoxing.com/mooc-ans/multimedia/log/a/%s/%s?clazzId=%s"+
		"&playingTime=%d&duration=%d&clipTime=0_%d&objectId=%s&otherInfo=%s&courseId=%s"+
		"&jobid=%s&userid=%s&isdrag=4&view=pc&enc=%s&dtype=Video&rt=%s&_t=%d",
		cpi, dtoken, clazzID, duration, duration, duration, job.ObjectID, url.QueryEscape(job.OtherInfo),
		courseID, job.JobID, userid, enc, rt, time.Now().UnixMilli())
	rr, err := s.http.Get(u, map[string]string{
		"Referer": "https://mooc1.chaoxing.com/ananas/modules/video/index.html?v=2025-0725-1842",
	})
	if err != nil || rr.Status != 200 {
		return false
	}
	return core.JBool(core.JObj(core.Parse(rr.Body))["isPassed"])
}

// studySimple 文档/阅读任务：GET 一下即完成。
func (s *Chaoxing) studySimple(job cxJob, courseID, clazzID, pointID string) bool {
	var u string
	if job.Type == "document" {
		know := pointID
		if m := reNodeID.FindStringSubmatch(job.OtherInfo); len(m) >= 2 {
			know = m[1]
		}
		u = fmt.Sprintf("https://mooc1.chaoxing.com/ananas/job/document?jobid=%s&knowledgeid=%s"+
			"&courseid=%s&clazzid=%s&jtoken=%s&_dc=%d",
			job.JobID, know, courseID, clazzID, job.JToken, time.Now().UnixMilli())
	} else {
		u = fmt.Sprintf("https://mooc1.chaoxing.com/ananas/job/readv2?jobid=%s&knowledgeid=%s"+
			"&jtoken=%s&courseid=%s&clazzid=%s",
			job.JobID, pointID, job.JToken, courseID, clazzID)
	}
	r, err := s.http.Get(u, nil)
	return err == nil && r.Status == 200
}

// Brush 刷课：遍历课程 → 未完成章节 → 任务点（video/live/document/read）。
func (s *Chaoxing) Brush(rows []core.CourseRow, cb func(name string, pct float64, detail string)) error {
	s.reloadCookies()
	donePoints, totalPoints := 0, 0
	for _, row := range rows {
		info := s.findInfo(row.Key, row.Extra)
		if info == nil {
			cb(row.Name, 100, "跳过：找不到课程信息")
			continue
		}
		points, err := s.cxPoints(info.CourseID, info.ClazzID, info.CPI)
		if err != nil {
			cb(row.Name, 100, "章节读取失败："+err.Error())
			continue
		}
		pending := []cxPoint{}
		for _, p := range points {
			if !p.Finished {
				pending = append(pending, p)
			}
		}
		cb(row.Name, 0, fmt.Sprintf("待刷 %d 章节", len(pending)))
		for i, p := range pending {
			totalPoints++
			jobs := s.getJobs(info.CourseID, info.ClazzID, info.CPI, p.ID)
			ok := true
			for _, j := range jobs {
				var passed bool
				switch j.Type {
				case "video", "live":
					passed = s.studyVideo(j, info.CourseID, info.ClazzID, info.CPI)
				case "document", "read":
					passed = s.studySimple(j, info.CourseID, info.ClazzID, p.ID)
				default:
					passed = true // workid 等作业另算
				}
				if !passed {
					ok = false
				}
				time.Sleep(200 * time.Millisecond)
			}
			if ok {
				donePoints++
			}
			detail := p.Title + " ✓"
			if !ok {
				detail = p.Title + " 部分未完成"
			}
			cb(row.Name, float64(i+1)*100/float64(cxPctDenom(1, len(pending))), detail)
		}
	}
	cb("完成", 100, fmt.Sprintf("学习通刷课结束 %d/%d 章节", donePoints, totalPoints))
	return nil
}

// ---------- 作业扫描 ----------

// ScanHomework 扫描章节里未完成的 workid 任务点。
func (s *Chaoxing) ScanHomework() []core.HomeworkItem {
	out := []core.HomeworkItem{}
	s.reloadCookies()
	rows, err := s.Courses(false)
	if err != nil {
		return out
	}
	for ci, row := range rows {
		info := s.findInfo(row.Key, row.Extra)
		if info == nil {
			continue
		}
		r, err := s.http.Get(studentCourseURL(info.CourseID, info.ClazzID, info.CPI), nil)
		if err != nil {
			continue
		}
		for _, li := range reLiBlock.FindAllString(r.Body, -1) {
			if !reCurID.MatchString(li) || !strings.Contains(li, "knowledgeJobCount") {
				continue
			}
			knowID := checkboxValue(li)
			if knowID == "" {
				continue
			}
			title := pointTitle(li, knowID)
			cr, err := s.http.Get(cardsPageURL(info.ClazzID, info.CourseID, knowID, info.CPI, "0"), nil)
			if err != nil {
				continue
			}
			for _, hw := range pendingWorks(cr.Body) {
				out = append(out, core.HomeworkItem{
					Platform: "chaoxing", Course: row.Name, Name: title + " · " + hw,
					State: "待完成", Key: "cx:" + info.CourseID + ":" + knowID + ":" + hw,
					CourseIndex: ci + 1, Extra: map[string]string{},
				})
			}
		}
	}
	return out
}

// ---------- 账密登录 ----------

// pkcs7 填充（AES 块 16 字节，等价 Java PKCS5Padding）。
func pkcs7Pad(raw []byte) []byte {
	pad := aes.BlockSize - len(raw)%aes.BlockSize
	return append(append([]byte{}, raw...), bytes.Repeat([]byte{byte(pad)}, pad)...)
}

// aesEncrypt 学习通 AES-128-CBC key=iv，输出 Base64。
func aesEncrypt(plain string) (string, error) {
	block, err := aes.NewCipher([]byte(aesKey))
	if err != nil {
		return "", err
	}
	padded := pkcs7Pad([]byte(plain))
	out := make([]byte, len(padded))
	cipher.NewCBCEncrypter(block, []byte(aesKey)).CryptBlocks(out, padded)
	return base64.StdEncoding.EncodeToString(out), nil
}

// LoginPassword 账密登录并保存 cookie。
func LoginPassword(slug, user, pass string) (bool, string) {
	if strings.TrimSpace(user) == "" || strings.TrimSpace(pass) == "" {
		return false, "账号或密码为空"
	}
	uname, err := aesEncrypt(strings.TrimSpace(user))
	if err != nil {
		return false, "AES 加密失败：" + err.Error()
	}
	pwd, err := aesEncrypt(strings.TrimSpace(pass))
	if err != nil {
		return false, "AES 加密失败：" + err.Error()
	}
	body := "fid=-1&uname=" + url.QueryEscape(uname) + "&password=" + url.QueryEscape(pwd) +
		"&refer=https%3A%2F%2Fi.chaoxing.com&t=true&forbidotherlogin=0" +
		"&validate=&doubleFactorLogin=0&independentId=0"
	h := core.NewHttp()
	r, err := h.PostForm(passHost+"/fanyalogin", body, map[string]string{
		"Referer": passHost + "/login?fid=-1&newversion=true&refer=https%3A%2F%2Fi.chaoxing.com",
	})
	if err != nil {
		return false, err.Error()
	}
	o := core.JObj(core.Parse(r.Body))
	if !core.JBool(o["status"]) {
		return false, core.JStr(o, "msg2")
	}
	if err := saveCookiesFor(slug, h); err != nil {
		return true, "登录成功（cookie 保存失败：" + err.Error() + "）"
	}
	return true, "登录成功"
}

// ---------- 二维码登录 ----------

// CxQRSession 学习通二维码登录会话（避免与智慧树 QRSession 冲突）。
type CxQRSession struct {
	mu       sync.RWMutex
	ID       string `json:"id"`
	Slug     string `json:"slug"`
	Platform string `json:"platform"`
	QR       string `json:"qr"` // base64 PNG
	State    string `json:"state"`
	Message  string `json:"message"`
}

func (q *CxQRSession) set(state, message, qr string) {
	q.mu.Lock()
	defer q.mu.Unlock()
	if state != "" {
		q.State = state
	}
	if message != "" {
		q.Message = message
	}
	if qr != "" {
		q.QR = qr
	}
}

func (q *CxQRSession) snapshot() CxQRSession {
	q.mu.RLock()
	defer q.mu.RUnlock()
	return CxQRSession{ID: q.ID, Slug: q.Slug, Platform: q.Platform, QR: q.QR, State: q.State, Message: q.Message}
}

var cxQRSessions sync.Map // map[string]*CxQRSession

// StartCxQR 发起学习通二维码登录，等待二维码就绪后返回会话。
func StartCxQR(slug string) (*CxQRSession, error) {
	id := fmt.Sprintf("CXQ%d-%d", time.Now().UnixMilli(), mathrand.Intn(1000))
	s := &CxQRSession{ID: id, Slug: slug, Platform: "chaoxing", State: "waiting"}
	cxQRSessions.Store(id, s)
	go runCXQR(s)
	for i := 0; i < 80; i++ {
		snap := s.snapshot()
		if snap.QR != "" || snap.State != "waiting" {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	snap := s.snapshot()
	return &snap, nil
}

// PollCxQR 按 id 查询学习通二维码登录状态。
func PollCxQR(id string) *CxQRSession {
	v, ok := cxQRSessions.Load(id)
	if !ok {
		return nil
	}
	s, ok := v.(*CxQRSession)
	if !ok {
		return nil
	}
	snap := s.snapshot()
	return &snap
}

// StartQR 发起学习通二维码登录（web 适配层调用），等待二维码就绪。
func StartQR(slug string) (*CxQRSession, error) { return StartCxQR(slug) }

// PollQR 统一分发：CXQ 前缀为学习通，其余为智慧树，统一返回 *QRSession。
func PollQR(id string) *QRSession {
	if len(id) >= 3 && id[:3] == "CXQ" {
		if c := PollCxQR(id); c != nil {
			return &QRSession{ID: c.ID, Slug: c.Slug, Platform: c.Platform,
				QR: c.QR, State: c.State, Message: c.Message}
		}
		return nil
	}
	return pollZhsQR(id)
}

// extractInput 兼容 value/id 两种顺序。
func extractInput(page, field string) string {
	q := regexp.QuoteMeta(field)
	if m := regexp.MustCompile(`value="([^"]+)"\s+id="` + q + `"`).FindStringSubmatch(page); len(m) >= 2 {
		return m[1]
	}
	if m := regexp.MustCompile(`id="` + q + `"\s+value="([^"]+)"`).FindStringSubmatch(page); len(m) >= 2 {
		return m[1]
	}
	return ""
}

// fetchBytes 带登录 cookie 下载二维码原图（二进制）。
func fetchBytes(u, cookie string) ([]byte, error) {
	req, err := http.NewRequest("GET", u, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0")
	if cookie != "" {
		req.Header.Set("Cookie", cookie)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	return io.ReadAll(resp.Body)
}

func fetchQR(h *core.Http, s *CxQRSession, uuid string) error {
	u := passHost + "/createqr?uuid=" + url.QueryEscape(uuid) + "&fid=-1"
	b, err := fetchBytes(u, h.CookieHeader())
	if err != nil {
		return err
	}
	path := qrPath(s.snapshot().Slug)
	if err := os.MkdirAll(filepath.Dir(path), 0755); err == nil {
		_ = os.WriteFile(path, b, 0644)
	}
	s.set("", "", base64.StdEncoding.EncodeToString(b))
	return nil
}

// runCXQR 登录页取 uuid+enc → 二维码 → 轮询 getauthstatus/v2。
func runCXQR(s *CxQRSession) {
	h := core.NewHttp()
	slug := s.snapshot().Slug
	defer func() {
		if r := recover(); r != nil {
			s.set("failed", fmt.Sprint(r), "")
		}
	}()
	page, err := h.Get(passHost+"/login?fid=-1&newversion=true&refer=https%3A%2F%2Fi.chaoxing.com", nil)
	if err != nil {
		s.set("failed", err.Error(), "")
		return
	}
	uuid := extractInput(page.Body, "uuid")
	encVal := extractInput(page.Body, "enc")
	if uuid == "" || encVal == "" {
		s.set("failed", "无法获取登录令牌", "")
		return
	}
	if err := fetchQR(h, s, uuid); err != nil {
		s.set("failed", err.Error(), "")
		return
	}
	for i := 0; i < 50; i++ {
		time.Sleep(3 * time.Second)
		form := "enc=" + url.QueryEscape(encVal) + "&uuid=" + url.QueryEscape(uuid) +
			"&doubleFactorLogin=0&forbidotherlogin=0"
		r, err := h.PostForm(passHost+"/getauthstatus/v2", form,
			map[string]string{"Referer": passHost + "/login"})
		if err != nil {
			continue
		}
		d := core.JObj(core.JObj(core.Parse(r.Body))["data"])
		if core.JBool(d["status"]) {
			if err := saveCookiesFor(slug, h); err != nil {
				s.set("failed", "cookie 保存失败："+err.Error(), "")
				return
			}
			s.set("success", "登录成功", "")
			return
		}
		switch core.JNum(d, "type", 0) {
		case 4:
			s.set("scanned", "已扫码，请在手机确认", "")
		case 6:
			s.set("expired", "已取消", "")
			return
		case 7:
			s.set("", core.JStr(d, "mes"), "")
		case 2:
			rr, err := h.PostForm(passHost+"/refreshQRCode", "", nil)
			if err != nil {
				continue
			}
			ro := core.JObj(core.Parse(rr.Body))
			uuid, encVal = core.JStr(ro, "uuid"), core.JStr(ro, "enc")
			if uuid == "" {
				s.set("expired", "二维码失效", "")
				return
			}
			if err := fetchQR(h, s, uuid); err != nil {
				s.set("failed", err.Error(), "")
				return
			}
			s.set("waiting", "已刷新二维码", "")
		}
	}
	s.set("expired", "二维码超时", "")
}
