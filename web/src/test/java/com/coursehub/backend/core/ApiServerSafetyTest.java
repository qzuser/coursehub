package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** 遗留 ApiServer：id 日志游标、POST 体上限、500 脱敏、无通配 CORS。 */
public class ApiServerSafetyTest {

    @Test
    public void readBodyCapsAtOneMiB() throws Exception {
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/body", ex -> reply(ex, ApiServer.readBody(ex) == null ? 413 : 200));
        srv.start();
        try {
            HttpClient c = HttpClient.newHttpClient();
            URI uri = URI.create("http://127.0.0.1:" + srv.getAddress().getPort() + "/body");
            byte[] small = "{}".getBytes(StandardCharsets.UTF_8);
            assertEquals(200, c.send(HttpRequest.newBuilder(uri)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(small)).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            byte[] big = new byte[ApiServer.MAX_BODY_BYTES + 1];
            assertEquals(413, c.send(HttpRequest.newBuilder(uri)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(big)).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
        } finally {
            srv.stop(0);
        }
    }

    @Test
    public void logsUseMonotonicIdsAndGenericErrors() throws Exception {
        Path root = Files.createTempDirectory("api-server-test");
        Backend b = new Backend(root, null);
        ApiServer api = new ApiServer(b);
        // 端口 0 由 OS 分配；从服务端读取实际绑定端口。
        api.start(0);
        try {
            URI base = URI.create("http://127.0.0.1:" + api.port());
            HttpClient c = HttpClient.newHttpClient();

            // 起点：start() 自身写了一条启动日志，记录其后的游标。
            Map<String, Object> before = json(c, base.resolve("api/logs"));
            long baseCursor = ((Number) before.get("next")).longValue();

            b.log("info", "first");
            b.log("err", "second");
            Map<String, Object> page1 = json(c, base.resolve("api/logs?since=" + baseCursor));
            assertEquals(200, (int) page1.get("__status"));
            @SuppressWarnings("unchecked") List<Map<String, Object>> l1 =
                    (List<Map<String, Object>>) page1.get("logs");
            assertEquals(2, l1.size());
            assertTrue(l1.get(0).containsKey("id"));
            assertTrue(l1.get(0).containsKey("level"));
            assertTrue(l1.get(0).containsKey("message"));
            assertTrue(l1.get(0).containsKey("time"));
            long max = ((Number) l1.get(1).get("id")).longValue();
            assertTrue(max > ((Number) l1.get(0).get("id")).longValue());
            assertEquals(max, ((Number) page1.get("next")).longValue());

            b.log("info", "third");
            Map<String, Object> page2 = json(c, base.resolve("api/logs?since=" + max));
            @SuppressWarnings("unchecked") List<Map<String, Object>> l2 =
                    (List<Map<String, Object>>) page2.get("logs");
            assertEquals(1, l2.size());
            assertEquals("third", l2.get(0).get("message"));
            assertEquals(((Number) l2.get(0).get("id")).longValue(),
                    ((Number) page2.get("next")).longValue());

            // 过去的 since 不应因日志淘汰后的下标位移而漏条目。
            Map<String, Object> page3 = json(c, base.resolve("api/logs?since=" + max));
            assertEquals(1, ((java.util.List<?>) page3.get("logs")).size());

            // 无通配 CORS 头；500 只回显通用错误（未知平台触发异常）。
            assertNull(page1.get("__cors"));
            HttpResponse<String> bad = c.send(HttpRequest.newBuilder(
                    base.resolve("api/courses?platform=unknown"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(500, bad.statusCode());
            assertTrue(bad.body(), bad.body().contains("\"internal\""));
            assertFalse(bad.body().contains("Exception"));
            assertFalse(bad.body().contains("未知平台"));
        } finally {
            api.stop();
        }
    }

    private static Map<String, Object> json(HttpClient c, URI uri) throws Exception {
        HttpResponse<String> r = c.send(HttpRequest.newBuilder(uri).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        @SuppressWarnings("unchecked") Map<String, Object> m =
                (Map<String, Object>) Json.parse(r.body());
        m.put("__status", r.statusCode());
        m.put("__cors", r.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
        return m;
    }

    private static void reply(HttpExchange ex, int code) throws IOException {
        ex.sendResponseHeaders(code, -1);
        ex.close();
    }
}
