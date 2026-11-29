package core

import (
    "os"
    "path/filepath"
    "sort"
    "strconv"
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
    if r.Total <= 0 { return 0 }
    return float64(r.Done) / float64(r.Total) * 100
}
func (r *CourseRow) Brushable() bool { return r.Total > 0 && r.Done < r.Total }

// HomeworkItem 作业项。
type HomeworkItem struct {
    Platform   string
    Course     string
    Name       string
    State      string
    Key        string
    CourseIndex int
    Extra      map[string]string
}

// Profile 账号档案。
type Profile struct {
    Slug string
    Dir  string
}

func (p Profile) StateDir() string { return filepath.Join(p.Dir, "state") }

// Profiles 管理 profiles/<slug>/。
type Profiles struct { Root string }

func NewProfiles(root string) *Profiles { return &Profiles{root} }
func (p *Profiles) ProfilesDir() string { return filepath.Join(p.Root, "profiles") }
func (p *Profiles) CurrentFile() string { return filepath.Join(p.Root, "current.txt") }

func (p *Profiles) Current() string {
    b, err := os.ReadFile(p.CurrentFile())
    if err != nil || len(b) == 0 { return "default" }
    return string(b)
}

func (p *Profiles) Switch(slug string) error {
    return os.WriteFile(p.CurrentFile(), []byte(slug), 0644)
}

func (p *Profiles) List() [][]string {
    entries, err := os.ReadDir(p.ProfilesDir())
    if err != nil { return nil }
    out := [][]string{}
    cur := p.Current()
    for _, e := range entries {
        if !e.IsDir() { continue }
        slug := e.Name()
        name := slug
        // created 用目录 modtime
        created := "0"
        if st, err := e.Info(); err == nil { created = strconv.FormatInt(st.ModTime().UnixMilli(), 10) }
        flag := "0"; if slug == cur { flag = "1" }
        out = append(out, []string{slug, name, created, flag})
    }
    sort.Slice(out, func(i, j int) bool { return out[i][2] < out[j][2] })
    return out
}

func (p *Profiles) Create(name string) string {
    slug := safeSlug(name)
    dir := filepath.Join(p.ProfilesDir(), slug)
    os.MkdirAll(filepath.Join(dir, "state"), 0755)
    os.MkdirAll(filepath.Join(dir, "logs"), 0755)
    return slug
}

func (p *Profiles) Delete(slug string) bool {
    if slug == p.Current() { return false }
    dir := filepath.Join(p.ProfilesDir(), slug)
    if _, err := os.Stat(dir); err != nil { return false }
    return os.RemoveAll(dir) == nil
}

func (p *Profiles) Profile(slug string) Profile {
    return Profile{slug, filepath.Join(p.ProfilesDir(), slug)}
}

func safeSlug(s string) string {
    out := []rune{}
    for _, r := range s {
        if r == '<' || r == '>' || r == ':' || r == '"' || r == '/' || r == '\\' || r == '|' || r == '?' || r == '*' { continue }
        if r <= 31 { continue }
        out = append(out, r)
    }
    return string(out)
}

// LoginStatus 三平台登录态（文件存在即 true，三态校验另做）。
type LoginStatus struct { Zhs, Icve, Chaoxing bool }

func (p *Profiles) LoginStatus() LoginStatus {
    dir := p.Profile(p.Current()).StateDir()
    zhs := fileExists(filepath.Join(dir, "cookies.json"))
    icve := fileExists(filepath.Join(dir, "session.json")) || fileExists(filepath.Join(dir, "mooc_token.json"))
    cx := fileExists(filepath.Join(dir, "chaoxing_cookies.txt"))
    return LoginStatus{zhs, icve, cx}
}

func fileExists(path string) bool { _, err := os.Stat(path); return err == nil }
