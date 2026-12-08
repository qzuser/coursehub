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
    /** 追踪每个 session 的登录任务线程，cancel 时中断；执行体在轮询等待处检查中断。 */
    private final ConcurrentHashMap<String, Thread> workers = new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicLong SESSION_SEQ = new java.util.concurrent.atomic.AtomicLong();
    private static final long SESSION_TTL_MS = 30L * 60 * 1000;
    /** 同时存在的 session 上限：UI 反复点开二维码不能无限堆积线程与内存。 */
    private static final int MAX_SESSIONS = 16;

    public static final class Session {
        public final String id, slug, platform;
        public final long created = System.currentTimeMillis();
        public volatile String qrBase64 = "", state = "waiting", message = "", nickname = "";
        public Session(String id, String slug, String platform) {
            this.id = id; this.slug = slug; this.platform = platform;
        }
        public Map<String, Object> toMap() {
            return Json.map("id", id, "slug", slug, "platform", platform,
                    "qr", qrBase64, "state", state, "message", message, "nickname", nickname);
        }
    }

    public CxLogin(Backend backend) { this.backend = backend; }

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
            String nick = getNickname(http);
            saveNickname(slug, nick);
            backend.log("ok", "学习通账密登录成功：" + slug + (nick.isEmpty() ? "" : "（" + nick + "）"));
            return Json.map("ok", true, "message", "登录成功", "nickname", nick);
        } catch (Exception e) {
            return Json.map("ok", false, "message", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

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

    /** 发起二维码登录，返回带二维码的 session。 */
    public Session startQr(String slug) {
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
        String id = "CXQ" + SESSION_SEQ.incrementAndGet();
        Session s = new Session(id, slug, "chaoxing");
        sessions.put(id, s);
        Thread worker = new Thread(() -> {
            try {
                runQr(s);
            } finally {
                workers.remove(id);
            }
        }, "cx-qr-" + id);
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

    private void runQr(Session s) {
        Http http = new Http();
        try {
            if (Thread.currentThread().isInterrupted()) return;
            // 1) 登录页拿 uuid + enc
            Http.Resp page = http.get(PASSPORT + "/login?fid=-1&newversion=true&refer=https%3A%2F%2Fi.chaoxing.com");
            String uuid = extractInput(page.body(), "uuid");
            String enc = extractInput(page.body(), "enc");
            if (uuid.isEmpty() || enc.isEmpty()) throw new IllegalStateException("无法获取登录令牌");
            // 2) 二维码图片
            fetchQr(http, s, uuid);
            // 3) 轮询 getauthstatus/v2（3s × 50）
            for (int i = 0; i < 50; i++) {
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                String form = "enc=" + enc(enc) + "&uuid=" + enc(uuid)
                        + "&doubleFactorLogin=0&forbidotherlogin=0";
                Http.Resp r = http.postForm(PASSPORT + "/getauthstatus/v2", form,
                        Map.of("Referer", PASSPORT + "/login"));
                // 真实响应：status/type/nickname 都在顶层，没有 data 包装（登录页 JS 用 data.status/data.type）
                Map<String, Object> d = Json.obj(Json.parse(r.body()));
                if (Json.jbool(d.get("status"))) {
                    // 扫码确认后主动访问 i.chaoxing.com，让服务端在业务域种全 vc3/uf 等鉴权 cookie
                    try {
                        String redirect = str(d.get("url"));
                        if (redirect.isEmpty()) redirect = "https://i.mooc.chaoxing.com/space/index";
                        http.get(redirect);
                        http.get("https://i.chaoxing.com/");
                    } catch (Exception ignored) {}
                    saveCookies(s.slug, http);
                    String nick = getNickname(http);
                    saveNickname(s.slug, nick);
                    s.nickname = nick;
                    backend.log("ok", "学习通扫码登录成功：" + s.slug + " cookie=" + http.cookies().size()
                            + (nick.isEmpty() ? "" : "（" + nick + "）"));
                    s.state = "success"; s.message = "登录成功";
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
        // 图片是二进制，直接按字节读取（复用 http 的 cookie）
        byte[] bytes = fetchBytes(PASSPORT + "/createqr?uuid=" + enc(uuid) + "&fid=-1", http);
        s.qrBase64 = Base64.getEncoder().encodeToString(bytes);
        Path png = backend.profiles().profilesDir().resolve(s.slug).resolve("state").resolve("qrcode_cx.png");
        Files.createDirectories(png.getParent());
        Files.write(png, bytes);
    }

    private byte[] fetchBytes(String url, Http http) throws IOException {
        // 复用 http 的 cookie：用 Http 的 cookieHeader；必须设有限超时防止挂死。
        var req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                .timeout(java.time.Duration.ofSeconds(10))
                .header("User-Agent", "Mozilla/5.0")
                .header("Cookie", http.cookieHeader()).GET().build();
        var client = java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(10)).build();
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

    /** 登录成功后获取账号昵称：上游 get_name() —— accountManage 页 id="messageName" value。 */
    private String getNickname(Http http) {
        try {
            Http.Resp r = http.get(PASSPORT + "/mooc/accountManage");
            if (r.status() == 200) {
                Matcher m = Pattern.compile("id=\"messageName\"\\s+value=\"([^\"]*)\"").matcher(r.body());
                if (m.find()) return m.group(1).trim();
                // 兼容属性顺序颠倒
                m = Pattern.compile("value=\"([^\"]*)\"\\s+id=\"messageName\"").matcher(r.body());
                if (m.find()) return m.group(1).trim();
            }
        } catch (Exception ignored) {}
        return "";
    }

    /** 昵称落盘，刷新页面后仍能显示。 */
    private void saveNickname(String slug, String nick) {
        if (nick == null || nick.isEmpty()) return;
        try {
            Path dir = backend.profiles().profilesDir().resolve(slug).resolve("state");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("chaoxing_nickname.txt"), nick, StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }

    /** 读取已保存的昵称。 */
    public String loadNickname(String slug) {
        try {
            Path p = backend.profiles().profilesDir().resolve(slug).resolve("state").resolve("chaoxing_nickname.txt");
            return Files.exists(p) ? Files.readString(p, StandardCharsets.UTF_8).trim() : "";
        } catch (Exception e) { return ""; }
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
