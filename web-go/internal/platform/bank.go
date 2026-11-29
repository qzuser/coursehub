package platform

import (
	"fmt"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"coursehub/internal/core"
)

// BankQuery enncy API + 本地缓存（question-bank.json）。查过不重复扣次数。
// stateDir 留空则用当前目录 shared/。
func BankQuery(title string, qtype int, token string) string {
	return bankQuery(title, qtype, token, "")
}

// bankQuery 是 BankQuery 的可指定缓存目录版本（供 DoHomework 用档案 state 目录）。
func bankQuery(title string, qtype int, token, stateDir string) string {
	if strings.TrimSpace(title) == "" { return "" }
	key := fmt.Sprintf("%d|%s", qtype, title)
	bank := &questionBank{stateDir: stateDir, token: token}
	bank.load()
	if v, ok := bank.cache[key]; ok { return v }
	ans := bank.queryAPI(title, qtype)
	bank.cache[key] = ans
	bank.save()
	return ans
}

type questionBank struct {
	cache map[string]string
	stateDir, token string
	mu sync.Mutex
}

var bankTypes = map[int]string{1: "single", 2: "multiple", 3: "completion", 14: "judgement"}

func (b *questionBank) paths() []string {
	paths := []string{}
	if b.stateDir != "" { paths = append(paths, filepath.Join(b.stateDir, "question-bank.json")) }
	// 共享缓存：环境变量 CH_SHARED_CACHE > 当前目录
	shared := "shared/question-bank.json"
	if env := os.Getenv("CH_SHARED_CACHE"); env != "" { shared = filepath.Join(env, "question-bank.json") }
	paths = append(paths, shared)
	return paths
}

func (b *questionBank) load() {
	b.cache = map[string]string{}
	for _, path := range b.paths() {
		raw, err := os.ReadFile(path)
		if err != nil { continue }
		for k, v := range core.JObj(core.Parse(string(raw))) { if _, ok := b.cache[k]; !ok { b.cache[k] = fmt.Sprint(v) } }
	}
}

func (b *questionBank) save() {
	b.mu.Lock()
	defer b.mu.Unlock()
	body := core.Dump(b.cache)
	for _, path := range b.paths() {
		_ = os.MkdirAll(filepath.Dir(path), 0755)
		_ = os.WriteFile(path, []byte(body), 0644)
	}
}

func (b *questionBank) queryAPI(title string, qtype int) string {
	t := title
	if len(t) > 400 { t = t[:400] }
	u := fmt.Sprintf("https://tk.enncy.cn/query?title=%s&token=%s&type=%s",
		url.QueryEscape(t), url.QueryEscape(b.token), bankTypes[qtype])
	client := &http.Client{Timeout: 20 * time.Second}
	req, err := http.NewRequest("GET", u, nil)
	if err != nil { return "" }
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
	resp, err := client.Do(req)
	if err != nil { return "" }
	defer resp.Body.Close()
	buf := make([]byte, 1<<20)
	n, _ := resp.Body.Read(buf)
	o := core.JObj(core.Parse(string(buf[:n])))
	if core.JNum(o, "code", 0) != 1 { return "" }
	d := core.JObj(o["data"])
	ans := core.JStr(d, "answer")
	if ans == "" { ans = core.JStr(d, "ai") }
	return ans
}

var htmlTagRe = regexp.MustCompile(`<[^>]+>`)
var splitRe = regexp.MustCompile(`[#\n\r;；,，、|]+`)
var normRe = regexp.MustCompile(`[\s。.，,；;：:]+`)

func bankNorm(s string) string { return strings.ToLower(normRe.ReplaceAllString(htmlTagRe.ReplaceAllString(s, ""), "")) }

// BankToAnswer 把题库原始答案映射到选项 ID：填空返回原文，其余返回逗号分隔 ID。
func BankToAnswer(raw string, qtype int, optIDs, optTexts []string) string {
	raw = strings.TrimSpace(raw)
	if raw == "" { return "" }
	if qtype == 3 { return strings.TrimSpace(raw) }
	selected := []string{}
	seen := map[string]bool{}
	add := func(v string) { if !seen[v] { seen[v] = true; selected = append(selected, v) } }
	for _, part := range splitRe.Split(raw, -1) {
		p := strings.TrimSpace(part)
		if p == "" { continue }
		matched := false
		for _, id := range optIDs {
			if strings.EqualFold(p, id) { add(id); matched = true; break }
		}
		if matched { continue }
		if len(p) == 1 && p[0] >= 'A' && p[0] <= 'Z' {
			idx := int(p[0] - 'A')
			if idx < len(optIDs) { add(optIDs[idx]); continue }
		}
		np := bankNorm(p)
		for i, t := range optTexts {
			nt := bankNorm(t)
			if nt != "" && (nt == np || strings.Contains(nt, np) || strings.Contains(np, nt)) {
				add(optIDs[i]); break
			}
		}
	}
	sort.Strings(selected)
	return strings.Join(selected, ",")
}
