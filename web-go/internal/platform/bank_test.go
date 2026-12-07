package platform

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"coursehub/internal/core"
)

func TestBankCacheHitAndConcurrentReads(t *testing.T) {
	stateDir := t.TempDir()
	key := "1|测试题目"
	cacheFile := filepath.Join(stateDir, "question-bank.json")
	if err := os.WriteFile(cacheFile, []byte(core.Dump(core.M(key, "答案A"))), 0644); err != nil {
		t.Fatal(err)
	}

	// 首次读取会加载缓存；命中时不发网络请求
	if got := bankQuery("测试题目", 1, "", stateDir); got != "答案A" {
		t.Fatalf("缓存命中应返回 答案A，实际 %q", got)
	}

	var wg sync.WaitGroup
	for i := 0; i < 32; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if got := bankQuery("测试题目", 1, "", stateDir); got != "答案A" {
				t.Errorf("并发缓存命中应返回 答案A，实际 %q", got)
			}
		}()
	}
	wg.Wait()
}

func TestBankCacheStateDirIsolation(t *testing.T) {
	dirA, dirB := t.TempDir(), t.TempDir()
	key := "2|隔离题目"
	if err := os.WriteFile(filepath.Join(dirA, "question-bank.json"), []byte(core.Dump(core.M(key, "A的答案"))), 0644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dirB, "question-bank.json"), []byte(core.Dump(core.M(key, "B的答案"))), 0644); err != nil {
		t.Fatal(err)
	}

	// 不同档案目录必须读到各自的缓存（进程级缓存按 stateDir 分组）
	if got := bankQuery("隔离题目", 2, "", dirA); got != "A的答案" {
		t.Fatalf("档案 A 应读到 A的答案，实际 %q", got)
	}
	if got := bankQuery("隔离题目", 2, "", dirB); got != "B的答案" {
		t.Fatalf("档案 B 应读到 B的答案，实际 %q", got)
	}
}

func TestBankStoreIsSingleton(t *testing.T) {
	dir := t.TempDir()
	key := "3|单例题目"
	if err := os.WriteFile(filepath.Join(dir, "question-bank.json"), []byte(core.Dump(core.M(key, "单例答案"))), 0644); err != nil {
		t.Fatal(err)
	}
	bankStore.Lock()
	before := len(bankStore.banks)
	bankStore.Unlock()

	for i := 0; i < 10; i++ {
		got := bankQuery("单例题目", 3, "", dir)
		if got != "单例答案" {
			t.Fatalf("第 %d 次查询应为 单例答案，实际 %q", i+1, got)
		}
	}

	bankStore.Lock()
	after := len(bankStore.banks)
	bankStore.Unlock()
	if after != before+1 {
		t.Fatal(fmt.Sprintf("缓存实例数应只增加 1，实际 %d -> %d", before, after))
	}
}

func TestBankEmptyAnswerIsNotPersisted(t *testing.T) {
	// 隔离共享缓存，避免其他测试留下的数据干扰。
	t.Setenv("CH_SHARED_CACHE", t.TempDir())
	stateDir := t.TempDir()
	title := fmt.Sprintf("瞬时失败题目%d", time.Now().UnixNano())
	key := "1|" + title
	cacheFile := filepath.Join(stateDir, "question-bank.json")

	old := bankQueryFunc
	defer func() { bankQueryFunc = old }()
	calls := 0
	bankQueryFunc = func(title string, qtype int, token string) string {
		calls++
		if calls == 1 {
			return "" // 第一次瞬时失败
		}
		return "恢复后的答案"
	}

	if got := bankQuery(title, 1, "", stateDir); got != "" {
		t.Fatalf("first query = %q, want empty", got)
	}
	if raw, err := os.ReadFile(cacheFile); err == nil && strings.Contains(string(raw), key) {
		t.Fatalf("empty answer should not be persisted: %s", raw)
	}
	if got := bankQuery(title, 1, "", stateDir); got != "恢复后的答案" {
		t.Fatalf("second query = %q, want recovered answer", got)
	}
	if calls != 2 {
		t.Fatalf("query calls = %d, want 2", calls)
	}
}

func TestBankSingleflightConcurrentIdenticalQueries(t *testing.T) {
	// 隔离共享缓存；使用唯一标题，避免命中进程内已有缓存。
	t.Setenv("CH_SHARED_CACHE", t.TempDir())
	stateDir := t.TempDir()
	title := fmt.Sprintf("并发题目%d", time.Now().UnixNano())
	old := bankQueryFunc
	defer func() { bankQueryFunc = old }()
	calls := 0
	entered := make(chan struct{})
	release := make(chan struct{})
	bankQueryFunc = func(title string, qtype int, token string) string {
		calls++
		close(entered)
		<-release
		return "共用答案"
	}

	const n = 8
	results := make([]string, n)
	var wg sync.WaitGroup
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			results[i] = bankQuery(title, 1, "", stateDir)
		}(i)
	}
	<-entered
	time.Sleep(20 * time.Millisecond)
	close(release)
	wg.Wait()

	if calls != 1 {
		t.Fatalf("network calls = %d, want 1 (singleflight)", calls)
	}
	for i, got := range results {
		if got != "共用答案" {
			t.Errorf("result[%d] = %q", i, got)
		}
	}
}

func TestJqEscapesJSONStringContent(t *testing.T) {
	in := `a"b\c` + "\n\t\x01"
	got := jq(in)
	var out interface{}
	if err := json.Unmarshal([]byte(`"`+got+`"`), &out); err != nil {
		t.Fatalf("jq output is not valid JSON string: %q err=%v", got, err)
	}
	if out != in {
		t.Fatalf("roundtrip = %q, want %q", out, in)
	}
	// 普通取值原样输出
	if jq("abc123") != "abc123" {
		t.Fatalf("well-formed value changed: %q", jq("abc123"))
	}
}
