package core

import (
	"fmt"
	"sync"
	"sync/atomic"
	"time"
)

// Task 异步任务。
type Task struct {
	ID       string
	Name     string
	Account  string
	Action   string
	Status   string // queued/running/done/failed/cancelled
	Progress int
	Message  string
	Created  int64
	done     chan struct{} // Cancel 关闭；任务函数据此尽快退出
	fn       TaskFunc
	q        *TaskQueue // 所属队列，供取消时登记回收
	mu       sync.RWMutex
}

func (t *Task) ToMap() map[string]interface{} {
	t.mu.RLock()
	defer t.mu.RUnlock()
	return M("id", t.ID, "name", t.Name, "account", t.Account, "type", t.Action,
		"status", t.Status, "progress", t.Progress, "message", t.Message, "created", t.Created)
}

func (t *Task) set(status string, progress int, msg string) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if isTerminal(t.Status) {
		return
	}
	t.Status = status
	if progress >= 0 {
		// 回调进度钳制到 [0,100]；负值沿用为“不更新进度”的哨兵。
		if progress > 100 {
			progress = 100
		}
		t.Progress = progress
	}
	if msg != "" {
		t.Message = msg
	}
}

func isTerminal(status string) bool {
	switch status {
	case "done", "failed", "cancelled":
		return true
	}
	return false
}

// Cancelled 供任务函数查询：Cancel 后返回 true，应尽快停止。
func (t *Task) Cancelled() bool {
	select {
	case <-t.done:
		return true
	default:
		return false
	}
}

func (t *Task) cancel() bool {
	t.mu.Lock()
	if t.Status != "queued" && t.Status != "running" {
		t.mu.Unlock()
		return false
	}
	t.Status = "cancelled"
	t.Message = "已取消"
	t.mu.Unlock()
	close(t.done)
	// 取消即终态：登记回收，避免排队/执行中被取消的任务永久驻留。
	if t.q != nil {
		t.q.evict(t.ID)
	}
	return true
}

// status 带锁读取当前状态。
func (t *Task) status() string {
	t.mu.RLock()
	defer t.mu.RUnlock()
	return t.Status
}

// TaskQueue 固定并发任务队列：固定数量 worker + 有界排队，避免每个提交都阻塞一个 goroutine。
type TaskQueue struct {
	concurrency int
	tasks       sync.Map
	seq         atomic.Int64
	jobs        chan *Task

	terminal    []string // 已结束任务的 id，FIFO 淘汰（上限 500）
	terminalSet map[string]bool
	terminalMu  sync.Mutex
}

const (
	maxTerminalTasks = 500
	maxQueuedTasks   = 1024
)

func NewTaskQueue(n int) *TaskQueue {
	if n < 1 {
		n = 1
	}
	q := &TaskQueue{concurrency: n, jobs: make(chan *Task, maxQueuedTasks), terminalSet: map[string]bool{}}
	for i := 0; i < n; i++ {
		go q.worker()
	}
	return q
}

type TaskFunc func(t *Task, cb func(name string, pct float64, detail string)) error

func (q *TaskQueue) worker() {
	for t := range q.jobs {
		// 每个出队任务无论取消、异常、完成都必须登记回收；evict 幂等。
		func() {
			defer q.evict(t.ID)
			// 排队期间被取消则不再执行任务体。
			if t.Cancelled() {
				return
			}
			t.set("running", 0, "")
			if t.Cancelled() {
				return
			}
			cb := func(n string, pct float64, d string) { t.set("running", int(pct), n+" "+d) }
			func() {
				defer func() { _ = recover() }() // 任务体的异常不应带崩整个进程
				err := t.fn(t, cb)
				// 取消信号可能在任务体执行期间到达：终态不得覆盖 cancelled。
				if t.Cancelled() || t.status() == "cancelled" {
					return
				}
				if err != nil {
					t.set("failed", -1, err.Error())
				} else {
					t.set("done", 100, "")
				}
			}()
		}()
	}
}

func (q *TaskQueue) Submit(name, action, account string, fn TaskFunc) *Task {
	id := fmt.Sprintf("T%d-%d", time.Now().UnixMilli(), q.seq.Add(1))
	t := &Task{ID: id, Name: name, Account: account, Action: action, Status: "queued", Created: time.Now().UnixMilli(), done: make(chan struct{}), fn: fn, q: q}
	q.tasks.Store(id, t)
	select {
	case q.jobs <- t:
	default:
		// 队列已满：直接以失败终态返回，避免无界排队与 goroutine 堆积。
		t.set("failed", -1, "任务队列已满")
		q.evict(id)
	}
	return t
}

// evict 把已结束任务登记入 FIFO 列表，超过上限时删除最旧的。
func (q *TaskQueue) evict(id string) {
	q.terminalMu.Lock()
	defer q.terminalMu.Unlock()
	if q.terminalSet[id] {
		return
	}
	q.terminalSet[id] = true
	q.terminal = append(q.terminal, id)
	if len(q.terminal) > maxTerminalTasks {
		old := q.terminal[0]
		q.terminal = q.terminal[1:]
		delete(q.terminalSet, old)
		q.tasks.Delete(old)
	}
}

func (q *TaskQueue) Get(id string) map[string]interface{} {
	if v, ok := q.tasks.Load(id); ok {
		return v.(*Task).ToMap()
	}
	return nil
}

func (q *TaskQueue) List(status string) []map[string]interface{} {
	out := []map[string]interface{}{}
	q.tasks.Range(func(k, v interface{}) bool {
		t := v.(*Task)
		if status == "" || t.status() == status {
			out = append(out, t.ToMap())
		}
		return true
	})
	return out
}

func (q *TaskQueue) Cancel(id string) bool {
	if v, ok := q.tasks.Load(id); ok {
		return v.(*Task).cancel()
	}
	return false
}

func (q *TaskQueue) Stats() map[string]interface{} {
	c := map[string]int{"running": 0, "done": 0, "failed": 0, "queued": 0, "cancelled": 0, "total": 0}
	q.tasks.Range(func(k, v interface{}) bool {
		c[v.(*Task).status()]++
		c["total"]++
		return true
	})
	return map[string]interface{}{"running": c["running"], "done": c["done"], "failed": c["failed"],
		"queued": c["queued"], "cancelled": c["cancelled"], "total": c["total"]}
}

func (q *TaskQueue) Concurrency() int { return q.concurrency }
