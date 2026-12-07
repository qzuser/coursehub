package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"time"

	"coursehub/internal/web"
)

// dataRoot 优先使用 exe 旁边的数据目录；go run . 时 exe 位于临时目录，
// 此时回退到当前工作目录，确保开发与正式便携版读取同一份登录态。
func dataRoot() string {
	exe, err := os.Executable()
	if err != nil {
		exe = ""
	}
	exeDir := filepath.Dir(exe)
	if hasDataRoot(exeDir) {
		return exeDir
	}
	cwd, err := os.Getwd()
	if err == nil && hasDataRoot(cwd) {
		return cwd
	}
	return exeDir
}

func hasDataRoot(dir string) bool {
	if dir == "" {
		return false
	}
	if st, err := os.Stat(filepath.Join(dir, "profiles")); err == nil && st.IsDir() {
		return true
	}
	st, err := os.Stat(filepath.Join(dir, "current.txt"))
	return err == nil && !st.IsDir()
}

func main() {
	root := dataRoot()

	srv := web.NewServer(root)
	srv.Wire()

	port := "8090"
	fmt.Println("============================================")
	fmt.Println("  CourseHub Web · 刷课中枢（Go 单文件版）")
	fmt.Println("============================================")
	fmt.Println("  服务地址：http://localhost:" + port)
	fmt.Println("  关闭本窗口即停止服务")
	fmt.Println()

	go func() {
		time.Sleep(800 * time.Millisecond)
		openBrowser("http://localhost:" + port)
	}()

	fmt.Println("启动失败：", srv.Start(port))
}

func openBrowser(url string) {
	var cmd *exec.Cmd
	switch runtime.GOOS {
	case "windows":
		cmd = exec.Command("rundll32", "url.dll,FileProtocolHandler", url)
	case "darwin":
		cmd = exec.Command("open", url)
	default:
		cmd = exec.Command("xdg-open", url)
	}
	_ = cmd.Start()
}
