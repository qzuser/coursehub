package web

import (
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"coursehub/internal/core"
)

// maxBody 请求体上限（multipart 等不涉及，这里只收 JSON）。
const maxBody = 1 << 20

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

// Handler 返回主 mux（API + 前端），外层包 CSRF 防护中间件。
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/api/", s.api)
	ServeFrontend(mux)
	return csrfGuard(mux)
}

// loopbackHost 只允许本机回环地址访问，防止 DNS rebinding。
func loopbackHost(hostport string) bool {
	host := hostport
	if h, _, err := net.SplitHostPort(hostport); err == nil {
		host = h
	}
	host = strings.Trim(host, "[]")
	if host == "localhost" {
		return true
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

// portOf 提取 host:port 的端口部分（无端口时返回默认端口）。
func portOf(hostport string) string {
	if _, p, err := net.SplitHostPort(hostport); err == nil {
		return p
	}
	return "80"
}

// csrfGuard 基于 Origin/Sec-Fetch-Site/Content-Type 的 CSRF 防护（无需 token）。
// 允许不带 Origin 的本地非浏览器客户端；Origin 存在时必须与 Host 完全一致。
func csrfGuard(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !loopbackHost(r.Host) {
			http.Error(w, "Forbidden host", 403)
			return
		}
		if origin := r.Header.Get("Origin"); origin != "" {
			// 仅接受 http 回环源（不接受 "null" 或其他来源）；端口须与 Host 一致。
			u, err := url.Parse(origin)
			if err != nil || u.Scheme != "http" || !loopbackHost(u.Host) ||
				portOf(u.Host) != portOf(r.Host) {
				http.Error(w, "Forbidden origin", 403)
				return
			}
		}
		if site := r.Header.Get("Sec-Fetch-Site"); site != "" {
			// 与服务端一致：只接受同源或直接地址栏导航，不接受 same-site（同站跨源）。
			switch site {
			case "same-origin", "none":
			default:
				http.Error(w, "Forbidden fetch site", 403)
				return
			}
		}
		// 状态变更型 GET（验证登录态会写缓存）不能由 <img>/<script> 等子资源触发。
		if r.Method == http.MethodGet && r.URL.Path == "/api/accounts/verify" {
			if dest := r.Header.Get("Sec-Fetch-Dest"); dest != "" && dest != "document" && dest != "empty" {
				http.Error(w, "Forbidden fetch dest", 403)
				return
			}
		}
		if r.Method == "POST" && !strings.HasPrefix(strings.ToLower(strings.TrimSpace(r.Header.Get("Content-Type"))), "application/json") {
			http.Error(w, "Content-Type must be application/json", 415)
			return
		}
		next.ServeHTTP(w, r)
	})
}

