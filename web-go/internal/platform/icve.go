package platform

// icve.go —— 智慧职教（icve）协议 Go 移植版。
// 逐方法对照 Java 的 IcveService.java（prod-api 链路：sso_token → 换票 → 课程/刷课）。
// 作业扫描部分参考 Python 的 tools.py::_hw_icve（作业/测验混在课件列表里，只读）。

import (
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"

	"coursehub/internal/core"
)

const (
	// PORTAL 门户 API 域名。
	PORTAL = "https://www.icve.com.cn/prod-api"
	// AI AI 学习记录 API 域名。
	AI = "https://ai.icve.com.cn/prod-api"
)

// Icve 智慧职教服务，持有换票后的三种凭据与一个带 cookie jar 的 HTTP 客户端。
type Icve struct {
	http        *core.Http
	slug        string
	ssoToken    string
	portalToken string
	aiToken     string
}

// NewIcve 创建服务实例。
func NewIcve() *Icve {
	return &Icve{http: core.NewHttp()}
}

// cell 课件任务（刷课 / 作业扫描共用）。
type cell struct {
	sourceId string
	courseId string
	infoId   string
	fileType string
	name     string
	total    float64 // 时长（秒）；无时长兜底 600
	speed    float64 // 学习进度百分比
	done     bool
	image    bool
}

// studyRecord 上报学习记录的明文 JSON（字段顺序与 Java LinkedHashMap 一致）。
type studyRecord struct {
	ActualNum        float64 `json:"actualNum"`
	LastNum          float64 `json:"lastNum"`
	ResourceTotalNum float64 `json:"resourceTotalNum"`
	TotalNum         float64 `json:"totalNum"`
	StudyDuration    float64 `json:"studyDuration"`
	Speed            float64 `json:"speed"`
	CourseID         string  `json:"courseId"`
	CourseInfoID     string  `json:"courseInfoId"`
	SourceID         string  `json:"sourceId"`
	ID               string  `json:"id"`
}

// enc URL 编码（对应 Java URLEncoder.encode UTF-8）。
func enc(s string) string { return url.QueryEscape(s) }

// sval 把任意 JSON 标量转字符串（对应 Java Json.str(Object)）。
func sval(v interface{}) string {
	if v == nil {
		return ""
	}
	switch x := v.(type) {
	case string:
		return x
	case float64:
		if x == math.Trunc(x) {
			return fmt.Sprintf("%d", int64(x))
		}
		return fmt.Sprintf("%v", x)
	case bool:
		if x {
			return "true"
		}
		return "false"
	default:
		b, _ := json.Marshal(x)
		return string(b)
	}
}

// rowsOf 通用行提取：数组直接返回；对象依次找 rows/data/list/records，
// 内层对象再找 rows/list/records（对应 Java rowsOf）。
func rowsOf(root interface{}) []interface{} {
	if a, ok := root.([]interface{}); ok {
		return a
	}
	o := core.JObj(root)
	for _, k := range []string{"rows", "data", "list", "records"} {
		v, ok := o[k]
		if !ok {
			continue
		}
		if a, ok := v.([]interface{}); ok {
			return a
		}
		if m, ok := v.(map[string]interface{}); ok {
			for _, k2 := range []string{"rows", "list", "records"} {
				if a, ok := m[k2].([]interface{}); ok {
					return a
				}
			}
		}
	}
	return nil
}

// login 门户换票 + AI 域换票（对应 Java login）。
// 顺序：uc/passLogin 拿门户票 → 写 token/zhzj-Token cookie → AI auth/passLogin 拿 AI 票。
func (s *Icve) login() error {
	if s.ssoToken == "" {
		return fmt.Errorf("智慧职教还没登录")
	}
	// 门户票：POST form，token 在 query 上。
	p, err := s.http.PostForm(PORTAL+"/uc/passLogin?token="+enc(s.ssoToken), "", map[string]string{
		"isToken": "false",
		"Referer": "https://www.icve.com.cn/userCenter",
	})
	if err != nil {
		return err
	}
	po := core.JObj(core.Parse(p.Body))
	if core.JNum(po, "code", -1) != 200 {
		return fmt.Errorf("门户换票失败：%s", core.JStr(po, "msg"))
	}
	s.portalToken = core.JStr(po, "data")
	s.http.SetCookie("token", s.ssoToken)
	s.http.SetCookie("zhzj-Token", s.portalToken)

	// AI 票：GET auth/passLogin；失败只影响刷课，不阻断整体（与 Java 一致）。
	a, err := s.http.Get(AI+"/auth/passLogin?token="+enc(s.ssoToken), map[string]string{
		"Referer": "https://ai.icve.com.cn/",
	})
	if err == nil && a.OK() {
		ao := core.JObj(core.Parse(a.Body))
		d := core.JObj(ao["data"])
		s.aiToken = core.JStr(d, "access_token")
		if s.aiToken == "" {
			s.aiToken = core.JStr(d, "accessToken")
		}
	}
	return nil
}

