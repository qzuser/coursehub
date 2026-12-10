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
	"errors"
	"fmt"
	"html"
	"io"
	"math/rand"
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
	slug     string
	stateDir string // 若由 web 适配层传绝对路径，直接写到该目录
	http     *core.Http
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
	Name      string
	ObjectID  string
	OtherInfo string
	JToken    string
	MID       string
	AID       string
	PlayTime  int64
	RT        string // property.rt
	AttDur    string // attDuration
	AttDurEnc string // attDurationEnc
	FaceEnc   string // videoFaceCaptureEnc
	WorkID    string // workid（章节检测）
	CardID    string
	KnowIDref string // property.knowledgeid（document/read 用）
}

// StudyResult 对齐 chaoxing 的结果枚举。
type StudyResult int

const (
	resSuccess StudyResult = iota
	resError
	resForbidden
)

// ---------- chaoxing 常量（对齐 gc 模块） ----------

var (
	cxVideoHeaders = map[string]string{
		"Referer": "https://mooc1.chaoxing.com/ananas/modules/video/index.html?v=2025-0725-1842",
	}
	cxAudioHeaders = map[string]string{
		"Referer": "https://mooc1.chaoxing.com/ananas/modules/audio/index_new.html?v=2025-0725-1842",
	}
	// THRESHOLD：对齐 gc.THRESHOLD=1（config.py）。
	cxThreshold = time.Second
)

// ---------- 正则（包级复用） ----------

