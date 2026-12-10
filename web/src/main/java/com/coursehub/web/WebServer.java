package com.coursehub.web;

import com.coursehub.backend.core.*;
import com.coursehub.backend.platform.*;
import com.coursehub.web.module.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** CourseHub Web 服务：静态 SPA + REST API。 */
public final class WebServer {
    private final Path root;
    private final Backend backend;
    private final ProxyPool proxies;
    private final AccountManager accounts;
    private final TaskQueue queue;
    private final Scheduler scheduler;
    private final QrLogin qrLogin;
    private final CxLogin cxLogin;
    /** 结构化日志存储（内存最近500 + 全量落盘）。 */
    private final LogStore logStore;
    /** 服务端缓存（课程/作业扫描结果）。 */
    private final CacheStore cacheStore;
    /** 登录态扫描器（定时 + 真实态覆盖）。 */
    private final LoginStateScanner loginScanner;
    /** 任务执行器（刷课/作业）。 */
    private final TaskExecutor taskExecutor;
    /** 当前线程的日志上下文（账号/平台），由任务与 API 入口设置，backend.log 自动继承。 */
    private static final ThreadLocal<String[]> LOG_CTX = ThreadLocal.withInitial(() -> new String[]{"", ""});
    private static void setLogCtx(String account, String platform) { LOG_CTX.set(new String[]{account == null ? "" : account, platform == null ? "" : platform}); }
    private static void clearLogCtx() { LOG_CTX.remove(); }
    /** 实际绑定端口（start 时写入），用于校验同源 POST 的 Origin。 */
    private volatile int boundPort;
    /** POST 请求体上限（1 MiB）。正常 API 负载远小于此值，防止恶意超大 body 打爆内存。 */
    private static final int MAX_BODY_BYTES = 1024 * 1024;

    public WebServer(Path root) {
        this.root = root;
        Path data = root.resolve("web-data");
        this.logStore = new LogStore(data.resolve("full-log.jsonl"));
        this.cacheStore = new CacheStore(this::safeStateDir);
        try { Files.createDirectories(data); } catch (Exception ignored) {}
        this.backend = new Backend(root, (lvl, msg) -> {
            System.out.printf("[%s] %s%n", lvl.toUpperCase(), msg);
            addLog(lvl, msg);
        });
        this.proxies = new ProxyPool(data.resolve("proxies.json"));
        this.accounts = new AccountManager(root, this::addLog);
        this.queue = new TaskQueue(4);
        this.scheduler = new Scheduler(data.resolve("schedules.json"), queue, this::dispatchSchedule);
        this.qrLogin = new QrLogin(backend);
        this.cxLogin = new CxLogin(backend);
        this.loginScanner = new LoginStateScanner(backend, accounts, this::addLog);
        this.taskExecutor = new TaskExecutor(this::backendFor, this::addLog, WebServer::setLogCtx,
                WebServer::clearLogCtx, WebServer::platName);
    }

    private void addLog(String level, String msg) {
        String[] ctx = LOG_CTX.get();
        addLog(level, msg, ctx[0], ctx[1], "");
    }

    private void addLog(String level, String msg, String account, String platform, String tag) {
        logStore.add(level, msg, account, platform, tag);
    }

    private Object readFullLog(String account, int limit) { return logStore.full(account, limit); }

    private void dispatchSchedule(String action, Map<String, Object> payload) {
        queue.submit(Json.str(payload, "name", "计划任务"), action, Json.str(payload, "account"),
                task -> { try { taskExecutor.execute(action, payload, task); }
                          catch (Exception e) { throw new RuntimeException(e); } });
    }

    private Backend backendFor(String slug) {
        return (slug == null || slug.isBlank()) ? backend : accounts.backend(slug);
    }

    public void start(int port) throws IOException {
        // 只监听回环地址：本服务没有任何鉴权，暴露到局域网会把账号/登录态接口敞开。
        HttpServer srv = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        this.boundPort = srv.getAddress().getPort();
        srv.createContext("/", this::handle);
        srv.setExecutor(Executors.newFixedThreadPool(8));
        srv.start();
        System.out.println("CourseHub Web 服务已启动：http://localhost:" + port);
        System.out.println("API 文档：http://localhost:" + port + "/api/health");
    }

