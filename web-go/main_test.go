package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestHasDataRoot(t *testing.T) {
	dir := t.TempDir()
	if hasDataRoot(dir) {
		t.Fatal("empty directory must not be a data root")
	}
	if err := os.Mkdir(filepath.Join(dir, "profiles"), 0755); err != nil {
		t.Fatal(err)
	}
	if !hasDataRoot(dir) {
		t.Fatal("directory with profiles/ must be a data root")
	}
}

func TestDataRootUsesCurrentDirectoryWhenExeDirHasNoData(t *testing.T) {
	dir := t.TempDir()
	if err := os.Mkdir(filepath.Join(dir, "profiles"), 0755); err != nil {
		t.Fatal(err)
	}
	old, err := os.Getwd()
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Chdir(dir); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.Chdir(old) })

	if got := dataRoot(); got != dir {
		t.Fatalf("data root = %q, want %q", got, dir)
	}
}
