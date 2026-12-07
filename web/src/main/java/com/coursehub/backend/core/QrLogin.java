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
    /** session 超过 30 分钟视为过期，poll/start 时清理；最多保留 32 个。 */
    private static final long SESSION_TTL_MS = 30L * 60 * 1000;
    private static final int MAX_SESSIONS = 32;
    private final ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "qr-login-worker");
        t.setDaemon(true);
        return t;
    });

    public QrLogin(Backend backend) { this.backend = backend; }

    private void cleanExpired() {
        long now = System.currentTimeMillis();
        for (var e : sessions.entrySet()) {
            if (now - e.getValue().created > SESSION_TTL_MS) sessions.remove(e.getKey(), e.getValue());
        }
    }

    /** 发起扫码，返回带二维码的 session。 */
    public Session start(String slug) {
        String id = "Q" + System.currentTimeMillis() + "-" + (int)(Math.random()*1000);
        Session s = new Session(id, slug, "");
        cleanExpired();
        if (sessions.size() >= MAX_SESSIONS) {
            // 超上限时先淘汰最老的一个，避免无界增长
            sessions.entrySet().stream()
                    .min(Comparator.comparingLong(e -> e.getValue().created))
                    .ifPresent(e -> sessions.remove(e.getKey()));
        }
        sessions.put(id, s);
        pool.execute(() -> runLogin(s));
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

    /** 会话被淘汰/过期后，后台轮询任务应立即退出，避免占用线程池队列。 */
    private boolean isActive(Session s) { return sessions.get(s.id) == s; }

    private void runLogin(Session s) {
        Http http = new Http();
        try {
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
                if (!isActive(s)) return;  // 会话已被淘汰/TTL 清理，停止后台轮询
                Thread.sleep(500);
                if (!isActive(s)) return;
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
