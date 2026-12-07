package com.coursehub.backend.core;

import com.coursehub.backend.platform.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * 后端门面：Kotlin UI 直接调用，无 HTTP、无桥接、同进程。
 * 对应 Python 的 service.make / tools / config 的组合。
 */
public final class Backend {
    private final Profiles profiles;
    private final Path root;
    private final List<LogEntry> logs = new CopyOnWriteArrayList<>();
    private final BiConsumer<String, String> logSink;
    private final Map<String, PlatformService> services = new ConcurrentHashMap<>();
    private final AtomicLong logSeq = new AtomicLong(0);

    public Backend(Path root, BiConsumer<String, String> logSink) {
        this(root, logSink, null);
    }

    /** 固定到某档案的 Backend：所有登录态/配置读写都指向该档案，不读全局 current.txt。 */
    public Backend(Path root, BiConsumer<String, String> logSink, String fixedSlug) {
        this.root = root;
        this.profiles = fixedSlug == null ? new Profiles(root) : Profiles.forProfile(root, fixedSlug);
        this.logSink = logSink != null ? logSink : (a, b) -> {};
    }

    public Profiles profiles() { return profiles; }
    public Path root() { return root; }

    public void log(String level, String msg) {
        LogEntry e = new LogEntry(logSeq.incrementAndGet(), level, msg);
        logs.add(e);
        if (logs.size() > 800) logs.remove(0);
        logSink.accept(level, msg);
    }

    public List<LogEntry> logs() { return new ArrayList<>(logs); }
    public void clearLogs() { logs.clear(); }

    public Config config() throws IOException {
        Config c = new Config(profiles.current().configPath());
        c.ensure();
        return c;
    }

    /** 不抛异常的配置读取（刷课参数适配用）。 */
    /** 验证所有账号的三平台登录态，返回 [{slug,name,zhs,icve,chaoxing}]。 */
    public java.util.List<Map<String, Object>> verifyAllAccounts() throws IOException {
        java.util.List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (String[] p : profiles.listProfiles()) {
            String slug = p[0];
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("slug", slug);
            row.put("name", p[1]);
            try {
                // 每个账号用固定 slug 的独立 Backend / service，既不改全局 current.txt，
                // 也不清掉其他任务共享的 service 缓存。
                Backend per = new Backend(root, logSink, slug);
                row.put("zhs", per.verifyOne("zhs").name());
                row.put("icve", per.verifyOne("icve").name());
                row.put("chaoxing", per.verifyOne("chaoxing").name());
            } catch (Exception e) {
                row.put("zhs", "ERROR"); row.put("icve", "ERROR"); row.put("chaoxing", "ERROR");
            }
            out.add(row);
        }
        return out;
    }

    /** 验证单个平台（当前档案）。 */
    private Profiles.LoginState verifyOne(String platform) {
        try {
            PlatformService svc = service(platform);
            if (svc instanceof com.coursehub.backend.platform.ZhsService z) return z.verifyLogin();
            if (svc instanceof com.coursehub.backend.platform.IcveService i) return i.verifyLogin();
            if (svc instanceof com.coursehub.backend.platform.ChaoxingService c) return c.verifyLogin();
            return Profiles.LoginState.NONE;
        } catch (Exception e) {
            return Profiles.LoginState.EXPIRED;
        }
    }

    public Config configSafe() {
        try { return config(); } catch (Exception e) { return null; }
    }

    /** 设置变更后清掉平台服务缓存，下一次刷课/作业按新配置重新构造。 */
    public void clearServiceCache() {
        services.clear();
    }

    public Profiles.LoginStatus loginStatus() throws IOException {
        return profiles.loginStatus();
    }

    /** 所有档案 [slug, 显示名, created]。 */
    public java.util.List<String[]> listProfiles() throws IOException {
        return profiles.listProfiles();
    }

    public String currentProfile() throws IOException {
        return profiles.current().slug();
    }

