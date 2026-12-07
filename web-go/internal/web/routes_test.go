package web

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"coursehub/internal/core"
)

func coreCourseRowFixture() []core.CourseRow {
	return []core.CourseRow{{
		Platform: "zhs",
		Key:      "1",
		Name:     "课程",
		Total:    10,
		Done:     5,
		Extra:    map[string]string{"rac": "secret-1", "recruitId": "7"},
	}}
}

// localReq 构造来自本机页面的请求：httptest 默认 Host 是 example.com，
// 会被 CSRF / DNS rebinding 防护拒绝，这里显式改成 127.0.0.1。
func localReq(method, path string, body io.Reader) *http.Request {
	req := httptest.NewRequest(method, path, body)
	req.Host = "127.0.0.1:8090"
	return req
}

func postJSONReq(path string, body string) *http.Request {
	req := localReq(http.MethodPost, path, strings.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	return req
}

func TestMethodNotAllowed(t *testing.T) {
	srv := NewServer(t.TempDir())
	req := localReq(http.MethodDelete, "/api/health", nil)
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, req)
	if rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("status = %d, want %d", rec.Code, http.StatusMethodNotAllowed)
	}
}

func TestHealthRoute(t *testing.T) {
	srv := NewServer(t.TempDir())
	req := localReq(http.MethodGet, "/api/health", nil)
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200", rec.Code)
	}
	if rec.Body.String() == "" {
		t.Fatal("empty health response")
	}
}

func TestUnknownRouteReturns404(t *testing.T) {
	srv := NewServer(t.TempDir())
	req := localReq(http.MethodGet, "/api/missing", nil)
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, req)
	if rec.Code != http.StatusNotFound {
		t.Fatalf("status = %d, want 404", rec.Code)
	}
}

func TestPlatformListAndFilter(t *testing.T) {
	if got := len(platformList("all")); got != 3 {
		t.Fatalf("all platforms = %d, want 3", got)
	}
	if got := platformList("zhs"); len(got) != 1 || got[0] != "zhs" {
		t.Fatalf("single platform = %v", got)
	}
	if !containsAny("已提交", "已完成", "已提交") {
		t.Fatal("expected submitted homework to be filtered")
	}
	if containsAny("待做", "已完成", "已提交") {
		t.Fatal("pending homework must not be filtered")
	}
}

func TestCourseMaps(t *testing.T) {
	out := courseMaps(coreCourseRowFixture())
	if len(out) != 1 || out[0]["platform_name"] != "智慧树" {
		t.Fatalf("unexpected course map: %v", out)
	}
	extra, ok := out[0]["extra"].(map[string]string)
	if !ok || extra["rac"] != "secret-1" {
		t.Fatalf("course extra missing: %#v", out[0]["extra"])
	}
}

func TestBrushTaskCarriesCourseExtra(t *testing.T) {
	d := map[string]interface{}{
		"platform": "zhs",
		"keys":     []interface{}{"secret-1"},
		"courses": []interface{}{map[string]interface{}{
			"platform": "zhs",
			"key":      "secret-1",
			"name":     "课程",
			"extra":    map[string]interface{}{"rac": "secret-1", "recruitId": "7"},
		}},
	}
	rows := courseRowsFromRequest("zhs", d)
	picked := pickCourses(rows, []string{"secret-1"})
	if len(picked) != 1 || picked[0].Extra["rac"] != "secret-1" || picked[0].Extra["recruitId"] != "7" {
		t.Fatalf("task lost course extra: %#v", picked)
	}
}

func TestAccountsExposeLoginFlags(t *testing.T) {
	root := t.TempDir()
	state := filepath.Join(root, "profiles", "default", "state")
	if err := os.MkdirAll(state, 0755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(state, "chaoxing_cookies.txt"), []byte("UID=1"), 0644); err != nil {
		t.Fatal(err)
	}
	srv := NewServer(root)
	items := srv.accountList()
	if len(items) != 1 {
		t.Fatalf("accounts = %d, want 1", len(items))
	}
	if items[0]["chaoxing"] != true || items[0]["zhs"] != false || items[0]["icve"] != false {
		t.Fatalf("unexpected login flags: %#v", items[0])
	}
}

