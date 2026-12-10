package core

import (
	"fmt"
	"sync"
	"testing"
	"time"
)

func TestTaskCancelSurvivesProgressUpdates(t *testing.T) {
	q := NewTaskQueue(1)
	release := make(chan struct{})
	task := q.Submit("test", "brush", "default", func(t *Task, cb func(string, float64, string)) error {
		<-release
		return nil
	})

	// 等待任务进入 running 状态
	deadline := time.Now().Add(2 * time.Second)
	for task.status() != "running" && time.Now().Before(deadline) {
		time.Sleep(time.Millisecond)
	}

	if !q.Cancel(task.ID) {
		t.Fatalf("取消应成功，当前状态 %s", task.status())
	}

	// 模拟任务执行中的迟到的进度/完成回调
	task.set("running", 90, "late progress")
	task.set("done", 100, "late done")
	close(release)

	// 等待 goroutine 结束后的终态写入
	time.Sleep(20 * time.Millisecond)
	task.mu.RLock()
	status := task.Status
	task.mu.RUnlock()

	if status != "cancelled" {
		t.Fatalf("取消后状态应为 cancelled，实际为 %s", status)
	}
}

func TestTaskFailureKeepsProgress(t *testing.T) {
	q := NewTaskQueue(1)
	task := q.Submit("test", "brush", "default", func(t *Task, cb func(string, float64, string)) error {
		cb("progress", 42, "半程失败")
		return fmt.Errorf("失败原因")
	})
	deadline := time.Now().Add(2 * time.Second)
	for !isTerminal(task.status()) && time.Now().Before(deadline) {
		time.Sleep(time.Millisecond)
	}
	m := task.ToMap()
	if m["status"] != "failed" {
		t.Fatalf("状态应为 failed，实际 %v", m["status"])
	}
	if m["progress"] != 42 {
		t.Fatalf("失败后进度应为最后一次非负值 42，实际 %v", m["progress"])
	}
	if m["message"] != "失败原因" {
		t.Fatalf("失败信息应写入 message，实际 %v", m["message"])
	}
}

func TestTaskCancelledChannel(t *testing.T) {
	q := NewTaskQueue(1)
	release := make(chan struct{})
	task := q.Submit("test", "brush", "default", func(cur *Task, cb func(string, float64, string)) error {
		<-release
		if !cur.Cancelled() {
			t.Error("Cancel 后任务函数应能观察到取消")
		}
		return nil
	})
	deadline := time.Now().Add(2 * time.Second)
	for task.status() != "running" && time.Now().Before(deadline) {
		time.Sleep(time.Millisecond)
	}
	if !q.Cancel(task.ID) {
		t.Fatal("取消应成功")
	}
	close(release)
	time.Sleep(20 * time.Millisecond)
	if status := task.status(); status != "cancelled" {
		t.Fatalf("取消后终态应为 cancelled，实际 %s", status)
	}
}

func TestTaskQueueListAndStatsConcurrent(t *testing.T) {
	q := NewTaskQueue(2)
	for i := 0; i < 20; i++ {
		q.Submit("t", "brush", "default", func(t *Task, cb func(string, float64, string)) error {
			for j := 0; j < 100; j++ {
				cb("progress", float64(j), "detail")
			}
			return nil
		})
	}

	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 50; j++ {
				_ = q.List("")
				_ = q.Stats()
			}
		}()
	}
	wg.Wait()
}

func TestValidSlug(t *testing.T) {
	valid := []string{"default", "account_1", "中文档案", "a-b.c"}
	for _, s := range valid {
		if !ValidSlug(s) {
			t.Errorf("%q 应为合法 slug", s)
		}
	}

	invalid := []string{"", ".", "..", "../etc", "a/b", `a\b`, "C:\\windows", "a:b", "a*b", "a?b", "x\x00y"}
	for _, s := range invalid {
		if ValidSlug(s) {
			t.Errorf("%q 应为非法 slug", s)
		}
	}
}

func TestProfilesDeleteRejectsTraversal(t *testing.T) {
	root := t.TempDir()
	p := NewProfiles(root)
	if p.Delete("../outside") {
		t.Fatal("路径遍历的删除应被拒绝")
	}
	if p.Delete("..") {
		t.Fatal("删除 .. 应被拒绝")
	}
	if err := p.Switch("../outside"); err == nil {
		t.Fatal("路径遍历的切换应被拒绝")
	}
}