    /** 切换档案（清掉 service 缓存，让它们重读新档案的登录态）。 */
    public void switchProfile(String slug) throws IOException {
        profiles.activate(slug);
        services.clear();
        log("info", "已切换到档案：" + slug);
    }

    /** 新建档案。 */
    public Profiles.Profile createProfile(String name) throws IOException {
        Profiles.Profile p = profiles.create(name, null, true);
        services.clear();
        log("info", "新建并切换到档案：" + p.slug());
        return p;
    }

    private PlatformService service(String platform) {
        return switch (platform) {
            case "zhs" -> services.computeIfAbsent("zhs", k -> new ZhsService(this));
            case "icve" -> services.computeIfAbsent("icve", k -> new IcveService(this));
            case "chaoxing" -> services.computeIfAbsent("chaoxing", k -> new ChaoxingService(this));
            default -> throw new IllegalArgumentException("未知平台：" + platform);
        };
    }

    public List<CourseRow> courses(String platform, boolean deep) throws Exception {
        log("info", "读取课程：" + platform);
        List<CourseRow> rows = service(platform).courses(deep);
        log("ok", platform + "：读到 " + rows.size() + " 门课");
        return rows;
    }

    /** 作业项。extra 携带平台内 ID（examId/stuExamId/recruitId/courseId）。 */
    public record HomeworkItem(String platform, String course, String name,
                               String state, int courseIndex, String key,
                               java.util.Map<String, String> extra) {
        public HomeworkItem(String platform, String course, String name,
                            String state, int courseIndex, String key) {
            this(platform, course, name, state, courseIndex, key, java.util.Map.of());
        }
        public String extra(String k) { return extra.getOrDefault(k, ""); }
    }

    /** 扫描作业进度（三平台，platform 空=全扫）。 */
    public java.util.List<HomeworkItem> homework(String platform) {
        java.util.List<HomeworkItem> out = new java.util.ArrayList<>();
        String[] targets = (platform == null || platform.isEmpty())
                ? new String[]{"zhs", "icve", "chaoxing"} : new String[]{platform};
        for (String p : targets) {
            try {
                PlatformService svc = service(p);
                if (svc instanceof HomeworkScanner hs) {
                    out.addAll(hs.scanHomework());
                } else {
                    log("warn", labelOf(p) + " 作业扫描：Java 协议实现中");
                }
            } catch (Exception e) {
                log("err", labelOf(p) + " 作业扫描失败：" + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        return out;
    }

    private String labelOf(String p) {
        return switch (p) {
            case "zhs" -> "智慧树"; case "icve" -> "智慧职教"; case "chaoxing" -> "学习通"; default -> p;
        };
    }

    /** 做作业（按勾选的 key 提交，真提交）。重新扫描作业按 key 匹配，拿到完整 ID。 */
    public void doHomework(java.util.List<String> keys, PlatformService.ProgressFn cb) {
        if (keys == null || keys.isEmpty()) { cb.accept("作业", 100, "没有选中作业"); return; }
        // 智慧树：扫描 → 按 key 匹配 → 逐份做
        var zhs = service("zhs");
        if (zhs instanceof com.coursehub.backend.platform.HomeworkDoer hd) {
            java.util.List<HomeworkItem> all = hd.scanForDo();
            java.util.List<HomeworkItem> picked = new java.util.ArrayList<>();
            for (HomeworkItem h : all) if (keys.contains(h.key())) picked.add(h);
            if (picked.isEmpty()) { cb.accept("作业", 100, "未找到匹配的作业（可能需重新扫描或登录态过期）"); return; }
            int i = 0;
            for (HomeworkItem h : picked) {
                i++;
                hd.doOne(h, cb, i, picked.size());
            }
        } else {
            cb.accept("作业", 100, "该平台作业提交暂不可用");
        }
    }

    public void brush(String platform, List<CourseRow> rows, PlatformService.ProgressFn cb) throws Exception {
        service(platform).brush(rows, cb);
    }

    public record LogEntry(long id, String level, String message, long time) {
        public LogEntry(long id, String level, String message) {
            this(id, level, message, System.currentTimeMillis());
        }
    }
}