    /**
     * CSRF 防护：POST 必须是 application/json（浏览器无法用 text/plain 等
     * no-cors 形式伪造），且若带 Origin 头，必须精确等于本地同源地址。
     * 允许缺省 Origin，兼容 curl 等非浏览器客户端；不降低对浏览器的保护。
     */
    private boolean isAllowedOrigin(String origin) {
        return isAllowedOrigin(origin, boundPort);
    }

    /** 纯函数形式，便于测试；port 为实际绑定端口。 */
    static boolean isAllowedOrigin(String origin, int port) {
        if (origin == null || origin.isBlank()) return true;
        return origin.equals("http://127.0.0.1:" + port) || origin.equals("http://localhost:" + port);
    }

    /**
     * 浏览器对 fetch/XHR/img 都带 Sec-Fetch-Site；只接受同源、直接地址栏导航（none）
     * 或该头缺省（非浏览器客户端）。same-site（子域）与 cross-site 一并拒绝。
     */
    static boolean isBlockedFetchSite(Headers h) {
        String site = h.getFirst("Sec-Fetch-Site");
        return site != null && !site.isBlank() && !"same-origin".equals(site) && !"none".equals(site);
    }

    private void handle(HttpExchange ex) throws IOException {
        setLogCtx("", ""); // 每请求初始化日志上下文，避免线程池复用串号
        try {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            Headers h = ex.getRequestHeaders();
            if (isBlockedFetchSite(h)) { send(ex, 403, "Forbidden"); return; }
            if ("POST".equals(method)) {
                if (!isAllowedOrigin(h.getFirst("Origin"))) { send(ex, 403, "Forbidden"); return; }
                String ct = h.getFirst("Content-Type");
                String mediaType = ct == null ? "" : ct.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
                if (!"application/json".equals(mediaType)) {
                    send(ex, 415, "Unsupported Media Type"); return;
                }
            }
            Map<String, String> q = query(ex.getRequestURI().getRawQuery());
            if (q.containsKey("account")) setLogCtx(q.get("account"), q.getOrDefault("platform", ""));
            Object result;
            if ("GET".equals(method)) result = handleGet(path, q);
            else if ("POST".equals(method)) {
                byte[] raw = readBody(ex);
                if (raw == null) { send(ex, 413, "Payload Too Large"); return; }
                String body = new String(raw, StandardCharsets.UTF_8);
                Map<String, Object> data = Json.obj(Json.parse(body));
                if (data.containsKey("account") || data.containsKey("slug"))
                    setLogCtx(Json.str(data, "account", Json.str(data, "slug", "")), Json.str(data, "platform", ""));
                result = handlePost(path, data);
            } else { send(ex, 405, "Method not allowed"); return; }

            if (path.startsWith("/api/")) {
                if (path.equals("/api/tasks/get") && result == null) { send(ex, 404, "Not found"); return; }
                if (result instanceof Map m && m.containsKey("error") && !path.equals("/api/health")) {
                    send(ex, 404, Json.stringify(result)); return;
                }
                send(ex, 200, Json.stringify(result));
            } else serveStatic(ex, path);
        } catch (Exception e) {
            addLog("err", e.getClass().getSimpleName() + ": " + e.getMessage());
            try { send(ex, 500, Json.stringify(Json.map("error", "internal", "message", "服务内部错误"))); }
            catch (Exception ignored) {}
        } finally { clearLogCtx(); }
    }

    /** 读取 POST 请求体，最多 MAX_BODY_BYTES 字节；超限返回 null（由调用方回 413）。 */
    static byte[] readBody(HttpExchange ex) throws IOException {
        byte[] raw = ex.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        return raw.length > MAX_BODY_BYTES ? null : raw;
    }

