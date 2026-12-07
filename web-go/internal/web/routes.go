package web

import (
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"strings"

	"coursehub/internal/core"
	"coursehub/internal/platform"
)

const maxBodyBytes = 1 << 20

func (s *Server) api(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	path := r.URL.Path
	q := r.URL.Query()
	var out interface{}
	var status int

	switch r.Method {
	case http.MethodGet:
		out, status = s.handleGet(path, q)
	case http.MethodPost:
		out, status = s.handlePost(path, r)
	default:
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}

	// status == 0 表示处理器未显式指定：带 "error" 的响应按未知路由/资源兜底 404，
	// health 始终 200；显式指定的 400/500/502 等状态原样保留。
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

// handleGet 返回 (响应, HTTP 状态码)；0 表示走 api 的默认状态推断。
func (s *Server) handleGet(path string, q map[string][]string) (interface{}, int) {
	query := url.Values(q)
	switch path {
	case "/api/health":
		return core.M("ok", true, "service", "CourseHub Web", "version", "1.0.0"), 0
	case "/api/status":
		account := query.Get("account")
		var st core.LoginStatus
		if account != "" {
			st = s.profiles.ProfileLoginStatus(account)
		} else {
			st = s.profiles.LoginStatus()
		}
		return core.M("logged_in", core.M("zhs", st.Zhs, "icve", st.Icve, "chaoxing", st.Chaoxing),
			"account", account), 0
	case "/api/accounts":
		return core.M("items", s.accountList()), 0
	case "/api/accounts/verify":
		return core.M("items", s.verifyAccounts(query.Get("account"))), 0
	case "/api/courses":
		return s.courseResponse(query.Get("platform"), query.Get("account"), query.Get("deep") == "1")
	case "/api/homework":
		return s.homeworkResponse(query.Get("platform"), query.Get("account"), query.Get("only_undone") == "1")
	case "/api/tasks":
		return core.M("items", s.queue.List(query.Get("status")), "stats", s.queue.Stats(), "concurrency", s.queue.Concurrency()), 0
	case "/api/tasks/get":
		if out := s.queue.Get(query.Get("id")); out != nil {
			return out, 0
		}
		return core.M("error", "not found"), 0
	case "/api/logs":
		return s.logsAfter(query.Get("after")), 0
	case "/api/login/poll":
		return s.loginPollResponse(query.Get("platform"), query.Get("id")), 0
	default:
		return core.M("error", "not found", "path", path), 0
	}
}

// logsAfter 只返回 id 大于 after 的日志，并以 next 返回本批最大 id（游标）。
func (s *Server) logsAfter(after string) interface{} {
	var cursor uint64
	if after != "" {
		cursor, _ = parseUint(after)
	}
	next := cursor
	s.mu.RLock()
	out := []map[string]interface{}{}
	for _, l := range s.logs {
		id := logID(l)
		if id > cursor {
			cp := make(map[string]interface{}, len(l)+1)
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

func parseUint(s string) (uint64, bool) {
	var v uint64
	for _, c := range s {
		if c < '0' || c > '9' {
			return 0, false
		}
		v = v*10 + uint64(c-'0')
	}
	return v, true
}

// handlePost 读取请求体并解析 JSON；返回 (响应, HTTP 状态码)，0 表示默认 200。
// Content-Type 已由 localOnly 中间件校验。
func (s *Server) handlePost(path string, r *http.Request) (interface{}, int) {
	body, err := io.ReadAll(io.LimitReader(r.Body, maxBodyBytes+1))
	if err != nil {
		return core.M("error", "读取请求失败"), http.StatusBadRequest
	}
	if len(body) > maxBodyBytes {
		return core.M("error", "请求体过大"), http.StatusRequestEntityTooLarge
	}
	parsed, err := core.ParseErr(string(body))
	if err != nil {
		return core.M("error", "请求体不是合法 JSON"), http.StatusBadRequest
	}
	d := core.JObj(parsed)
	switch path {
	case "/api/accounts/create":
		slug, err := s.profiles.Create(core.JStr(d, "name"))
		if err != nil {
			// 具体 OS / 路径细节仅写日志，客户端只收到可读提示。
			s.log("warn", "创建档案失败："+err.Error())
			return core.M("ok", false, "message", "无法创建档案，请检查名称或重试"), 0
		}
		return core.M("ok", true, "slug", slug), 0
	case "/api/accounts/switch":
		if !core.ValidSlug(core.JStr(d, "slug")) {
			return core.M("ok", false), 0
		}
		return core.M("ok", s.profiles.Switch(core.JStr(d, "slug")) == nil), 0
	case "/api/accounts/delete":
		if !core.ValidSlug(core.JStr(d, "slug")) {
			return core.M("ok", false), 0
		}
		return core.M("ok", s.profiles.Delete(core.JStr(d, "slug"))), 0
	case "/api/settings":
		return s.saveSettings(d), 0
	case "/api/tasks/submit":
		action, name, acc := core.JStr(d, "action"), core.JStr(d, "name"), core.JStr(d, "account")
		if acc != "" && !core.ValidSlug(acc) {
			return core.M("error", "无效的档案名"), http.StatusBadRequest
		}
		t := s.queue.Submit(name, action, acc, func(task *core.Task, cb func(string, float64, string)) error {
			return s.runTask(task, action, d, cb)
		})
		if t.Rejected() {
			// 有界队列已满：保持响应形状（ok / task_id），但明确报告未入队。
			return core.M("ok", false, "task_id", t.ID, "message", "任务队列已满"), 0
		}
		return core.M("ok", true, "task_id", t.ID), 0
	case "/api/tasks/cancel":
		return core.M("ok", s.queue.Cancel(core.JStr(d, "id"))), 0
	case "/api/logs/clear":
		s.mu.Lock()
		s.logs = []map[string]interface{}{}
		s.mu.Unlock()
		return core.M("ok", true), 0
	case "/api/login/password":
		slug := core.JStr(d, "slug")
		if !core.ValidSlug(slug) {
			return core.M("error", "无效的档案名"), http.StatusBadRequest
		}
		if s.LoginPwdFn == nil {
			return core.M("ok", false, "message", "未实现"), 0
		}
		ok, msg := s.LoginPwdFn(slug, core.JStr(d, "username"), core.JStr(d, "password"))
		return core.M("ok", ok, "message", msg), 0
	case "/api/login/icve/token":
		slug := core.JStr(d, "slug")
		if !core.ValidSlug(slug) {
			return core.M("error", "无效的档案名"), http.StatusBadRequest
		}
		if s.SaveTokenFn == nil {
			return core.M("ok", false), 0
		}
		return core.M("ok", s.SaveTokenFn(slug, core.JStr(d, "token")) == nil), 0
	case "/api/qrlogin/start":
		plat := core.JStrDef(d, "platform", "zhs")
		slug := core.JStrDef(d, "slug", "default")
		if !core.ValidSlug(slug) {
			return core.M("error", "无效的档案名"), http.StatusBadRequest
		}
		if s.LoginStartFn == nil {
			return core.M("error", "未实现"), 0
		}
		id, qr, err := s.LoginStartFn(plat, slug)
		if err != nil {
			s.log("warn", "二维码登录启动失败："+err.Error())
			return core.M("error", "启动登录失败，请稍后重试"), http.StatusBadGateway
		}
		return core.M("id", id, "slug", slug, "qr", qr, "platform", plat), 0
	default:
		return core.M("error", "not found", "path", path), 0
	}
}

func pathIsHealth(p string) bool { return p == "/api/health" }

func (s *Server) loginPollResponse(plat, id string) interface{} {
	if s.LoginPollFn != nil {
		if out := s.LoginPollFn(plat, id); out != nil {
			return out
		}
	}
	// CXQ 为学习通会话；显式兜底避免 QR 分发前缀或参数变化导致误判为不存在。
	if len(id) >= 3 && id[:3] == "CXQ" {
		if cx := platform.PollCxQR(id); cx != nil {
			return core.M("id", cx.ID, "slug", cx.Slug, "platform", cx.Platform,
				"qr", cx.QR, "state", cx.State, "message", cx.Message)
		}
	}
	return core.M("error", "not found")
}

func (s *Server) courseResponse(plat, acc string, deep bool) (interface{}, int) {
	rows := []core.CourseRow{}
	plats := platformList(plat)
	if acc != "" && !core.ValidSlug(acc) {
		return core.M("error", "无效的档案名"), http.StatusBadRequest
	}
	if s.CoursesFn != nil {
		for _, p := range plats {
			rs, err := s.CoursesFn(p, acc, deep)
			if err != nil {
				s.log("warn", platformLabel(p)+" 课程读取失败："+err.Error())
				continue
			}
			rows = append(rows, rs...)
		}
	}
	return core.M("platform", plat, "count", len(rows), "courses", courseMaps(rows)), 0
}

func platformLabel(p string) string {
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

func (s *Server) homeworkResponse(plat, acc string, onlyUndone bool) (interface{}, int) {
	items := []core.HomeworkItem{}
	if acc != "" && !core.ValidSlug(acc) {
		return core.M("error", "无效的档案名"), http.StatusBadRequest
	}
	if s.HomeworkFn != nil {
		for _, p := range platformList(plat) {
			items = append(items, s.HomeworkFn(p, acc)...)
		}
	}
	out := []map[string]interface{}{}
	for _, h := range items {
		if onlyUndone && (containsAny(h.State, "已完成", "已提交")) {
			continue
		}
		out = append(out, core.M("platform", h.Platform, "course", h.Course, "name", h.Name,
			"state", h.State, "key", h.Key, "courseIndex", h.CourseIndex,
			"platform_name", platName(h.Platform), "extra", h.Extra))
	}
	return core.M("count", len(out), "items", out), 0
}

func platformList(plat string) []string {
	if plat != "" && plat != "all" {
		return []string{plat}
	}
	return []string{"zhs", "icve", "chaoxing"}
}

func containsAny(s string, subs ...string) bool {
	for _, x := range subs {
		if x != "" && strings.Contains(s, x) {
			return true
		}
	}
	return false
}
