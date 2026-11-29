package web

import (
    "encoding/json"
    "fmt"
    "io"
    "net/http"
    "sync"
    "time"

    "coursehub/internal/core"
)

// Server Web 服务。
type Server struct {
    root    string
    profiles *core.Profiles
    queue   *core.TaskQueue
    logs    []map[string]interface{}
    mu      sync.RWMutex

    // 平台函数（由 main 注入，避免包循环依赖）
    CoursesFn    func(platform, account string, deep bool) ([]core.CourseRow, error)
    HomeworkFn   func(platform, account string) []core.HomeworkItem
    BrushFn      func(platform, account string, rows []core.CourseRow, cb func(string,float64,string)) error
    DoHomeworkFn func(account string, keys []string, cb func(string,float64,string)) error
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
    s.logs = append(s.logs, core.M("level", level, "message", msg, "time", time.Now().UnixMilli()))
    if len(s.logs) > 500 { s.logs = s.logs[len(s.logs)-500:] }
    s.mu.Unlock()
    fmt.Printf("[%s] %s\n", level, msg)
}

// Handler 返回主 mux（API + 前端）。
func (s *Server) Handler() http.Handler {
    mux := http.NewServeMux()
    mux.HandleFunc("/api/", s.api)
    ServeFrontend(mux)
    return mux
}

func (s *Server) api(w http.ResponseWriter, r *http.Request) {
    w.Header().Set("Content-Type", "application/json; charset=utf-8")
    path := r.URL.Path
    q := r.URL.Query()
    var out interface{}

    if r.Method == "GET" {
        switch path {
        case "/api/health":
            out = core.M("ok", true, "service", "CourseHub Web", "version", "1.0.0")
        case "/api/status":
            st := s.profiles.LoginStatus()
            out = core.M("logged_in", core.M("zhs", st.Zhs, "icve", st.Icve, "chaoxing", st.Chaoxing),
                "account", q.Get("account"))
        case "/api/accounts":
            out = core.M("items", s.accountList())
        case "/api/accounts/verify":
            items := []map[string]interface{}{}
            if s.VerifyFn != nil { items = s.VerifyFn() }
            out = core.M("items", items)
        case "/api/courses":
            plat, acc, deep := q.Get("platform"), q.Get("account"), q.Get("deep") == "1"
            rows := []core.CourseRow{}
            plats := []string{"zhs", "icve", "chaoxing"}
            if plat != "" && plat != "all" { plats = []string{plat} }
            if s.CoursesFn != nil {
                for _, p := range plats {
                    rs, err := s.CoursesFn(p, acc, deep)
                    if err != nil { s.log("warn", p+" 课程读取失败："+err.Error()); continue }
                    rows = append(rows, rs...)
                }
            }
            out = core.M("platform", plat, "count", len(rows), "courses", s.courseMaps(rows))
        case "/api/homework":
            plat, acc := q.Get("platform"), q.Get("account")
            undone := q.Get("only_undone") == "1"
            items := []core.HomeworkItem{}
            plats := []string{"zhs", "icve", "chaoxing"}
            if plat != "" && plat != "all" { plats = []string{plat} }
            if s.HomeworkFn != nil {
                for _, p := range plats { items = append(items, s.HomeworkFn(p, acc)...) }
            }
            outMaps := []map[string]interface{}{}
            for _, h := range items {
                if undone && (containsAny(h.State, "已完成", "已提交")) { continue }
                outMaps = append(outMaps, core.M("platform", h.Platform, "course", h.Course, "name", h.Name,
                    "state", h.State, "key", h.Key, "courseIndex", h.CourseIndex,
                    "platform_name", platName(h.Platform), "extra", h.Extra))
            }
            out = core.M("count", len(outMaps), "items", outMaps)
        case "/api/tasks":
            out = core.M("items", s.queue.List(q.Get("status")), "stats", s.queue.Stats(), "concurrency", s.queue.Concurrency())
        case "/api/tasks/get":
            out = s.queue.Get(q.Get("id")); if out == nil { out = core.M("error", "not found") }
        case "/api/logs":
            s.mu.RLock(); cp := append([]map[string]interface{}{}, s.logs...); s.mu.RUnlock()
            out = core.M("logs", cp)
        case "/api/login/poll":
            if s.LoginPollFn != nil { out = s.LoginPollFn(q.Get("platform"), q.Get("id")) }
            if out == nil { out = core.M("error", "not found") }
        default:
            out = core.M("error", "not found", "path", path)
        }
    } else if r.Method == "POST" {
        body, _ := io.ReadAll(r.Body)
        d := core.JObj(core.Parse(string(body)))
        switch path {
        case "/api/accounts/create":
            slug := s.profiles.Create(core.JStr(d, "name"))
            out = core.M("ok", true, "slug", slug)
        case "/api/accounts/switch":
            out = core.M("ok", s.profiles.Switch(core.JStr(d, "slug")) == nil)
        case "/api/accounts/delete":
            out = core.M("ok", s.profiles.Delete(core.JStr(d, "slug")))
        case "/api/tasks/submit":
            action := core.JStr(d, "action"); name := core.JStr(d, "name"); acc := core.JStr(d, "account")
            t := s.queue.Submit(name, action, acc, func(t *core.Task, cb func(string,float64,string)) error {
                return s.runTask(action, d, cb)
            })
            out = core.M("ok", true, "task_id", t.ID)
        case "/api/tasks/cancel":
            out = core.M("ok", s.queue.Cancel(core.JStr(d, "id")))
        case "/api/logs/clear":
            s.mu.Lock(); s.logs = []map[string]interface{}{}; s.mu.Unlock()
            out = core.M("ok", true)
        case "/api/login/password":
            if s.LoginPwdFn != nil {
                ok, msg := s.LoginPwdFn(core.JStr(d, "slug"), core.JStr(d, "username"), core.JStr(d, "password"))
                out = core.M("ok", ok, "message", msg)
            } else { out = core.M("ok", false, "message", "未实现") }
        case "/api/login/icve/token":
            if s.SaveTokenFn != nil { out = core.M("ok", s.SaveTokenFn(core.JStr(d, "slug"), core.JStr(d, "token")) == nil) } else { out = core.M("ok", false) }
        case "/api/qrlogin/start":
            plat, slug := core.JStrDef(d, "platform", "zhs"), core.JStrDef(d, "slug", "default")
            if s.LoginStartFn != nil {
                id, qr, err := s.LoginStartFn(plat, slug)
                if err != nil { out = core.M("error", err.Error()) } else { out = core.M("id", id, "slug", slug, "qr", qr, "platform", plat) }
            } else { out = core.M("error", "未实现") }
        default:
            out = core.M("error", "not found", "path", path)
        }
    } else { http.Error(w, "Method not allowed", 405); return }

    if m, ok := out.(map[string]interface{}); ok {
        if _, bad := m["error"]; bad && !pathIsHealth(path) { w.WriteHeader(404) }
    }
    json.NewEncoder(w).Encode(out)
}

