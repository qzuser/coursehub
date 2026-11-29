package com.coursehub.backend.core;

import java.util.LinkedHashMap;
import java.util.Map;

/** 课程行（对应 Python CourseRow）。extra 携带 deep 统计所需的平台内 ID。 */
public final class CourseRow {
    private final String platform;
    private final String key;
    private final String name;
    private int total;
    private int done;
    private String status;
    private final Map<String, String> extra;

    public CourseRow(String platform, String key, String name, int total, int done, String status) {
        this(platform, key, name, total, done, status, Map.of());
    }

    public CourseRow(String platform, String key, String name, int total, int done,
                     String status, Map<String, String> extra) {
        this.platform = platform;
        this.key = key;
        this.name = name;
        this.total = total;
        this.done = done;
        this.status = status;
        this.extra = new LinkedHashMap<>(extra);
    }

    public String platform() { return platform; }
    public String key() { return key; }
    public String name() { return name; }
    public int total() { return total; }
    public int done() { return done; }
    public String status() { return status; }
    public void setTotal(int total) { this.total = total; }
    public void setDone(int done) { this.done = done; }
    public void setStatus(String status) { this.status = status; }
    public String extra(String k) { return extra.getOrDefault(k, ""); }
    public Map<String, String> extra() { return extra; }
    public double pct() { return total > 0 ? (double) done / total * 100.0 : 0.0; }
    public boolean brushable() { return total > 0 && done < total; }
}