// portalHeaders 门户接口请求头。
func (s *Icve) portalHeaders() map[string]string {
	return map[string]string{
		"Authorization": "Bearer " + s.portalToken,
		"Referer":       "https://www.icve.com.cn/",
	}
}

// aiHeaders AI 学习记录接口请求头。
func (s *Icve) aiHeaders() map[string]string {
	return map[string]string{
		"Authorization": "Bearer " + s.aiToken,
		"X-AI-Token":    "Bearer " + s.aiToken,
		"Referer":       "https://ai.icve.com.cn/app/",
	}
}

// Courses 列课程（myCourse + myLearn 去重）。deep=true 时逐课统计课件完成情况。
func (s *Icve) Courses(deep bool) ([]core.CourseRow, error) {
	if err := s.login(); err != nil {
		return nil, err
	}
	return s.courses(deep)
}

// courses 不含登录的内部列课逻辑，供 ScanHomework 复用避免重复换票。
func (s *Icve) courses(deep bool) ([]core.CourseRow, error) {
	rows := make([]core.CourseRow, 0)
	seen := map[string]bool{}
	for _, endpoint := range []string{"myCourse", "myLearn"} {
		u := fmt.Sprintf("%s/mooc/%s?pageNum=1&pageSize=100", PORTAL, endpoint)
		r, err := s.http.Get(u, s.portalHeaders())
		if err != nil {
			continue
		}
		for _, item := range rowsOf(core.Parse(r.Body)) {
			c := core.JObj(item)
			cid := core.JStr(c, "courseId")
			if cid == "" {
				cid = core.JStr(c, "id")
			}
			infoId := core.JStr(c, "courseInfoId")
			name := core.JStr(c, "courseName")
			if name == "" {
				name = core.JStr(c, "openCourseName")
			}
			if name == "" {
				name = core.JStr(c, "courseInfoName")
			}
			if cid == "" || seen[cid] {
				continue
			}
			seen[cid] = true

			total, done, status := 0, 0, "待统计"
			if deep {
				t, d, err := s.cellStat(cid, infoId)
				if err != nil {
					status = "统计失败：" + err.Error()
				} else {
					total, done = t, d
					switch {
					case total > 0 && done >= total:
						status = "已完成"
					case total > 0:
						status = fmt.Sprintf("待刷 %d", total-done)
					default:
						status = ""
					}
				}
			}
			rows = append(rows, core.CourseRow{
				Platform: "icve",
				Key:      cid,
				Name:     name,
				Total:    total,
				Done:     done,
				Status:   status,
				Extra:    map[string]string{"infoId": infoId},
			})
		}
	}
	return rows, nil
}

// cellStat 统计某门课课件总数与已完成数（对应 Java cellStat）。
func (s *Icve) cellStat(courseId, infoId string) (int, int, error) {
	base := AI + "/course/studyRecord/"
	doneR, err := s.http.Get(base+"completed/courseware?courseInfoId="+enc(infoId)+"&courseId="+enc(courseId), s.aiHeaders())
	if err != nil {
		return 0, 0, err
	}
	doneSet := map[string]bool{}
	for _, id := range rowsOf(core.Parse(doneR.Body)) {
		doneSet[sval(id)] = true
	}

	cellR, err := s.http.Get(base+"getCellStudyList?courseInfoId="+enc(infoId)+"&courseId="+enc(courseId)+"&pageNum=1&pageSize=500", s.aiHeaders())
	if err != nil {
		return 0, 0, err
	}
	cells := rowsOf(core.Parse(cellR.Body))
	done := 0
	for _, item := range cells {
		c := core.JObj(item)
		sid := core.JStr(c, "sourceId")
		if sid == "" {
			sid = core.JStr(c, "nodeId")
		}
		if doneSet[sid] {
			done++
		}
	}
	return len(cells), done, nil
}

