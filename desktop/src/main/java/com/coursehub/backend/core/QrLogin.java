package com.coursehub.backend.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/**
 * 智慧树扫码登录（每账号独立保存登录态）。
 * 流程：GET login 页拿初始 cookie → getLoginQrImg → 轮询 getLoginQrInfo →
 * status=1 拿 oncePassword → GET login?pwd= → 保存 cookies 到 profiles/<slug>/state/cookies.json
 *
 * 用法：
 *   QrLogin.Session s = mgr.start(slug);        // 拿二维码
 *   QrLogin.Status st = mgr.poll(s.id);         // 前端反复轮询
 */
public final class QrLogin {
    private static final String PASSPORT = "https://passport.zhihuishu.com";
    private static final String Gologin = "https://onlineservice-api.zhihuishu.com/login/gologin";

    public static final class Session {
        public final String id;
        public final String slug;
        public final long created = System.currentTimeMillis();
        public volatile String qrBase64;   // PNG 的 base64（含 data 前缀由调用方加）
        public volatile String state = "waiting"; // waiting/scanned/success/failed/expired
        public volatile String message = "";
        public void setQr(String qr) { this.qrBase64 = qr; }
        public Session(String id, String slug, String qrBase64) {
            this.id = id; this.slug = slug; this.qrBase64 = qrBase64;
        }
        public Map<String, Object> toMap() {
            return Json.map("id", id, "slug", slug, "qr", qrBase64, "state", state, "message", message);
        }
    }

    private final Backend backend;
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();
    /** 追踪每个 session 的登录任务线程，cancel 时中断；执行体在轮询/等待处检查中断。 */
    private final ConcurrentHashMap<String, Thread> workers = new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicLong SESSION_SEQ = new java.util.concurrent.atomic.AtomicLong();
    /** session 超过 30 分钟视为过期，poll 时清理；登录任务本身最多 5 分钟 */
    private static final long SESSION_TTL_MS = 30L * 60 * 1000;
    /** 同时存在的 session 上限：UI 反复点开二维码不能无限堆积线程与内存。 */
    private static final int MAX_SESSIONS = 16;

    public QrLogin(Backend backend) { this.backend = backend; }

    private void cleanExpired() {
        long now = System.currentTimeMillis();
        for (var e : sessions.entrySet()) {
            if (now - e.getValue().created > SESSION_TTL_MS) purge(e.getKey());
        }
    }

    /** 终止并移除一个 session；中断轮询等待，让登录任务尽快退出。 */
    private void purge(String id) {
        Session removed = sessions.remove(id);
        Thread worker = workers.remove(id);
        if (worker != null) worker.interrupt();
        if (removed != null) removed.state = "expired";
    }

    /** 取消登录会话（供 UI 关闭二维码弹窗时调用）；幂等。 */
    public void cancel(String id) {
        if (id == null || id.isEmpty()) return;
        cleanExpired();
        purge(id);
    }

    /** 发起扫码，返回带二维码的 session。 */
    public Session start(String slug) {
        cleanExpired();
        // 达到上限时淘汰最老的会话（先取消其任务），保证 session 数量有界。
        while (sessions.size() >= MAX_SESSIONS) {
            String oldest = null;
            long min = Long.MAX_VALUE;
            for (var e : sessions.entrySet()) {
                if (e.getValue().created < min) { min = e.getValue().created; oldest = e.getKey(); }
            }
            if (oldest == null) break;
            purge(oldest);
        }
        String id = "Q" + SESSION_SEQ.incrementAndGet();
        Session s = new Session(id, slug, "");
        sessions.put(id, s);
        Thread worker = new Thread(() -> {
            try {
                runLogin(s);
            } finally {
                workers.remove(id);
            }
        }, "qr-login-" + id);
        worker.setDaemon(true);
        workers.put(id, worker);
        worker.start();
        // 等二维码就绪（最多 8 秒）
        for (int i = 0; i < 80 && s.qrBase64.isEmpty() && s.state.equals("waiting"); i++) {
            try { Thread.sleep(100); } catch (InterruptedException e) { break; }
        }
        return s;
    }

    public Session poll(String id) {
        cleanExpired();
        return sessions.get(id);
    }

