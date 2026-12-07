package core

import (
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestVerifiedLoginStatusPersistsAcrossReaders(t *testing.T) {
	root := t.TempDir()
	p := NewProfiles(root)
	state := filepath.Join(root, "profiles", "default", "state")
	if err := os.MkdirAll(state, 0755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(state, "chaoxing_cookies.txt"), []byte("UID=1"), 0644); err != nil {
		t.Fatal(err)
	}
	if got := p.VerifiedLoginStatus("default"); !got.Chaoxing {
		t.Fatalf("fallback status = %#v, want Chaoxing=true", got)
	}
	p.SetVerifiedLoginStatus("default", LoginStatus{Zhs: false, Icve: false, Chaoxing: false})
	if got := NewProfiles(root).VerifiedLoginStatus("default"); got.Chaoxing || got.Zhs || got.Icve {
		t.Fatalf("persisted status = %#v, want all false", got)
	}
}

func TestStaleLoginStatusDoesNotOverrideNewLoginFile(t *testing.T) {
	root := t.TempDir()
	p := NewProfiles(root)
	state := filepath.Join(root, "profiles", "default", "state")
	if err := os.MkdirAll(state, 0755); err != nil {
		t.Fatal(err)
	}
	// 先验证为全 false 并写入缓存。
	p.SetVerifiedLoginStatus("default", LoginStatus{})
	// 随后用户重新登录，写入 cookies 文件（mtime 更新）。
	time.Sleep(5 * time.Millisecond)
	if err := os.WriteFile(filepath.Join(state, "cookies.json"), []byte("[]"), 0644); err != nil {
		t.Fatal(err)
	}
	if got := p.VerifiedLoginStatus("default"); !got.Zhs {
		t.Fatalf("stale cached status overrode fresh login file: %#v", got)
	}
}
