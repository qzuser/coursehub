package com.coursehub.backend.core;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 本地 REST API（零第三方依赖，JDK 自带 com.sun.net.httpserver）。
 * 把 Backend 的能力暴露给任意外部程序（浏览器 / 脚本 / 其他语言）。
 *
 * 启动：ApiServer.start(backend, 8765)
 */
public final class ApiServer {
    /** 请求体上限，防止本地客户端无限 POST 把内存吃光。 */
    private static final int MAX_BODY_BYTES = 1 << 20;
    private final Backend backend;
    private HttpServer server;
    private ExecutorService httpPool;
    private final ExecutorService taskPool;
    /** 在途异步任务，stop() 时统一取消，避免进程残留。 */
    private final Set<Thread> asyncTasks = ConcurrentHashMap.newKeySet();
    /** 服务绑定的回环端口，供 Origin 校验复用。 */
    private volatile int port;

    public ApiServer(Backend backend) {
        this.backend = backend;
        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "api-task");
            t.setDaemon(true);
            return t;
        };
        this.taskPool = Executors.newFixedThreadPool(2, tf);
    }

    public void start(int port) throws IOException {
        this.port = port;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/api/", this::route);
        httpPool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "api-http");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(httpPool);
        server.start();
        backend.log("info", "REST API 已启动 http://127.0.0.1:" + port);
    }

    public void stop() {
        if (server != null) server.stop(0);
        if (httpPool != null) httpPool.shutdownNow();
        for (Thread t : asyncTasks) t.interrupt();
        asyncTasks.clear();
        taskPool.shutdownNow();
    }

    /** 回环请求头：Host 必须是本机地址；Sec-Fetch-Site 为跨站时拒绝（DNS rebinding / CSRF）。 */
    private boolean localRequest(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        if (host != null && !host.isEmpty()) {
            String h = host.trim();
            int portAt = h.lastIndexOf(':');
            if (portAt > 0 && h.indexOf(']') < portAt) h = h.substring(0, portAt);
            h = h.replaceAll("^\\[|\\]$", "");
            if (!"127.0.0.1".equalsIgnoreCase(h) && !"localhost".equalsIgnoreCase(h)
                    && !"::1".equalsIgnoreCase(h)) return false;
        }
        String site = ex.getRequestHeaders().getFirst("Sec-Fetch-Site");
        if (site != null && !site.isBlank()
                && !"same-origin".equalsIgnoreCase(site) && !"none".equalsIgnoreCase(site)) return false;
        return true;
    }

    private void route(HttpExchange ex) throws IOException {
        try {
            if (!localRequest(ex)) {
                send(ex, 403, map("error", "forbidden origin"));
                return;
            }
            if (!allowedOrigin(ex)) {
                send(ex, 403, map("error", "forbidden origin"));
                return;
            }
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            if ("POST".equals(method) && !validJsonContentType(ex)) {
                send(ex, 415, map("error", "Content-Type must be application/json"));
                return;
            }
            Map<String, String> q = query(ex);
            if ("GET".equals(method)) {
                switch (path) {
                    case "/api/health" -> send(ex, 200, map("ok", true, "service", "CourseHub API"));
                    case "/api/status" -> apiStatus(ex);
                    case "/api/courses" -> apiCourses(ex, q);
                    case "/api/homework" -> apiHomework(ex, q);
                    case "/api/profiles" -> apiProfiles(ex);
                    case "/api/logs" -> apiLogs(ex, q);
                    default -> send(ex, 404, map("error", "not found", "path", path));
                }
            } else if ("POST".equals(method)) {
                byte[] raw = readBody(ex);
                if (raw == null) {
                    send(ex, 413, map("error", "request body too large"));
                    return;
                }
                Map<String, Object> data = Json.obj(Json.parse(new String(raw, StandardCharsets.UTF_8)));
                switch (path) {
                    case "/api/profile/switch" -> apiSwitchProfile(ex, data);
                    case "/api/profile/create" -> apiCreateProfile(ex, data);
                    case "/api/brush" -> apiBrush(ex, data);
                    case "/api/homework/run" -> apiHomeworkRun(ex, data);
                    default -> send(ex, 404, map("error", "not found", "path", path));
                }
            } else {
                send(ex, 405, map("error", "method not allowed"));
            }
        } catch (Exception e) {
            backend.log("err", "API " + ex.getRequestMethod() + " " + ex.getRequestURI().getPath()
                    + "：" + e.getClass().getSimpleName() + ": " + e.getMessage());
            try {
                send(ex, 500, map("error", sanitizedErrorMessage(e)));
            } catch (Exception ignored) {}
        } finally {
            ex.close();
        }
    }

    /** POST 统一要求 application/json；非 POST 不强校验（与既有行为一致）。 */
    private boolean validJsonContentType(HttpExchange ex) {
        String ct = ex.getRequestHeaders().getFirst("Content-Type");
        return ct != null && ct.toLowerCase(java.util.Locale.ROOT).startsWith("application/json");
    }

    /** 有界读取请求体：超过上限返回 null（由调用方回 413），逐块读避免一次性分配过大。 */
    private static byte[] readBody(HttpExchange ex) throws IOException {
        var in = ex.getRequestBody();
        byte[] buf = new byte[8192];
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > MAX_BODY_BYTES) return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private void apiStatus(HttpExchange ex) throws IOException {
        var st = backend.loginStatus();
        Map<String, Object> platforms = new LinkedHashMap<>();
        platforms.put("zhs", map("label", "智慧树", "logged_in", st.zhs()));
        platforms.put("icve", map("label", "智慧职教", "logged_in", st.icve()));
        platforms.put("chaoxing", map("label", "学习通", "logged_in", st.chaoxing()));
        send(ex, 200, map("platforms", platforms, "profile", backend.currentProfile()));
    }

    private void apiCourses(HttpExchange ex, Map<String, String> q) throws Exception {
        String platform = q.getOrDefault("platform", "zhs");
        boolean deep = "1".equals(q.get("deep")) || "true".equalsIgnoreCase(q.get("deep"));
        List<CourseRow> rows = backend.courses(platform, deep);
        List<Object> arr = new ArrayList<>();
        for (CourseRow r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("platform", r.platform());
            m.put("key", r.key());
            m.put("name", r.name());
            m.put("total", r.total());
            m.put("done", r.done());
            m.put("pct", round(r.pct(), 1));
            m.put("status", r.status());
            m.put("brushable", r.brushable());
            m.put("extra", r.extra());
            arr.add(m);
        }
        send(ex, 200, map("platform", platform, "deep", deep, "courses", arr));
    }

    private void apiHomework(HttpExchange ex, Map<String, String> q) throws IOException {
        String platform = q.getOrDefault("platform", "");
        List<Backend.HomeworkItem> items = backend.homework(platform);
        List<Object> arr = new ArrayList<>();
        for (var h : items) {
            arr.add(map("platform", h.platform(), "course", h.course(), "name", h.name(),
                    "state", h.state(), "course_index", h.courseIndex(), "key", h.key()));
        }
        send(ex, 200, map("count", items.size(), "items", arr));
    }

    private void apiProfiles(HttpExchange ex) throws IOException {
        List<Object> arr = new ArrayList<>();
        for (String[] p : backend.listProfiles()) {
            arr.add(map("slug", p[0], "name", p[1], "created", p[2]));
        }
        send(ex, 200, map("current", backend.currentProfile(), "profiles", arr));
    }

    private void apiLogs(HttpExchange ex, Map<String, String> q) throws IOException {
        long since = parseLong(q.get("since"), 0);
        List<Backend.LogEntry> all = backend.logs();
        List<Object> arr = new ArrayList<>();
        long next = since;
        for (var e : all) {
            if (e.id() > since) {
                arr.add(map("level", e.level(), "message", e.message(), "time", e.time()));
                // 并发插入时列表顺序不保证 id 递增，游标必须取最大值，避免重复投递。
                next = Math.max(next, e.id());
            }
        }
        send(ex, 200, map("logs", arr, "next", next));
    }

    private void apiSwitchProfile(HttpExchange ex, Map<String, Object> data) throws IOException {
        String slug = Json.str(data, "slug");
        if (slug.isEmpty() || !Profiles.isValidSlug(slug)) {
            send(ex, 400, map("error", "invalid slug"));
            return;
        }
        backend.switchProfile(slug);
        send(ex, 200, map("ok", true, "current", slug));
    }

    private void apiCreateProfile(HttpExchange ex, Map<String, Object> data) throws IOException {
        String name = Json.str(data, "name");
        if (name.isEmpty()) { send(ex, 400, map("error", "name required")); return; }
        var p = backend.createProfile(name);
        send(ex, 200, map("ok", true, "slug", p.slug()));
    }

    /** 允许抛出受检异常的异步任务体。 */
    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private void submitAsync(String name, ThrowingRunnable work) {
        Thread t = new Thread(() -> {
            try {
                work.run();
            } catch (Exception e) {
                backend.log("err", name + "失败：" + e.getClass().getSimpleName() + ": " + e.getMessage());
            } finally {
                asyncTasks.remove(Thread.currentThread());
            }
        }, name);
        asyncTasks.add(t);
        try {
            taskPool.execute(t);
        } catch (RuntimeException e) {
            asyncTasks.remove(t);
            throw e;
        }
    }

    private void apiBrush(HttpExchange ex, Map<String, Object> data) throws IOException {
        String platform = Json.str(data, "platform");
        if (platform.isEmpty()) platform = "zhs";
        JSONArray keys = new JSONArray(data.get("keys"));
        boolean deep = Boolean.TRUE.equals(data.get("deep"));
        String plat = platform;
        final JSONArray fkeys = keys;
        submitAsync("api-brush", () -> {
            List<CourseRow> all = backend.courses(plat, deep);
            List<CourseRow> picked = new ArrayList<>();
            for (CourseRow r : all) {
                if (fkeys.isEmpty() || fkeys.contains(r.key())) picked.add(r);
            }
            backend.brush(plat, picked, (name, pct, detail) ->
                    backend.log("info", "[" + name + "] " + (int) pct + "% " + detail));
            backend.log("ok", plat + " 刷课任务结束");
        });
        send(ex, 200, map("started", true, "platform", plat));
    }

    private void apiHomeworkRun(HttpExchange ex, Map<String, Object> data) throws IOException {
        JSONArray keys = new JSONArray(data.get("keys"));
        final JSONArray fkeys = keys;
        submitAsync("api-homework", () ->
                backend.doHomework(fkeys.strings(), (name, pct, detail) ->
                        backend.log("info", "[" + name + "] " + (int) pct + "% " + detail)));
        send(ex, 200, map("started", true, "count", keys.size()));
    }

    // ---------- helpers ----------

    private Map<String, String> query(HttpExchange ex) {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = ex.getRequestURI().getQuery();
        if (raw == null) return out;
        for (String pair : raw.split("&")) {
            String[] kv = pair.split("=", 2);
            out.put(java.net.URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                    kv.length > 1 ? java.net.URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
        }
        return out;
    }

    /** Origin 头存在时必须精确匹配绑定的回环端口；缺省放行本地非浏览器客户端；"null" 拒绝。 */
    private boolean allowedOrigin(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin == null || origin.isEmpty()) return true;
        try {
            URI u = URI.create(origin);
            if (!"http".equalsIgnoreCase(u.getScheme())) return false;
            String host = u.getHost();
            if (!"127.0.0.1".equals(host) && !"localhost".equalsIgnoreCase(host)) return false;
            return u.getPort() == port;
        } catch (Exception e) {
            return false;
        }
    }

    private void send(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] body = Json.stringify(payload).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (allowedOrigin(ex) && origin != null && !origin.isEmpty()) {
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
            ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
            ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
        }
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(body); }
    }

    /** 500 响应统一脱敏：只回固定文案，不泄露异常类型/消息（细节仅写日志）。 */
    static String sanitizedErrorMessage(Exception e) {
        return "internal server error";
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    private static long parseLong(String s, long def) {
        try { return Long.parseLong(s); } catch (Exception e) { return def; }
    }
    private static double round(double v, int digits) {
        double p = Math.pow(10, digits);
        return Math.round(v * p) / p;
    }

    /** 轻量 JSON 数组读取（支持 List 或逗号分隔字符串）。 */
    static final class JSONArray {
        private final List<String> vals = new ArrayList<>();
        JSONArray(Object o) {
            if (o instanceof List<?> l) {
                for (Object x : l) vals.add(String.valueOf(x));
            } else if (o instanceof String s && !s.isEmpty()) {
                for (String p : s.split(",")) vals.add(p.trim());
            }
        }
        boolean isEmpty() { return vals.isEmpty(); }
        boolean contains(String v) { return vals.contains(v); }
        int size() { return vals.size(); }
        List<String> strings() { return vals; }
    }
}
