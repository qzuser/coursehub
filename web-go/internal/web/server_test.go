package web

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"coursehub/internal/core"
)

func TestCSRFGuard(t *testing.T) {
	handler := csrfGuard(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
	}))
	cases := []struct {
		name       string
		method     string
		path       string
		host       string
		origin     string
		fetchSite  string
		fetchDest  string
		contentTyp string
		want       int
	}{
		{"get no origin", "GET", "/api/health", "127.0.0.1:8090", "", "", "", "", http.StatusOK},
		{"post local json", "POST", "/api/health", "127.0.0.1:8090", "http://127.0.0.1:8090", "same-origin", "", "application/json", http.StatusOK},
		{"post localhost origin", "POST", "/api/health", "localhost:8090", "http://localhost:8090", "", "", "application/json", http.StatusOK},
		{"origin other port", "POST", "/api/health", "127.0.0.1:8090", "http://127.0.0.1:9999", "", "", "application/json", http.StatusForbidden},
		{"origin null", "POST", "/api/health", "127.0.0.1:8090", "null", "", "", "application/json", http.StatusForbidden},
		{"origin remote", "POST", "/api/health", "127.0.0.1:8090", "http://evil.example", "", "", "application/json", http.StatusForbidden},
		{"cross-site fetch", "POST", "/api/health", "127.0.0.1:8090", "", "cross-site", "", "application/json", http.StatusForbidden},
		{"same-site fetch rejected", "POST", "/api/health", "127.0.0.1:8090", "", "same-site", "", "application/json", http.StatusForbidden},
		{"verify GET document allowed", "GET", "/api/accounts/verify", "127.0.0.1:8090", "", "", "document", "", http.StatusOK},
		{"verify GET empty allowed", "GET", "/api/accounts/verify", "127.0.0.1:8090", "", "", "empty", "", http.StatusOK},
		{"verify GET image rejected", "GET", "/api/accounts/verify", "127.0.0.1:8090", "", "", "image", "", http.StatusForbidden},
		{"verify GET script rejected", "GET", "/api/accounts/verify", "127.0.0.1:8090", "", "", "script", "", http.StatusForbidden},
		{"health GET image allowed", "GET", "/api/health", "127.0.0.1:8090", "", "", "image", "", http.StatusOK},
		{"post form", "POST", "/api/health", "127.0.0.1:8090", "", "", "", "application/x-www-form-urlencoded", http.StatusUnsupportedMediaType},
		{"remote host", "GET", "/api/health", "evil.example:8090", "", "", "", "", http.StatusForbidden},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			r := httptest.NewRequest(c.method, "http://"+c.host+c.path, strings.NewReader("{}"))
			if c.origin != "" {
				r.Header.Set("Origin", c.origin)
			}
			if c.fetchSite != "" {
				r.Header.Set("Sec-Fetch-Site", c.fetchSite)
			}
			if c.fetchDest != "" {
				r.Header.Set("Sec-Fetch-Dest", c.fetchDest)
			}
			if c.contentTyp != "" {
				r.Header.Set("Content-Type", c.contentTyp)
			}
			w := httptest.NewRecorder()
			handler.ServeHTTP(w, r)
			if w.Code != c.want {
				t.Fatalf("期望 %d，实际 %d", c.want, w.Code)
			}
		})
	}
}

