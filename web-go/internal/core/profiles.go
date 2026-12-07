package core

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

// CourseRow 课程行。
type CourseRow struct {
	Platform string
	Key      string
	Name     string
	Status   string
	Total    int
	Done     int
	Extra    map[string]string
}

func (r *CourseRow) Pct() float64 {
	if r.Total <= 0 {
		return 0
	}
	return float64(r.Done) / float64(r.Total) * 100
}
func (r *CourseRow) Brushable() bool { return r.Total > 0 && r.Done < r.Total }

// HomeworkItem 作业项。
type HomeworkItem struct {
	Platform    string
	Course      string
	Name        string
	State       string
	Key         string
	CourseIndex int
	Extra       map[string]string
}

// Profile 账号档案。
type Profile struct {
	Slug string
	Dir  string
}

func (p Profile) StateDir() string { return filepath.Join(p.Dir, "state") }

// Profiles 管理 profiles/<slug>/。
type Profiles struct{ Root string }

func NewProfiles(root string) *Profiles { return &Profiles{root} }
func (p *Profiles) ProfilesDir() string { return filepath.Join(p.Root, "profiles") }
func (p *Profiles) CurrentFile() string { return filepath.Join(p.Root, "current.txt") }

func (p *Profiles) Current() string {
	b, err := os.ReadFile(p.CurrentFile())
	slug := strings.TrimSpace(string(b))
	if err != nil || slug == "" {
		return "default"
	}
	return slug
}

func (p *Profiles) Switch(slug string) error {
	if !ValidSlug(slug) {
		return fmt.Errorf("无效的档案名：%q", slug)
	}
	return os.WriteFile(p.CurrentFile(), []byte(slug), 0644)
}

func (p *Profiles) List() [][]string {
	entries, err := os.ReadDir(p.ProfilesDir())
	if err != nil {
		return nil
	}
	out := [][]string{}
	cur := p.Current()
	for _, e := range entries {
		if !e.IsDir() {
			continue
		}
		slug := e.Name()
		name := slug
		// created 用目录 modtime
		created := "0"
		if st, err := e.Info(); err == nil {
			created = strconv.FormatInt(st.ModTime().UnixMilli(), 10)
		}
		flag := "0"
		if slug == cur {
			flag = "1"
		}
		out = append(out, []string{slug, name, created, flag})
	}
	sort.Slice(out, func(i, j int) bool { return out[i][2] < out[j][2] })
	return out
}

