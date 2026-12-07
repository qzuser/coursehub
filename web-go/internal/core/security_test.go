package core

import (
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

	deadline := time.Now().Add(2 * time.Second)
	for task.status() != "running" && time.Now().Before(deadline) {
		time.Sleep(time.Millisecond)
	}

	if !q.Cancel(task.ID) {
		t.Fatalf("取消应成功，当前状态 %s", task.status())
	}
	task.set("running", 90, "late progress")
	task.set("done", 100, "late done")
	close(release)
	time.Sleep(20 * time.Millisecond)

	task.mu.RLock()
	status := task.Status
	task.mu.RUnlock()
	if status != "cancelled" {
		t.Fatalf("取消后状态应为 cancelled，实际为 %s", status)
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
	for _, s := range []string{"default", "account_1", "中文档案", "a-b.c"} {
		if !ValidSlug(s) {
			t.Errorf("%q 应为合法 slug", s)
		}
	}
	for _, s := range []string{"", ".", "..", "../etc", "a/b", `a\b`, "C:\\windows", "a:b", "a*b", "a?b", "x\x00y"} {
		if ValidSlug(s) {
			t.Errorf("%q 应为非法 slug", s)
		}
	}
}

func TestProfilesRejectsPathTraversal(t *testing.T) {
	p := NewProfiles(t.TempDir())
	if p.Delete("../outside") || p.Delete("..") {
		t.Fatal("路径遍历的删除应被拒绝")
	}
	if err := p.Switch("../outside"); err == nil {
		t.Fatal("路径遍历的切换应被拒绝")
	}
}

func TestProfilesCreateRejectsInvalidNames(t *testing.T) {
	p := NewProfiles(t.TempDir())
	for _, name := range []string{"..", "///", "   ", ".", "../escape"} {
		slug, err := p.Create(name)
		if err == nil || slug != "" {
			t.Errorf("Create(%q) = (%q, %v), want error", name, slug, err)
		}
	}
	slug, err := p.Create("My Account")
	if err != nil || !ValidSlug(slug) {
		t.Fatalf("Create valid name = (%q, %v)", slug, err)
	}
}

// TestTaskSetClampsProgress 回调进度超出 [0,100] 时钳制，负值仍作为“不更新”哨兵。
func TestTaskSetClampsProgress(t *testing.T) {
	task := &Task{ID: "T-test", done: make(chan struct{})}
	task.set("running", 150, "over")
	if got := task.ToMap()["progress"]; got != 100 {
		t.Fatalf("progress over 100 = %v, want 100", got)
	}
	// 负值不改进度（沿用失败哨兵 -1 的既有语义）。
	task.set("failed", -1, "boom")
	if got := task.ToMap()["progress"]; got != 100 {
		t.Fatalf("negative sentinel changed progress = %v, want 100", got)
	}
	task.set("running", -5, "under")
	if got := task.ToMap()["progress"]; got != 100 {
		t.Fatalf("progress under 0 = %v, want unchanged 100", got)
	}
}

func TestTaskPanicDoesNotKillWorker(t *testing.T) {
	q := NewTaskQueue(1)
	panicking := q.Submit("panic", "brush", "default", func(t *Task, cb func(string, float64, string)) error {
		panic("boom")
	})
	done := make(chan struct{})
	q.Submit("after", "brush", "default", func(t *Task, cb func(string, float64, string)) error {
		close(done)
		return nil
	})

	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("panic 后 worker 应继续处理后续任务")
	}
	deadline := time.Now().Add(2 * time.Second)
	for panicking.status() != "failed" && time.Now().Before(deadline) {
		time.Sleep(time.Millisecond)
	}
	if m := panicking.ToMap(); m["status"] != "failed" {
		t.Fatalf("panic 任务状态 = %v, want failed", m["status"])
	}
}

// TestTaskQueueFullMarksRejected 有界队列满时提交的任务应被标记 Rejected 且为 failed 终态。
func TestTaskQueueFullMarksRejected(t *testing.T) {
	// 用 0 并发无法实现（NewTaskQueue 强制 >=1）；改用一个阻塞 worker + 填满缓冲。
	q := NewTaskQueue(1)
	release := make(chan struct{})
	blockFn := func(t *Task, cb func(string, float64, string)) error {
		<-release
		return nil
	}
	noOp := func(t *Task, cb func(string, float64, string)) error { return nil }
	first := q.Submit("block", "brush", "default", blockFn)
	_ = first
	// maxQueuedTasks+1 次提交：缓冲被填满后多出的一个走 default 分支被拒。
	var last *Task
	for i := 0; i < maxQueuedTasks+1; i++ {
		last = q.Submit("queued", "brush", "default", noOp)
	}
	close(release)
	if last == nil || !last.Rejected() {
		t.Fatalf("queue-full task should be rejected: %#v", last)
	}
	if m := last.ToMap(); m["status"] != "failed" {
		t.Fatalf("rejected task status = %v, want failed", m["status"])
	}
}