    private void runLogin(Session s) {
        Http http = new Http();
        try {
            // 每轮循环检查中断，cancel 后不再继续轮询（不改变正常轮询节奏）。
            if (Thread.currentThread().isInterrupted()) return;
            // 1) 访问登录页拿初始 cookie
            http.get(PASSPORT + "/login?service=" + Gologin);
            backend.log("info", "扫码登录：已获取初始会话");

            // 2) 拿二维码（封装成可重试）
            String[] token = fetchQr(http, s);
            String qrToken = token[0];

            // 3) 轮询（status=2 过期时重取二维码，最多 5 次）
            boolean scannedNotified = false;
            int retries = 5;
            for (int i = 0; i < 600; i++) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                Http.Resp pr = http.get(PASSPORT + "/qrCodeLogin/getLoginQrInfo?qrToken=" + qrToken);
                Map<String, Object> po = Json.obj(Json.parse(pr.body()));
                int status = Json.num(po, "status", -1);
                switch (status) {
                    case -1 -> { /* 未扫描 */ }
                    case 0 -> {
                        if (!scannedNotified) { scannedNotified = true; s.state = "scanned"; s.message = "已扫码，请在手机确认"; }
                    }
                    case 1 -> {
                        String once = Json.str(po, "oncePassword");
                        // 换票必须手动跟随 302 并每步吸收 Set-Cookie，否则 CASTGC/CASLOGC 丢失
                        String ticketUrl = PASSPORT + "/login?service=" + Gologin
                                + "&pwd=" + java.net.URLEncoder.encode(once, StandardCharsets.UTF_8);
                        Http.Resp loginResp = http.getFollowCookies(ticketUrl, 10);
                        backend.log("dim", "换票 status=" + loginResp.status() + " cookies=" + http.cookies().size());
                        if (http.cookies().isEmpty()) throw new IllegalStateException("登录后没有 cookie");
                        saveCookies(s.slug, http.cookies());
                        s.state = "success";
                        s.message = "登录成功";
                        backend.log("ok", "扫码登录成功：" + s.slug + "（" + http.cookies().size() + " 条 cookie）");
                        return;
                    }
                    case 2 -> {
                        if (retries-- <= 0) { s.state = "expired"; s.message = "二维码过期重试次数已达上限"; return; }
                        backend.log("warn", "二维码过期，重取（剩 " + retries + " 次）");
                        token = fetchQr(http, s);
                        qrToken = token[0];
                        scannedNotified = false;
                        s.state = "waiting"; s.message = "已刷新二维码";
                    }
                    case 3 -> { s.state = "failed"; s.message = "用户取消"; return; }
                    default -> { s.state = "failed"; s.message = "未知状态 " + status; return; }
                }
            }
            s.state = "expired"; s.message = "轮询超时";
        } catch (Exception e) {
            s.state = "failed";
            s.message = e.getClass().getSimpleName() + ": " + e.getMessage();
            backend.log("err", "扫码登录失败：" + s.message);
        }
    }

    /** 取二维码，返回 [qrToken]；图片写入 session 和档案 png。 */
    private String[] fetchQr(Http http, Session s) throws Exception {
        Http.Resp qr = http.get(PASSPORT + "/qrCodeLogin/getLoginQrImg");
        Map<String, Object> qo = Json.obj(Json.parse(qr.body()));
        String qrToken = Json.str(qo, "qrToken");
        String img = Json.str(qo, "img");
        if (img.isEmpty()) throw new IllegalStateException("二维码为空：" + qr.body().substring(0, Math.min(200, qr.body().length())));
        s.setQr(img);
        Path png = backend.profiles().profilesDir().resolve(s.slug).resolve("state").resolve("qrcode.png");
        Files.createDirectories(png.getParent());
        Files.write(png, Base64.getDecoder().decode(img));
        return new String[]{qrToken};
    }

    /** 保存 cookie 到指定档案的 state/cookies.json。 */
    private void saveCookies(String slug, Map<String, String> cookies) {
        try {
            Path dir = backend.profiles().profilesDir().resolve(slug).resolve("state");
            Files.createDirectories(dir);
            List<Object> arr = new ArrayList<>();
            for (var e : cookies.entrySet()) {
                arr.add(Json.map("name", e.getKey(), "value", e.getValue(),
                        "domain", "zhihuishu.com", "path", "/"));
            }
            Files.writeString(dir.resolve("cookies.json"), Json.stringify(arr), StandardCharsets.UTF_8);
            backend.profiles().activate(slug);   // 切到刚登录的账号
        } catch (Exception e) {
            throw new RuntimeException("保存 cookie 失败：" + e.getMessage(), e);
        }
    }
}