func TestVerifyAccountsPersistsStatusForAccountList(t *testing.T) {
	root := t.TempDir()
	state := filepath.Join(root, "profiles", "default", "state")
	if err := os.MkdirAll(state, 0755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(state, "chaoxing_cookies.txt"), []byte("UID=1"), 0644); err != nil {
		t.Fatal(err)
	}
	srv := NewServer(root)
	srv.VerifyFn = func() []map[string]interface{} {
		return []map[string]interface{}{core.M("slug", "default", "zhs", "EXPIRED", "icve", "NONE", "chaoxing", "VALID")}
	}
	srv.verifyAccounts("")
	items := srv.accountList()
	if len(items) != 1 || items[0]["chaoxing"] != true || items[0]["zhs"] != false {
		t.Fatalf("account flags did not follow verified status: %#v", items)
	}
	srv.VerifyFn = nil
	if got := NewServer(root).accountList(); len(got) != 1 || got[0]["chaoxing"] != true {
		t.Fatalf("verified status did not survive restart: %#v", got)
	}
}

func TestVerifyOneAccountLeavesOtherStatusUntouched(t *testing.T) {
	root := t.TempDir()
	for _, slug := range []string{"default", "text"} {
		state := filepath.Join(root, "profiles", slug, "state")
		if err := os.MkdirAll(state, 0755); err != nil {
			t.Fatal(err)
		}
	}
	srv := NewServer(root)
	srv.ProfilesForTest().SetVerifiedLoginStatus("text", core.LoginStatus{Zhs: true, Icve: false, Chaoxing: true})
	srv.VerifyFn = func() []map[string]interface{} {
		return []map[string]interface{}{
			core.M("slug", "default", "zhs", "VALID", "icve", "NONE", "chaoxing", "VALID"),
			core.M("slug", "text", "zhs", "NONE", "icve", "NONE", "chaoxing", "NONE"),
		}
	}
	items := srv.verifyAccounts("default")
	if len(items) != 1 || items[0]["slug"] != "default" {
		t.Fatalf("single account verification = %#v", items)
	}
	text := core.NewProfiles(root).VerifiedLoginStatus("text")
	if !text.Zhs || !text.Chaoxing {
		t.Fatalf("other account status was reset: %#v", text)
	}
}

func TestLoginPollCXQFallback(t *testing.T) {
	srv := NewServer(t.TempDir())
	srv.Wire()
	id, _, err := srv.LoginStartFn("chaoxing", "default")
	if err != nil || id == "" {
		t.Fatalf("start login: id=%q err=%v", id, err)
	}
	out := srv.LoginPollFn("chaoxing", id)
	if out == nil || out["id"] != id {
		t.Fatalf("poll login = %#v, want id %q", out, id)
	}
	hresp, _ := srv.handleGet("/api/login/poll", map[string][]string{"id": {id}, "platform": {"chaoxing"}})
	hout, ok := hresp.(map[string]interface{})
	if !ok || hout["id"] != id {
		t.Fatalf("HTTP poll body = %#v, want id %q", hresp, id)
	}
}

func TestTaskGetRouteFindsSubmittedTask(t *testing.T) {
	srv := NewServer(t.TempDir())
	req := postJSONReq("/api/tasks/submit", `{"action":"noop","name":"local fixture","account":"default"}`)
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("submit status = %d, body = %s", rec.Code, rec.Body.String())
	}
	var submitted map[string]interface{}
	if err := json.Unmarshal(rec.Body.Bytes(), &submitted); err != nil {
		t.Fatal(err)
	}
	id, _ := submitted["task_id"].(string)
	if id == "" {
		t.Fatalf("missing task id: %#v", submitted)
	}
	getReq := localReq(http.MethodGet, "/api/tasks/get?id="+url.QueryEscape(id), nil)
	getRec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(getRec, getReq)
	if getRec.Code != http.StatusOK {
		t.Fatalf("get status = %d, body = %s", getRec.Code, getRec.Body.String())
	}
	var got map[string]interface{}
	if err := json.Unmarshal(getRec.Body.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	if got["id"] != id {
		t.Fatalf("get body = %#v, want id %q", got, id)
	}
}