var (
	reDivAny     = regexp.MustCompile(`(?i)<div\b[^>]*class\s*=\s*["'][^"']*["'][^>]*>`)
	reInputTag   = regexp.MustCompile(`(?i)<input\b[^>]*>`)
	reAnchor     = regexp.MustCompile(`(?i)<a\b[^>]*href\s*=\s*["']([^"']*)["'][^>]*>`)
	reCourseName = regexp.MustCompile(`(?is)<span\b[^>]*class\s*=\s*["'][^"']*course-name[^"']*["'][^>]*>(.*?)</span>`)
	reNameTag    = regexp.MustCompile(`(?is)<span\b[^>]*class\s*=\s*["'][^"']*course-name[^"']*["'][^>]*>`)
	reTag        = regexp.MustCompile(`<[^>]+>`)
	reCPI        = regexp.MustCompile(`cpi=([^&]*)`)
	reCurID      = regexp.MustCompile(`(?i)\bid\s*=\s*["']cur(\d{1,20})["']`)
	reLiBlock    = regexp.MustCompile(`(?is)<li\b[^>]*>.*?</li>`)
	reFileList   = regexp.MustCompile(`(?is)<ul\b[^>]*class\s*=\s*["'][^"']*file-list[^"']*["'][^>]*>.*?</ul>`)
	reLiFileID   = regexp.MustCompile(`(?i)<li\b[^>]*\bfileid\s*=\s*["']([^"']*)["'][^>]*>`)
	reClickTitle = regexp.MustCompile(`(?is)<a\b[^>]*class\s*=\s*["'][^"']*clicktitle[^"']*["'][^>]*>(.*?)</a>`)
	reMAArg      = regexp.MustCompile(`(?s)mArg\s*=\s*(\{.*?\});`)
	reRT         = regexp.MustCompile(`-rt_([1d])`)
	reNodeID     = regexp.MustCompile(`nodeId_(.*?)-`)
	reAttrClass  = regexp.MustCompile(`(?i)\bclass\s*=\s*["']([^"']*)["']`)
	reAttrValue  = regexp.MustCompile(`(?i)\bvalue\s*=\s*["']([^"']*)["']`)
	reAttrType   = regexp.MustCompile(`(?i)\btype\s*=\s*["']([^"']*)["']`)
	reAttrID     = regexp.MustCompile(`(?i)\bid\s*=\s*["']([^"']*)["']`)
	reAttrTitle  = regexp.MustCompile(`(?i)\btitle\s*=\s*["']([^"']*)["']`)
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

func qrPath(slug, stateDir string) string {
	if !core.ValidSlug(slug) {
		slug = "default"
	}
	if stateDir != "" {
		return filepath.Join(stateDir, "qrcode_cx.png")
	}
	return filepath.Join("profiles", slug, "state", "qrcode_cx.png")
}

// stateCookiePath 优先用构造时传入的 state 目录，否则按 profiles/<slug>/state 约定。
func stateCookiePath(slug, stateDir string) string {
	if stateDir != "" {
		return filepath.Join(stateDir, "chaoxing_cookies.txt")
	}
	if !core.ValidSlug(slug) {
		slug = "default"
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

// saveCookiesFor 写出 cookie 到指定 state 目录。
func saveCookiesFor(slug, stateDir string, h *core.Http) error {
	path := stateCookiePath(slug, stateDir)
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

// jobInfo 对齐 chaoxing _extract_job_info：从 cards_data.defaults 提取。
type cxJobInfo struct {
	KToken   string
	MtEnc    string
	ReportTI int64 // reportTimeInterval
	DefEnc   string
	CardID   string
	CPI      string
	QnEnc    string
	KnowID   string
	NotOpen  bool
}

// extractJobInfo 从 mArg defaults 拿 ktoken/mtEnc/defenc/qnenc 等（章节检测提交用）。
func extractJobInfo(cardsData map[string]interface{}) cxJobInfo {
	ji := cxJobInfo{ReportTI: 60}
	def := core.JObj(cardsData["defaults"])
	if len(def) == 0 {
		return ji
	}
	ji.KToken = core.JStr(def, "ktoken")
	ji.MtEnc = core.JStr(def, "mtEnc")
	if v := core.JNum(def, "reportTimeInterval", 60); v > 0 {
		ji.ReportTI = int64(v)
	}
	ji.DefEnc = core.JStr(def, "defenc")
	ji.CardID = core.JStr(def, "cardid")
	ji.CPI = core.JStr(def, "cpi")
	ji.QnEnc = core.JStr(def, "qnenc")
	ji.KnowID = core.JStr(def, "knowledgeid")
	return ji
}

// jstrAny 从 card/property 两级取字符串字段（对齐 chaoxing 的 card.get / property.get 双查）。
func jstrAny(card, prop map[string]interface{}, keys ...string) string {
	for _, k := range keys {
		if v := core.JStr(card, k); v != "" {
			return v
		}
	}
	if len(prop) > 0 {
		for _, k := range keys {
			if v := core.JStr(prop, k); v != "" {
				return v
			}
		}
	}
	return ""
}

// processReadTask 对齐 _process_read_task：job 为 None 时的阅读任务。
func processReadTask(card map[string]interface{}) *cxJob {
	prop := core.JObj(card["property"])
	jobID := jstrAny(card, prop, "jobid")
	knowID := jstrAny(card, prop, "knowledgeid")
	jtok := jstrAny(card, prop, "jtoken")
	if jobID == "" || jtok == "" {
		return nil
	}
	return &cxJob{Type: "read", JobID: jobID, JToken: jtok, OtherInfo: knowID,
		Name: jstrAny(card, prop, "name", "title")}
}

// processWorkTask 对齐 _process_work_task：章节检测。
func processWorkTask(card map[string]interface{}) *cxJob {
	prop := core.JObj(card["property"])
	jobID := jstrAny(card, prop, "jobid")
	workID := jstrAny(card, prop, "workid")
	if jobID == "" && workID == "" {
		return nil
	}
	return &cxJob{Type: "workid", JobID: jobID, WorkID: workID,
		ObjectID: jstrAny(card, prop, "objectId", "objectid"),
		JToken:   jstrAny(card, prop, "jtoken"),
		Name:     jstrAny(card, prop, "title", "name")}
}

// processDocumentTask 对齐 _process_document_task。
func processDocumentTask(card map[string]interface{}) *cxJob {
	prop := core.JObj(card["property"])
	jobID := jstrAny(card, prop, "jobid")
	if jobID == "" {
		return nil
	}
	return &cxJob{Type: "document", JobID: jobID,
		ObjectID:  jstrAny(card, prop, "objectId", "objectid"),
		OtherInfo: core.JStr(card, "otherInfo"),
		JToken:    jstrAny(card, prop, "jtoken"),
		Name:      jstrAny(card, prop, "name", "title"),
		KnowIDref: jstrAny(card, prop, "knowledgeid")}
}

// processVideoTask 对齐 _process_video_task。
func processVideoTask(card map[string]interface{}) *cxJob {
	prop := core.JObj(card["property"])
	jobID := jstrAny(card, prop, "jobid")
	objID := jstrAny(card, prop, "objectId", "objectid")
	if jobID == "" || objID == "" {
		return nil
	}
	play, _ := strconv.ParseInt(core.JStr(card, "playTime"), 10, 64)
	return &cxJob{Type: "video", JobID: jobID, ObjectID: objID,
		Name:      jstrAny(card, prop, "name"),
		OtherInfo: core.JStr(card, "otherInfo"),
		MID:       core.JStr(card, "mid"),
		AID:       core.JStr(card, "aid"),
		PlayTime:  play,
		RT:        jstrAny(card, prop, "rt"),
		AttDur:    jstrAny(card, prop, "attDuration"),
		AttDurEnc: jstrAny(card, prop, "attDurationEnc"),
		FaceEnc:   jstrAny(card, prop, "videoFaceCaptureEnc")}
}

// processAttachmentCards 对齐 _process_attachment_cards：job==null 走 read、otherInfo 按 & split。
func processAttachmentCards(cards []interface{}) []cxJob {
	out := []cxJob{}
	for _, o := range cards {
		card := core.JObj(o)
		if core.JBool(card["isPassed"]) {
			continue
		}
		// job 为 null → 阅读类
		if _, hasJob := card["job"]; !hasJob || card["job"] == nil {
			if rj := processReadTask(card); rj != nil {
				out = append(out, *rj)
			}
			continue
		}
		// otherInfo 取 & 前第一段（chaoxing: Fixing other info... split('&')[0]）
		if oi := core.JStr(card, "otherInfo"); strings.Contains(oi, "&") {
			card["otherInfo"] = strings.SplitN(oi, "&", 2)[0]
		}
		var job *cxJob
		switch strings.ToLower(core.JStr(card, "type")) {
		case "video":
			job = processVideoTask(card)
		case "document":
			job = processDocumentTask(card)
		case "workid":
			job = processWorkTask(card)
		case "read":
			job = processReadTask(card)
		default:
			job = nil
		}
		if job != nil {
			out = append(out, *job)
		}
	}
	return out
}

// decodeCourseCard 对齐 decode_course_card：返回任务列表 + job_info（含 notOpen）。
func (s *Chaoxing) decodeCourseCard(page string) ([]cxJob, cxJobInfo) {
	if strings.Contains(page, "章节未开放") {
		return []cxJob{}, cxJobInfo{NotOpen: true}
	}
	body := strings.ReplaceAll(page, " ", "")
	m := reMAArg.FindStringSubmatch(body)
	if len(m) < 2 {
		return []cxJob{}, cxJobInfo{}
	}
	cardsData := core.JObj(core.Parse(m[1]))
	if len(cardsData) == 0 {
		return []cxJob{}, cxJobInfo{}
	}
	info := extractJobInfo(cardsData)
	jobs := processAttachmentCards(core.JArr(cardsData["attachments"]))
	return jobs, info
}

// getJobs 展开章节 cards（num=0..6）里的未完成任务点；同时回收 job_info（以最后一次为准）。
func (s *Chaoxing) getJobs(courseID, clazzID, cpi, pointID string) ([]cxJob, cxJobInfo) {
	out := []cxJob{}
	var info cxJobInfo
	for _, num := range []string{"0", "1", "2", "3", "4", "5", "6"} {
		r, err := s.http.Get(cardsPageURL(clazzID, courseID, pointID, cpi, num), nil)
		if err != nil {
			continue
		}
		jobs, ji := s.decodeCourseCard(r.Body)
		if ji.NotOpen {
			info.NotOpen = true
		}
		if ji.KToken != "" || ji.QnEnc != "" {
			info = ji
			info.NotOpen = false
		}
		out = append(out, jobs...)
	}
	return out, info
}

// cxEnc 学习通视频签名（get_enc）。
func cxEnc(clazzID, userid, jobID, objectID string, playingSec, durationSec int64) string {
	raw := fmt.Sprintf("[%s][%s][%s][%s][%d][d_yHJ!$pdA~5][%d][0_%d]",
		clazzID, userid, jobID, objectID, playingSec*1000, durationSec*1000, durationSec)
	sum := md5.Sum([]byte(raw))
	return hex.EncodeToString(sum[:])
}

// getUID 对齐 chaoxing get_uid：_uid → UID，都没有则空。
func (s *Chaoxing) getUID() string {
	if v := s.http.Cookie("_uid"); v != "" {
		return v
	}
	return s.http.Cookie("UID")
}

// getFID 对齐 chaoxing get_fid：cookie fid，缺省 1024。
func (s *Chaoxing) getFID() string {
	if v := s.http.Cookie("fid"); v != "" {
		return v
	}
	return "1024"
}

// cxRateLimiter 对齐 chaoxing rate_limiter.limit_rate(random_min, random_max)。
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

var cxVideoLimiter, cxJobLimiter cxRateLimiter

// videoProgressLog 对齐 chaoxing video_progress_log：
// GET https://mooc1.chaoxing.com/mooc-ans/multimedia/log/a/{cpi}/{dtoken}
// params: clazzId, playingTime, duration, clipTime=0_{duration}, objectId, otherInfo,
//         courseId, jobid, userid, isdrag(首次探测=4/循环=3), view=pc, enc, dtype={Video|Audio}, rt, _t
// 附加：videoFaceCaptureEnc/attDuration/attDurationEnc（有值才带）。
func (s *Chaoxing) videoProgressLog(job cxJob, course courseInfo, dtoken string,
	duration, playingTime int64, mediaType string, headers map[string]string, isdrag int) (bool, int) {
	cxVideoLimiter.limit(0, 2000)
	// enc 用当前 playingTime 动态签（对齐 get_enc(clazzId, jobid, objectId, playingTime, duration, uid)）
	enc := cxEnc(course.ClazzID, s.getUID(), job.JobID, job.ObjectID, playingTime, duration)
	q := url.Values{}
	q.Set("clazzId", course.ClazzID)
	q.Set("playingTime", strconv.FormatInt(playingTime, 10))
	q.Set("duration", strconv.FormatInt(duration, 10))
	q.Set("clipTime", "0_"+strconv.FormatInt(duration, 10))
	q.Set("objectId", job.ObjectID)
	q.Set("otherInfo", job.OtherInfo)
	q.Set("courseId", course.CourseID)
	q.Set("jobid", job.JobID)
	q.Set("userid", s.getUID())
	q.Set("isdrag", strconv.Itoa(isdrag))
	q.Set("view", "pc")
	q.Set("enc", enc)
	q.Set("dtype", mediaType)
	if job.FaceEnc != "" {
		q.Set("videoFaceCaptureEnc", job.FaceEnc)
	}
	if job.AttDur != "" {
		q.Set("attDuration", job.AttDur)
	}
	if job.AttDurEnc != "" {
		q.Set("attDurationEnc", job.AttDurEnc)
	}

	doReq := func(rtVal string) (core.Resp, error) {
		qq := cloneValues(q)
		qq.Set("rt", rtVal)
		qq.Set("_t", strconv.FormatInt(time.Now().UnixMilli(), 10))
		u := "https://mooc1.chaoxing.com/mooc-ans/multimedia/log/a/" + course.CPI + "/" + dtoken + "?" + qq.Encode()
		resp, err := s.http.Get(u, headers)
		if err == nil && (resp.Status == 403 || strings.Contains(resp.Body, "验证码") || strings.Contains(resp.Body, "validate")) {
			// 对齐 chaoxing perform_request：检测验证码后带原参数重试一次。
			cxVideoLimiter.limit(500, 2000)
			qq.Set("_t", strconv.FormatInt(time.Now().UnixMilli(), 10))
			u = "https://mooc1.chaoxing.com/mooc-ans/multimedia/log/a/" + course.CPI + "/" + dtoken + "?" + qq.Encode()
			resp2, err2 := s.http.Get(u, headers)
			if err2 == nil {
				resp = resp2
			} else {
				err = err2
			}
		}
		return resp, err
	}

	var resp core.Resp
	var err error
	// 源码 782-808：rt = _job['rt'] → otherinfo -rt_([1d]) → 缺省轮询 [0.9, 1]。
	rtVal := strings.TrimSpace(job.RT)
	if rtVal == "" {
		if m := reRT.FindStringSubmatch(job.OtherInfo); len(m) >= 2 {
			if m[1] == "d" {
				rtVal = "0.9"
			} else {
				rtVal = "1"
			}
		}
	}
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

func cloneValues(v url.Values) url.Values {
	out := url.Values{}
	for k, vals := range v {
		for _, x := range vals {
			out.Add(k, x)
		}
	}
	return out
}

// refreshAfterForbidden 对齐 _recover_after_forbidden：更新 cookie 后重新拉 status 拿新 dtoken。
// 源码：SessionManager.update_cookies() → _refresh_video_status()；失败时 relogin_if_needed() 后再拉一次。
func (s *Chaoxing) refreshAfterForbidden(job cxJob, headers map[string]string, mediaType string) (string, int64, int64, bool) {
	s.reloadCookies() // 对齐 SessionManager.update_cookies()
	fetch := func() (string, int64, int64, bool) {
		u := "https://mooc1.chaoxing.com/ananas/status/" + job.ObjectID + "?k=" + s.getFID() + "&flag=normal"
		r, err := s.http.Get(u, headers)
		if err != nil || r.Status != 200 {
			return "", 0, 0, false
		}
		o := core.JObj(core.Parse(r.Body))
		if core.JStr(o, "status") != "success" {
			return "", 0, 0, false
		}
		dur := int64(core.JNum(o, "duration", 0))
		pt := int64(core.JNum(o, "playTime", -1)) // status 返回 playTime 时用它
		return core.JStr(o, "dtoken"), dur, pt, true
	}
	if d, dur, pt, ok := fetch(); ok {
		return d, dur, pt, true
	}
	// 源码 relogin_if_needed：cookie 失效则重登录（Go 端无法自动重登，仅重载后重试一次）。
	s.reloadCookies()
	return fetch()
}

// studyVideo 对齐 chaoxing study_video：先瞬时探测，再次数递增模拟观看，403 刷新重试，Video 失败回退 Audio。
func (s *Chaoxing) studyVideo(job cxJob, course courseInfo, speed float64, mediaType string) StudyResult {
	h := cxVideoHeaders
	if mediaType == "Audio" {
		h = cxAudioHeaders
	}
	u := "https://mooc1.chaoxing.com/ananas/status/" + job.ObjectID + "?k=" + s.getFID() + "&flag=normal"
	st, err := s.http.Get(u, h)
	if err != nil {
		return resError
	}
	so := core.JObj(core.Parse(st.Body))
	if core.JStr(so, "status") != "success" {
		return resError
	}
	dtoken := core.JStr(so, "dtoken")
	duration := int64(core.JNum(so, "duration", 0))
	playTime := job.PlayTime / 1000
	if dtoken == "" || duration <= 0 {
		return resError
	}
	if speed <= 0 {
		speed = 1
	}
	var lastLogTime int64 // 源码 last_log_time = 0
	waitTime := int64(30 + rand.Intn(61)) // random.uniform(30, 90)
	lastIter := time.Now()
	forbiddenRetry := 0
	const maxForbiddenRetry = 2

	// 源码 914：首次探测只发一次 duration，_isdrag=4。
	passed, state := s.videoProgressLog(job, course, dtoken, duration, duration, mediaType, h, 4)
	if passed {
		return resSuccess
	}

	for !passed {
		// 源码 924：play_time - last_log_time >= wait_time 或 play_time == duration
		if playTime-lastLogTime >= waitTime || playTime == duration {
			// 源码 926：_isdrag 默认 3
			passed, state = s.videoProgressLog(job, course, dtoken, duration, playTime, mediaType, h, 3)
			if state == 403 {
				if forbiddenRetry >= maxForbiddenRetry {
					return resForbidden
				}
				forbiddenRetry++
				time.Sleep(time.Duration(2+rand.Intn(3)) * time.Second) // random.uniform(2, 4)
				// 源码 939：_recover_after_forbidden → 刷新元数据，失败即 ERROR。
				nd, ndur, npt, ok := s.refreshAfterForbidden(job, h, mediaType)
				if !ok || nd == "" || ndur <= 0 {
					return resError
				}
				dtoken, duration = nd, ndur
				if npt > 0 {
					playTime = npt
				}
				continue
			}
			if !passed && state != 200 {
				return resError
			}
			waitTime = int64(30 + rand.Intn(61))
			lastLogTime = playTime
		}
		if passed {
			break
		}
		// 源码 966-968：dt 为浮点，play_time 可累加小数，min(duration, play_time+dt)。
		now := time.Now()
		dt := now.Sub(lastIter).Seconds() * speed
		lastIter = now
		playTime += int64(dt)
		if playTime > duration {
			playTime = duration
		}
		time.Sleep(cxThreshold)
	}
	return resSuccess
}

// processJob 对齐 chaoxing process_job：video→Audio 回退，document/workid/read 分派。
func (s *Chaoxing) processJob(job cxJob, course courseInfo, ji cxJobInfo, pointID string, speed float64) StudyResult {
	switch job.Type {
	case "video", "live":
		r := s.studyVideo(job, course, speed, "Video")
		if r == resError || r == resForbidden {
			// 对齐 chaoxing：当前任务非视频任务，尝试音频解码
			r = s.studyVideo(job, course, speed, "Audio")
		}
		return r
	case "document":
		return s.studyDocument(job, course.CourseID, course.ClazzID, pointID)
	case "workid":
		return s.studyWork(job, course, ji)
	case "read":
		return s.studyRead(job, course.CourseID, course.ClazzID, pointID)
	default:
		return resError
	}
}

// studyDocument 对齐 chaoxing study_document。
func (s *Chaoxing) studyDocument(job cxJob, courseID, clazzID, pointID string) StudyResult {
	know := pointID
	if m := reNodeID.FindStringSubmatch(job.OtherInfo); len(m) >= 2 {
		know = m[1]
	}
	if job.KnowIDref != "" {
		know = job.KnowIDref
	}
	u := fmt.Sprintf("https://mooc1.chaoxing.com/ananas/job/document?jobid=%s&knowledgeid=%s"+
		"&courseid=%s&clazzid=%s&jtoken=%s&_dc=%d",
		job.JobID, know, courseID, clazzID, job.JToken, time.Now().UnixMilli())
	r, err := s.http.Get(u, nil)
	if err != nil || r.Status != 200 {
		return resError
	}
	return resSuccess
}

// studyRead 对齐 chaoxing study_read：readv2 提交。
func (s *Chaoxing) studyRead(job cxJob, courseID, clazzID, pointID string) StudyResult {
	know := pointID
	if job.OtherInfo != "" {
		know = job.OtherInfo
	}
	u := fmt.Sprintf("https://mooc1.chaoxing.com/ananas/job/readv2?jobid=%s&knowledgeid=%s"+
		"&jtoken=%s&courseid=%s&clazzid=%s",
		job.JobID, know, job.JToken, courseID, clazzID)
	r, err := s.http.Get(u, nil)
	if err != nil || r.Status != 200 {
		return resError
	}
	return resSuccess
}

// studyWork 对齐 chaoxing study_work：章节检测任务（workid）。
// 有 workid 时通过题库查答案并提交；未配置题库则打 studentstudyAjax 空页面完成标记。
func (s *Chaoxing) studyWork(job cxJob, course courseInfo, ji cxJobInfo) StudyResult {
	if job.WorkID != "" && s.submitCxWorkByBank(job, course, ji) {
		return resSuccess
	}
	return s.studyEmptypage(course, job.ObjectID, job.Name)
}

// submitCxWorkByBank 学习通章节测验：拉取题目 → 题库查答案 → 提交。
// 请求序列对齐 chaoxing study_work 的 workid 分支。
func (s *Chaoxing) submitCxWorkByBank(job cxJob, course courseInfo, ji cxJobInfo) bool {
	// 章节测验题目页：workid 拿题目（表单/JSON 两种返回都兼容）。
	u := "https://mooc1.chaoxing.com/mooc-ans/work/getWork?workId=" + url.QueryEscape(job.WorkID) +
		"&courseId=" + course.CourseID + "&clazzId=" + course.ClazzID + "&knowledgeId=" + ji.KnowID
	r, err := s.http.Get(u, nil)
	if err != nil || !r.OK() {
		return false
	}
	questions := core.JArr(core.JObj(core.Parse(r.Body))["questions"])
	if len(questions) == 0 {
		return false
	}
	var answers strings.Builder
	answers.WriteByte('[')
	count, missing := 0, 0
	for _, q := range questions {
		qm := core.JObj(q)
		title := core.JStr(qm, "title")
		if title == "" {
			title = core.JStr(qm, "question")
		}
		qtype := int(core.JNum(core.JObj(qm["questionType"]), "id", core.JNum(qm, "type", 1)))
		ans := BankQuery(title, qtype, "")
		if ans == "" {
			missing++
			continue
		}
		if count > 0 {
			answers.WriteByte(',')
		}
		answers.WriteString(`{"questionId":` + strconv.Quote(core.JStr(qm, "id")) +
			`,"answer":` + strconv.Quote(ans) + `}`)
		count++
	}
	answers.WriteByte(']')
	if missing > 0 || count == 0 {
		return false
	}
	// 提交（与 chaoxing study_work 请求一致）：workid + answers + cpi + clipTime。
	form := url.Values{}
	form.Set("workId", job.WorkID)
	form.Set("courseId", course.CourseID)
	form.Set("clazzId", course.ClazzID)
	form.Set("cpi", course.CPI)
	form.Set("answers", answers.String())
	resp, err := s.http.PostForm("https://mooc1.chaoxing.com/mooc-ans/work/submitWork", form.Encode(), nil)
	if err != nil || !resp.OK() {
		return false
	}
	o := core.JObj(core.Parse(resp.Body))
	return core.JBool(o["status"]) || core.JStr(o, "status") == "1" || core.JBool(o["isPassed"])
}

// studyEmptypage 对齐 chaoxing study_emptypage：
// GET studentstudyAjax?courseId&clazzid&chapterId&cpi&verificationcode=&mooc2=1&microTopicId=0&editorPreview=0
func (s *Chaoxing) studyEmptypage(course courseInfo, chapterID, title string) StudyResult {
	q := url.Values{}
	q.Set("courseId", course.CourseID)
	q.Set("clazzid", course.ClazzID)
	q.Set("chapterId", chapterID)
	q.Set("cpi", course.CPI)
	q.Set("verificationcode", "")
	q.Set("mooc2", "1")
	q.Set("microTopicId", "0")
	q.Set("editorPreview", "0")
	u := "https://mooc1.chaoxing.com/mooc-ans/mycourse/studentstudyAjax?" + q.Encode()
	r, err := s.http.Get(u, nil)
	if err != nil || r.Status != 200 {
		return resError
	}
	return resSuccess
}

// processChapter 对齐 chaoxing process_chapter：限速 + 5 线程并发处理 job，任一失败即 ERROR。
func (s *Chaoxing) processChapter(course courseInfo, p cxPoint, speed float64) StudyResult {
	cxJobLimiter.limit(0, 200) // random_time=True, random_min=0, random_max=0.2
	jobs, ji := s.getJobs(course.CourseID, course.ClazzID, course.CPI, p.ID)
	if ji.NotOpen {
		return resForbidden
	}
	if len(jobs) == 0 {
		return resSuccess
	}
	const maxWorkers = 5
	sem := make(chan struct{}, maxWorkers)
	results := make([]StudyResult, len(jobs))
	var wg sync.WaitGroup
	for i, j := range jobs {
		wg.Add(1)
		sem <- struct{}{}
		go func(idx int, job cxJob) {
			defer wg.Done()
			defer func() { <-sem }()
			results[idx] = s.processJob(job, course, ji, p.ID, speed)
		}(i, j)
	}
	wg.Wait()
	for _, r := range results {
		if r == resError || r == resForbidden {
			return resError
		}
	}
	return resSuccess
}

// Brush 刷课：遍历课程 → 未完成章节 → 任务点，对齐 chaoxing worker_thread 重试队列。
func (s *Chaoxing) Brush(rows []core.CourseRow, cb func(name string, pct float64, detail string)) error {
	s.reloadCookies()
	donePoints, totalPoints := 0, 0
	failures := []error{}
	const maxTries = 3
	speed := 1.0 // 学习通不建议倍速（记忆：学习通不建议倍速但是可以多线程）
	for _, row := range rows {
		info := s.findInfo(row.Key, row.Extra)
		if info == nil {
			cb(row.Name, 100, "跳过：找不到课程信息")
			continue
		}
		points, err := s.cxPoints(info.CourseID, info.ClazzID, info.CPI)
		if err != nil {
			cb(row.Name, 100, "章节读取失败："+err.Error())
			failures = append(failures, fmt.Errorf("%s 章节读取：%w", row.Name, err))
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
			tries := 0
			result := resError
			for tries < maxTries {
				result = s.processChapter(*info, p, speed)
				if result == resSuccess {
					break
				}
				tries++
				if result == resForbidden {
					cb(row.Name, 0, "章节未开启："+p.Title+"，跳过")
					break
				}
				cb(row.Name, 0, fmt.Sprintf("重试 %s (%d/%d)", p.Title, tries, maxTries))
			}
			ok := result == resSuccess
			if ok {
				donePoints++
			} else {
				failures = append(failures, fmt.Errorf("%s 章节 %s 未完成", row.Name, p.ID))
			}
			detail := p.Title + " ✓"
			if !ok {
				detail = p.Title + " 未完成"
			}
			cb(row.Name, float64(i+1)*100/float64(cxPctDenom(1, len(pending))), detail)
		}
	}
	cb("完成", 100, fmt.Sprintf("学习通刷课结束 %d/%d 章节", donePoints, totalPoints))
	return errors.Join(failures...)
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
func LoginPassword(slug, user, pass, stateDir string) (bool, string) {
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
	if err := saveCookiesFor(slug, stateDir, h); err != nil {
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
	StateDir string `json:"-"`
	Platform string `json:"platform"`
	QR       string `json:"qr"` // base64 PNG
	State    string `json:"state"`
	Message  string `json:"message"`
	Created  time.Time
	done     chan struct{}
	doneOnce sync.Once
}

func (q *CxQRSession) Done() <-chan struct{} { return q.done }

func (q *CxQRSession) finish() {
	if q.done != nil {
		q.doneOnce.Do(func() { close(q.done) })
	}
}

// maxCxQRSessions 限制学习通二维码轮询会话数量，避免反复启动登录堆积 goroutine。
const maxCxQRSessions = 32

func (q *CxQRSession) set(state, message, qr string) {
	q.mu.Lock()
	terminal := false
	if state != "" {
		q.State = state
		terminal = state == "success" || state == "failed" || state == "expired"
	}
	if message != "" {
		q.Message = message
	}
	if qr != "" {
		q.QR = qr
	}
	q.mu.Unlock()
	if terminal {
		q.finish()
	}
}

func (q *CxQRSession) snapshot() CxQRSession {
	q.mu.RLock()
	defer q.mu.RUnlock()
	return CxQRSession{ID: q.ID, Slug: q.Slug, StateDir: q.StateDir, Platform: q.Platform, QR: q.QR, State: q.State, Message: q.Message}
}

var cxQRSessions sync.Map // map[string]*CxQRSession
var cxQRSessionsMu sync.Mutex

// StartCxQR 发起学习通二维码登录，等待二维码就绪后返回会话。
func StartCxQR(slug, stateDir string) (*CxQRSession, error) {
	id := "CXQ" + randomUUID()
	s := &CxQRSession{ID: id, Slug: slug, StateDir: stateDir, Platform: "chaoxing", State: "waiting", Created: time.Now(), done: make(chan struct{})}
	// 清理超过 10 分钟或已到终态的旧会话，并通知后台轮询退出。
	cutoff := time.Now().Add(-10 * time.Minute)
	var stale []interface{}
	cxQRSessions.Range(func(key, val interface{}) bool {
		old, ok := val.(*CxQRSession)
		if !ok {
			return true
		}
		old.mu.RLock()
		terminal := old.State == "success" || old.State == "failed" || old.State == "expired"
		old.mu.RUnlock()
		if terminal || old.Created.Before(cutoff) {
			old.finish()
			stale = append(stale, key)
		}
		return true
	})
	for _, key := range stale {
		cxQRSessions.Delete(key)
	}
	// 达上限时淘汰最早创建的会话，避免长期运行堆积 goroutine。
	cxQRSessionsMu.Lock()
	defer cxQRSessionsMu.Unlock()
	for {
		var count int
		var oldestKey interface{}
		var oldest *CxQRSession
		cxQRSessions.Range(func(key, val interface{}) bool {
			count++
			old, ok := val.(*CxQRSession)
			if ok && (oldest == nil || old.Created.Before(oldest.Created)) {
				oldestKey, oldest = key, old
			}
			return true
		})
		if count < maxCxQRSessions || oldest == nil {
			break
		}
		oldest.finish()
		cxQRSessions.Delete(oldestKey)
	}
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
func StartQR(slug, stateDir string) (*CxQRSession, error) { return StartCxQR(slug, stateDir) }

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

// extractInput 兼容 value/id 两种顺序、双/单引号、属性换行等写法。
// 线上页面样例：<input type="hidden" value="fd3265c4..." id="uuid"/>
var (
	reInputValueBeforeID = map[string]*regexp.Regexp{}
	reInputIDBeforeValue = map[string]*regexp.Regexp{}
)

func inputFieldRe(field string, valueFirst bool) *regexp.Regexp {
	if re := inputFieldReCache(field, valueFirst); re != nil {
		return re
	}
	q := regexp.QuoteMeta(field)
	var re *regexp.Regexp
	if valueFirst {
		re = regexp.MustCompile(`(?is)<input\b[^>]*\bvalue\s*=\s*["']([^"']+)["'][^>]*\bid\s*=\s*["']` + q + `["']`)
	} else {
		re = regexp.MustCompile(`(?is)<input\b[^>]*\bid\s*=\s*["']` + q + `["'][^>]*\bvalue\s*=\s*["']([^"']+)["']`)
	}
	if valueFirst {
		reInputValueBeforeID[field] = re
	} else {
		reInputIDBeforeValue[field] = re
	}
	return re
}

func inputFieldReCache(field string, valueFirst bool) *regexp.Regexp {
	if valueFirst {
		return reInputValueBeforeID[field]
	}
	return reInputIDBeforeValue[field]
}

func extractInput(page, field string) string {
	if m := inputFieldRe(field, true).FindStringSubmatch(page); len(m) >= 2 {
		return strings.TrimSpace(m[1])
	}
	if m := inputFieldRe(field, false).FindStringSubmatch(page); len(m) >= 2 {
		return strings.TrimSpace(m[1])
	}
	return ""
}

// extractTokenFromScript 兜底：从 var enc = "xxx"; var uuid = "xxx"; 提取令牌。
func extractTokenFromScript(page, field string) string {
	re := regexp.MustCompile(`(?m)\b(?:var\s+)?` + regexp.QuoteMeta(field) + `\s*=\s*["']([0-9a-zA-Z_-]{16,})["']`)
	if m := re.FindStringSubmatch(page); len(m) >= 2 {
		return m[1]
	}
	return ""
}

func parseLoginTokens(page string) (uuid, enc string) {
	uuid = extractInput(page, "uuid")
	enc = extractInput(page, "enc")
	if uuid == "" {
		uuid = extractTokenFromScript(page, "uuid")
	}
	if enc == "" {
		enc = extractTokenFromScript(page, "enc")
	}
	return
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
	client := &http.Client{Timeout: 30 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	const maxQRBytes = 8 << 20
	b, err := io.ReadAll(io.LimitReader(resp.Body, maxQRBytes+1))
	if err != nil {
		return nil, err
	}
	if len(b) > maxQRBytes {
		return nil, fmt.Errorf("二维码响应超过 %d 字节上限", maxQRBytes)
	}
	return b, nil
}

func fetchQR(h *core.Http, s *CxQRSession, uuid string) error {
	u := passHost + "/createqr?uuid=" + url.QueryEscape(uuid) + "&fid=-1"
	b, err := fetchBytes(u, h.CookieHeader())
	if err != nil {
		return err
	}
	path := qrPath(s.Slug, s.StateDir)
	if err := os.MkdirAll(filepath.Dir(path), 0755); err == nil {
		_ = os.WriteFile(path, b, 0644)
	}
	s.set("", "", base64.StdEncoding.EncodeToString(b))
	return nil
}

// runCXQR 登录页取 uuid+enc → 二维码 → 轮询 getauthstatus/v2。
func runCXQR(s *CxQRSession) {
	// 会话在进入后台前就已被清理时直接退出。
	select {
	case <-s.Done():
		return
	default:
	}
	h := core.NewHttp()
	slug := s.snapshot().Slug
	stateDir := s.snapshot().StateDir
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
	uuid, encVal := parseLoginTokens(page.Body)
	if uuid == "" || encVal == "" {
		s.set("failed", "无法获取登录令牌", "")
		return
	}
	if err := fetchQR(h, s, uuid); err != nil {
		s.set("failed", err.Error(), "")
		return
	}
	for i := 0; i < 50; i++ {
		// 会话被清理/终态时及时退出，不再继续轮询。
		select {
		case <-s.Done():
			return
		case <-time.After(3 * time.Second):
		}
		form := "enc=" + url.QueryEscape(encVal) + "&uuid=" + url.QueryEscape(uuid) +
			"&doubleFactorLogin=0&forbidotherlogin=0"
		r, err := h.PostForm(passHost+"/getauthstatus/v2", form,
			map[string]string{"Referer": passHost + "/login"})
		if err != nil {
			continue
		}
		// getauthstatus/v2 返回两种情况：{status:true,...} 或 {status:false,data:{type:...}}
		root := core.JObj(core.Parse(r.Body))
		d := core.JObj(root["data"])
		// 顶层 status 与 data.status 都算成功（不同版本返回不同）。
		if core.JBool(root["status"]) || core.JBool(d["status"]) {
			if err := saveCookiesFor(slug, stateDir, h); err != nil {
				s.set("failed", "cookie 保存失败："+err.Error(), "")
				return
			}
			s.set("success", "登录成功", "")
			return
		}
		typ := core.JNum(d, "type", 0)
		if typ == 0 {
			typ = core.JNum(root, "type", 0)
		}
		switch typ {
		case 4:
			s.set("scanned", "已扫码，请在手机确认", "")
		case 6:
			s.set("expired", "已取消", "")
			return
		case 7:
			msg := core.JStr(d, "mes")
			if msg == "" {
				msg = core.JStr(root, "mes")
			}
			if msg == "" {
				msg = "扫码出错，请重试"
			}
			s.set("", msg, "")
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
