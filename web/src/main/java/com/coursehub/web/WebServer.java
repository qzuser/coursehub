package com.coursehub.web;

import com.coursehub.backend.core.*;
import com.coursehub.backend.platform.*;
import com.coursehub.web.module.*;
import com.sun.net.httpserver.*;
import java.io.*;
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
    private final List<Map<String, Object>> logs = Collections.synchronizedList(new ArrayList<>());

    public WebServer(Path root) {
        this.root = root;
        Path data = root.resolve("web-data");
        this.backend = new Backend(root, (lvl, msg) -> {
            System.out.printf("[%s] %s%n", lvl.toUpperCase(), msg);
            addLog(lvl, msg);
        });
        this.proxies = new ProxyPool(data.resolve("proxies.json"));
        this.accounts = new AccountManager(root);
        this.queue = new TaskQueue(4);
        this.scheduler = new Scheduler(data.resolve("schedules.json"), queue, this::dispatchSchedule);
        this.qrLogin = new QrLogin(backend);
        this.cxLogin = new CxLogin(backend);
    }

    private void addLog(String level, String msg) {
        logs.add(Json.map("level", level, "message", msg, "time", System.currentTimeMillis()));
        if (logs.size() > 500) logs.remove(0);
    }

    private void dispatchSchedule(String action, Map<String, Object> payload) {
        queue.submit(Json.str(payload, "name", "计划任务"), action, Json.str(payload, "account"),
                task -> { try { executeAction(action, payload, task); }
                          catch (Exception e) { throw new RuntimeException(e); } });
    }

    private Backend backendFor(String slug) {
        return (slug == null || slug.isBlank()) ? backend : accounts.backend(slug);
    }

    private void executeAction(String action, Map<String, Object> p, TaskQueue.Task task) throws Exception {
        String platform = Json.str(p, "platform", "zhs");
        switch (action) {
            case "brush" -> {
                Backend b = backendFor(Json.str(p, "account"));
                List<CourseRow> rows = b.courses(platform, false);
                List<CourseRow> picked = filterCourses(rows, p);
                task.message = "刷课：" + picked.size() + " 门课";
                int[] idx = {0};
                for (CourseRow row : picked) {
                    int ci = ++idx[0];
                    b.brush(platform, List.of(row), (name, pct, detail) -> {
                        task.progress = (int)((ci - 1 + pct/100.0) / Math.max(1, picked.size()) * 100);
                        task.message = name + " " + detail;
                    });
                }
                task.message = "刷课完成 " + picked.size() + " 门";
            }
            case "doHomework" -> {
                Backend b = backendFor(Json.str(p, "account"));
                List<String> keys = new ArrayList<>();
                for (Object k : Json.arr(p.get("keys"))) keys.add(String.valueOf(k));
                task.message = "开始做作业 " + keys.size() + " 项";
                b.doHomework(keys, (name, pct, detail) -> {
                    task.progress = (int) pct; task.message = name + " " + detail;
                });
            }
            default -> throw new IllegalArgumentException("未知动作：" + action);
        }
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

    public void start(int port) throws IOException {
        HttpServer srv = HttpServer.create(new InetSocketAddress(port), 0);
        srv.createContext("/", this::handle);
        srv.setExecutor(Executors.newFixedThreadPool(8));
        srv.start();
        System.out.println("CourseHub Web 服务已启动：http://localhost:" + port);
        System.out.println("API 文档：http://localhost:" + port + "/api/health");
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            Map<String, String> q = query(ex.getRequestURI().getRawQuery());
            Object result;
            if ("GET".equals(method)) result = handleGet(path, q);
            else if ("POST".equals(method)) {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, Object> data = Json.obj(Json.parse(body));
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
            try { send(ex, 500, Json.stringify(Json.map("error", "internal", "message", String.valueOf(e.getMessage())))); }
            catch (Exception ignored) {}
        }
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
                Backend b = backendFor(acc);
                List<String> plats = plat.equals("all") ? List.of("zhs", "icve", "chaoxing") : List.of(plat);
                List<Map<String, Object>> out = new ArrayList<>();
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
                yield Json.map("platform", plat, "count", out.size(), "courses", out);
            }
            case "/api/homework" -> {
                String plat = q.getOrDefault("platform", "all"), acc = q.get("account");
                boolean undone = "1".equals(q.get("only_undone"));
                Backend b = backendFor(acc);
                List<Backend.HomeworkItem> items = plat.equals("all") ? b.homework("") : b.homework(plat);
                List<Map<String, Object>> out = new ArrayList<>();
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
                yield Json.map("count", out.size(), "items", out);
            }
            case "/api/accounts" -> Json.map("items", accounts.list());
            case "/api/accounts/verify" -> {
                try { yield Json.map("items", backend.verifyAllAccounts()); }
                catch (Exception e) { yield Json.map("items", List.of(), "error", e.getMessage()); }
            }
            case "/api/tasks" -> Json.map("items", queue.list(q.get("status")), "stats", queue.stats(), "concurrency", queue.concurrency());
            case "/api/tasks/get" -> objOr404(queue.get(q.get("id")));
            case "/api/proxies" -> Json.map("items", proxies.list(), "stats", proxies.stats());
            case "/api/schedules" -> Json.map("items", scheduler.list());
            case "/api/logs" -> Json.map("logs", new ArrayList<>(logs));
            case "/api/login/poll" -> {
                String plat = q.getOrDefault("platform", "zhs");
                Object s = plat.equals("chaoxing") ? cxLogin.poll(q.get("id")) : qrLogin.poll(q.get("id"));
                if (s == null) yield Json.map("error", "not found");
                yield s instanceof QrLogin.Session qs ? qs.toMap() : ((CxLogin.Session)s).toMap();
            }
            case "/api/qrlogin/poll" -> {
                var s = qrLogin.poll(q.get("id"));
                yield s == null ? Json.map("error", "not found") : s.toMap();
            }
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
                yield plat.equals("chaoxing") ? cxLogin.startQr(slug).toMap() : qrLogin.start(slug).toMap();
            }
            case "/api/login/password" -> cxLogin.loginPassword(Json.str(data, "slug", "default"),
                    Json.str(data, "username"), Json.str(data, "password"));
            case "/api/login/icve/token" -> saveIcveToken(Json.str(data, "slug", "default"), Json.str(data, "token"));
            case "/api/qrlogin/import" -> importCookies(Json.str(data, "slug", "default"),
                    Json.str(data, "text"), Json.str(data, "platform", "zhs"));
            case "/api/qrlogin/clear" -> clearLogin(Json.str(data, "slug", "default"), Json.str(data, "platform", "zhs"));
            case "/api/tasks/submit" -> submitTask(data);
            case "/api/tasks/cancel" -> Json.map("ok", queue.cancel(Json.str(data, "id")));
            case "/api/schedules/create" -> scheduler.create(data);
            case "/api/schedules/remove" -> Json.map("ok", scheduler.remove(Json.str(data, "id")));
            case "/api/schedules/toggle" -> Json.map("ok", scheduler.toggle(Json.str(data, "id"), Boolean.TRUE.equals(data.get("enabled"))));
            case "/api/logs/clear" -> { logs.clear(); yield Json.map("ok", true); }
            default -> Json.map("error", "not found", "path", path);
        };
    }

    private Object submitTask(Map<String, Object> data) {
        String action = Json.str(data, "action"), name = Json.str(data, "name", action);
        TaskQueue.Task t = queue.submit(name, action, Json.str(data, "account"),
                task -> { try { executeAction(action, data, task); }
                          catch (Exception e) { throw new RuntimeException(e); } });
        return Json.map("task_id", t.id, "ok", true);
    }

    private Object importCookies(String slug, String raw, String platform) {
        try {
            raw = raw.trim();
            if ("chaoxing".equals(platform) && !raw.startsWith("[") && !raw.startsWith("{")) {
                Path dir = backend.profiles().profilesDir().resolve(slug).resolve("state");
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
            Path dir = backend.profiles().profilesDir().resolve(slug).resolve("state");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("cookies.json"), Json.stringify(arr), StandardCharsets.UTF_8);
            accounts.invalidate(slug);
            addLog("ok", slug + "：导入 " + arr.size() + " 条 cookie");
            return Json.map("ok", true, "count", arr.size());
        } catch (Exception e) { return Json.map("ok", false, "message", e.getMessage()); }
    }

    private Object saveIcveToken(String slug, String token) {
        try {
            token = token.trim();
            if (token.isEmpty()) return Json.map("ok", false, "message", "token 为空");
            Path dir = backend.profiles().profilesDir().resolve(slug).resolve("state");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("session.json"),
                    Json.stringify(Json.map("sso_token", token, "saved_at", System.currentTimeMillis())),
                    StandardCharsets.UTF_8);
            accounts.invalidate(slug);
            return Json.map("ok", true);
        } catch (Exception e) { return Json.map("ok", false, "message", e.getMessage()); }
    }

    private Object clearLogin(String slug, String platform) {
        try {
            Path dir = backend.profiles().profilesDir().resolve(slug).resolve("state");
            String file = switch (platform) {
                case "zhs" -> "cookies.json"; case "icve" -> "session.json";
                case "chaoxing" -> "chaoxing_cookies.txt"; default -> "";
            };
            if (file.isEmpty()) return Json.map("ok", false, "message", "未知平台");
            boolean existed = Files.deleteIfExists(dir.resolve(file));
            accounts.invalidate(slug);
            return Json.map("ok", true, "deleted", existed);
        } catch (Exception e) { return Json.map("ok", false, "message", e.getMessage()); }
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

    private void serveStatic(HttpExchange ex, String path) throws IOException {
        String p = path.equals("/") ? "/index.html" : path;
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
