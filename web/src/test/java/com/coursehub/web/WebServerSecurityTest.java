package com.coursehub.web;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

/** 安全助手纯函数测试：静态路径穿越与同源校验。 */
public class WebServerSecurityTest {

    @Test
    public void staticPathRejectsTraversalAndBackslash() {
        for (String bad : new String[]{
                "/../secret", "/web/../secret", "/a/../../b", "/a/./b",
                "/web\\..\\secret", "/x\\y", "relative/path", ""}) {
            assertFalse("should reject: " + bad, WebServer.isSafeStaticPath(bad));
        }
        assertTrue(WebServer.isSafeStaticPath("/"));
        assertTrue(WebServer.isSafeStaticPath("/index.html"));
        assertTrue(WebServer.isSafeStaticPath("/web/app.js"));
        assertTrue(WebServer.isSafeStaticPath("/a/b-c_d.css"));
    }

    @Test
    public void originAllowsLocalhostAndRejectsOthers() {
        assertTrue(WebServer.isAllowedOrigin(null, 8090));
        assertTrue(WebServer.isAllowedOrigin("", 8090));
        assertTrue(WebServer.isAllowedOrigin("http://127.0.0.1:8090", 8090));
        assertTrue(WebServer.isAllowedOrigin("http://localhost:8090", 8090));
        assertFalse(WebServer.isAllowedOrigin("http://evil.example:8090", 8090));
        assertFalse(WebServer.isAllowedOrigin("http://127.0.0.1:9999", 8090));
        assertFalse(WebServer.isAllowedOrigin("null", 8090));
        assertFalse(WebServer.isAllowedOrigin("http://localhost", 8090));
    }

    @Test
    public void blockedFetchSiteCoversCrossSiteAndSameSite() {
        assertTrue(WebServer.isBlockedFetchSite(headers("cross-site")));
        assertTrue(WebServer.isBlockedFetchSite(headers("same-site")));
        assertFalse(WebServer.isBlockedFetchSite(headers("same-origin")));
        assertFalse(WebServer.isBlockedFetchSite(headers("none")));
        assertFalse(WebServer.isBlockedFetchSite(new Headers()));
        assertFalse(WebServer.isBlockedFetchSite(headers("")));
    }

    @Test
    public void bodyReadIsBounded() throws Exception {
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/body", ex -> {
            byte[] body = WebServer.readBody(ex);
            byte[] out;
            int code;
            if (body == null) { code = 413; out = "too large".getBytes(StandardCharsets.UTF_8); }
            else { code = 200; out = body; }
            ex.sendResponseHeaders(code, out.length);
            try (var os = ex.getResponseBody()) { os.write(out); }
        });
        srv.start();
        try {
            HttpClient client = HttpClient.newHttpClient();
            URI uri = URI.create("http://127.0.0.1:" + srv.getAddress().getPort() + "/body");
            byte[] small = "{\"x\":1}".getBytes(StandardCharsets.UTF_8);
            HttpResponse<byte[]> ok = client.send(
                    HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.ofByteArray(small)).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertArrayEquals(small, ok.body());

            byte[] tooBig = new byte[1024 * 1024 + 1];
            HttpResponse<byte[]> big = client.send(
                    HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.ofByteArray(tooBig)).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertTrue("超限应返回 413，实际 " + big.statusCode(), big.statusCode() == 413);
        } finally {
            srv.stop(0);
        }
    }

    private static Headers headers(String site) {
        Headers h = new Headers();
        if (site != null) h.set("Sec-Fetch-Site", site);
        return h;
    }
}