// TestTaskSetClampsProgress 回调进度超出 [0,100] 时钳制；负值仍作为“不更新”哨兵。
func TestTaskSetClampsProgress(t *testing.T) {
	task := &Task{ID: "T-test", done: make(chan struct{})}
	task.set("running", 150, "over")
	if got := task.ToMap()["progress"]; got != 100 {
		t.Fatalf("progress over 100 = %v, want 100", got)
	}
	task.set("failed", -1, "boom")
	if got := task.ToMap()["progress"]; got != 100 {
		t.Fatalf("negative sentinel changed progress = %v, want 100", got)
	}
	task.set("running", -5, "under")
	if got := task.ToMap()["progress"]; got != 100 {
		t.Fatalf("progress under 0 = %v, want unchanged 100", got)
	}
}

// TestEvictOnAllTerminalAndAbandonedPaths 所有终态/放弃路径都应登记回收（且只登记一次）。
func TestEvictOnAllTerminalAndAbandonedPaths(t *testing.T) {
	registered := func(q *TaskQueue, id string) bool {
		q.terminalMu.Lock()
		defer q.terminalMu.Unlock()
		return q.terminalSet[id]
	}

	// 1) 排队中取消：worker 未执行即被丢弃。
	{
		q := NewTaskQueue(1)
		release := make(chan struct{})
		q.Submit("block", "brush", "default", func(t *Task, cb func(string, float64, string)) error {
			<-release
			return nil
		})
		victim := q.Submit("queued-cancel", "brush", "default", func(t *Task, cb func(string, float64, string)) error { return nil })
		if !q.Cancel(victim.ID) {
			t.Fatal("queued cancel should succeed")
		}
		if !registered(q, victim.ID) {
			t.Fatal("queued-cancelled task was not evicted")
		}
		close(release)
	}

	// 2) 执行中取消。
	{
		q := NewTaskQueue(1)
		release := make(chan struct{})
		task := q.Submit("running-cancel", "brush", "default", func(t *Task, cb func(string, float64, string)) error {
			<-release
			return nil
		})
		deadline := time.Now().Add(2 * time.Second)
		for task.status() != "running" && time.Now().Before(deadline) {
			time.Sleep(time.Millisecond)
		}
		if !q.Cancel(task.ID) {
			t.Fatal("running cancel should succeed")
		}
		if !registered(q, task.ID) {
			t.Fatal("running-cancelled task was not evicted")
		}
		close(release)
	}

	// 3) panic 路径：任务体 panic 被 recover 后仍应回收。
	{
		q := NewTaskQueue(1)
		task := q.Submit("panic", "brush", "default", func(t *Task, cb func(string, float64, string)) error {
			panic("boom")
		})
		deadline := time.Now().Add(2 * time.Second)
		for !registered(q, task.ID) && time.Now().Before(deadline) {
			time.Sleep(time.Millisecond)
		}
		if !registered(q, task.ID) {
			t.Fatal("panicked task was not evicted")
		}
	}

	// 4) 正常完成。
	{
		q := NewTaskQueue(1)
		task := q.Submit("done", "brush", "default", func(t *Task, cb func(string, float64, string)) error { return nil })
		deadline := time.Now().Add(2 * time.Second)
		for !registered(q, task.ID) && time.Now().Before(deadline) {
			time.Sleep(time.Millisecond)
		}
		if !registered(q, task.ID) {
			t.Fatal("done task was not evicted")
		}
	}

	// 5) 失败。
	{
		q := NewTaskQueue(1)
		task := q.Submit("failed", "brush", "default", func(t *Task, cb func(string, float64, string)) error {
			return fmt.Errorf("boom")
		})
		deadline := time.Now().Add(2 * time.Second)
		for !registered(q, task.ID) && time.Now().Before(deadline) {
			time.Sleep(time.Millisecond)
		}
		if !registered(q, task.ID) {
			t.Fatal("failed task was not evicted")
		}
	}
}

// TestEvictIdempotent 同一 id 重复 evict 不应重复登记。
func TestEvictIdempotent(t *testing.T) {
	q := NewTaskQueue(1)
	q.evict("T-unique")
	q.evict("T-unique")
	q.terminalMu.Lock()
	defer q.terminalMu.Unlock()
	if len(q.terminal) != 1 || !q.terminalSet["T-unique"] {
		t.Fatalf("evict should be idempotent, terminal = %v", q.terminal)
	}
}