// Create 新建档案目录；对清洗后的名字再做 ValidSlug 校验，拒绝空名/路径遍历。
func (p *Profiles) Create(name string) (string, error) {
	name = strings.TrimSpace(name)
	// 含路径分隔符的名字一律拒绝，避免清洗后变成 "..escape" 之类的歧义目录。
	if strings.ContainsAny(name, `/\`) || name == "." || name == ".." {
		return "", fmt.Errorf("无效的档案名：%q", name)
	}
	slug := safeSlug(name)
	if !ValidSlug(slug) {
		return "", fmt.Errorf("无效的档案名：%q", name)
	}
	dir := p.Profile(slug).Dir
	if err := os.MkdirAll(filepath.Join(dir, "state"), 0755); err != nil {
		return "", err
	}
	if err := os.MkdirAll(filepath.Join(dir, "logs"), 0755); err != nil {
		return "", err
	}
	return slug, nil
}

func (p *Profiles) Delete(slug string) bool {
	if !ValidSlug(slug) || slug == p.Current() {
		return false
	}
	dir := p.Profile(slug).Dir
	if _, err := os.Stat(dir); err != nil {
		return false
	}
	return os.RemoveAll(dir) == nil
}

func (p *Profiles) Profile(slug string) Profile {
	if !ValidSlug(slug) {
		slug = "default"
	}
	return Profile{slug, filepath.Join(p.ProfilesDir(), slug)}
}

// ValidSlug 判断 slug 是否可作为档案目录名，防止路径遍历。
func ValidSlug(s string) bool {
	if s == "" || s == "." || s == ".." {
		return false
	}
	if filepath.Base(s) != s || filepath.IsAbs(s) {
		return false
	}
	return s == safeSlug(s)
}

func safeSlug(s string) string {
	out := []rune{}
	for _, r := range s {
		if r == '<' || r == '>' || r == ':' || r == '"' || r == '/' || r == '\\' || r == '|' || r == '?' || r == '*' {
			continue
		}
		if r <= 31 {
			continue
		}
		out = append(out, r)
	}
	return string(out)
}

// LoginStatus 三平台登录态（文件存在即 true，三态校验另做）。
type LoginStatus struct{ Zhs, Icve, Chaoxing bool }

func (p *Profiles) LoginStatus() LoginStatus {
	return p.VerifiedLoginStatus(p.Current())
}

// ProfileLoginStatus 返回指定档案的登录文件标记，供 Web 账号列表显示。
func (p *Profiles) ProfileLoginStatus(slug string) LoginStatus {
	dir := p.Profile(slug).StateDir()
	zhs := fileExists(filepath.Join(dir, "cookies.json"))
	icve := fileExists(filepath.Join(dir, "session.json")) || fileExists(filepath.Join(dir, "mooc_token.json"))
	cx := fileExists(filepath.Join(dir, "chaoxing_cookies.txt"))
	return LoginStatus{zhs, icve, cx}
}

// loginStatusCache 给 Web 验证结果加时间戳，避免旧缓存覆盖后来写入的登录文件。
type loginStatusCache struct {
	Status  LoginStatus `json:"status"`
	SavedAt int64       `json:"saved_at"`
}

const loginStatusMaxAge = 7 * 24 * time.Hour

// statusFileMtime 返回该档案下登录态文件的最新修改时间（UnixMilli）；没有则 0。
func (p *Profiles) statusFileMtime(slug string) int64 {
	dir := p.Profile(slug).StateDir()
	newest := int64(0)
	for _, name := range []string{"cookies.json", "session.json", "mooc_token.json", "chaoxing_cookies.txt"} {
		if st, err := os.Stat(filepath.Join(dir, name)); err == nil && st.ModTime().UnixMilli() > newest {
			newest = st.ModTime().UnixMilli()
		}
	}
	return newest
}

// VerifiedLoginStatus 优先使用时间有效的 Web 验证结果；缓存过期或早于登录文件时回退到登录文件标记。
func (p *Profiles) VerifiedLoginStatus(slug string) LoginStatus {
	if p == nil {
		return LoginStatus{}
	}
	if slug == "" {
		slug = p.Current()
	}
	fileStatus := p.ProfileLoginStatus(slug)
	fileMtime := p.statusFileMtime(slug)
	b, err := os.ReadFile(filepath.Join(p.Profile(slug).StateDir(), "login_status.json"))
	if err == nil {
		var c loginStatusCache
		if json.Unmarshal(b, &c) == nil && c.SavedAt > 0 {
			if c.SavedAt >= fileMtime && time.Since(time.UnixMilli(c.SavedAt)) <= loginStatusMaxAge {
				return c.Status
			}
		} else {
			// 兼容旧格式（无时间戳的纯 LoginStatus）：没有登录文件证据时才信任。
			var st LoginStatus
			if json.Unmarshal(b, &st) == nil && fileMtime == 0 {
				return st
			}
		}
	}
	return fileStatus
}

// SetVerifiedLoginStatus 持久化 Web 验证结果，刷新页面或重启进程后仍保持该状态。
func (p *Profiles) SetVerifiedLoginStatus(slug string, st LoginStatus) {
	if p == nil {
		return
	}
	if slug == "" {
		slug = p.Current()
	}
	dir := p.Profile(slug).StateDir()
	if err := os.MkdirAll(dir, 0755); err != nil {
		return
	}
	b, err := json.Marshal(loginStatusCache{Status: st, SavedAt: time.Now().UnixMilli()})
	if err != nil {
		return
	}
	_ = os.WriteFile(filepath.Join(dir, "login_status.json"), b, 0644)
}

func fileExists(path string) bool { _, err := os.Stat(path); return err == nil }
