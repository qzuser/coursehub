package com.coursehub.backend.core;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 轻量 HTTP 客户端：带 cookie jar、统一 UA，对应 Python 的 httpx.Client。 */
public final class Http {
    private final HttpClient client;
    private final HttpClient noRedirectClient;
    private final Map<String, String> cookies = new ConcurrentHashMap<>();
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    public Http() {
        this.client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
        this.noRedirectClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    /** 从 cookies.json（list of {name,value,domain,path}）加载。 */
    public void loadCookies(String json) {
        cookies.clear();
        try {
            List<Object> arr = Json.arr(Json.parse(json));
            for (Object o : arr) {
                Map<String, Object> c = Json.obj(o);
                String name = Json.str(c, "name");
                String value = Json.str(c, "value");
                if (!name.isEmpty()) cookies.put(name, value);
            }
        } catch (Exception ignored) {}
    }

    public void setCookie(String name, String value) { cookies.put(name, value); }
    public String cookie(String name) { return cookies.getOrDefault(name, ""); }
    public Map<String, String> cookies() { return cookies; }
    /** 全量 cookie 拼成 "k=v; k=v"（polymas 跨域用，忽略 domain）。 */
    public String cookieHeader() { return cookieHeader(false); }
    private String cookieHeader(boolean force) {
        if (cookies.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        // 并发容器中 entrySet 顺序不稳定；按名字排序保证 header 确定性。
        List<String> names = new ArrayList<>(cookies.keySet());
        java.util.Collections.sort(names);
        for (String name : names) {
            if (!sb.isEmpty()) sb.append("; ");
            sb.append(name).append('=').append(cookies.get(name));
        }
        return sb.toString();
    }

    public record Resp(int status, String body, Map<String, List<String>> headers) {
        public boolean ok() { return status >= 200 && status < 300; }
    }

    public Resp get(String url) throws IOException, InterruptedException {
        return get(url, Map.of());
    }

    /** 不跟随重定向的 GET（CAS SSO 用，需要读 302 的 Location）。 */
    public Resp getNoRedirect(String url) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", UA);
        String ck = cookieHeader(false);
        if (!ck.isEmpty()) b.header("Cookie", ck);
        HttpResponse<String> r = noRedirectClient.send(b.GET().build(),
                HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
        absorbCookies(r.headers().allValues("Set-Cookie"));
        return new Resp(r.statusCode(), r.body(), r.headers().map());
    }

    /** 取响应头里的 Location（SSO ticket）。 */
    public String location(Resp r) {
        java.util.List<String> v = r.headers().get("location");
        return (v == null || v.isEmpty()) ? "" : v.get(0);
    }

    public Resp get(String url, Map<String, String> extraHeaders)
            throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", UA)
                .header("Accept", "application/json, text/plain, */*");
        String ck = cookieHeader();
        if (!ck.isEmpty()) b.header("Cookie", ck);
        extraHeaders.forEach((k, v) -> b.header(k, v));
        HttpResponse<String> r = client.send(b.GET().build(),
                HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
        absorbCookies(r.headers().allValues("Set-Cookie"));
        return new Resp(r.statusCode(), r.body(), r.headers().map());
    }

    /** 手动跟随重定向，每一步都吸收 Set-Cookie（用于 CAS 换票链，中间票不能丢）。 */
    public Resp getFollowCookies(String url, int maxRedirects)
            throws IOException, InterruptedException {
        String cur = url;
        for (int i = 0; i < maxRedirects; i++) {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(cur))
                    .timeout(Duration.ofSeconds(30))
                    .header("User-Agent", UA)
                    .header("Accept", "text/html,application/xhtml+xml,*/*");
            String ck = cookieHeader();
            if (!ck.isEmpty()) b.header("Cookie", ck);
            HttpResponse<String> r = noRedirectClient.send(b.GET().build(),
                    HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
            absorbCookies(r.headers().allValues("Set-Cookie"));
            if (r.statusCode() >= 300 && r.statusCode() < 400) {
                String loc = r.headers().firstValue("location").orElse("");
                if (!loc.isEmpty()) {
                    cur = loc.startsWith("http") ? loc :
                            URI.create(cur).resolve(loc).toString();
                    continue;
                }
            }
            return new Resp(r.statusCode(), r.body(), r.headers().map());
        }
        return new Resp(0, "重定向次数过多", Map.of());
    }

    public Resp postJson(String url, String jsonBody, Map<String, String> extraHeaders)
            throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", UA)
                .header("Content-Type", "application/json;charset=UTF-8")
                .header("Accept", "application/json, text/plain, */*");
        String ck = cookieHeader();
        if (!ck.isEmpty()) b.header("Cookie", ck);
        extraHeaders.forEach((k, v) -> b.header(k, v));
        HttpResponse<String> r = client.send(
                b.POST(HttpRequest.BodyPublishers.ofString(jsonBody, java.nio.charset.StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
        absorbCookies(r.headers().allValues("Set-Cookie"));
        return new Resp(r.statusCode(), r.body(), r.headers().map());
    }

    public Resp postForm(String url, String formBody, Map<String, String> extraHeaders)
            throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", UA)
                .header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
        String ck = cookieHeader();
        if (!ck.isEmpty()) b.header("Cookie", ck);
        extraHeaders.forEach((k, v) -> b.header(k, v));
        HttpResponse<String> r = client.send(
                b.POST(HttpRequest.BodyPublishers.ofString(formBody, java.nio.charset.StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
        absorbCookies(r.headers().allValues("Set-Cookie"));
        return new Resp(r.statusCode(), r.body(), r.headers().map());
    }

    private void absorbCookies(List<String> setCookies) {
        for (String sc : setCookies) {
            String first = sc.split(";", 2)[0];
            int eq = first.indexOf('=');
            if (eq > 0) cookies.put(first.substring(0, eq).trim(), first.substring(eq + 1).trim());
        }
    }
}
