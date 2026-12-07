package com.coursehub.backend.core;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 学习通登录：账号密码 + 二维码，登录态保存到指定档案的 chaoxing_cookies.txt。
 * 密码加密 AES-128-CBC key=iv="u2oh6Vu^HWe4_AES"。
 */
public final class CxLogin {
    private static final String PASSPORT = "https://passport2.chaoxing.com";
    private static final String AES_KEY = "u2oh6Vu^HWe4_AES";
    private final Backend backend;
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();
    private static final long SESSION_TTL_MS = 30L * 60 * 1000;
    private static final int MAX_SESSIONS = 32;
    private final ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "cx-qr-worker");
        t.setDaemon(true);
        return t;
    });

    public static final class Session {
        public final String id, slug, platform;
        public final long created = System.currentTimeMillis();
        public volatile String qrBase64 = "", state = "waiting", message = "";
        public Session(String id, String slug, String platform) {
            this.id = id; this.slug = slug; this.platform = platform;
        }
        public Map<String, Object> toMap() {
            return Json.map("id", id, "slug", slug, "platform", platform,
                    "qr", qrBase64, "state", state, "message", message);
        }
    }

    public CxLogin(Backend backend) { this.backend = backend; }

    private void cleanExpired() {
        long now = System.currentTimeMillis();
        for (var e : sessions.entrySet()) {
            if (now - e.getValue().created > SESSION_TTL_MS) sessions.remove(e.getKey(), e.getValue());
        }
    }

    /** 账号密码登录，返回 {ok, message}。 */
    public Map<String, Object> loginPassword(String slug, String username, String password) {
        try {
            if (username.isBlank() || password.isBlank())
                return Json.map("ok", false, "message", "账号或密码为空");
            Http http = new Http();
            String uname = aesEncrypt(username.trim());
            String pwd = aesEncrypt(password.trim());
            String body = "fid=-1&uname=" + enc(uname) + "&password=" + enc(pwd)
                    + "&refer=https%3A%2F%2Fi.chaoxing.com&t=true&forbidotherlogin=0"
                    + "&validate=&doubleFactorLogin=0&independentId=0";
            Http.Resp r = http.postForm(PASSPORT + "/fanyalogin", body,
                    Map.of("Referer", PASSPORT + "/login?fid=-1&newversion=true&refer=https%3A%2F%2Fi.chaoxing.com"));
            Map<String, Object> o = Json.obj(Json.parse(r.body()));
            boolean ok = Boolean.TRUE.equals(o.get("status"));
            if (!ok) return Json.map("ok", false, "message", str(o.get("msg2")));
            saveCookies(slug, http);
            backend.log("ok", "学习通账密登录成功：" + slug);
            return Json.map("ok", true, "message", "登录成功");
        } catch (Exception e) {
            return Json.map("ok", false, "message", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** 发起二维码登录，返回带二维码的 session。 */
    public Session startQr(String slug) {
        String id = "CXQ" + System.currentTimeMillis() + "-" + (int)(Math.random()*1000);
        Session s = new Session(id, slug, "chaoxing");
        cleanExpired();
        if (sessions.size() >= MAX_SESSIONS) {
            sessions.entrySet().stream()
                    .min(Comparator.comparingLong(e -> e.getValue().created))
                    .ifPresent(e -> sessions.remove(e.getKey()));
        }
        sessions.put(id, s);
        pool.execute(() -> runQr(s));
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

    private void runQr(Session s) {
        Http http = new Http();
        try {
            // 1) 登录页拿 uuid + enc
            Http.Resp page = http.get(PASSPORT + "/login?fid=-1&newversion=true&refer=https%3A%2F%2Fi.chaoxing.com");
            String uuid = extractInput(page.body(), "uuid");
            String enc = extractInput(page.body(), "enc");
            if (uuid.isEmpty() || enc.isEmpty()) throw new IllegalStateException("无法获取登录令牌");
            // 2) 二维码图片
            fetchQr(http, s, uuid);
            // 3) 轮询 getauthstatus/v2（3s × 50）
            for (int i = 0; i < 50; i++) {
                if (!isActive(s)) return;  // 会话已被淘汰/TTL 清理，停止后台轮询
                Thread.sleep(3000);
                if (!isActive(s)) return;
                String form = "enc=" + enc(enc) + "&uuid=" + enc(uuid)
                        + "&doubleFactorLogin=0&forbidotherlogin=0";
                Http.Resp r = http.postForm(PASSPORT + "/getauthstatus/v2", form,
                        Map.of("Referer", PASSPORT + "/login"));
                Map<String, Object> root = Json.obj(Json.parse(r.body()));
                Map<String, Object> d = Json.obj(root.get("data"));
                if (Boolean.TRUE.equals(d.get("status"))) {
                    saveCookies(s.slug, http);
                    s.state = "success"; s.message = "登录成功";
                    backend.log("ok", "学习通扫码登录成功：" + s.slug);
                    return;
                }
                int type = Json.num(d, "type", 0);
                switch (type) {
                    case 4 -> { s.state = "scanned"; s.message = "已扫码，请在手机确认"; }
                    case 6 -> { s.state = "expired"; s.message = "已取消"; return; }
                    case 7 -> { s.message = str(d.get("mes")); }
                    case 2 -> {
                        // 刷新二维码
                        Http.Resp rr = http.postForm(PASSPORT + "/refreshQRCode", "", Map.of());
                        Map<String, Object> ro = Json.obj(Json.parse(rr.body()));
                        uuid = str(ro.get("uuid")); enc = str(ro.get("enc"));
                        if (uuid.isEmpty()) { s.state = "expired"; s.message = "二维码失效"; return; }
                        fetchQr(http, s, uuid);
                        s.state = "waiting"; s.message = "已刷新二维码";
                    }
                    default -> { /* 继续轮询 */ }
                }
            }
            s.state = "expired"; s.message = "二维码超时";
        } catch (Exception e) {
            s.state = "failed"; s.message = e.getClass().getSimpleName() + ": " + e.getMessage();
            backend.log("err", "学习通扫码失败：" + s.message);
        }
    }

    private void fetchQr(Http http, Session s, String uuid) throws Exception {
        Http.Resp img = http.get(PASSPORT + "/createqr?uuid=" + enc(uuid) + "&fid=-1");
        if (img.status() == 200 && img.body() != null) {
            // 图片是二进制，Http 返回 String 会乱码——改用直接读字节
            byte[] bytes = fetchBytes(PASSPORT + "/createqr?uuid=" + enc(uuid) + "&fid=-1", http);
            s.qrBase64 = Base64.getEncoder().encodeToString(bytes);
            Path png = backend.profiles().profilesDir().resolve(s.slug).resolve("state").resolve("qrcode_cx.png");
            Files.createDirectories(png.getParent());
            Files.write(png, bytes);
        }
    }

    private byte[] fetchBytes(String url, Http http) throws IOException {
        // 复用 http 的 cookie：用 Http 的 cookieHeader
        var req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                .header("User-Agent", "Mozilla/5.0")
                .header("Cookie", http.cookieHeader()).GET().build();
        var client = java.net.http.HttpClient.newHttpClient();
        try {
            var resp = client.send(req, java.net.http.HttpResponse.BodyHandlers.ofByteArray());
            return resp.body();
        } catch (InterruptedException e) { throw new IOException(e); }
    }

    private static String extractInput(String html, String id) {
        // 兼容 value="..." id="uuid" 和 id="uuid" value="..." 两种顺序
        Matcher m = Pattern.compile("value=\"([^\"]+)\"\\s+id=\"" + Pattern.quote(id) + "\"").matcher(html);
        if (m.find()) return m.group(1);
        m = Pattern.compile("id=\"" + Pattern.quote(id) + "\"\\s+value=\"([^\"]+)\"").matcher(html);
        return m.find() ? m.group(1) : "";
    }

    private void saveCookies(String slug, Http http) throws Exception {
        Path dir = backend.profiles().profilesDir().resolve(slug).resolve("state");
        Files.createDirectories(dir);
        StringBuilder sb = new StringBuilder();
        for (var e : http.cookies().entrySet()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        Files.writeString(dir.resolve("chaoxing_cookies.txt"), sb.toString(), StandardCharsets.UTF_8);
        backend.profiles().activate(slug);
    }

    private static String aesEncrypt(String plain) {
        try {
            byte[] key = AES_KEY.getBytes(StandardCharsets.UTF_8);
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(javax.crypto.Cipher.ENCRYPT_MODE,
                    new javax.crypto.spec.SecretKeySpec(key, "AES"),
                    new javax.crypto.spec.IvParameterSpec(key));
            return Base64.getEncoder().encodeToString(c.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new RuntimeException("AES 加密失败", e); }
    }

    private static String enc(String s) {
        return java.net.URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }
    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