    private Object handleGet(String path, Map<String, String> q) {
        return switch (path) {
            case "/api/health" -> Json.map("ok", true, "service", "CourseHub Web", "version", "1.0.0");
            case "/api/status" -> {
                String acc = q.get("account");
                try {
                    var st = backendFor(acc).loginStatus();
                    yield Json.map("logged_in", Json.map("zhs", st.zhs(), "icve", st.icve(), "chaoxing", st.chaoxing()),
                            "account", acc == null ? "" : acc);
                } catch (Exception e) {
                    yield Json.map("logged_in", Json.map("zhs", false, "icve", false, "chaoxing", false),
                            "account", acc == null ? "" : acc);
                }
            }
            case "/api/courses" -> {
                String plat = q.getOrDefault("platform", "all");
                boolean deep = "1".equals(q.get("deep"));
                String acc = q.get("account");
                boolean useCache = "1".equals(q.get("cached"));
                Backend b = backendFor(acc);
                List<String> plats = plat.equals("all") ? List.of("zhs", "icve", "chaoxing") : List.of(plat);
                List<Map<String, Object>> out = new ArrayList<>();
                Path cache = courseCachePath(acc);
                if (useCache) {
                    // 只读服务端缓存，秒回；筛选交给前端实时完成，不改动缓存文件。
                    for (Object o : (acc == null || acc.isEmpty()) ? allAccountsCache("courses_cache.json") : readCourseCache(cache)) {
                        Map<String, Object> m = Json.obj(o);
                        if (plat.equals("all") || plat.equals(Json.str(m, "platform"))) out.add(m);
                    }
                    yield Json.map("platform", plat, "count", out.size(), "courses", out, "cached", true);
                }
                for (String p : plats) {
                    try {
                        for (CourseRow r : b.courses(p, deep)) {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("platform", r.platform()); m.put("key", r.key());
                            m.put("name", r.name()); m.put("total", r.total());
                            m.put("done", r.done()); m.put("pct", r.pct());
                            m.put("status", r.status()); m.put("brushable", r.brushable());
                            m.put("platform_name", platName(p));
                            out.add(m);
                        }
                    } catch (Exception e) { addLog("warn", p + " 课程读取失败：" + e.getMessage()); }
                }
                // 扫描结果落服务端缓存（含章节进度），下次刷新直接读，不再重新扫描。
                writeCourseCache(cache, out);
                yield Json.map("platform", plat, "count", out.size(), "courses", out, "cached", false);
            }
            case "/api/homework" -> {
                String plat = q.getOrDefault("platform", "all"), acc = q.get("account");
                boolean undone = "1".equals(q.get("only_undone"));
                boolean useCache = "1".equals(q.get("cached"));
                Path cache = stateCachePath(acc, "homework_cache.json");
                List<Map<String, Object>> out = new ArrayList<>();
                if (useCache) {
                    // 只读服务端缓存，秒回
                    for (Object o : (acc == null || acc.isEmpty()) ? allAccountsCache("homework_cache.json") : readCourseCache(cache)) {
                        Map<String, Object> m = Json.obj(o);
                        if (!plat.equals("all") && !plat.equals(Json.str(m, "platform"))) continue;
                        if (undone && !isUndone(Json.str(m, "state"))) continue;
                        out.add(m);
                    }
                    yield Json.map("count", out.size(), "items", out, "cached", true);
                }
                Backend b = backendFor(acc);
                List<Backend.HomeworkItem> items = plat.equals("all") ? b.homework("") : b.homework(plat);
                for (var h : items) {
                    if (undone && !isUndone(h.state())) continue;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("platform", h.platform()); m.put("course", h.course());
                    m.put("name", h.name()); m.put("state", h.state());
                    m.put("courseIndex", h.courseIndex()); m.put("key", h.key());
                    m.put("extra", h.extra());
                    m.put("platform_name", platName(h.platform()));
                    out.add(m);
                }
                writeCourseCache(cache, out);
                yield Json.map("count", out.size(), "items", out, "cached", false);
            }
            case "/api/accounts" -> Json.map("items", loginScanner.accountsWithRealState());
            case "/api/accounts/verify" -> {
                try {
                    loginScanner.refresh(); // 点验证时立即重扫并更新缓存
                    List<Map<String, Object>> items = backend.verifyAllAccounts();
                    // 按账号过滤：点某个档案的「刷新」只更新该档案，不把其他账号状态一起覆盖。
                    String acc = q.get("account");
                    if (acc != null && !acc.isEmpty()) {
                        List<Map<String, Object>> filtered = new ArrayList<>();
                        for (Map<String, Object> it : items) {
                            if (acc.equals(Json.str(it, "slug"))) filtered.add(it);
                        }
                        items = filtered;
                    }
                    yield Json.map("items", items);
                } catch (Exception e) { yield Json.map("items", List.of(), "error", e.getMessage()); }
            }
            case "/api/tasks" -> Json.map("items", queue.list(q.get("status")), "stats", queue.stats(), "concurrency", queue.concurrency());
            case "/api/tasks/get" -> objOr404(queue.get(q.get("id")));
            case "/api/proxies" -> Json.map("items", proxies.list(), "stats", proxies.stats());
            case "/api/schedules" -> Json.map("items", scheduler.list());
            case "/api/logs" -> Json.map("logs", logStore.recent());
            case "/api/logs/full" -> {
                int lim = 1000;
                try { lim = Integer.parseInt(q.getOrDefault("limit", "1000")); } catch (Exception ignored) {}
                yield readFullLog(q.get("account"), Math.max(1, Math.min(5000, lim)));
            }
            case "/api/logs/activity" -> {
                int lim = 500;
                try { lim = Integer.parseInt(q.getOrDefault("limit", "500")); } catch (Exception ignored) {}
                yield Json.map("items", logStore.activity(q.get("account"), q.get("tag"), q.get("platform"), Math.max(1, Math.min(5000, lim))));
            }
            case "/api/logs/activity/tags" -> logStore.activityTags();
            case "/api/login/poll" -> {
                String plat = q.getOrDefault("platform", "zhs");
                Object s = plat.equals("chaoxing") ? cxLogin.poll(q.get("id")) : qrLogin.poll(q.get("id"));
                if (s == null) yield Json.map("error", "not found");
                yield s instanceof QrLogin.Session qs ? qs.toMap() : ((CxLogin.Session)s).toMap();
            }
            case "/api/login/nickname" -> {
                String slug = q.getOrDefault("slug", "default");
                String nick = cxLogin.loadNickname(slug);
                yield Json.map("ok", true, "slug", slug, "nickname", nick);
            }
            case "/api/qrlogin/poll" -> {
                var s = qrLogin.poll(q.get("id"));
                yield s == null ? Json.map("error", "not found") : s.toMap();
            }
            case "/api/config" -> readConfig(q.get("account"));
            default -> Json.map("error", "not found", "path", path);
        };
    }

