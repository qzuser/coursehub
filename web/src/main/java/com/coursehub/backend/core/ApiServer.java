package com.coursehub.backend.core;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * 本地 REST API（零第三方依赖，JDK 自带 com.sun.net.httpserver）。
 * 把 Backend 的能力暴露给任意外部程序（浏览器 / 脚本 / 其他语言）。
 *
 * 启动：ApiServer.start(backend, 8765)
 */
public final class ApiServer {
    private final Backend backend;
    private HttpServer server;
    /** POST 请求体上限（1 MiB）；正常负载远小于此值，防止超大 body 打爆内存。 */
    static final int MAX_BODY_BYTES = 1024 * 1024;

    public ApiServer(Backend backend) {
        this.backend = backend;
    }

    public void start(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/api/", this::route);
        // 固定线程池 + 守护线程：避免无界 newCachedThreadPool，进程退出时也不残留线程。
        server.setExecutor(Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "api-http");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        backend.log("info", "REST API 已启动 http://127.0.0.1:" + port);
    }

    /** 实际绑定的端口（start 后有效；port=0 时为 OS 分配值）。 */
    public int port() { return server == null ? -1 : server.getAddress().getPort(); }

    public void stop() {
        if (server != null) server.stop(0);
    }

    private void route(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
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
                if (raw == null) { send(ex, 413, map("error", "payload too large")); return; }
                String body = new String(raw, StandardCharsets.UTF_8);
                Map<String, Object> data = Json.obj(Json.parse(body));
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
                // 细节只写服务端日志，响应不回显异常信息。
                send(ex, 500, map("error", "internal"));
            } catch (Exception ignored) {}
        } finally {
            ex.close();
        }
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
            if (e.id() <= since) continue;   // 单调 id 游标：不受日志淘汰导致的下标位移影响
            arr.add(map("id", e.id(), "level", e.level(), "message", e.message(), "time", e.time()));
            if (e.id() > next) next = e.id();
        }
        send(ex, 200, map("logs", arr, "next", next));
    }

    private void apiSwitchProfile(HttpExchange ex, Map<String, Object> data) throws IOException {
        String slug = Json.str(data, "slug");
        if (slug.isEmpty()) { send(ex, 400, map("error", "slug required")); return; }
        backend.switchProfile(slug);
        send(ex, 200, map("ok", true, "current", slug));
    }

    private void apiCreateProfile(HttpExchange ex, Map<String, Object> data) throws IOException {
        String name = Json.str(data, "name");
        if (name.isEmpty()) { send(ex, 400, map("error", "name required")); return; }
        var p = backend.createProfile(name);
        send(ex, 200, map("ok", true, "slug", p.slug()));
    }

    private void apiBrush(HttpExchange ex, Map<String, Object> data) throws IOException {
        String platform = Json.str(data, "platform");
        if (platform.isEmpty()) platform = "zhs";
        JSONArray keys = new JSONArray(data.get("keys"));
        boolean deep = Boolean.TRUE.equals(data.get("deep"));
        String plat = platform;
        final JSONArray fkeys = keys;
        new Thread(() -> {
            try {
                List<CourseRow> all = backend.courses(plat, deep);
                List<CourseRow> picked = new ArrayList<>();
                for (CourseRow r : all) {
                    if (fkeys.isEmpty() || fkeys.contains(r.key())) picked.add(r);
                }
                backend.brush(plat, picked, (name, pct, detail) ->
                        backend.log("info", "[" + name + "] " + (int) pct + "% " + detail));
                backend.log("ok", plat + " 刷课任务结束");
            } catch (Exception e) {
                backend.log("err", "刷课失败：" + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }, "api-brush").start();
        send(ex, 200, map("started", true, "platform", plat));
    }

    private void apiHomeworkRun(HttpExchange ex, Map<String, Object> data) throws IOException {
        JSONArray keys = new JSONArray(data.get("keys"));
        final JSONArray fkeys = keys;
        new Thread(() -> {
            backend.doHomework(fkeys.strings(), (name, pct, detail) ->
                    backend.log("info", "[" + name + "] " + (int) pct + "% " + detail));
        }, "api-homework").start();
        send(ex, 200, map("started", true, "count", keys.size()));
    }

    // ---------- helpers ----------

    /** 读取请求体，最多 MAX_BODY_BYTES 字节；超限返回 null（由调用方回 413）。 */
    static byte[] readBody(HttpExchange ex) throws IOException {
        byte[] raw = ex.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        return raw.length > MAX_BODY_BYTES ? null : raw;
    }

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

    private void send(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] body = Json.stringify(payload).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        // 仅绑定 127.0.0.1，不再设置通配 CORS 响应头。
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(body); }
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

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