func (s *Server) api(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	path := r.URL.Path
	q := r.URL.Query()
	var out interface{}
	var status int

	if r.Method == "GET" {
		switch path {
		case "/api/health":
			out = core.M("ok", true, "service", "CourseHub Web", "version", "1.0.0")
		case "/api/status":
			acc := q.Get("account")
			st := s.profiles.LoginStatus()
			if acc != "" {
				st = s.profiles.ProfileLoginStatus(acc)
			}
			out = core.M("logged_in", core.M("zhs", st.Zhs, "icve", st.Icve, "chaoxing", st.Chaoxing),
				"account", acc)
		case "/api/accounts":
			out = core.M("items", s.accountList())
		case "/api/accounts/verify":
			items := []map[string]interface{}{}
			if s.VerifyFn != nil {
				items = s.VerifyFn()
			}
			// 指定账号时只回该账号的结果，避免刷新某个账号却把别的账号状态一起改写。
			if acc := q.Get("account"); acc != "" {
				filtered := []map[string]interface{}{}
				for _, it := range items {
					if core.JStr(it, "slug") == acc {
						filtered = append(filtered, it)
					}
				}
				items = filtered
			}
			out = core.M("items", items)
		case "/api/courses":
			plat, acc, deep := q.Get("platform"), q.Get("account"), q.Get("deep") == "1"
			rows := []core.CourseRow{}
			plats := []string{"zhs", "icve", "chaoxing"}
			if plat != "" && plat != "all" {
				plats = []string{plat}
			}
			if s.CoursesFn != nil {
				for _, p := range plats {
					rs, err := s.CoursesFn(p, acc, deep)
					if err != nil {
						s.log("warn", p+" 课程读取失败："+err.Error())
						continue
					}
					rows = append(rows, rs...)
				}
			}
			out = core.M("platform", plat, "count", len(rows), "courses", s.courseMaps(rows))
		case "/api/homework":
			plat, acc := q.Get("platform"), q.Get("account")
			undone := q.Get("only_undone") == "1"
			items := []core.HomeworkItem{}
			plats := []string{"zhs", "icve", "chaoxing"}
			if plat != "" && plat != "all" {
				plats = []string{plat}
			}
			if s.HomeworkFn != nil {
				for _, p := range plats {
					items = append(items, s.HomeworkFn(p, acc)...)
				}
			}
			outMaps := []map[string]interface{}{}
			for _, h := range items {
				if undone && (containsAny(h.State, "已完成", "已提交")) {
					continue
				}
				outMaps = append(outMaps, core.M("platform", h.Platform, "course", h.Course, "name", h.Name,
					"state", h.State, "key", h.Key, "courseIndex", h.CourseIndex,
					"platform_name", platName(h.Platform), "extra", h.Extra))
			}
			out = core.M("count", len(outMaps), "items", outMaps)
		case "/api/tasks":
			out = core.M("items", s.queue.List(q.Get("status")), "stats", s.queue.Stats(), "concurrency", s.queue.Concurrency())
		case "/api/tasks/get":
			out = s.queue.Get(q.Get("id"))
			if out == nil {
				out = core.M("error", "not found")
			}
		case "/api/logs":
			out = s.logsAfter(q.Get("after"))
		case "/api/login/poll":
			if s.LoginPollFn != nil {
				out = s.LoginPollFn(q.Get("platform"), q.Get("id"))
			}
			if out == nil {
				out = core.M("error", "not found")
			}
		default:
			out = core.M("error", "not found", "path", path)
		}
	} else if r.Method == "POST" {
		// 多读一字节以识别超限，避免静默截断导致 JSON 解析歧义。
		body, err := io.ReadAll(io.LimitReader(r.Body, maxBody+1))
		if err != nil {
			http.Error(w, "读取请求失败", 400)
			return
		}
		if len(body) > maxBody {
			http.Error(w, "请求体过大", 413)
			return
		}
		parsed, err := core.ParseErr(string(body))
		if err != nil {
			http.Error(w, "请求体不是合法 JSON", 400)
			return
		}
		d := core.JObj(parsed)
		switch path {
		case "/api/accounts/create":
			slug, err := s.profiles.Create(core.JStr(d, "name"))
			if err != nil {
				// 具体 OS / 路径细节仅写日志，客户端只收到可读提示。
				s.log("warn", "创建档案失败："+err.Error())
				out = core.M("error", "无法创建档案，请检查名称或重试")
				status = http.StatusBadRequest
			} else {
				out = core.M("ok", true, "slug", slug)
			}
		case "/api/accounts/switch":
			out = core.M("ok", s.profiles.Switch(core.JStr(d, "slug")) == nil)
		case "/api/accounts/delete":
			out = core.M("ok", s.profiles.Delete(core.JStr(d, "slug")))
		case "/api/tasks/submit":
			action := core.JStr(d, "action")
			if action == "doHomework" {
				if err := validateHomeworkSelection(d); err != nil {
					out = core.M("error", err.Error())
					status = http.StatusBadRequest
					break
				}
			}
			name := core.JStr(d, "name")
			acc := core.JStr(d, "account")
			t := s.queue.Submit(name, action, acc, func(t *core.Task, cb func(string, float64, string)) error {
				return s.runTask(t, action, d, cb)
			})
			out = core.M("ok", true, "task_id", t.ID)
		case "/api/tasks/cancel":
			out = core.M("ok", s.queue.Cancel(core.JStr(d, "id")))
		case "/api/logs/clear":
			s.mu.Lock()
			s.logs = []map[string]interface{}{}
			s.mu.Unlock()
			out = core.M("ok", true)
		case "/api/login/password":
			if s.LoginPwdFn != nil {
				ok, msg := s.LoginPwdFn(core.JStr(d, "slug"), core.JStr(d, "username"), core.JStr(d, "password"))
				out = core.M("ok", ok, "message", msg)
			} else {
				out = core.M("ok", false, "message", "未实现")
			}
		case "/api/login/icve/token":
			if s.SaveTokenFn != nil {
				out = core.M("ok", s.SaveTokenFn(core.JStr(d, "slug"), core.JStr(d, "token")) == nil)
			} else {
				out = core.M("ok", false)
			}
		case "/api/qrlogin/start":
			plat, slug := core.JStrDef(d, "platform", "zhs"), core.JStrDef(d, "slug", "default")
			if s.LoginStartFn != nil {
				id, qr, err := s.LoginStartFn(plat, slug)
				if err != nil {
					s.log("warn", "二维码登录启动失败："+err.Error())
					out = core.M("error", "启动登录失败，请稍后重试")
					status = http.StatusBadGateway
				} else {
					out = core.M("id", id, "slug", slug, "qr", qr, "platform", plat)
				}
			} else {
				out = core.M("error", "未实现")
			}
		default:
			out = core.M("error", "not found", "path", path)
		}
	} else {
		http.Error(w, "Method not allowed", 405)
		return
	}

	// status == 0 表示处理器未显式指定：带 "error" 的响应仍按未知路由/资源兜底 404，
	// health 正常 200；显式指定的 400/502 等状态原样保留。
	if status == 0 {
		if m, ok := out.(map[string]interface{}); ok {
			if _, bad := m["error"]; bad && !pathIsHealth(path) {
				status = http.StatusNotFound
			}
		}
	}
	if status == 0 {
		status = http.StatusOK
	}
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(out)
}