    private Object handlePost(String path, Map<String, Object> data) {
        return switch (path) {
            case "/api/proxies/add" -> Json.map("ok", proxies.add(Json.str(data, "address")));
            case "/api/proxies/remove" -> Json.map("ok", proxies.remove(Json.str(data, "address")));
            case "/api/proxies/import" -> proxies.importBatch(Json.str(data, "text"));
            case "/api/proxies/check" -> Json.map("items", proxies.checkAll(Json.num(data, "timeout_ms", 2000)));
            case "/api/proxies/strategy" -> { proxies.setStrategy(Json.str(data, "strategy")); yield Json.map("ok", true, "strategy", proxies.strategy()); }
            case "/api/accounts/create" -> Json.map("ok", true, "slug", accounts.create(Json.str(data, "name")));
            case "/api/accounts/switch" -> Json.map("ok", accounts.switchTo(Json.str(data, "slug")));
            case "/api/accounts/delete" -> Json.map("ok", accounts.delete(Json.str(data, "slug")));
            case "/api/qrlogin/start" -> {
                String plat = Json.str(data, "platform", "zhs"), slug = Json.str(data, "slug", "default");
                if (!Profiles.isValidSlug(slug)) yield Json.map("ok", false, "message", "非法档案名");
                addLog("info", "【登录】账号=" + slug + " 平台=" + platName(plat) + " 方式=二维码", slug, plat, "login");
                yield plat.equals("chaoxing") ? cxLogin.startQr(slug).toMap() : qrLogin.start(slug).toMap();
            }
            case "/api/login/password" -> {
                String slug = Json.str(data, "slug", "default");
                if (!Profiles.isValidSlug(slug)) yield Json.map("ok", false, "message", "非法档案名");
                addLog("info", "【登录】账号=" + slug + " 平台=学习通 方式=账密", slug, "chaoxing", "login");
                yield cxLogin.loginPassword(slug, Json.str(data, "username"), Json.str(data, "password"));
            }
            case "/api/login/icve/token" -> {
                String slug = Json.str(data, "slug", "default");
                if (!Profiles.isValidSlug(slug)) yield Json.map("ok", false, "message", "非法档案名");
                addLog("info", "【登录】账号=" + slug + " 平台=智慧职教 方式=Token", slug, "icve", "login");
                yield saveIcveToken(slug, Json.str(data, "token"));
            }
            case "/api/qrlogin/import" -> importCookies(Json.str(data, "slug", "default"),
                    Json.str(data, "text"), Json.str(data, "platform", "zhs"));
            case "/api/qrlogin/clear" -> clearLogin(Json.str(data, "slug", "default"), Json.str(data, "platform", "zhs"));
            case "/api/tasks/submit" -> submitTask(data);
            case "/api/tasks/cancel" -> Json.map("ok", queue.cancel(Json.str(data, "id")));
            case "/api/schedules/create" -> scheduler.create(data);
            case "/api/schedules/remove" -> Json.map("ok", scheduler.remove(Json.str(data, "id")));
            case "/api/schedules/toggle" -> Json.map("ok", scheduler.toggle(Json.str(data, "id"), Boolean.TRUE.equals(data.get("enabled"))));
            case "/api/logs/clear" -> { logStore.clearRecent(); yield Json.map("ok", true); }
            case "/api/config/save" -> writeConfig(Json.str(data, "account"), data.get("items"));
            default -> Json.map("error", "not found", "path", path);
        };
    }

