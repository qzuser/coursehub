package com.coursehub.web.module;

import com.coursehub.backend.core.Json;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 结构化日志存储：内存(最近N条) + 全量 JSONL 落盘，跨重启保留。 */
public final class LogStore {
    private final Path fullLogPath;
    private final Object writeLock = new Object();
    private final List<Map<String, Object>> recent = Collections.synchronizedList(new ArrayList<>());
    private final int keepRecent;

    public LogStore(Path fullLogPath) { this(fullLogPath, 500); }
    public LogStore(Path fullLogPath, int keepRecent) {
        this.fullLogPath = fullLogPath;
        this.keepRecent = keepRecent;
    }

    /** 记录一条结构化日志。 */
    public void add(String level, String msg, String account, String platform, String tag) {
        Map<String, Object> e = Json.map("level", level, "message", msg,
                "account", account == null ? "" : account,
                "platform", platform == null ? "" : platform,
                "tag", tag == null ? "" : tag,
                "time", System.currentTimeMillis());
        recent.add(e);
        if (recent.size() > keepRecent) recent.remove(0);
        synchronized (writeLock) {
            try {
                Files.createDirectories(fullLogPath.getParent());
                Files.writeString(fullLogPath, Json.stringify(e) + "\n", StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            } catch (Exception ignored) {}
        }
    }

    /** 最近日志（副本，供 API 返回）。 */
    public List<Map<String, Object>> recent() {
        synchronized (recent) { return new ArrayList<>(recent); }
    }

    /** 全量日志（可选按账号过滤，取最近 limit 条）。 */
    public Map<String, Object> full(String account, int limit) {
        List<Object> out = new ArrayList<>();
        if (!Files.exists(fullLogPath)) return Json.map("ok", true, "items", out);
        try {
            List<String> lines = Files.readAllLines(fullLogPath, StandardCharsets.UTF_8);
            for (int i = lines.size() - 1; i >= 0 && out.size() < limit; i--) {
                String line = lines.get(i).trim();
                if (line.isEmpty()) continue;
                Map<String, Object> e = Json.obj(Json.parse(line));
                if (account != null && !account.isEmpty() && !account.equals(Json.str(e, "account"))) continue;
                out.add(e);
            }
        } catch (Exception e) { return Json.map("error", "读取全量日志失败：" + e.getMessage()); }
        return Json.map("ok", true, "items", out);
    }

    /** 任务动态：按账号/标签/平台过滤全量日志。 */
    public java.util.List<Map<String, Object>> activity(String account, String tag, String platform, int limit) {
        java.util.List<Map<String, Object>> out = new java.util.ArrayList<>();
        if (!Files.exists(fullLogPath)) return out;
        try {
            java.util.List<String> lines = Files.readAllLines(fullLogPath, StandardCharsets.UTF_8);
            for (int i = lines.size() - 1; i >= 0 && out.size() < limit; i--) {
                String line = lines.get(i).trim(); if (line.isEmpty()) continue;
                Map<String, Object> e = Json.obj(Json.parse(line));
                if (account != null && !account.isEmpty() && !account.equals(Json.str(e, "account"))) continue;
                if (tag != null && !tag.isEmpty() && !tag.equals(Json.str(e, "tag"))) continue;
                if (platform != null && !platform.isEmpty() && !platform.equals(Json.str(e, "platform"))) continue;
                out.add(e);
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** 全量日志里出现过的标签（供任务动态筛选）。 */
    public java.util.Map<String, Object> activityTags() {
        java.util.Set<String> tags = new java.util.LinkedHashSet<>();
        if (Files.exists(fullLogPath)) {
            try {
                for (String line : Files.readAllLines(fullLogPath, StandardCharsets.UTF_8)) {
                    String t = Json.str(Json.obj(Json.parse(line.trim())), "tag");
                    if (!t.isEmpty()) tags.add(t);
                }
            } catch (Exception ignored) {}
        }
        return Json.map("ok", true, "tags", new java.util.ArrayList<>(tags));
    }

    public void clearRecent() { synchronized (recent) { recent.clear(); } }
}
