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
    Status   string  // queued/running/done/failed/cancelled
    Progress int
    Message  string
    Created  int64
    mu       sync.RWMutex
}

func (t *Task) ToMap() map[string]interface{} {
    t.mu.RLock(); defer t.mu.RUnlock()
    return M("id", t.ID, "name", t.Name, "account", t.Account, "type", t.Action,
        "status", t.Status, "progress", t.Progress, "message", t.Message, "created", t.Created)
}

func (t *Task) set(status string, progress int, msg string) {
    t.mu.Lock(); defer t.mu.Unlock()
    t.Status = status
    if progress >= 0 { t.Progress = progress }
    if msg != "" { t.Message = msg }
}

// TaskQueue 固定并发任务队列。
type TaskQueue struct {
    concurrency int
    sem         chan struct{}
    tasks       sync.Map
    seq         atomic.Int64
}

func NewTaskQueue(n int) *TaskQueue {
    return &TaskQueue{concurrency: n, sem: make(chan struct{}, n)}
}

type TaskFunc func(t *Task, cb func(name string, pct float64, detail string)) error

func (q *TaskQueue) Submit(name, action, account string, fn TaskFunc) *Task {
    id := fmt.Sprintf("T%d-%d", time.Now().UnixMilli(), q.seq.Add(1))
    t := &Task{ID: id, Name: name, Account: account, Action: action, Status: "queued", Created: time.Now().UnixMilli()}
    q.tasks.Store(id, t)
    go func() {
        q.sem <- struct{}{}
        defer func() { <-q.sem }()
        t.set("running", 0, "")
        cb := func(n string, pct float64, d string) { t.set("running", int(pct), n+" "+d) }
        err := fn(t, cb)
        if err != nil { t.set("failed", -1, err.Error()) } else { t.set("done", 100, "") }
    }()
    return t
}

func (q *TaskQueue) Get(id string) map[string]interface{} {
    if v, ok := q.tasks.Load(id); ok { return v.(*Task).ToMap() }
    return nil
}

func (q *TaskQueue) List(status string) []map[string]interface{} {
    out := []map[string]interface{}{}
    q.tasks.Range(func(k, v interface{}) bool {
        t := v.(*Task)
        if status == "" || t.Status == status { out = append(out, t.ToMap()) }
        return true
    })
    return out
}

func (q *TaskQueue) Cancel(id string) bool {
    if v, ok := q.tasks.Load(id); ok {
        t := v.(*Task)
        if t.Status == "queued" || t.Status == "running" { t.set("cancelled", -1, "已取消"); return true }
    }
    return false
}

func (q *TaskQueue) Stats() map[string]interface{} {
    c := map[string]int{"running":0,"done":0,"failed":0,"queued":0,"cancelled":0,"total":0}
    q.tasks.Range(func(k, v interface{}) bool {
        c[v.(*Task).Status]++; c["total"]++; return true
    })
    return map[string]interface{}{"running":c["running"],"done":c["done"],"failed":c["failed"],
        "queued":c["queued"],"cancelled":c["cancelled"],"total":c["total"]}
}

func (q *TaskQueue) Concurrency() int { return q.concurrency }