// collectCells 列出某门课所有课件 + 已完成集合（对应 Java collectCells）。
func (s *Icve) collectCells(courseId, infoId string) ([]cell, error) {
	base := AI + "/course/studyRecord/"
	doneR, err := s.http.Get(base+"completed/courseware?courseInfoId="+enc(infoId)+"&courseId="+enc(courseId), s.aiHeaders())
	if err != nil {
		return nil, err
	}
	doneSet := map[string]bool{}
	for _, id := range rowsOf(core.Parse(doneR.Body)) {
		doneSet[sval(id)] = true
	}

	cellR, err := s.http.Get(base+"getCellStudyList?courseInfoId="+enc(infoId)+"&courseId="+enc(courseId)+"&pageNum=1&pageSize=500", s.aiHeaders())
	if err != nil {
		return nil, err
	}
	out := make([]cell, 0)
	for _, item := range rowsOf(core.Parse(cellR.Body)) {
		c := core.JObj(item)
		sid := core.JStr(c, "sourceId")
		if sid == "" {
			sid = core.JStr(c, "nodeId")
		}
		if sid == "" {
			continue
		}
		sec := float64(core.JNum(c, "videoTime", 0))
		ft := core.JStr(c, "fileType")
		if ft == "" {
			ft = core.JStr(c, "file_type")
		}
		nm := core.JStr(c, "name")
		if nm == "" {
			nm = core.JStr(c, "fileName")
		}
		if nm == "" {
			nm = core.JStr(c, "cellName")
		}
		spd := float64(core.JNum(c, "speed", 0))
		if spd == 0 {
			spd = float64(core.JNum(c, "studySpeed", 0))
		}
		if spd == 0 {
			spd = float64(core.JNum(c, "completeRate", 0))
		}
		if spd == 0 {
			spd = float64(core.JNum(c, "progress", 0))
		}
		isImage := strings.EqualFold(ft, "image")
		if sec <= 0 {
			sec = 600 // 无时长兜底 10 分钟
		}
		out = append(out, cell{
			sourceId: sid, courseId: courseId, infoId: infoId,
			fileType: ft, name: nm, total: sec, speed: spd,
			done: doneSet[sid], image: isImage,
		})
	}
	return out, nil
}

// beat 上报一次学习记录（明文 JSON，aiHeaders）。失败返回 false。
func (s *Icve) beat(c cell, pos float64) bool {
	rec := studyRecord{
		ActualNum:        pos,
		LastNum:          pos,
		ResourceTotalNum: c.total,
		TotalNum:         c.total,
		StudyDuration:    c.total,
		Speed:            100.0,
		CourseID:         c.courseId,
		CourseInfoID:     c.infoId,
		SourceID:         c.sourceId,
		ID:               randomUUID(),
	}
	body, _ := json.Marshal(rec)
	r, err := s.http.PostJSON(AI+"/course/studyRecord", string(body), s.aiHeaders())
	if err != nil {
		return false
	}
	return core.JNum(core.JObj(core.Parse(r.Body)), "code", -1) == 200
}

// Brush 刷课：逐课取未完成的课件，分段上报学习记录。
// 图片类课件只报一次；视频按每 5 秒一段上报，失败重试一次。
func (s *Icve) Brush(rows []core.CourseRow, cb func(string, float64, string)) error {
	if err := s.login(); err != nil {
		return err
	}
	totalCells, doneCells := 0, 0
	failures := []error{}
	for _, row := range rows {
		infoId := ""
		if row.Extra != nil {
			infoId = row.Extra["infoId"]
		}
		if infoId == "" {
			infoId = row.Key
		}
		cells, err := s.collectCells(row.Key, infoId)
		if err != nil {
			failures = append(failures, fmt.Errorf("%s 课件读取：%w", row.Name, err))
			continue
		}
		pending := make([]cell, 0)
		for _, c := range cells {
			if !c.done {
				pending = append(pending, c)
			}
		}
		if cb != nil {
			cb(row.Name, 0, fmt.Sprintf("待刷 %d 个课件", len(pending)))
		}

		ci := 0
		for _, c := range pending {
			ci++
			totalCells++
			n := 1
			if !c.image {
				n = int(math.Ceil(c.total / 5.0))
			}
			for i := 1; i <= n; i++ {
				pos := c.total
				if i != n {
					pos = math.Min(c.total, float64(i)*5.0)
				}
				if !s.beat(c, pos) {
					time.Sleep(1500 * time.Millisecond)
					if !s.beat(c, pos) { // 失败重试一次
						failures = append(failures, fmt.Errorf("%s 课件 %s 上报失败", row.Name, c.sourceId))
					}
				}
				if i%2 == 0 || i == n {
					time.Sleep(120 * time.Millisecond)
				}
			}
			doneCells++
			if cb != nil {
				pct := float64(ci) * 100.0 / float64(max(1, len(pending)))
				cb(row.Name, pct, fmt.Sprintf("课件 %d/%d", ci, len(pending)))
			}
		}
	}
	if cb != nil {
		cb("完成", 100, fmt.Sprintf("职教刷课结束 %d/%d", doneCells, totalCells))
	}
	return errors.Join(failures...)
}