func TestLocalOnlyRejectsCrossOriginAndBadHost(t *testing.T) {
	srv := NewServer(t.TempDir())
	cases := []struct {
		name    string
		host    string
		headers map[string]string
	}{
		{"foreign host", "evil.example", nil},
		{"cross origin", "127.0.0.1:8090", map[string]string{"Origin": "http://evil.example"}},
		{"origin null", "127.0.0.1:8090", map[string]string{"Origin": "null"}},
		{"cross-site fetch", "127.0.0.1:8090", map[string]string{"Sec-Fetch-Site": "cross-site"}},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			req := localReq(http.MethodGet, "/api/health", nil)
			req.Host = tc.host
			for k, v := range tc.headers {
				req.Header.Set(k, v)
			}
			rec := httptest.NewRecorder()
			srv.Handler().ServeHTTP(rec, req)
			if rec.Code != http.StatusForbidden {
				t.Fatalf("status = %d, want 403; body = %s", rec.Code, rec.Body.String())
			}
		})
	}
}

func TestLocalOnlyAcceptsMatchingOrigin(t *testing.T) {
	srv := NewServer(t.TempDir())
	req := localReq(http.MethodGet, "/api/health", nil)
	req.Header.Set("Origin", "http://127.0.0.1:8090")
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body = %s", rec.Code, rec.Body.String())
	}
}

func TestPostRequiresJSONContentType(t *testing.T) {
	srv := NewServer(t.TempDir())
	req := localReq(http.MethodPost, "/api/logs/clear", strings.NewReader(`{}`))
	req.Header.Set("Content-Type", "text/plain")
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, req)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("status = %d, want 403; body = %s", rec.Code, rec.Body.String())
	}
}

func TestPostRejectsMalformedJSON(t *testing.T) {
	srv := NewServer(t.TempDir())
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, postJSONReq("/api/logs/clear", `{bad`))
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("status = %d, want 400; body = %s", rec.Code, rec.Body.String())
	}
}

func TestPostRejectsOversizedBody(t *testing.T) {
	srv := NewServer(t.TempDir())
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, postJSONReq("/api/logs/clear", strings.Repeat(" ", maxBodyBytes+1)))
	if rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("status = %d, want 413; body = %s", rec.Code, rec.Body.String())
	}
}

func TestSaveSettingsRejectsPathTraversal(t *testing.T) {
	srv := NewServer(t.TempDir())
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, postJSONReq("/api/settings", `{"account":"../../evil"}`))
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, body = %s", rec.Code, rec.Body.String())
	}
	var out map[string]interface{}
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	if out["ok"] != false {
		t.Fatalf("traversal slug should be rejected: %#v", out)
	}
}

func TestAccountCreateRejectsDotDot(t *testing.T) {
	srv := NewServer(t.TempDir())
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, postJSONReq("/api/accounts/create", `{"name":".."}`))
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, body = %s", rec.Code, rec.Body.String())
	}
	var out map[string]interface{}
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	if out["ok"] != false {
		t.Fatalf("name '..' should be rejected: %#v", out)
	}
}

func TestLogsCursor(t *testing.T) {
	srv := NewServer(t.TempDir())
	srv.log("info", "one")
	first, _ := srv.handleGet("/api/logs", map[string][]string{})
	firstLogs := first.(map[string]interface{})
	if len(firstLogs["logs"].([]map[string]interface{})) != 1 || firstLogs["next"] == uint64(0) {
		t.Fatalf("first logs = %#v", firstLogs)
	}
	srv.log("info", "two")
	req := localReq(http.MethodGet, "/api/logs?after="+url.QueryEscape(strconv.FormatUint(firstLogs["next"].(uint64), 10)), nil)
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, req)
	var second map[string]interface{}
	if err := json.Unmarshal(rec.Body.Bytes(), &second); err != nil {
		t.Fatal(err)
	}
	logs, _ := second["logs"].([]interface{})
	if len(logs) != 1 {
		t.Fatalf("incremental logs = %#v, want 1 new entry", second)
	}
}