// logsAfter 只返回 id 大于 after 的日志，并以 next 返回本批最大 id（游标）。
func (s *Server) logsAfter(after string) map[string]interface{} {
	var cursor uint64
	if after != "" {
		cursor, _ = strconv.ParseUint(after, 10, 64)
	}
	next := cursor
	s.mu.RLock()
	out := []map[string]interface{}{}
	for _, l := range s.logs {
		id := logID(l)
		if id > cursor {
			cp := make(map[string]interface{}, len(l))
			for k, v := range l {
				cp[k] = v
			}
			out = append(out, cp)
		}
		if id > next {
			next = id
		}
	}
	s.mu.RUnlock()
	return core.M("logs", out, "next", next)
}

func logID(l map[string]interface{}) uint64 {
	switch v := l["id"].(type) {
	case uint64:
		return v
	case float64:
		if v > 0 {
			return uint64(v)
		}
	}
	return 0
}

func pathIsHealth(p string) bool { return p == "/api/health" }

func validateHomeworkSelection(d map[string]interface{}) error {
	keys := core.JArr(d["keys"])
	if len(keys) == 0 {
		return fmt.Errorf("请先选择作业")
	}
	if platform := core.JStr(d, "platform"); platform != "" && platform != "zhs" {
		return fmt.Errorf("本地作业队列仅支持智慧树；请前往对应平台手动作答")
	}
	for _, item := range keys {
		key, _ := item.(string)
		parts := strings.Split(key, ":")
		if len(parts) != 3 || parts[0] != "zhs" || strings.TrimSpace(parts[1]) == "" || strings.TrimSpace(parts[2]) == "" {
			return fmt.Errorf("本地作业队列仅接受智慧树作业；其他平台请前往官网手动作答")
		}
	}
	return nil
}