// ScanHomework 作业类课件扫描：作业/测验混在课件列表里，只能列状态不能作答。
// 按 file_type 识别作业类，进度达标（done 或 speed>=100）记为 state=4，否则 1。
func (s *Icve) ScanHomework() []core.HomeworkItem {
	if err := s.login(); err != nil {
		return nil
	}
	rows, err := s.courses(false)
	if err != nil {
		return nil
	}

	// 作业类 fileType（与 Python 的 WORK_TYPES / SKIP_TYPES 一致）。
	workTypes := map[string]bool{}
	for _, t := range []string{"作业", "测验", "考试", "讨论", "课堂活动", "签到", "homework", "exam", "quiz", "topic", "discussion"} {
		workTypes[strings.ToLower(t)] = true
	}

	out := make([]core.HomeworkItem, 0)
	for ci, row := range rows {
		infoId := ""
		if row.Extra != nil {
			infoId = row.Extra["infoId"]
		}
		if infoId == "" {
			infoId = row.Key
		}
		cells, err := s.collectCells(row.Key, infoId)
		if err != nil {
			continue
		}
		for _, c := range cells {
			if !workTypes[strings.ToLower(strings.TrimSpace(c.fileType))] {
				continue
			}
			state := "1"
			if c.done || c.speed >= 100 {
				state = "4"
			}
			out = append(out, core.HomeworkItem{
				Platform:    "icve",
				Course:      row.Name,
				Name:        c.name,
				State:       state,
				Key:         c.sourceId,
				CourseIndex: ci + 1,
				Extra: map[string]string{
					"infoId":   infoId,
					"courseId": row.Key,
					"fileType": c.fileType,
					"score":    fmt.Sprintf("%.0f%%", c.speed),
				},
			})
		}
	}
	return out
}

// LoadAuth 从指定 state 目录读 session.json 里的 sso_token，再换票（auth/passLogin + uc/passLogin）。
// stateDir 为空时回退到 profiles/<slug>/state（兼容旧调用）。
func (s *Icve) LoadAuth(slug, stateDir string) error {
	if !core.ValidSlug(slug) {
		return fmt.Errorf("无效的档案名：%q", slug)
	}
	s.slug = slug
	if stateDir == "" {
		stateDir = filepath.Join("profiles", slug, "state")
	}
	path := filepath.Join(stateDir, "session.json")
	data, err := os.ReadFile(path)
	if err != nil {
		return fmt.Errorf("读取登录态失败：%w", err)
	}
	sess := core.JObj(core.Parse(string(data)))
	s.ssoToken = strings.TrimSpace(core.JStr(sess, "sso_token"))
	if s.ssoToken == "" {
		return fmt.Errorf("session.json 里没有 sso_token")
	}
	return s.login()
}

// SaveToken 写指定 state 目录的 session.json，保存 sso_token 与保存时间。
func SaveToken(slug, token, stateDir string) error {
	if !core.ValidSlug(slug) {
		return fmt.Errorf("无效的档案名：%q", slug)
	}
	if stateDir == "" {
		stateDir = filepath.Join("profiles", slug, "state")
	}
	dir := stateDir
	if err := os.MkdirAll(dir, 0755); err != nil {
		return err
	}
	sess := map[string]string{
		"sso_token": token,
		"saved_at":  time.Now().Format(time.RFC3339),
	}
	b, _ := json.MarshalIndent(sess, "", "  ")
	return os.WriteFile(filepath.Join(dir, "session.json"), b, 0644)
}

// VerifyLogin 登录态探测：尝试换票并列一门课，返回 VALID / EXPIRED / NONE。
func (s *Icve) VerifyLogin() string {
	if s.ssoToken == "" {
		return "NONE"
	}
	if err := s.login(); err != nil {
		return "EXPIRED"
	}
	if _, err := s.http.Get(PORTAL+"/mooc/myCourse?pageNum=1&pageSize=1", s.portalHeaders()); err != nil {
		return "EXPIRED"
	}
	return "VALID"
}

// randomUUID 标准库实现的 UUID v4（大写，对应 Java UUID.randomUUID().toString().toUpperCase()）。
func randomUUID() string {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		return fmt.Sprintf("%08X-%04X-%04X-%04X-%012X", time.Now().UnixNano(), 0, 0, 0, 0)
	}
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	return strings.ToUpper(fmt.Sprintf("%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:16]))
}