func TestSetIniValueCaseInsensitiveAndInSection(t *testing.T) {
	text := "[Plats]\nZHS_jobs = 1\n\n[Other]\nx = 1\n"
	got := setIniValue(text, "plats", "zhs_speed", "8")
	if strings.Contains(got, "[plats]") {
		t.Fatalf("should not append a duplicate section: %q", got)
	}
	if !strings.Contains(got, "ZHS_jobs = 1") {
		t.Fatalf("original key text should be preserved: %q", got)
	}
	lines := strings.Split(got, "\n")
	beforeOther := false
	for _, l := range lines {
		if strings.TrimSpace(l) == "[Other]" {
			break
		}
		if strings.Contains(l, "zhs_speed = 8") {
			beforeOther = true
		}
	}
	if !beforeOther {
		t.Fatalf("new key should be inserted inside [Plats]: %q", got)
	}
	// 已有 key 大小写不敏感替换
	got = setIniValue(got, "PLATS", "ZHS_JOBS", "3")
	if !strings.Contains(got, "ZHS_jobs = 3") {
		t.Fatalf("existing key not replaced case-insensitively: %q", got)
	}
}

// TestSubmitQueueFullReportsFailure 队列满时 /api/tasks/submit 必须 ok:false + message，
// 不能像旧实现那样明明没入队却返回 ok:true。
func TestSubmitQueueFullReportsFailure(t *testing.T) {
	srv := NewServer(t.TempDir())
	// 阻塞唯一 worker，并把有界队列填满；后续提交应被拒绝。
	release := make(chan struct{})
	srv.BrushFn = func(plat, acc string, rows []core.CourseRow, cb func(string, float64, string)) error {
		<-release
		return nil
	}
	submit := func(body string) map[string]interface{} {
		rec := httptest.NewRecorder()
		srv.Handler().ServeHTTP(rec, postJSONReq("/api/tasks/submit", body))
		if rec.Code != http.StatusOK {
			t.Fatalf("submit status = %d, body = %s", rec.Code, rec.Body.String())
		}
		var out map[string]interface{}
		if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
			t.Fatal(err)
		}
		return out
	}
	// 先占用全部 4 个 worker（NewServer 的并发度为 4），否则空闲 worker 会消费队列。
	for i := 0; i < 4; i++ {
		first := submit(`{"action":"brush","name":"block","account":"default","platform":"zhs",
			"courses":[{"key":"k","name":"课","extra":{}}]}`)
		if first["ok"] != true {
			t.Fatalf("blocking submit %d should succeed: %#v", i, first)
		}
	}
	deadline := time.Now().Add(2 * time.Second)
	for srv.queue.Stats()["running"] != 4 && time.Now().Before(deadline) {
		time.Sleep(time.Millisecond)
	}
	if running := srv.queue.Stats()["running"]; running != 4 {
		t.Fatalf("want 4 blocked workers, got %v", running)
	}
	// 填满队列缓冲（1024 个 noop 动作任务，worker 被占用不会消费）。
	for i := 0; i < 1024; i++ {
		out := submit(`{"action":"unknown-action","name":"q","account":"default"}`)
		if out["ok"] != true {
			t.Fatalf("queued submit %d should succeed: %#v", i, out)
		}
	}
	// 再多一个提交：队列已满，必须返回 ok:false + message + task_id。
	last := submit(`{"action":"unknown-action","name":"overflow","account":"default"}`)
	if last["ok"] != false {
		t.Fatalf("queue-full submit should report ok:false: %#v", last)
	}
	if msg, _ := last["message"].(string); msg == "" {
		t.Fatalf("queue-full submit should include message: %#v", last)
	}
	if id, _ := last["task_id"].(string); id == "" {
		t.Fatalf("queue-full submit should still include task_id: %#v", last)
	}
	close(release)
}