func pathIsHealth(p string) bool { return p == "/api/health" }

func (s *Server) runTask(action string, d map[string]interface{}, cb func(string,float64,string)) error {
    plat, acc := core.JStr(d, "platform"), core.JStr(d, "account")
    switch action {
    case "brush":
        if s.BrushFn == nil { return fmt.Errorf("刷课未实现") }
        keys := []string{}; for _, k := range core.JArr(d["keys"]) { keys = append(keys, str(k)) }
        rows, err := s.CoursesFn(plat, acc, false); if err != nil { return err }
        picked := []core.CourseRow{}
        for _, r := range rows {
            if len(keys) == 0 || contains(keys, r.Key) { picked = append(picked, r) }
        }
        cb("刷课", 0, fmt.Sprintf("%d 门课", len(picked)))
        total := float64(len(picked))
        for i, r := range picked {
            if err := s.BrushFn(plat, acc, []core.CourseRow{r}, func(n string, pct float64, det string) {
                cb(n, float64(i)*100/total + pct/total, det)
            }); err != nil { s.log("warn", r.Name+" 刷课失败："+err.Error()) }
        }
        return nil
    case "doHomework":
        if s.DoHomeworkFn == nil { return fmt.Errorf("作业未实现") }
        keys := []string{}; for _, k := range core.JArr(d["keys"]) { keys = append(keys, str(k)) }
        return s.DoHomeworkFn(acc, keys, cb)
    }
    return fmt.Errorf("未知动作：%s", action)
}

func (s *Server) accountList() []map[string]interface{} {
    out := []map[string]interface{}{}
    for _, p := range s.profiles.List() {
        out = append(out, core.M("slug", p[0], "name", p[1], "created", p[2], "current", p[3] == "1"))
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
    switch p { case "zhs": return "智慧树"; case "icve": return "智慧职教"; case "chaoxing": return "学习通" }
    return p
}
func containsAny(s string, subs ...string) bool { for _, x := range subs { if x != "" && containsStr(s, x) { return true } }; return false }
func containsStr(s, sub string) bool { return len(sub) > 0 && len(s) >= len(sub) && (s == sub || len(sub) <= len(s) && indexOf(s, sub) >= 0) }
func indexOf(s, sub string) int { for i := 0; i+len(sub) <= len(s); i++ { if s[i:i+len(sub)] == sub { return i } }; return -1 }
func contains(list []string, v string) bool { for _, x := range list { if x == v { return true } }; return false }
func str(v interface{}) string { if s, ok := v.(string); ok { return s }; return fmt.Sprint(v) }

// Start 启动服务并打开浏览器。
func (s *Server) Start(port string) error {
    return http.ListenAndServe("0.0.0.0:"+port, s.Handler())
}
