package com.coursehub.backend.core;

/**
 * 刷课参数自动适配：按平台给出安全并发数与倍速。
 * 依据实测（见 README）：智慧树怕并发不怕倍速、学习通反过来、职教居中。
 */
public final class BrushProfile {
    private static final BrushProfile ZHS = new BrushProfile("智慧树", 1, 100.0, 1, 1);
    private static final BrushProfile ICVE = new BrushProfile("智慧职教", 3, 1.0, 2, 4);
    private static final BrushProfile CX = new BrushProfile("学习通", 4, 1.0, 4, 8);

    private final String label;
    private final int defaultJobs;
    private final double defaultSpeed;
    private final int minJobs;
    private final int maxJobs;

    private BrushProfile(String label, int jobs, double speed, int min, int max) {
        this.label = label; this.defaultJobs = jobs; this.defaultSpeed = speed;
        this.minJobs = min; this.maxJobs = max;
    }

    public static BrushProfile of(String platform) {
        return switch (platform) {
            case "zhs" -> ZHS;
            case "icve" -> ICVE;
            case "chaoxing" -> CX;
            default -> new BrushProfile(platform, 1, 1.0, 1, 1);
        };
    }

    /** 从配置读取，缺省用推荐值，并夹在安全范围内。 */
    public int jobs(Config cfg) {
        int v = cfg != null ? cfg.getInt("plats", platformKey() + "_jobs", defaultJobs) : defaultJobs;
        if (v <= 0) v = defaultJobs;
        return Math.max(minJobs, Math.min(maxJobs, v));
    }

    /** 倍速：只有智慧树允许 >1，其余强制 1.0（防作弊）。 */
    public double speed(Config cfg) {
        if (!allowsSpeed()) return 1.0;
        double v = cfg != null ? cfg.getDouble("plats", platformKey() + "_speed", defaultSpeed) : defaultSpeed;
        if (v <= 0) v = defaultSpeed;
        int max = this == ZHS ? 100 : 20;
        return Math.max(1.0, Math.min(max, v));
    }

    private String platformKey() {
        return this == ZHS ? "zhs" : this == ICVE ? "icve" : this == CX ? "chaoxing" : "common";
    }

    public String label() { return label; }
    public int defaultJobs() { return defaultJobs; }
    public double defaultSpeed() { return defaultSpeed; }
    public int minJobs() { return minJobs; }
    public int maxJobs() { return maxJobs; }
    public boolean allowsSpeed() { return this == ZHS; }

    /** 给 UI/API 展示的适配信息。 */
    public java.util.Map<String, Object> toMap(Config cfg) {
        return Json.map("platform", platformKey(), "label", label,
                "jobs", jobs(cfg), "speed", speed(cfg),
                "jobs_range", minJobs + "-" + maxJobs,
                "speed_allowed", allowsSpeed());
    }
}
