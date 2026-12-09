package com.coursehub.web.module;

import com.coursehub.backend.core.Backend;
import com.coursehub.backend.core.CourseRow;
import com.coursehub.backend.core.Json;
import com.coursehub.backend.platform.ChaoxingService;
import com.coursehub.web.WebServer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** 任务执行器：刷课 / 做作业的具体流程与进度填充，从 WebServer 拆出以精简主类。 */
public final class TaskExecutor {
    private final java.util.function.Function<String, Backend> backendFor;
    private final BiConsumer<String, String> log;                  // (level,msg) 带线程上下文
    private final BiConsumer<String, String> logCtx;               // (account,platform) 设置上下文
    private final Runnable clearLogCtx;
    private final java.util.function.Function<String, String> platName;

    public TaskExecutor(java.util.function.Function<String, Backend> backendFor,
                        BiConsumer<String, String> log, BiConsumer<String, String> logCtx,
                        Runnable clearLogCtx, java.util.function.Function<String, String> platName) {
        this.backendFor = backendFor;
        this.log = log;
        this.logCtx = logCtx;
        this.clearLogCtx = clearLogCtx;
        this.platName = platName;
    }

    /** 执行一个任务（brush / doHomework），把进度写入 task。 */
    public void execute(String action, Map<String, Object> p, TaskQueue.Task task) throws Exception {
        String platform = Json.str(p, "platform", "zhs");
        String accountRaw = Json.str(p, "account", "default");
        final String account = accountRaw.isEmpty() ? "default" : accountRaw;
        String label = platName.apply(platform);
        logCtx.accept(account, platform);
        try {
            java.util.regex.Pattern progressRe = java.util.regex.Pattern.compile("(\\d+)\\s*/\\s*(\\d+)");
            long taskStart = System.currentTimeMillis();
            switch (action) {
                case "brush" -> brush(task, platform, account, label, p, progressRe, taskStart);
                case "doHomework" -> homework(task, platform, account, label, p, progressRe, taskStart);
                default -> throw new IllegalArgumentException("未知动作：" + action);
            }
        } finally { clearLogCtx.run(); }
    }

    private void brush(TaskQueue.Task task, String platform, String account, String label,
                       Map<String, Object> p, java.util.regex.Pattern progressRe, long taskStart) throws Exception {
        task.kind = "brush"; task.running = true;
        log.accept("info", "【开始刷课】账号=" + account + " 平台=" + label);
        Backend b = backendFor.apply(account);
        List<CourseRow> rows = b.courses(platform, false);
        List<CourseRow> picked = filterCourses(rows, p);
        task.courseTotal = picked.size();
        task.message = "刷课：" + picked.size() + " 门课";
        log.accept("info", "【课程筛选】账号=" + account + " 共 " + rows.size() + " 门，选中 " + picked.size() + " 门待刷");
        int failedCourses = 0;
        int[] idx = {0};
        for (CourseRow row : picked) {
            final CourseRow crow = row;
            int ci = ++idx[0];
            long courseStart = System.currentTimeMillis();
            task.courseIndex = ci; task.taskName = row.name(); task.coursePct = 0; task.detail = "准备中…";
            log.accept("info", "【课程开始 " + ci + "/" + picked.size() + "】" + row.name()
                    + "（进度 " + row.done() + "/" + row.total() + "）");
            ChaoxingService.setVideoProgressSink((type, json) -> {
                Map<String, Object> v = Json.obj(Json.parse(json));
                String vname = Json.str(v, "name");
                task.videoName = vname;
                task.videoPct = Json.num(v, "pct", 0);
                task.videoPlayed = Json.num(v, "played", 0);
                task.videoDuration = Json.num(v, "duration", 0);
                if (!vname.isEmpty()) {
                    if ("done".equals(type) || (task.videoDuration > 0 && task.videoPlayed >= task.videoDuration)) {
                        task.videos.remove(vname);
                    } else {
                        Map<String, Object> item = new java.util.LinkedHashMap<>();
                        item.put("name", vname); item.put("pct", task.videoPct);
                        item.put("played", task.videoPlayed); item.put("duration", task.videoDuration);
                        item.put("ts", System.currentTimeMillis());
                        task.videos.put(vname, item);
                    }
                }
            });
            final String[] lastDetail = new String[]{""};
            b.brush(platform, List.of(row), (name, pct, detail) -> {
                int cp = (int) Math.max(0, Math.min(100, pct));
                task.progress = (int)((ci - 1 + pct/100.0) / Math.max(1, picked.size()) * 100);
                task.overallPct = task.progress;
                task.coursePct = cp;
                task.taskName = (name == null || name.isBlank()) ? task.taskName : name;
                task.detail = detail == null ? "" : detail;
                task.message = task.taskName + " " + task.detail;
                if (!task.detail.isEmpty() && !task.detail.equals(lastDetail[0])) {
                    lastDetail[0] = task.detail;
                    log.accept("info", "【" + crow.name() + "】" + task.detail + "（" + cp + "%）");
                }
                if (detail != null) {
                    java.util.regex.Matcher m = progressRe.matcher(detail);
                    if (m.find()) {
                        try { task.doneCount = Integer.parseInt(m.group(1));
                              task.totalCount = Integer.parseInt(m.group(2)); } catch (Exception ignored) {}
                    }
                }
            });
            long courseSec = (System.currentTimeMillis() - courseStart) / 1000;
            boolean courseOk = task.detail != null && !task.detail.contains("失败") && !task.detail.contains("跳过");
            if (!courseOk) failedCourses++;
            log.accept(courseOk ? "ok" : "warn",
                    "【课程" + (courseOk ? "完成" : "未完全完成") + "】" + row.name()
                            + " 用时 " + courseSec + "s，进度 " + task.doneCount + "/" + task.totalCount
                            + "，末状态：" + task.detail);
        }
        ChaoxingService.setVideoProgressSink(null);
        long totalSec = (System.currentTimeMillis() - taskStart) / 1000;
        task.message = "刷课完成 " + picked.size() + " 门（失败 " + failedCourses + "）";
        log.accept(failedCourses == 0 ? "ok" : "warn",
                "【刷课结束】账号=" + account + " 平台=" + label + " 共 " + picked.size()
                        + " 门，完成 " + (picked.size() - failedCourses) + " 门，未完全完成 " + failedCourses
                        + " 门，总用时 " + totalSec + "s");
    }

