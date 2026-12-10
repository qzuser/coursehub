package main

import (
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"

	"coursehub/internal/web"
)

func main() {
	// 数据根 = exe 所在目录（便携版解压即用）
	root, err := os.Executable()
	if err != nil {
		root = "."
	}
	root = filepath.Dir(root)

	srv := web.NewServer(root)
	srv.Wire()

	port := "8090"
	// 先绑定端口，成功后再开浏览器，避免打开一个连不上的页面。
	listener, err := net.Listen("tcp", "127.0.0.1:"+port)
	if err != nil {
		fmt.Println("启动失败：", err)
		return
	}
	fmt.Println("============================================")
	fmt.Println("  CourseHub Web · 刷课中枢（Go 单文件版）")
	fmt.Println("============================================")
	fmt.Println("  服务地址：http://localhost:" + port)
	fmt.Println("  关闭本窗口即停止服务")
	fmt.Println()

	go openBrowser("http://localhost:" + port)

	fmt.Println("启动失败：", srv.Serve(listener))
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
	if cmd != nil {
		go func() { _ = cmd.Run() }()
	}
}