    private Object submitTask(Map<String, Object> data) {
        String action = Json.str(data, "action"), name = Json.str(data, "name", action);
        TaskQueue.Task t = queue.submit(name, action, Json.str(data, "account"),
                task -> { try { taskExecutor.execute(action, data, task); }
                          catch (Exception e) { throw new RuntimeException(e); } });
        return Json.map("task_id", t.id, "ok", true);
    }

    /** 课程缓存路径：profiles/<slug>/state/courses_cache.json。 */
    private Path courseCachePath(String slug) { return cacheStore.path(resolveSlug(slug), "courses_cache.json"); }

    /** 档案 state 目录下的缓存文件路径（课程/作业共用）。 */
    private Path stateCachePath(String slug, String fileName) {
        return cacheStore.path(resolveSlug(slug), fileName);
    }

    /** 空 slug 回退到当前档案。 */
    private String resolveSlug(String slug) {
        if (slug != null && !slug.isBlank()) return slug;
        try { return backend.profiles().currentSlug(); } catch (Exception e) { return "default"; }
    }

    /** 聚合所有账号的缓存，每行打 account/accountName 标记（全部账号视图用）。 */
    private List<Object> allAccountsCache(String file) {
        List<Object> out = new ArrayList<>();
        try {
            for (String[] p : backend.profiles().listProfiles()) {
                String slug = p[0];
                String name = p.length > 1 ? p[1] : slug;
                for (Object o : readCourseCache(stateCachePath(slug, file))) {
                    Map<String, Object> m = new LinkedHashMap<>(Json.obj(o));
                    m.put("account", slug); m.put("accountName", name);
                    out.add(m);
                }
            }
        } catch (Exception e) { addLog("warn", "聚合缓存失败：" + e.getMessage()); }
        return out;
    }

    private List<Object> readCourseCache(Path p) { return cacheStore.read(p); }

    private void writeCourseCache(Path p, List<Map<String, Object>> rows) { cacheStore.write(p, rows); }

