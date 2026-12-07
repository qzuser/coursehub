package platform

import (
	"crypto/md5"
	"encoding/hex"
	"errors"
	"fmt"
	"net/url"
	"regexp"
	"strconv"
	"strings"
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
func (s *Chaoxing) studyVideo(job cxJob, courseID, clazzID, cpi string, cb func(string, float64, string)) bool {
	return s.studyVideoWithRetry(job, courseID, clazzID, cpi, 2, cb)
}

// studyVideoWithRetry 对学习通的 403 风控返回做有限退避重试。
func (s *Chaoxing) studyVideoWithRetry(job cxJob, courseID, clazzID, cpi string, retries int, cb func(string, float64, string)) bool {
	fid := s.http.Cookie("fid")
	if fid == "" {
		fid = "1024"
	}
	userid := s.http.Cookie("_uid")
	if userid == "" {
		userid = s.http.Cookie("UID")
	}
	rt := "0.9"
	if m := reRT.FindStringSubmatch(job.OtherInfo); len(m) >= 2 && m[1] == "1" {
		rt = "1"
	}
	for attempt := 0; attempt <= retries; attempt++ {
		st, err := s.http.Get("https://mooc1.chaoxing.com/ananas/status/"+job.ObjectID+"?k="+fid+"&flag=normal", nil)
		if err != nil {
			cb("诊断", 0, fmt.Sprintf("视频状态请求失败 jobid=%s：%v", job.JobID, err))
			return false
		}
		so := core.JObj(core.Parse(st.Body))
		dtoken := core.JStr(so, "dtoken")
		duration := int64(core.JNum(so, "duration", 0))
		if dtoken == "" || duration <= 0 {
			if st.Status == 403 || cxBlockedBody(st.Body) {
				cb("诊断", 0, fmt.Sprintf("视频状态被拦截 jobid=%s attempt=%d/%d status=%d", job.JobID, attempt+1, retries+1, st.Status))
				time.Sleep(time.Duration(2+attempt*2) * time.Second)
				continue
			}
			cb("诊断", 0, fmt.Sprintf("视频状态无效 jobid=%s status=%d body=%s", job.JobID, st.Status, cxDiagText(st.Body)))
			return false
		}
		enc := cxEnc(clazzID, userid, job.JobID, job.ObjectID, duration, duration)
		u := fmt.Sprintf("https://mooc1.chaoxing.com/mooc-ans/multimedia/log/a/%s/%s?clazzId=%s"+
			"&playingTime=%d&duration=%d&clipTime=0_%d&objectId=%s&otherInfo=%s&courseId=%s"+
			"&jobid=%s&userid=%s&isdrag=4&view=pc&enc=%s&dtype=Video&rt=%s%s&_t=%d",
			cpi, dtoken, clazzID, duration, duration, duration, job.ObjectID, url.QueryEscape(job.OtherInfo),
			courseID, job.JobID, userid, enc, rt, videoExtraParams(job), time.Now().UnixMilli())
		rr, err := s.http.Get(u, map[string]string{
			"Referer": "https://mooc1.chaoxing.com/ananas/modules/video/index.html?v=2025-0725-1842",
		})
		if err != nil || rr.Status != 200 {
			if rr.Status == 403 || err != nil {
				cb("诊断", 0, fmt.Sprintf("视频上报被拦截 jobid=%s attempt=%d/%d status=%d err=%v", job.JobID, attempt+1, retries+1, rr.Status, err))
				time.Sleep(time.Duration(2+attempt*2) * time.Second)
				continue
			}
			cb("诊断", 0, fmt.Sprintf("视频上报失败 jobid=%s status=%d err=%v body=%s", job.JobID, rr.Status, err, cxDiagText(rr.Body)))
			return false
		}
		result := core.JObj(core.Parse(rr.Body))
		passed := core.JBool(result["isPassed"])
		cb("诊断", 0, fmt.Sprintf("视频上报 jobid=%s duration=%d rt=%s dtoken=%s isPassed=%t body=%s",
			job.JobID, duration, rt, cxDiagValue(dtoken), passed, cxDiagText(rr.Body)))
		return passed
	}
	return false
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
