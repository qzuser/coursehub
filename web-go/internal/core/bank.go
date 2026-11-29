package core

import (
    "io"
    "net/http"
    "net/url"
    "os"
    "path/filepath"
    "sync"
    "time"
)

// Bank 题库查询（enncy）+ 本地缓存（查过不重复扣额度）。
type Bank struct {
    token string
    cacheFile string
    cache map[string]string
    mu sync.RWMutex
    client *http.Client
}

func NewBank(token, cacheFile string) *Bank {
    b := &Bank{token: token, cacheFile: cacheFile, cache: map[string]string{},
        client: &http.Client{Timeout: 20*time.Second}}
    b.load()
    return b
}

func (b *Bank) load() {
    f, err := os.Open(b.cacheFile); if err != nil { return }
    defer f.Close()
    data, _ := io.ReadAll(f)
    for k, v := range JObj(Parse(string(data))) { b.cache[k] = str(v) }
}

func (b *Bank) save() {
    os.MkdirAll(filepath.Dir(b.cacheFile), 0755)
    b.mu.RLock(); data := Dump(b.cache); b.mu.RUnlock()
    os.WriteFile(b.cacheFile, []byte(data), 0644)
}

// Query 查题库，返回原始答案；无答案空串。命中缓存不发请求。
func (b *Bank) Query(title string, qtype int) string {
    if title == "" { return "" }
    key := itoa(int64(qtype)) + "|" + title
    b.mu.RLock(); v, hit := b.cache[key]; b.mu.RUnlock()
    if hit { return v }

    ans := ""
    typeStr := map[int]string{1:"single",2:"multiple",3:"completion",14:"judgement"}[qtype]
    if typeStr == "" { typeStr = "unknown" }
    if len(title) > 400 { title = title[:400] }
    u := "https://tk.enncy.cn/query?title=" + url.QueryEscape(title) +
        "&token=" + url.QueryEscape(b.token) + "&type=" + typeStr
    if resp, err := b.client.Get(u); err == nil {
        defer resp.Body.Close()
        body, _ := io.ReadAll(resp.Body)
        o := JObj(Parse(string(body)))
        if JNum(o, "code", 0) == 1 {
            d := JObj(o["data"])
            ans = JStr(d, "answer")
            if ans == "" { ans = JStr(d, "ai") }
        }
    }
    b.mu.Lock(); b.cache[key] = ans; b.mu.Unlock()
    b.save()
    return ans
}