func (s *Server) runTask(t *core.Task, action string, d map[string]interface{}, cb func(string, float64, string)) error {
	cancelled := func() bool { return t != nil && t.Cancelled() }
	plat, acc := core.JStr(d, "platform"), core.JStr(d, "account")
	switch action {
	case "brush":
		if s.BrushFn == nil {
			return fmt.Errorf("刷课未实现")
		}
		keys := []string{}
		for _, k := range core.JArr(d["keys"]) {
			keys = append(keys, str(k))
		}
		rows, err := s.CoursesFn(plat, acc, false)
		if err != nil {
			return err
		}
		picked := []core.CourseRow{}
		for _, r := range rows {
			if len(keys) == 0 || contains(keys, r.Key) {
				picked = append(picked, r)
			}
		}
		cb("刷课", 0, fmt.Sprintf("%d 门课", len(picked)))
		total := float64(len(picked))
		failed := []string{}
		for i, r := range picked {
			if cancelled() {
				return fmt.Errorf("已取消")
			}
			if err := s.BrushFn(plat, acc, []core.CourseRow{r}, func(n string, pct float64, det string) {
				cb(n, float64(i)*100/total+pct/total, det)
			}); err != nil {
				s.log("warn", r.Name+" 刷课失败："+err.Error())
				failed = append(failed, r.Name)
			}
		}
		if len(failed) > 0 {
			return fmt.Errorf("%d 门课刷课失败：%s", len(failed), strings.Join(failed, "、"))
		}
		return nil
	case "doHomework":
		if s.DoHomeworkFn == nil {
			return fmt.Errorf("作业未实现")
		}
		keys := []string{}
		for _, k := range core.JArr(d["keys"]) {
			keys = append(keys, str(k))
		}
		return s.DoHomeworkFn(acc, keys, cb, func() bool { return cancelled() })
	}
	return fmt.Errorf("未知动作：%s", action)
}

func (s *Server) accountList() []map[string]interface{} {
	out := []map[string]interface{}{}
	for _, p := range s.profiles.List() {
		slug := p[0]
		st := s.profiles.ProfileLoginStatus(slug)
		out = append(out, core.M("slug", slug, "name", p[1], "created", p[2], "current", p[3] == "1",
			"zhs", st.Zhs, "icve", st.Icve, "chaoxing", st.Chaoxing))
	}
	return out
}

func (s *Server) courseMaps(rows []core.CourseRow) []map[string]interface{} {
	out := []map[string]interface{}{}
	for _, r := range rows {
		name := r.Name
		out = append(out, core.M("platform", r.Platform, "key", r.Key, "name", name,
			"total", r.Total, "done", r.Done, "pct", r.Pct(), "status", r.Status,
			"brushable", r.Brushable(), "platform_name", platName(r.Platform)))
	}
	return out
}

func platName(p string) string {
	switch p {
	case "zhs":
		return "智慧树"
	case "icve":
		return "智慧职教"
	case "chaoxing":
		return "学习通"
	}
	return p
}
func containsAny(s string, subs ...string) bool {
	for _, x := range subs {
		if x != "" && containsStr(s, x) {
			return true
		}
	}
	return false
}
func containsStr(s, sub string) bool {
	return len(sub) > 0 && len(s) >= len(sub) && (s == sub || len(sub) <= len(s) && indexOf(s, sub) >= 0)
}
func indexOf(s, sub string) int {
	for i := 0; i+len(sub) <= len(s); i++ {
		if s[i:i+len(sub)] == sub {
			return i
		}
	}
	return -1
}
func contains(list []string, v string) bool {
	for _, x := range list {
		if x == v {
			return true
		}
	}
	return false
}
func str(v interface{}) string {
	if s, ok := v.(string); ok {
		return s
	}
	return fmt.Sprint(v)
}

// Serve 在已绑定的 listener 上运行服务（调用方先确认端口可用再开浏览器）。
func (s *Server) Serve(listener net.Listener) error {
	srv := &http.Server{
		Handler:           s.Handler(),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       30 * time.Second,
		// 账号验证会串行探测所有档案的三个平台（每个 HTTP 调用可达 30s），
		// 账号数动态，固定 WriteTimeout 可能在响应写入前就断开连接。
		WriteTimeout: 0,
		IdleTimeout:  60 * time.Second,
	}
	return srv.Serve(listener)
}

// Start 绑定本机回环地址并启动服务。
func (s *Server) Start(port string) error {
	listener, err := net.Listen("tcp", "127.0.0.1:"+port)
	if err != nil {
		return err
	}
	return s.Serve(listener)
}
