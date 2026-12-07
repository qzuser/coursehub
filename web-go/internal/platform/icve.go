package platform

// icve.go —— 智慧职教（icve）协议 Go 移植版。
// 逐方法对照 Java 的 IcveService.java（prod-api 链路：sso_token → 换票 → 课程/刷课）。
// 作业扫描部分参考 Python 的 tools.py::_hw_icve（作业/测验混在课件列表里，只读）。

import (
	"crypto/rand"
	"encoding/json"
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
	root        string
}

func NewIcveRoot(root string) *Icve {
	return &Icve{http: core.NewHttp(), root: root}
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

// LoadAuth 从 profiles/<slug>/state/session.json 读 sso_token，再换票（auth/passLogin + uc/passLogin）。
func (s *Icve) LoadAuth(slug string) error {
	return s.LoadAuthRoot("", slug)
}

func (s *Icve) LoadAuthRoot(root, slug string) error {
	s.root = root
	s.slug = slug
	path := stateFilePath(root, slug, "", "session.json")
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

func SaveTokenRoot(root, slug, token string) error {
	if !core.ValidSlug(slug) {
		return fmt.Errorf("无效的档案名：%q", slug)
	}
	dir := filepath.Dir(stateFilePath(root, slug, "", "session.json"))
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
