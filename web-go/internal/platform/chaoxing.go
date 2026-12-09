package platform

// 学习通（chaoxing）协议 Go 移植：课程列表、章节进度、刷课、作业扫描、账密/二维码登录。
// 对应 Java: ChaoxingService.java + core/CxLogin.java。

import (
	"html"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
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
	ObjectID  string
	OtherInfo string
	JToken    string
	MID       string
	AID       string
	PlayTime  int64
	FaceEnc   string
	AttDur    string
	AttEnc    string
	RT        string // property.rt，对齐上游 _job['rt']
}

// CxQRSession 学习通二维码登录会话（避免与智慧树 QRSession 冲突）。
type CxQRSession struct {
	mu       sync.RWMutex
	ID       string `json:"id"`
	Slug     string `json:"slug"`
	Platform string `json:"platform"`
	QR       string `json:"qr"` // base64 PNG
	State    string `json:"state"`
	Message  string `json:"message"`
	stateDir string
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

var cxQRSessions sync.Map // map[string]*CxQRSession
var cxQRSessionsMu sync.Mutex
var cxQRSeq atomic.Int64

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

// ---------- Cookie 持久化 ----------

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

// stateFilePath 按显式 state 目录或 root/profiles/<slug>/state 构造文件路径。
// slug 来自外部时必须合法，避免 ../ 逃出档案目录。
func stateFilePath(root, slug, stateDir, name string) string {
	if stateDir != "" {
		return filepath.Join(stateDir, name)
	}
	if slug != "" && !core.ValidSlug(slug) {
		slug = "default"
	}
	if root == "" {
		root = "."
	}
	return filepath.Join(root, "profiles", slug, "state", name)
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
func saveCookiesForRoot(root, slug string, h *core.Http) error {
	return saveCookiesToPath(stateFilePath(root, slug, "", "chaoxing_cookies.txt"), h)
}

func saveCookiesToStateDir(stateDir string, h *core.Http) error {
	return saveCookiesToPath(stateFilePath("", "", stateDir, "chaoxing_cookies.txt"), h)
}

func saveCookiesToPath(path string, h *core.Http) error {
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
