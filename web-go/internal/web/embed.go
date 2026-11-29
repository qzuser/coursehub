package web

import (
    "embed"
    "io/fs"
    "net/http"
)

//go:embed web/*
var frontend embed.FS

// Frontend 返回去掉 web/ 前缀的静态文件系统。
func Frontend() (fs.FS, error) {
    return fs.Sub(frontend, "web")
}

// ServeFrontend 挂载静态资源到 mux。
func ServeFrontend(mux *http.ServeMux) {
    sub, err := Frontend()
    if err != nil { return }
    mux.Handle("/", http.FileServer(http.FS(sub)))
}
