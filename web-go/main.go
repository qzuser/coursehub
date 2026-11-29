package main

import (
    "fmt"
    "net/http"
    "os"
    "os/exec"
    "path/filepath"
    "runtime"
    "time"

    "coursehub/internal/web"
)

func main() {
    // 数据根 = exe 所在目录（便携版解压即用）
    root, err := os.Executable()
    if err != nil { root = "." }
    root = filepath.Dir(root)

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

    fmt.Println("启动失败：", http.ListenAndServe("0.0.0.0:"+port, srv.Handler()))
}

func openBrowser(url string) {
    var cmd *exec.Cmd
    switch runtime.GOOS {
    case "windows": cmd = exec.Command("rundll32", "url.dll,FileProtocolHandler", url)
    case "darwin":  cmd = exec.Command("open", url)
    default:        cmd = exec.Command("xdg-open", url)
    }
    _ = cmd.Start()
}
