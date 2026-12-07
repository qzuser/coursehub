package platform

import (
	"os"
	"path/filepath"
	"testing"

	"coursehub/internal/core"
)

func TestStateFilePathUsesRoot(t *testing.T) {
	root := t.TempDir()
	got := stateFilePath(root, "default", "", "session.json")
	want := filepath.Join(root, "profiles", "default", "state", "session.json")
	if got != want {
		t.Fatalf("path = %q, want %q", got, want)
	}
}

func TestSaveTokenRootWritesUnderRoot(t *testing.T) {
	root := t.TempDir()
	if err := SaveTokenRoot(root, "default", "test-token"); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(root, "profiles", "default", "state", "session.json")
	if _, err := os.Stat(path); err != nil {
		t.Fatalf("session.json missing: %v", err)
	}
}

func TestCxQRSessionKeepsStateDir(t *testing.T) {
	root := t.TempDir()
	got := stateFilePath(root, "default", "", "chaoxing_cookies.txt")
	want := filepath.Join(root, "profiles", "default", "state", "chaoxing_cookies.txt")
	if got != want {
		t.Fatalf("cookie path = %q, want %q", got, want)
	}
}

func TestSaveCookiesToStateDirDoesNotNestProfiles(t *testing.T) {
	stateDir := filepath.Join(t.TempDir(), "profiles", "default", "state")
	h := core.NewHttp()
	h.SetCookie("UID", "123")
	if err := saveCookiesToStateDir(stateDir, h); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(stateDir, "chaoxing_cookies.txt")); err != nil {
		t.Fatalf("cookie file missing: %v", err)
	}
	nested := filepath.Join(stateDir, "profiles", "default", "state", "chaoxing_cookies.txt")
	if _, err := os.Stat(nested); !os.IsNotExist(err) {
		t.Fatalf("unexpected nested cookie file: %s", nested)
	}
}

func TestPollCxQRFindsStartedSession(t *testing.T) {
	root := t.TempDir()
	session, err := StartCxQRRoot(root, "default")
	if err != nil {
		t.Fatal(err)
	}
	polled := PollCxQR(session.ID)
	if polled == nil {
		t.Fatalf("PollCxQR(%q) = nil", session.ID)
	}
	if polled.ID != session.ID || polled.Platform != "chaoxing" {
		t.Fatalf("unexpected session: %#v", polled)
	}
}

// TestDoHomeworkStopsBeforeNetwork 取消钩子在入口即为 true 时，DoHomework 应立即返回，
// 不触发任何网络请求（用空 stateDir 的 Zhs，若继续会走 CAS 认证失败而报错）。
func TestDoHomeworkStopsBeforeNetwork(t *testing.T) {
	zhs := NewZhs(t.TempDir(), "", nil)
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