    /** 可配置项清单：[section, key, 中文标签, 类型, 归属平台]。归属平台决定设置页分组。 */
    private static final String[][] CONFIG_FIELDS = {
            // 智慧树
            {"plats", "zhs_jobs", "并发数", "int", "zhs"},
            {"plats", "zhs_speed", "视频倍速", "double", "zhs"},
            {"ai", "learn_optional", "学习可选任务", "bool", "zhs"},
            {"ai", "video_threshold", "AI视频阈值", "int", "zhs"},
            // 智慧职教
            {"plats", "icve_jobs", "并发数", "int", "icve"},
            {"plats", "icve_speed", "视频倍速", "double", "icve"},
            // 学习通
            {"plats", "chaoxing_jobs", "线程数", "int", "chaoxing"},
            {"plats", "chaoxing_speed", "视频倍速", "double", "chaoxing"},
            {"chaoxing", "username", "账号", "str", "chaoxing"},
            {"chaoxing", "password", "密码", "str", "chaoxing"},
            // 通用（限速/行为）
            {"stealth", "adaptive", "自适应限速", "bool", "global"},
            {"stealth", "rest_every", "每N章休息", "int", "global"},
            {"stealth", "rest_seconds", "休息秒数区间", "str", "global"},
            {"stealth", "night_off", "夜间暂停", "bool", "global"},
            {"stealth", "night_from", "夜间起始(时)", "int", "global"},
            {"stealth", "night_to", "夜间结束(时)", "int", "global"},
            {"stealth", "max_per_day", "每日上限(0不限)", "int", "global"},
            {"stealth", "device_tag", "设备标识", "str", "global"},
            // 作业
            {"homework", "enable", "启用作业", "bool", "homework"},
            {"homework", "threshold", "作业阈值", "int", "homework"},
            {"homework", "max_submit", "最大提交数", "int", "homework"},
            {"homework", "require_all", "要求全部", "bool", "homework"},
            // 题库
            {"question_bank", "enabled", "启用题库", "bool", "bank"},
            {"question_bank", "token", "题库TOKEN", "str", "bank"},
            {"question_bank", "url", "题库URL", "str", "bank"},
            // AI 答题（题库查不到时用，对标 XueXiTong-Plus）
            {"ai_answer", "enabled", "启用AI答题", "bool", "bank"},
            {"ai_answer", "endpoint", "AI接口地址", "str", "bank"},
            {"ai_answer", "key", "AI密钥", "str", "bank"},
            {"ai_answer", "model", "AI模型", "str", "bank"},
            {"ai_answer", "backup_providers", "备用服务商JSON", "str", "bank"},
            {"ai_answer", "batch", "批量题数(1=逐题)", "int", "bank"},
            {"ai_answer", "min_interval", "请求最小间隔(秒)", "int", "bank"},
            {"ai_answer", "image_mode", "题目图片模式", "str", "bank"},
            {"ai_answer", "query_delay", "单题补问延迟(秒)", "int", "bank"},
            // 输出
            {"output", "verbose", "详细日志", "bool", "global"},
            {"output", "color", "彩色输出", "bool", "global"},
    };

    /** 全局配置路径：web-data/config.ini（与账号无关，刷课参数全局生效）。 */
    private Path globalConfigPath() { return root.resolve("web-data").resolve("config.ini"); }

    /** 读取全局配置（供设置页渲染）。 */
    private Object readConfig(String account) {
        try {
            Config cfg = new Config(globalConfigPath());
            cfg.ensure();
            List<Object> items = new ArrayList<>();
            for (String[] f : CONFIG_FIELDS) {
                String v = cfg.get(f[0], f[1], "");
                items.add(Json.map("section", f[0], "key", f[1], "label", f[2],
                        "type", f[3], "platform", f.length > 4 ? f[4] : "global", "value", v));
            }
            return Json.map("ok", true, "items", items);
        } catch (Exception e) {
            return Json.map("error", "读取配置失败：" + e.getMessage());
        }
    }

