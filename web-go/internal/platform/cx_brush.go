package platform

import (
	"crypto/md5"
	"encoding/hex"
	"errors"
	"fmt"
	"math/rand"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"coursehub/internal/core"
)

// ---------- 刷课 ----------

func cxPctDenom(a, b int) int {
	if a > b {
		return a
	}
	return b
}

var reCxDiagTag = regexp.MustCompile(`(?is)<[^>]+>`)

func cxDiagText(body string) string {
	s := reCxDiagTag.ReplaceAllString(body, " ")
	s = strings.Join(strings.Fields(s), " ")
	if len(s) > 160 {
		return s[:160]
	}
	return s
}

func cxDiagValue(v string) string {
	if len(v) > 64 {
		return v[:64]
	}
	return v
}

func cxBlockedBody(body string) bool {
	text := cxDiagText(body)
	return strings.Contains(text, "验证码") || strings.Contains(text, "validate") ||
		strings.Contains(text, "访问频繁") || strings.Contains(text, "操作频繁")
}

// videoPassedRatio cards 里 video/document/live 的完成比例（0~1，workid 不计）。
func videoPassedRatio(cardsHTML string) float64 {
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
	if vt == 0 {
		return 0
	}
	return float64(vp) / float64(vt)
}

// videosAllPassed cards 里 video/document/live 是否全部完成（workid 不计）。
func videosAllPassed(cardsHTML string) bool {
	return videoPassedRatio(cardsHTML) >= 1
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
					FaceEnc: core.JStr(prop, "videoFaceCaptureEnc"),
					AttDur:  core.JStr(card, "attDuration"),
					AttEnc:  core.JStr(card, "attDurationEnc"),
					RT:      core.JStr(prop, "rt"),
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

// THRESHOLD / Video+Audio headers：对齐上游 config.py。
const cxThreshold = 1 * time.Second

var (
	cxVideoHeaders = map[string]string{"Referer": "https://mooc1.chaoxing.com/ananas/modules/video/index.html?v=2025-0725-1842"}
	cxAudioHeaders = map[string]string{"Referer": "https://mooc1.chaoxing.com/ananas/modules/audio/index_new.html?v=2025-0725-1842"}
)

// cxRateLimiter 对齐上游 rate_limiter.limit_rate(random_min, random_max)。
type cxRateLimiter struct{ mu sync.Mutex }

func (r *cxRateLimiter) limit(minMS, maxMS int) {
	if maxMS <= 0 {
		return
	}
	d := minMS
	if maxMS > minMS {
		d += rand.Intn(maxMS - minMS + 1)
	}
	r.mu.Lock()
	time.Sleep(time.Duration(d) * time.Millisecond)
	r.mu.Unlock()
}

var cxVideoLimiter cxRateLimiter

// cloneValues 复制 url.Values。
func cloneValues(v url.Values) url.Values {
	out := url.Values{}
	for k, vals := range v {
		for _, x := range vals {
			out.Add(k, x)
		}
	}
	return out
}

// cxLogParams 构造 multimedia/log 的完整 query（对齐 base.py:714-745）。
func (s *Chaoxing) cxLogParams(job cxJob, courseID, clazzID, cpi, dtoken string,
	duration, playingTime int64, dtype string, isdrag int) url.Values {
	userid := s.http.Cookie("_uid")
	if userid == "" {
		userid = s.http.Cookie("UID")
	}
	enc := cxEnc(clazzID, userid, job.JobID, job.ObjectID, playingTime, duration)
	q := url.Values{}
	q.Set("clazzId", clazzID)
	q.Set("playingTime", strconv.FormatInt(playingTime, 10))
	q.Set("duration", strconv.FormatInt(duration, 10))
	q.Set("clipTime", "0_"+strconv.FormatInt(duration, 10))
	q.Set("objectId", job.ObjectID)
	q.Set("otherInfo", job.OtherInfo)
	q.Set("courseId", courseID)
	q.Set("jobid", job.JobID)
	q.Set("userid", userid)
	q.Set("isdrag", strconv.Itoa(isdrag))
	q.Set("view", "pc")
	q.Set("enc", enc)
	q.Set("dtype", dtype) // Video / Audio
	if job.FaceEnc != "" {
		q.Set("videoFaceCaptureEnc", job.FaceEnc)
	}
	if job.AttDur != "" {
		q.Set("attDuration", job.AttDur)
	}
	if job.AttEnc != "" {
		q.Set("attDurationEnc", job.AttEnc)
	}
	return q
}

// cxVideoLog 发一次进度上报，返回 (isPassed, status)。rt 三段逻辑对齐 base.py:782-830。
func (s *Chaoxing) cxVideoLog(job cxJob, q url.Values, cpi, dtoken string,
	headers map[string]string, rt string) (bool, int) {
	cxVideoLimiter.limit(0, 2000)
	base := "https://mooc1.chaoxing.com/mooc-ans/multimedia/log/a/" + cpi + "/" + dtoken
	doReq := func(rtVal string) (core.Resp, error) {
		qq := cloneValues(q)
		qq.Set("rt", rtVal)
		qq.Set("_t", strconv.FormatInt(time.Now().UnixMilli(), 10))
		resp, err := s.http.Get(base+"?"+qq.Encode(), headers)
		if err == nil && (resp.Status == 403 || strings.Contains(resp.Body, "验证码") || strings.Contains(resp.Body, "validate")) {
			// 对齐上游 perform_request：验证码拦截后带新时间戳重试一次。
			cxVideoLimiter.limit(500, 2000)
			qq.Set("_t", strconv.FormatInt(time.Now().UnixMilli(), 10))
			resp2, err2 := s.http.Get(base+"?"+qq.Encode(), headers)
			if err2 == nil {
				resp = resp2
			} else {
				err = err2
			}
		}
		return resp, err
	}
	rtVal := rt
	if rtVal == "" {
		rtVal = strings.TrimSpace(job.RT)
	}
	if rtVal == "" {
		if m := reRT.FindStringSubmatch(job.OtherInfo); len(m) >= 2 {
			if m[1] == "d" {
				rtVal = "0.9"
			} else {
				rtVal = "1"
			}
		}
	}
	var resp core.Resp
	var err error
	if rtVal != "" {
		resp, err = doReq(rtVal)
	} else {
		for _, tryRT := range []string{"0.9", "1"} {
			resp, err = doReq(tryRT)
			if err != nil {
				continue
			}
			if resp.Status == 200 {
				return core.JBool(core.JObj(core.Parse(resp.Body))["isPassed"]), 200
			}
			if resp.Status != 403 {
				break
			}
		}
		return false, resp.Status
	}
	if err != nil {
		return false, 0
	}
	if resp.Status == 200 {
		return core.JBool(core.JObj(core.Parse(resp.Body))["isPassed"]), 200
	}
	return false, resp.Status
}

// refreshMeta 403 后重拉 ananas/status 换新 dtoken（对齐 _recover_after_forbidden）。
func (s *Chaoxing) refreshMeta(job cxJob, headers map[string]string) (string, int64, bool) {
	s.reloadCookies()
	u := "https://mooc1.chaoxing.com/ananas/status/" + job.ObjectID + "?k=" + s.getFID() + "&flag=normal"
	r, err := s.http.Get(u, headers)
	if err != nil || r.Status != 200 {
		return "", 0, false
	}
	o := core.JObj(core.Parse(r.Body))
	if core.JStr(o, "status") != "success" {
		return "", 0, false
	}
	return core.JStr(o, "dtoken"), int64(core.JNum(o, "duration", 0)), true
}

// getFID 对齐上游 get_fid：cookie fid，缺省 1024。
func (s *Chaoxing) getFID() string {
	if v := s.http.Cookie("fid"); v != "" {
		return v
	}
	return "1024"
}

// studyVideo 对齐 chaoxing study_video：首次探测 duration/isdrag=4 → 渐进播放循环 → 403 刷新 → Video 失败回退 Audio。
func (s *Chaoxing) studyVideo(job cxJob, courseID, clazzID, cpi string, cb func(string, float64, string)) bool {
	if s.studyVideoType(job, courseID, clazzID, cpi, "Video", cb) {
		return true
	}
	// 对齐上游 process_job：Video 失败后尝试 Audio 解码。
	cb("诊断", 0, fmt.Sprintf("视频任务失败，尝试音频解码 jobid=%s", job.JobID))
	return s.studyVideoType(job, courseID, clazzID, cpi, "Audio", cb)
}

// studyVideoWithRetry 保留上游重试入口（兼容原调用）。
func (s *Chaoxing) studyVideoWithRetry(job cxJob, courseID, clazzID, cpi string, retries int, cb func(string, float64, string)) bool {
	return s.studyVideo(job, courseID, clazzID, cpi, cb)
}

// studyVideoType 单类型（Video/Audio）完整上报流程。
func (s *Chaoxing) studyVideoType(job cxJob, courseID, clazzID, cpi, dtype string, cb func(string, float64, string)) bool {
	headers := cxVideoHeaders
	if dtype == "Audio" {
		headers = cxAudioHeaders
	}
	st, err := s.http.Get("https://mooc1.chaoxing.com/ananas/status/"+job.ObjectID+"?k="+s.getFID()+"&flag=normal", headers)
	if err != nil {
		cb("诊断", 0, fmt.Sprintf("视频状态请求失败 jobid=%s err=%v", job.JobID, err))
		return false
	}
	so := core.JObj(core.Parse(st.Body))
	if core.JStr(so, "status") != "success" {
		if st.Status == 403 || cxBlockedBody(st.Body) {
			cb("诊断", 0, fmt.Sprintf("视频状态被拦截 jobid=%s status=%d", job.JobID, st.Status))
		}
		return false
	}
	dtoken := core.JStr(so, "dtoken")
	duration := int64(core.JNum(so, "duration", 0))
	playTime := job.PlayTime / 1000
	if dtoken == "" || duration <= 0 {
		return false
	}

	// 首次探测：playingTime=duration, isdrag=4（对齐 base.py:914）。
	q := s.cxLogParams(job, courseID, clazzID, cpi, dtoken, duration, duration, dtype, 4)
	passed, state := s.cxVideoLog(job, q, cpi, dtoken, headers, "")
	if passed {
		return true
	}

	lastLogTime := int64(0)
	waitTime := int64(30 + rand.Intn(61)) // 30-90s
	lastIter := time.Now()
	forbiddenRetry := 0
	const maxForbiddenRetry = 2
	for !passed {
		if playTime-lastLogTime >= waitTime || playTime == duration {
			q = s.cxLogParams(job, courseID, clazzID, cpi, dtoken, duration, playTime, dtype, 3)
			passed, state = s.cxVideoLog(job, q, cpi, dtoken, headers, "")
			if state == 403 {
				if forbiddenRetry >= maxForbiddenRetry {
					cb("诊断", 0, fmt.Sprintf("403重试失败跳过 jobid=%s", job.JobID))
					return false
				}
				forbiddenRetry++
				time.Sleep(time.Duration(2+rand.Intn(3)) * time.Second)
				nd, ndur, ok := s.refreshMeta(job, headers)
				if !ok || nd == "" || ndur <= 0 {
					cb("诊断", 0, fmt.Sprintf("会话恢复失败 jobid=%s", job.JobID))
					return false
				}
				dtoken, duration = nd, ndur
				continue
			}
			if !passed && state != 200 {
				return false
			}
			waitTime = int64(30 + rand.Intn(61))
			lastLogTime = playTime
		}
		if passed {
			break
		}
		now := time.Now()
		dt := now.Sub(lastIter).Seconds() // speed=1（学习通不建议倍速）
		lastIter = now
		playTime += int64(dt)
		if playTime > duration {
			playTime = duration
		}
		time.Sleep(cxThreshold)
	}
	return true
}

// videoExtraParams 对齐上游 video_progress_log：有值才带上，避免破坏旧接口。
func videoExtraParams(job cxJob) string {
	var b strings.Builder
	if job.FaceEnc != "" {
		b.WriteString("&videoFaceCaptureEnc=")
		b.WriteString(url.QueryEscape(job.FaceEnc))
	}
	if job.AttDur != "" {
		b.WriteString("&attDuration=")
		b.WriteString(url.QueryEscape(job.AttDur))
	}
	if job.AttEnc != "" {
		b.WriteString("&attDurationEnc=")
		b.WriteString(url.QueryEscape(job.AttEnc))
	}
	return b.String()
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
	var errs []error
	for _, row := range rows {
		info := s.findInfo(row.Key, row.Extra)
		if info == nil {
			cb(row.Name, 100, "跳过：找不到课程信息")
			errs = append(errs, fmt.Errorf("%s：找不到课程信息", row.Name))
			continue
		}
		points, err := s.cxPoints(info.CourseID, info.ClazzID, info.CPI)
		if err != nil {
			cb(row.Name, 100, "章节读取失败："+err.Error())
			errs = append(errs, fmt.Errorf("%s：章节读取失败：%w", row.Name, err))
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
					passed = s.studyVideo(j, info.CourseID, info.ClazzID, info.CPI, cb)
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
			detail := p.Title + " 部分未完成"
			if len(jobs) == 0 {
				detail = p.Title + " 无可刷任务点"
				errs = append(errs, fmt.Errorf("%s：%s：无可刷任务点", row.Name, p.Title))
			} else if ok {
				donePoints++
				detail = p.Title + " ✓"
			} else {
				errs = append(errs, fmt.Errorf("%s：%s：部分任务点未完成", row.Name, p.Title))
			}
			cb(row.Name, float64(i+1)*100/float64(cxPctDenom(1, len(pending))), detail)
		}
	}
	cb("完成", 100, fmt.Sprintf("学习通刷课结束 %d/%d 章节", donePoints, totalPoints))
	return errors.Join(errs...)
}
