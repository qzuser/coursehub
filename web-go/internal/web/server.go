package web

import (
	"fmt"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"coursehub/internal/core"
)

// Server Web 服务。
type Server struct {
	root     string
	profiles *core.Profiles
	queue    *core.TaskQueue
	logs     []map[string]interface{}
	mu       sync.RWMutex
	nextID   atomic.Uint64

	// 平台函数（由 main 注入，避免包循环依赖）
	CoursesFn    func(platform, account string, deep bool) ([]core.CourseRow, error)
	HomeworkFn   func(platform, account string) []core.HomeworkItem
	BrushFn      func(platform, account string, rows []core.CourseRow, cb func(string, float64, string)) error
	DoHomeworkFn func(account string, keys []string, cb func(string, float64, string), stop func() bool) error
	VerifyFn     func() []map[string]interface{}
	LoginStartFn func(platform, slug string) (id, qr string, err error)
	LoginPollFn  func(platform, id string) map[string]interface{}
	LoginPwdFn   func(slug, user, pass string) (bool, string)
	SaveTokenFn  func(slug, token string) error
}

func NewServer(root string) *Server {
	return &Server{root: root, profiles: core.NewProfiles(root), queue: core.NewTaskQueue(4), logs: []map[string]interface{}{}}
}

// Root 返回便携版数据根目录，登录态文件必须写在这里。
func (s *Server) Root() string { return s.root }

// ProfilesForTest 暴露档案目录给路由层测试，避免测试依赖真实用户数据。
func (s *Server) ProfilesForTest() *core.Profiles { return s.profiles }

func (s *Server) log(level, msg string) {
	s.mu.Lock()
	id := s.nextID.Add(1)
	s.logs = append(s.logs, core.M("id", id, "level", level, "message", msg, "time", time.Now().UnixMilli()))
	if len(s.logs) > 500 {
		s.logs = s.logs[len(s.logs)-500:]
	}
	s.mu.Unlock()
	fmt.Printf("[%s] %s\n", level, msg)
}

// Handler 返回主 mux（API + 前端），API 外包一层本地请求校验（CSRF/DNS rebinding）。
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.Handle("/api/", s.localOnly(http.HandlerFunc(s.api)))
	ServeFrontend(mux)
	return mux
}

// localOnly 限制 API 只接受本机页面/客户端发起的请求：
//   - Host 必须是 127.0.0.1 / localhost（防止 DNS rebinding）
//   - Sec-Fetch-Site 为 cross-site 时拒绝
//   - Origin 存在时必须等于本服务的 http://127.0.0.1:<port> 或 http://localhost:<port>
//     （"null" 也拒绝；Origin 缺省时放行本地非浏览器客户端）
//   - POST 必须带 Content-Type: application/json
//
// 注意：端口从运行时请求 Host 推导，因此 s.Start 绑定的端口与校验一致。
func (s *Server) localOnly(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		reject := func(msg string) {
			w.Header().Set("Content-Type", "application/json; charset=utf-8")
			w.WriteHeader(http.StatusForbidden)
			_, _ = w.Write([]byte(`{"error":"` + msg + `"}`))
		}

		host := r.Host
		if h, _, err := net.SplitHostPort(host); err == nil {
			host = h
		}
		host = strings.Trim(host, "[]")
		if host != "127.0.0.1" && host != "localhost" && host != "::1" {
			reject("仅允许本机访问")
			return
		}
		// 浏览器对 fetch/XHR/img 都会带 Sec-Fetch-Site；只接受同源或直接地址栏导航。
		if site := r.Header.Get("Sec-Fetch-Site"); site != "" && site != "same-origin" && site != "none" {
			reject("跨站请求被拒绝")
			return
		}
		// 状态变更型 GET（验证登录态会写入缓存）不能由 <img>/<script> 等子资源触发。
		if r.Method == http.MethodGet && r.URL.Path == "/api/accounts/verify" {
			if dest := r.Header.Get("Sec-Fetch-Dest"); dest != "" && dest != "document" && dest != "empty" {
				reject("跨站子资源请求被拒绝")
				return
			}
		}
		if origin := r.Header.Get("Origin"); origin != "" {
			u, err := url.Parse(origin)
			if err != nil || u.Scheme != "http" || !validOriginHost(u.Hostname()) || u.Port() == "" || u.Port() != portOf(r.Host) {
				reject("非法来源")
				return
			}
		}
		if r.Method == http.MethodPost {
			ct := r.Header.Get("Content-Type")
			if !strings.HasPrefix(strings.ToLower(ct), "application/json") {
				reject("请求 Content-Type 必须为 application/json")
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}

func validOriginHost(h string) bool { return h == "127.0.0.1" || h == "localhost" || h == "::1" }

// portOf 从 Host 取端口；无端口时按默认 80。
func portOf(host string) string {
	if _, p, err := net.SplitHostPort(host); err == nil {
		return p
	}
	return "80"
}

// Start 启动服务并打开浏览器。
func (s *Server) Start(port string) error {
	srv := &http.Server{
		Addr:              "127.0.0.1:" + port,
		Handler:           s.Handler(),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       30 * time.Second,
		// 账号验证会串行探测所有档案的三个平台（每个 HTTP 调用可达 30s），
		// 账号数动态，固定 WriteTimeout 可能在响应写入前就断开连接。
		WriteTimeout: 0,
		IdleTimeout:  60 * time.Second,
	}
	return srv.ListenAndServe()
}