    /** 保存全局设置项。items 为 [{section,key,value},...]。 */
    private Object writeConfig(String account, Object itemsObj) {
        try {
            Config cfg = new Config(globalConfigPath());
            cfg.ensure();
            int n = 0;
            // 锁定项：平台策略强制 1.0，后端也拒绝写入
            java.util.Set<String> locked = java.util.Set.of("chaoxing_speed", "icve_speed");
            for (Object o : Json.arr(itemsObj)) {
                Map<String, Object> it = Json.obj(o);
                String sec = Json.str(it, "section"), key = Json.str(it, "key"), val = Json.str(it, "value");
                if (sec.isEmpty() || key.isEmpty() || locked.contains(key)) continue;
                cfg.set(sec, key, val);
                n++;
            }
            // 同步到各账号档案，让 brush 读到的 configSafe() 也用新值
            try {
                for (String[] p : backend.profiles().listProfiles()) {
                    Path acPath = backend.profiles().profilesDir().resolve(p[0]).resolve("config.ini");
                    Config ac = new Config(acPath);
                    ac.ensure();
                    for (Object o : Json.arr(itemsObj)) {
                        Map<String, Object> it = Json.obj(o);
                        String sec = Json.str(it, "section"), key = Json.str(it, "key"), val = Json.str(it, "value");
                        if (!sec.isEmpty() && !key.isEmpty() && !locked.contains(key)) ac.set(sec, key, val);
                    }
                    accounts.invalidate(p[0]);
                }
            } catch (Exception ignored) {}
            addLog("ok", "已保存 " + n + " 项全局配置");
            return Json.map("ok", true, "count", n);
        } catch (Exception e) {
            addLog("err", "保存配置失败：" + e.getMessage());
            return Json.map("ok", false, "message", "保存失败：" + e.getMessage());
        }
    }

    /** 校验来自请求的 slug，解析出档案 state 目录；非法/越界时返回 null。 */
    private Path safeStateDir(String slug) {
        if (!Profiles.isValidSlug(slug)) return null;
        Path base = backend.profiles().profilesDir().normalize();
        Path dir = base.resolve(slug).resolve("state").normalize();
        return dir.startsWith(base) ? dir : null;
    }