// TestDoHomeworkCancellationHook runTask 把任务的取消状态作为 stop 钩子传给 DoHomeworkFn，
// 且 keys/cb 等请求参数按原样透传。
func TestDoHomeworkCancellationHook(t *testing.T) {
	srv := NewServer(t.TempDir())
	type invocation struct {
		keys []string
		stop func() bool
	}
	calls := make(chan invocation, 1)
	srv.DoHomeworkFn = func(account string, keys []string, cb func(string, float64, string), stop func() bool) error {
		calls <- invocation{keys, stop}
		return nil
	}
	r := httptest.NewRequest("POST", "http://127.0.0.1:8090/api/tasks/submit",
		strings.NewReader(`{"action":"doHomework","name":"hw","account":"default","keys":["zhs:1:11","zhs:2:22"]}`))
	r.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	srv.Handler().ServeHTTP(w, r)
	if w.Code != http.StatusOK {
		t.Fatalf("submit status = %d, body = %s", w.Code, w.Body.String())
	}
	select {
	case got := <-calls:
		if len(got.keys) != 2 || got.keys[0] != "zhs:1:11" || got.keys[1] != "zhs:2:22" {
			t.Fatalf("keys changed: %#v", got.keys)
		}
		if got.stop == nil || got.stop() {
			t.Fatal("fresh task should have a stop hook returning false")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("DoHomeworkFn was not called")
	}
}

func TestHomeworkQueueRejectsUnsupportedSelection(t *testing.T) {
	cases := map[string]string{
		"chaoxing":                `"keys":["cx:1:2:work"]`,
		"mixed":                   `"keys":["zhs:1:11","cx:1:2:work"]`,
		"icve":                    `"keys":["course-resource"]`,
		"explicit-other-platform": `"platform":"chaoxing","keys":["zhs:1:11"]`,
		"empty":                   `"keys":[]`,
		"malformed":               `"keys":["zhs:1:"]`,
	}
	for name, input := range cases {
		t.Run(name, func(t *testing.T) {
			srv := NewServer(t.TempDir())
			r := httptest.NewRequest("POST", "http://127.0.0.1/api/tasks/submit",
				strings.NewReader(`{"action":"doHomework",`+input+`}`))
			r.Header.Set("Content-Type", "application/json")
			w := httptest.NewRecorder()
			srv.Handler().ServeHTTP(w, r)
			if w.Code != http.StatusBadRequest || len(srv.queue.List("")) != 0 {
				t.Fatalf("want 400 and empty queue, got %d: %s", w.Code, w.Body.String())
			}
		})
	}
}

// TestExplicitErrorStatuses 坏输入/上游错误返回明确状态（400/502），而非被通用 error 映射强制 404；
// 未知路由仍 404。
func TestExplicitErrorStatuses(t *testing.T) {
	srv := NewServer(t.TempDir())

	// 无效档案名创建 -> 400，且不泄漏原始错误细节。
	r := httptest.NewRequest("POST", "http://127.0.0.1:8090/api/accounts/create", strings.NewReader(`{"name":".."}`))
	r.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	srv.Handler().ServeHTTP(w, r)
	if w.Code != http.StatusBadRequest {
		t.Fatalf("accounts/create bad name = %d, want 400; body = %s", w.Code, w.Body.String())
	}
	if strings.Contains(w.Body.String(), "无效的档案名") || strings.Contains(w.Body.String(), "..") {
		t.Fatalf("raw create error leaked: %s", w.Body.String())
	}

	// QR 登录上游失败 -> 502，不泄漏网络细节。
	srv.LoginStartFn = func(plat, slug string) (string, string, error) {
		return "", "", fmt.Errorf("Dial tcp 10.0.0.5:443: connection refused")
	}
	r = httptest.NewRequest("POST", "http://127.0.0.1:8090/api/qrlogin/start", strings.NewReader(`{"platform":"zhs","slug":"default"}`))
	r.Header.Set("Content-Type", "application/json")
	w = httptest.NewRecorder()
	srv.Handler().ServeHTTP(w, r)
	if w.Code != http.StatusBadGateway {
		t.Fatalf("qrlogin upstream = %d, want 502; body = %s", w.Code, w.Body.String())
	}
	if strings.Contains(w.Body.String(), "10.0.0.5") || strings.Contains(w.Body.String(), "Dial tcp") {
		t.Fatalf("upstream error leaked: %s", w.Body.String())
	}

	// 未知路由仍 404，health 仍 200。
	r = httptest.NewRequest("GET", "http://127.0.0.1:8090/api/missing", nil)
	w = httptest.NewRecorder()
	srv.Handler().ServeHTTP(w, r)
	if w.Code != http.StatusNotFound {
		t.Fatalf("unknown route = %d, want 404", w.Code)
	}
	r = httptest.NewRequest("GET", "http://127.0.0.1:8090/api/health", nil)
	w = httptest.NewRecorder()
	srv.Handler().ServeHTTP(w, r)
	if w.Code != http.StatusOK {
		t.Fatalf("health = %d, want 200", w.Code)
	}
}

// TestVerifyAccountFilter verify?account= 只回指定档案，供前端按账号刷新登录态。
func TestVerifyAccountFilter(t *testing.T) {
	srv := NewServer(t.TempDir())
	srv.VerifyFn = func() []map[string]interface{} {
		return []map[string]interface{}{
			core.M("slug", "a", "zhs", "VALID"),
			core.M("slug", "b", "zhs", "EXPIRED"),
		}
	}
	r := httptest.NewRequest("GET", "http://127.0.0.1:8090/api/accounts/verify?account=b", nil)
	w := httptest.NewRecorder()
	srv.Handler().ServeHTTP(w, r)
	if w.Code != http.StatusOK {
		t.Fatalf("status = %d", w.Code)
	}
	var out struct {
		Items []map[string]interface{} `json:"items"`
	}
	if err := json.Unmarshal(w.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	if len(out.Items) != 1 || out.Items[0]["slug"] != "b" || out.Items[0]["zhs"] != "EXPIRED" {
		t.Fatalf("filtered verify = %#v", out.Items)
	}
}

// TestLogsCursor logs 带单调递增 id，after 游标只返回新日志，next 为本批最大 id。
func TestLogsCursor(t *testing.T) {
	srv := NewServer(t.TempDir())
	srv.log("info", "one")
	first := srv.logsAfter("")
	logs, _ := first["logs"].([]map[string]interface{})
	if len(logs) != 1 || logs[0]["id"] == nil || first["next"] == uint64(0) {
		t.Fatalf("first logs = %#v", first)
	}
	srv.log("info", "two")
	second := srv.logsAfter(strconv.FormatUint(first["next"].(uint64), 10))
	logs2, _ := second["logs"].([]map[string]interface{})
	if len(logs2) != 1 || logs2[0]["message"] != "two" {
		t.Fatalf("incremental logs = %#v, want 1 new entry", second)
	}
	if second["next"].(uint64) <= first["next"].(uint64) {
		t.Fatalf("next cursor should advance: %v -> %v", first["next"], second["next"])
	}
}