// TestExplicitBadInputStatus 坏输入/上游错误必须返回明确状态（400/502），
// 而不是被通用 "error" 映射规则强制成 404。
func TestExplicitBadInputStatus(t *testing.T) {
	srv := NewServer(t.TempDir())
	// GET 课程：无效档案名 -> 400（而非 404）。
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, localReq(http.MethodGet, "/api/courses?account=../evil", nil))
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("courses bad account status = %d, want 400; body = %s", rec.Code, rec.Body.String())
	}
	// GET 作业：无效档案名 -> 400。
	rec = httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, localReq(http.MethodGet, "/api/homework?account=../evil", nil))
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("homework bad account status = %d, want 400; body = %s", rec.Code, rec.Body.String())
	}
	// 二维码登录上游失败 -> 502，且响应不含原始错误细节。
	srv.LoginStartFn = func(plat, slug string) (string, string, error) {
		return "", "", fmt.Errorf("Dial tcp 10.0.0.5:443: connection refused")
	}
	rec = httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, postJSONReq("/api/qrlogin/start", `{"platform":"zhs","slug":"default"}`))
	if rec.Code != http.StatusBadGateway {
		t.Fatalf("qrlogin upstream status = %d, want 502; body = %s", rec.Code, rec.Body.String())
	}
	if strings.Contains(rec.Body.String(), "10.0.0.5") || strings.Contains(rec.Body.String(), "Dial tcp") {
		t.Fatalf("upstream error leaked to client: %s", rec.Body.String())
	}
	// 未知路由仍 404，health 仍 200。
	rec = httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, localReq(http.MethodGet, "/api/missing", nil))
	if rec.Code != http.StatusNotFound {
		t.Fatalf("unknown route status = %d, want 404", rec.Code)
	}
	rec = httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, localReq(http.MethodGet, "/api/health", nil))
	if rec.Code != http.StatusOK {
		t.Fatalf("health status = %d, want 200", rec.Code)
	}
}

// TestDoHomeworkCancellationHook 取消钩子触发后 DoHomeworkFn 收到 stop，
// 且不会改变请求参数（keys/cb 仍按原样透传）。
func TestDoHomeworkCancellationHook(t *testing.T) {
	srv := NewServer(t.TempDir())
	var gotKeys []string
	var gotStop func() bool
	srv.DoHomeworkFn = func(account string, keys []string, cb func(string, float64, string), stop func() bool) error {
		gotKeys = keys
		gotStop = stop
		return nil
	}
	body := `{"action":"doHomework","name":"hw","account":"default","keys":["k1","k2"]}`
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, postJSONReq("/api/tasks/submit", body))
	if rec.Code != http.StatusOK {
		t.Fatalf("submit status = %d, body = %s", rec.Code, rec.Body.String())
	}
	deadline := time.Now().Add(2 * time.Second)
	for gotStop == nil && time.Now().Before(deadline) {
		time.Sleep(time.Millisecond)
	}
	if gotStop == nil {
		t.Fatal("DoHomeworkFn was not called")
	}
	if len(gotKeys) != 2 || gotKeys[0] != "k1" || gotKeys[1] != "k2" {
		t.Fatalf("keys changed: %#v", gotKeys)
	}
	if gotStop() {
		t.Fatal("fresh task stop should be false")
	}
}

// TestBrushProgressClampedTo100 detailCB 传入超出 [0,100] 的 pct 时，外层回调仍钳制在 [0,100]。
func TestBrushProgressClampedTo100(t *testing.T) {
	srv := NewServer(t.TempDir())
	// BrushFn 对每门课都报 500%（异常值），外层应把整体进度钳制到 100。
	srv.BrushFn = func(plat, acc string, rows []core.CourseRow, cb func(string, float64, string)) error {
		cb("brush", 500, "over")
		return nil
	}
	var maxPct float64
	// 直接调用 runTask，绕过队列异步，便于同步检查 cb 值。
	// 用未取消的任务（done 通道未关闭）确保 taskStopped 为 false。
	task := &core.Task{ID: "T-clamp"}
	err := srv.runTask(task, "brush", map[string]interface{}{
		"platform": "zhs",
		"courses": []interface{}{
			map[string]interface{}{"key": "k1", "name": "课1"},
			map[string]interface{}{"key": "k2", "name": "课2"},
		},
	}, func(n string, pct float64, d string) {
		if pct > maxPct {
			maxPct = pct
		}
		if pct < 0 || pct > 100 {
			t.Errorf("callback pct out of range: %v", pct)
		}
	})
	if err != nil {
		t.Fatalf("runTask error: %v", err)
	}
	if maxPct != 100 {
		t.Fatalf("max pct = %v, want 100 (clamped)", maxPct)
	}
}
