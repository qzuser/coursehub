package com.coursehub.web.module;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/** Web 独有：异步任务队列，固定并发度。 */
public final class TaskQueue {
    public static final class Task {
        public final String id, name, account;
        public volatile String status = "queued";   // queued/running/done/failed/cancelled
        public volatile int progress = 0;
        public volatile String message = "";
        public final long created = System.currentTimeMillis();
        // 结构化进度（对齐桌面版 TaskProgress）：任务类型/当前课程/视频与任务进度
        public volatile String kind = "";           // brush / homework
        public volatile String taskName = "";       // 当前课程/作业名
        public volatile String detail = "";         // 当前动作详情
        public volatile int courseIndex = 0, courseTotal = 0, coursePct = 0;
        public volatile int doneCount = 0, totalCount = 0, overallPct = 0;
        public volatile boolean running = false;
        // 当前视频进度（视频级实时）：名称、百分比、已播秒数、总秒数
        public volatile String videoName = "";
        public volatile int videoPct = 0, videoPlayed = 0, videoDuration = 0;
        // 所有并发视频的进度：videoName -> {name,pct,played,duration}，供 UI 同时显示多路
        public final java.util.concurrent.ConcurrentHashMap<String, Map<String, Object>> videos =
                new java.util.concurrent.ConcurrentHashMap<>();
        final java.util.function.Consumer<Task> body;
        final CompletableFuture<Void> future = new CompletableFuture<>();
        Task(String id, String name, String account, java.util.function.Consumer<Task> body) {
            this.id = id; this.name = name; this.account = account; this.body = body;
        }
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id); m.put("name", name); m.put("account", account);
            m.put("status", status); m.put("progress", progress); m.put("message", message);
            m.put("created", created);
            m.put("kind", kind); m.put("taskName", taskName); m.put("detail", detail);
            m.put("courseIndex", courseIndex); m.put("courseTotal", courseTotal);
            m.put("coursePct", coursePct); m.put("doneCount", doneCount);
            m.put("totalCount", totalCount); m.put("overallPct", overallPct);
            m.put("running", running);
            m.put("videoName", videoName); m.put("videoPct", videoPct);
            m.put("videoPlayed", videoPlayed); m.put("videoDuration", videoDuration);
            m.put("videos", new ArrayList<>(videos.values()));
            return m;
        }
    }

    private final ExecutorService pool;
    private final ConcurrentHashMap<String, Task> tasks = new ConcurrentHashMap<>();
    private final AtomicLong seq = new AtomicLong();

    public TaskQueue(int concurrency) { this.pool = Executors.newFixedThreadPool(concurrency); }

    public Task submit(String name, String action, String account, java.util.function.Consumer<Task> body) {
        String id = "T" + System.currentTimeMillis() + "-" + seq.incrementAndGet();
        Task t = new Task(id, name, account, body);
        tasks.put(id, t);
        pool.submit(() -> {
            synchronized (t) {
                if (!t.status.equals("cancelled")) { t.status = "running"; t.running = true; }
            }
            try {
                body.accept(t);
                // 取消后任务体仍会跑完（不打断刷课协议），但终态不能被覆盖回 done。
                synchronized (t) {
                    if (!t.status.equals("cancelled")) { t.status = "done"; t.progress = 100; t.running = false; t.overallPct = 100; }
                }
            }
            catch (Exception e) {
                synchronized (t) {
                    if (!t.status.equals("cancelled")) {
                        t.status = "failed";
                        t.running = false;
                        t.message = e.getClass().getSimpleName()+": "+e.getMessage();
                    }
                }
            }
            finally { t.future.complete(null); }
        });
        return t;
    }

    public boolean cancel(String id) {
        Task t = tasks.get(id);
        if (t == null) return false;
        synchronized (t) {
            if (!t.status.equals("queued") && !t.status.equals("running")) return false;
            t.status = "cancelled";
            t.running = false;
            return true;
        }
    }

    public List<Map<String, Object>> list(String status) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Task t : tasks.values())
            if (status == null || status.isBlank() || status.equals(t.status)) out.add(t.toMap());
        out.sort((a,b) -> Long.compare((long)b.get("created"), (long)a.get("created")));
        return out;
    }

    public Map<String, Object> get(String id) {
        Task t = tasks.get(id); return t == null ? null : t.toMap();
    }

    public Map<String, Object> stats() {
        int running=0, done=0, failed=0, queued=0, cancelled=0;
        for (Task t : tasks.values()) switch (t.status) {
            case "running" -> running++; case "done" -> done++;
            case "failed" -> failed++; case "cancelled" -> cancelled++;
            default -> queued++;
        }
        return Map.of("running", running, "done", done, "failed", failed,
                "queued", queued, "cancelled", cancelled, "total", tasks.size());
    }

    public int concurrency() { return ((java.util.concurrent.ThreadPoolExecutor)pool).getMaximumPoolSize(); }
}
