package platform

import (
	"fmt"
	"io"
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

// bankStore 进程级题库缓存：按 stateDir 分组，避免每次查询全量读写文件。
var bankStore = struct {
	sync.Mutex
	banks map[string]*questionBank
}{banks: map[string]*questionBank{}}

// bankQueryFunc 可被测试替换，避免真实网络请求。
var bankQueryFunc = queryBankAPI

// bankQuery 是题库查询的可指定缓存目录版本（供 DoHomework 用档案 state 目录）。
func bankQuery(title string, qtype int, token, stateDir string) string {
	if strings.TrimSpace(title) == "" {
		return ""
	}
	key := fmt.Sprintf("%d|%s", qtype, title)

	bankStore.Lock()
	bank := bankStore.banks[stateDir]
	if bank == nil {
		bank = &questionBank{stateDir: stateDir, cache: map[string]string{}, inflight: map[string]*bankCall{}}
		bank.load()
		bankStore.banks[stateDir] = bank
	}
	if v, ok := bank.cache[key]; ok {
		bankStore.Unlock()
		return v
	}
	// 同一个 key 的并发查询共用第一次结果；其他 key 不受阻塞。
	if call := bank.inflight[key]; call != nil {
		bankStore.Unlock()
		<-call.done
		call.mu.RLock()
		defer call.mu.RUnlock()
		return call.answer
	}
	call := &bankCall{done: make(chan struct{})}
	bank.inflight[key] = call
	bankStore.Unlock()

	// 网络查询放在锁外，避免阻塞其他档案/题目的缓存命中。
	ans := bankQueryFunc(title, qtype, token)
	call.mu.Lock()
	call.answer = ans
	call.mu.Unlock()

	bankStore.Lock()
	// 只有查到答案才缓存并持久化；空结果（网络失败/接口异常）不落盘，
	// 避免一次抖动让题目永久失去答案。
	if ans != "" {
		bank.cache[key] = ans
		delete(bank.inflight, key)
		// 写盘用快照，避免持全局锁做 IO，也避免与其他查询的写竞争。
		snapshot := make(map[string]string, len(bank.cache))
		for k, v := range bank.cache {
			snapshot[k] = v
		}
		bankStore.Unlock()
		writeBankCache(bank, snapshot)
	} else {
		// 失败也结束 in-flight，放行等待者重试；短暂保留失败标记避免同刻风暴。
		delete(bank.inflight, key)
		bankStore.Unlock()
	}
	close(call.done)
	return ans
}

type bankCall struct {
	mu     sync.RWMutex
	done   chan struct{}
	answer string
}

type questionBank struct {
	cache    map[string]string
	stateDir string
	inflight map[string]*bankCall
}

var bankTypes = map[int]string{1: "single", 2: "multiple", 3: "completion", 14: "judgement"}

func (b *questionBank) paths() []string {
	paths := []string{}
	if b.stateDir != "" {
		paths = append(paths, filepath.Join(b.stateDir, "question-bank.json"))
	}
	// 共享缓存：环境变量 CH_SHARED_CACHE > 当前目录
	shared := "shared/question-bank.json"
	if env := os.Getenv("CH_SHARED_CACHE"); env != "" {
		shared = filepath.Join(env, "question-bank.json")
	}
	paths = append(paths, shared)
	return paths
}

func (b *questionBank) load() {
	b.cache = map[string]string{}
	for _, path := range b.paths() {
		raw, err := os.ReadFile(path)
		if err != nil {
			continue
		}
		for k, v := range core.JObj(core.Parse(string(raw))) {
			if _, ok := b.cache[k]; !ok {
				b.cache[k] = fmt.Sprint(v)
			}
		}
	}
}

// bankWriteMu 串行化缓存文件的落盘，避免不同 key 的并发写互相覆盖。
var bankWriteMu sync.Mutex

func writeBankCache(b *questionBank, cache map[string]string) {
	body := core.Dump(cache)
	bankWriteMu.Lock()
	defer bankWriteMu.Unlock()
	for _, path := range b.paths() {
		_ = os.MkdirAll(filepath.Dir(path), 0755)
		_ = os.WriteFile(path, []byte(body), 0644)
	}
}

func queryBankAPI(title string, qtype int, token string) string {
	t := title
	if len(t) > 400 {
		t = t[:400]
	}
	u := fmt.Sprintf("https://tk.enncy.cn/query?title=%s&token=%s&type=%s",
		url.QueryEscape(t), url.QueryEscape(token), bankTypes[qtype])
	client := &http.Client{Timeout: 20 * time.Second}
	req, err := http.NewRequest("GET", u, nil)
	if err != nil {
		return ""
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
	resp, err := client.Do(req)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	o := core.JObj(core.Parse(string(raw)))
	if core.JNum(o, "code", 0) != 1 {
		return ""
	}
	d := core.JObj(o["data"])
	ans := core.JStr(d, "answer")
	if ans == "" {
		ans = core.JStr(d, "ai")
	}
	return ans
}

var htmlTagRe = regexp.MustCompile(`<[^>]+>`)
var splitRe = regexp.MustCompile(`[#\n\r;；,，、|]+`)
var normRe = regexp.MustCompile(`[\s。.，,；;：:]+`)

func bankNorm(s string) string {
	return strings.ToLower(normRe.ReplaceAllString(htmlTagRe.ReplaceAllString(s, ""), ""))
}

// BankToAnswer 把题库原始答案映射到选项 ID：填空返回原文，其余返回逗号分隔 ID。
func BankToAnswer(raw string, qtype int, optIDs, optTexts []string) string {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return ""
	}
	if qtype == 3 {
		return strings.TrimSpace(raw)
	}
	selected := []string{}
	seen := map[string]bool{}
	add := func(v string) {
		if !seen[v] {
			seen[v] = true
			selected = append(selected, v)
		}
	}
	for _, part := range splitRe.Split(raw, -1) {
		p := strings.TrimSpace(part)
		if p == "" {
			continue
		}
		matched := false
		for _, id := range optIDs {
			if strings.EqualFold(p, id) {
				add(id)
				matched = true
				break
			}
		}
		if matched {
			continue
		}
		if len(p) == 1 && p[0] >= 'A' && p[0] <= 'Z' {
			idx := int(p[0] - 'A')
			if idx < len(optIDs) {
				add(optIDs[idx])
				continue
			}
		}
		np := bankNorm(p)
		for i, t := range optTexts {
			nt := bankNorm(t)
			if nt != "" && (nt == np || strings.Contains(nt, np) || strings.Contains(np, nt)) {
				add(optIDs[i])
				break
			}
		}
	}
	sort.Strings(selected)
	return strings.Join(selected, ",")
}
