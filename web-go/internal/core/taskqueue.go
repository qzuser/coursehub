package core

import (
	"fmt"
	"sync"
	"sync/atomic"
	"time"
)

// 任务队列容量上限：只保留最近 N 个终态任务，运行/排队中的任务始终保留。
const (
	maxStoredTasks = 500
	maxQueuedTasks = 1024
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
	mu       sync.RWMutex
	done     chan struct{}
	doneOnce sync.Once
	fn       TaskFunc
	q        *TaskQueue
	// rejected 标记提交瞬间因有界队列已满而被直接拒绝（区别于任务体执行失败）。
	rejected bool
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
	if t.Status == "cancelled" {
		return
	}
	t.Status = status
	if progress >= 0 {
		// 回调进度钳制到 [0,100]；负值（如 -1）沿用为“不更新进度”的哨兵。
		if progress > 100 {
			progress = 100
		}
		t.Progress = progress
	}
	if msg != "" {
		t.Message = msg
	}
}

// Rejected 报告任务是否在提交瞬间因有界队列已满被拒绝。
func (t *Task) Rejected() bool {
	t.mu.RLock()
	defer t.mu.RUnlock()
	return t.rejected
}

// Done 返回取消通知：仅在任务被取消时关闭，供耗时任务在阶段之间检查；
// 正常完成/失败不会关闭该通道，判断取消请用 Cancelled()。
func (t *Task) Done() <-chan struct{} { return t.done }

// Cancelled 判断任务是否已收到取消信号。
func (t *Task) Cancelled() bool {
	select {
	case <-t.done:
		return true
	default:
		return false
	}
}

// cancel 原子地取消一个尚未结束的任务。
func (t *Task) cancel() bool {
	t.mu.Lock()
	if t.Status != "queued" && t.Status != "running" {
		t.mu.Unlock()
		return false
	}
	t.Status = "cancelled"
	t.Message = "已取消"
	t.mu.Unlock()
	t.doneOnce.Do(func() { close(t.done) })
	if t.q != nil {
		t.q.trackTerminal(t.ID)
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

	termMu  sync.Mutex
	termIDs []string
	termSet map[string]bool
}

func NewTaskQueue(n int) *TaskQueue {
	if n < 1 {
		n = 1
	}
	q := &TaskQueue{concurrency: n, jobs: make(chan *Task, maxQueuedTasks), termSet: map[string]bool{}}
	for i := 0; i < n; i++ {
		go q.worker()
	}
	return q
}

// trackTerminal 记录终态任务并淘汰最旧的终态条目，防止任务对象无限驻留。
func (q *TaskQueue) trackTerminal(id string) {
	q.termMu.Lock()
	defer q.termMu.Unlock()
	if q.termSet[id] {
		return
	}
	q.termSet[id] = true
	q.termIDs = append(q.termIDs, id)
	for len(q.termIDs) > maxStoredTasks {
		old := q.termIDs[0]
		q.termIDs = q.termIDs[1:]
		delete(q.termSet, old)
		q.tasks.Delete(old)
	}
}

type TaskFunc func(t *Task, cb func(name string, pct float64, detail string)) error

func (q *TaskQueue) worker() {
	for t := range q.jobs {
		q.runTask(t)
	}
}

// runTask 执行单个任务；任务体 panic 时只让该任务失败，避免 worker 退出导致队列停摆。
func (q *TaskQueue) runTask(t *Task) {
	defer func() {
		if rec := recover(); rec != nil {
			if t.Cancelled() || t.status() == "cancelled" {
				return
			}
			t.set("failed", -1, fmt.Sprintf("任务执行异常: %v", rec))
			q.trackTerminal(t.ID)
		}
	}()
	// 排队期间被取消则不再执行任务体。
	if t.Cancelled() {
		return
	}
	t.set("running", 0, "")
	if t.Cancelled() {
		return
	}
	cb := func(n string, pct float64, d string) { t.set("running", int(pct), n+" "+d) }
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
	q.trackTerminal(t.ID)
}

func (q *TaskQueue) Submit(name, action, account string, fn TaskFunc) *Task {
	id := fmt.Sprintf("T%d-%d", time.Now().UnixMilli(), q.seq.Add(1))
	t := &Task{ID: id, Name: name, Account: account, Action: action, Status: "queued",
		Created: time.Now().UnixMilli(), done: make(chan struct{}), fn: fn, q: q}
	q.tasks.Store(id, t)
	select {
	case q.jobs <- t:
	default:
		// 队列已满：直接以失败终态返回，避免无界排队与 goroutine 堆积。
		t.rejected = true
		t.set("failed", -1, "任务队列已满")
		q.trackTerminal(id)
	}
	return t
}

func (q *TaskQueue) Get(id string) map[string]interface{} {
	if v, ok := q.tasks.Load(id); ok {
		return v.(*Task).ToMap()
	}
	return nil
}

func (q *TaskQueue) List(status string) []map[string]interface{} {
	out := []map[string]interface{}{}
	q.tasks.Range(func(_, v interface{}) bool {
		m := v.(*Task).ToMap()
		if status == "" || m["status"] == status {
			out = append(out, m)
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
	q.tasks.Range(func(_, v interface{}) bool {
		m := v.(*Task).ToMap()
		c[fmt.Sprint(m["status"])]++
		c["total"]++
		return true
	})
	return map[string]interface{}{"running": c["running"], "done": c["done"], "failed": c["failed"],
		"queued": c["queued"], "cancelled": c["cancelled"], "total": c["total"]}
}

func (q *TaskQueue) Concurrency() int { return q.concurrency }