    private void homework(TaskQueue.Task task, String platform, String account, String label,
                          Map<String, Object> p, java.util.regex.Pattern progressRe, long taskStart) throws Exception {
        task.kind = "homework"; task.running = true;
        log.accept("info", "【开始做作业】账号=" + account + " 平台=" + label);
        Backend b = backendFor.apply(account);
        List<String> keys = new ArrayList<>();
        for (Object k : Json.arr(p.get("keys"))) keys.add(String.valueOf(k));
        task.totalCount = keys.size();
        task.message = "开始做作业 " + keys.size() + " 项";
        b.doHomework(keys, (name, pct, detail) -> {
            task.progress = (int) pct; task.overallPct = (int) pct;
            task.coursePct = (int) pct;
            task.taskName = name; task.detail = detail == null ? "" : detail;
            task.message = name + " " + task.detail;
            java.util.regex.Matcher m = progressRe.matcher(task.detail);
            if (m.find()) {
                try { task.doneCount = Integer.parseInt(m.group(1));
                      task.totalCount = Integer.parseInt(m.group(2)); } catch (Exception ignored) {}
            }
            log.accept("info", "【作业】" + name + " " + task.detail);
        });
        long hwSec = (System.currentTimeMillis() - taskStart) / 1000;
        log.accept("ok", "【作业结束】账号=" + account + " 共 " + keys.size() + " 项，用时 " + hwSec + "s");
    }

    private List<CourseRow> filterCourses(List<CourseRow> rows, Map<String, Object> p) {
        List<String> keys = new ArrayList<>();
        for (Object k : Json.arr(p.get("keys"))) keys.add(String.valueOf(k));
        String courseKey = Json.str(p, "courseKey"), courseName = Json.str(p, "courseName");
        if (keys.isEmpty() && courseKey.isEmpty() && courseName.isEmpty()) return rows;
        List<CourseRow> out = new ArrayList<>();
        for (CourseRow r : rows) {
            if (keys.contains(r.key()) || keys.contains(r.platform()+":"+r.key())
                    || (!courseKey.isEmpty() && courseKey.equals(r.key()))
                    || (!courseName.isEmpty() && courseName.equals(r.name()))) out.add(r);
        }
        return out;
    }
}
