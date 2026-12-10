package platform

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"coursehub/internal/core"
)

func TestQuestionBankPathsUseRoot(t *testing.T) {
	t.Setenv("CH_SHARED_CACHE", "")
	b := &questionBank{stateDir: filepath.Join("C:", "root", "profiles", "default", "state"), root: filepath.Join("C:", "root")}
	paths := b.paths()
	if len(paths) != 2 {
		t.Fatalf("期望 2 个缓存路径，实际 %d: %v", len(paths), paths)
	}
	wantShared := filepath.Join(filepath.Join("C:", "root"), "shared", "question-bank.json")
	if paths[1] != wantShared {
		t.Fatalf("共享缓存路径应基于数据根，期望 %s，实际 %s", wantShared, paths[1])
	}
}

func TestQRStatePathsUseStateDir(t *testing.T) {
	dir := filepath.Join("C:", "root", "profiles", "default", "state")
	if got := qrPath("default", dir); got != filepath.Join(dir, "qrcode_cx.png") {
		t.Fatalf("qrPath 应使用绝对 state 目录，实际 %s", got)
	}
	if got := stateCookiePath("default", dir); got != filepath.Join(dir, "chaoxing_cookies.txt") {
		t.Fatalf("stateCookiePath 应使用绝对 state 目录，实际 %s", got)
	}
}

// TestDoHomeworkStopsBeforeNetwork 取消钩子在入口即为 true 时，DoHomework 应立即返回，
// 不触发任何网络请求（空 stateDir 的 Zhs 若继续会走 CAS 认证失败而报错）。
func TestDoHomeworkStopsBeforeNetwork(t *testing.T) {
	zhs := NewZhs(t.TempDir(), t.TempDir(), "", nil)
	called := 0
	err := zhs.DoHomework([]string{"k1"}, func(string, float64, string) { called++ }, func() bool { return true })
	if err != nil {
		t.Fatalf("cancelled DoHomework should not error: %v", err)
	}
	if called != 0 {
		t.Fatalf("cancelled DoHomework should not emit callbacks, got %d", called)
	}
}

// TestDoHomeworkDefaultHookNoOp 不传取消钩子时行为与旧版一致（默认不取消）。
func TestDoHomeworkDefaultHookNoOp(t *testing.T) {
	if stopOrDefault(nil)() {
		t.Fatal("default stop must be false")
	}
	if stopOrDefault([]func() bool{nil})() {
		t.Fatal("nil stop must default to false")
	}
}

// TestBankTransientFailureNotPersisted 瞬时空结果（网络失败/接口异常）不应缓存或落盘；
// 下一次查询应重新查询并返回恢复后的答案，同时保留已有缓存条目（merge-on-write）。
func TestBankTransientFailureNotPersisted(t *testing.T) {
	t.Setenv("CH_SHARED_CACHE", t.TempDir())
	stateDir := t.TempDir()
	root := t.TempDir()
	existingKey := "1|已有题目"
	if err := os.WriteFile(filepath.Join(stateDir, "question-bank.json"),
		[]byte(core.Dump(core.M(existingKey, "已有答案"))), 0644); err != nil {
		t.Fatal(err)
	}

	title := fmt.Sprintf("瞬时失败题目%d", time.Now().UnixNano())
	key := "1|" + title
	old := bankQueryFunc
	defer func() { bankQueryFunc = old }()
	calls := 0
	bankQueryFunc = func(title string, qtype int, token string) string {
		calls++
		if calls == 1 {
			return ""
		}
		return "恢复后的答案"
	}

	if got := bankQuery(title, 1, "", stateDir, root); got != "" {
		t.Fatalf("first query = %q, want empty", got)
	}
	if raw, err := os.ReadFile(filepath.Join(stateDir, "question-bank.json")); err == nil && strings.Contains(string(raw), key) {
		t.Fatalf("empty answer should not be persisted: %s", raw)
	}
	if got := bankQuery(title, 1, "", stateDir, root); got != "恢复后的答案" {
		t.Fatalf("second query = %q, want recovered answer", got)
	}
	if calls != 2 {
		t.Fatalf("query calls = %d, want 2", calls)
	}
	// 恢复后的写入应合并已有缓存，而不是覆盖成只有新条目。
	raw, err := os.ReadFile(filepath.Join(stateDir, "question-bank.json"))
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(raw), existingKey) || !strings.Contains(string(raw), "已有答案") {
		t.Fatalf("existing cache entries were lost on merge: %s", raw)
	}
	if !strings.Contains(string(raw), key) || !strings.Contains(string(raw), "恢复后的答案") {
		t.Fatalf("recovered answer missing from cache: %s", raw)
	}
}