    private Object importCookies(String slug, String raw, String platform) {
        Path dir = safeStateDir(slug);
        if (dir == null) return Json.map("ok", false, "message", "非法档案名");
        try {
            raw = raw.trim();
            if ("chaoxing".equals(platform) && !raw.startsWith("[") && !raw.startsWith("{")) {
                Files.createDirectories(dir);
                Files.writeString(dir.resolve("chaoxing_cookies.txt"), raw, StandardCharsets.UTF_8);
                accounts.invalidate(slug);
                return Json.map("ok", true, "count", raw.split(";").length);
            }
            if (raw.toLowerCase().startsWith("cookie:")) raw = raw.substring(7).trim();
            List<Object> arr = new ArrayList<>();
            if (raw.startsWith("[")) {
                for (Object o : Json.arr(Json.parse(raw))) {
                    Map<String, Object> m = Json.obj(o);
                    String name = Json.str(m, "name");
                    if (!name.isEmpty()) arr.add(Json.map("name", name, "value", Json.str(m, "value"),
                            "domain", Json.str(m, "domain", "zhihuishu.com"), "path", Json.str(m, "path", "/")));
                }
            } else if (raw.startsWith("{")) {
                Map<String, Object> m = Json.obj(Json.parse(raw));
                for (var e : m.entrySet()) arr.add(Json.map("name", e.getKey(), "value", str(e.getValue()),
                        "domain", "zhihuishu.com", "path", "/"));
            } else {
                for (String part : raw.replace("\n", ";").split(";")) {
                    String[] kv = part.trim().split("=", 2);
                    if (kv.length == 2 && !kv[0].trim().isEmpty())
                        arr.add(Json.map("name", kv[0].trim(), "value", kv[1].trim(), "domain", "zhihuishu.com", "path", "/"));
                }
            }
            if (arr.isEmpty()) return Json.map("ok", false, "message", "没解析出 cookie");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("cookies.json"), Json.stringify(arr), StandardCharsets.UTF_8);
            accounts.invalidate(slug);
            addLog("ok", slug + "：导入 " + arr.size() + " 条 cookie");
            return Json.map("ok", true, "count", arr.size());
        } catch (Exception e) {
            addLog("err", "导入 cookie 失败：" + e.getClass().getSimpleName() + ": " + e.getMessage());
            return Json.map("ok", false, "message", "导入失败，请检查输入内容");
        }
    }

    private Object saveIcveToken(String slug, String token) {
        Path dir = safeStateDir(slug);
        if (dir == null) return Json.map("ok", false, "message", "非法档案名");
        try {
            token = token.trim();
            if (token.isEmpty()) return Json.map("ok", false, "message", "token 为空");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("session.json"),
                    Json.stringify(Json.map("sso_token", token, "saved_at", System.currentTimeMillis())),
                    StandardCharsets.UTF_8);
            accounts.invalidate(slug);
            return Json.map("ok", true);
        } catch (Exception e) {
            addLog("err", "保存 token 失败：" + e.getClass().getSimpleName() + ": " + e.getMessage());
            return Json.map("ok", false, "message", "保存失败");
        }
    }

    private Object clearLogin(String slug, String platform) {
        Path dir = safeStateDir(slug);
        if (dir == null) return Json.map("ok", false, "message", "非法档案名");
        try {
            String file = switch (platform) {
                case "zhs" -> "cookies.json"; case "icve" -> "session.json";
                case "chaoxing" -> "chaoxing_cookies.txt"; default -> "";
            };
            if (file.isEmpty()) return Json.map("ok", false, "message", "未知平台");
            boolean existed = Files.deleteIfExists(dir.resolve(file));
            accounts.invalidate(slug);
            return Json.map("ok", true, "deleted", existed);
        } catch (Exception e) {
            addLog("err", "清除登录态失败：" + e.getClass().getSimpleName() + ": " + e.getMessage());
            return Json.map("ok", false, "message", "清除失败");
        }
    }

    private boolean isUndone(String state) {
        return state == null || (!state.contains("已完成") && !state.contains("已提交"));
    }

    private static String platName(String p) {
        return switch (p) { case "zhs" -> "智慧树"; case "icve" -> "智慧职教"; case "chaoxing" -> "学习通"; default -> p; };
    }

    private static Object objOr404(Object o) { return o == null ? Json.map("error", "not found") : o; }
    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private Map<String, String> query(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null) return out;
        for (String part : raw.split("&")) {
            String[] kv = part.split("=", 2);
            try { out.put(java.net.URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                    kv.length > 1 ? java.net.URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : ""); }
            catch (Exception ignored) {}
        }
        return out;
    }

    private void send(HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(b); }
    }

    /**
     * 静态资源路径必须是 / 开头的普通路径，且不含 .. 段或反斜杠（Windows 下也是分隔符），
     * 杜绝目录穿越。用解码后的 path 校验，%2e%2e 等编码形式也在这里被拦下。
     */
    static boolean isSafeStaticPath(String path) {
        if (path == null || !path.startsWith("/") || path.contains("\\")) return false;
        for (String seg : path.split("/", -1)) {
            if (seg.equals("..") || seg.equals(".")) return false;
        }
        return true;
    }

    private void serveStatic(HttpExchange ex, String path) throws IOException {
        String p = path.equals("/") ? "/index.html" : path;
        if (!isSafeStaticPath(p)) { send(ex, 404, "Not found"); return; }
        String name = "web" + p;
        // 优先 classpath（jar 打包在 resources/web/）
        byte[] bytes = null;
        try (var in = WebServer.class.getClassLoader().getResourceAsStream(name)) {
            if (in != null) bytes = in.readAllBytes();
        }
        // 兜底：项目源码 resources
        if (bytes == null) {
            Path src = Path.of("src", "main", "resources", name);
            if (Files.exists(src)) bytes = Files.readAllBytes(src);
        }
        if (bytes == null) { send(ex, 404, "Not found"); return; }
        String ct = p.endsWith(".js") ? "application/javascript; charset=utf-8"
                : p.endsWith(".html") ? "text/html; charset=utf-8"
                : p.endsWith(".css") ? "text/css; charset=utf-8" : "application/octet-stream";
        ex.getResponseHeaders().set("Content-Type", ct);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length > 0 ? args[0] : System.getProperty("user.dir"));
        System.setProperty("coursehub.root", root.toAbsolutePath().toString());
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 8090;
        new WebServer(root).start(port);
    }
}
