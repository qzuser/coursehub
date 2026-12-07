package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.After;
import org.junit.Test;

/** ApiServer 的 Host/Sec-Fetch-Site 校验、有界请求体与脱敏 500。 */
public class ApiServerSecurityTest {
    private ApiServer api;

    @After
    public void tearDown() {
        if (api != null) api.stop();
    }

    private static int freePort() throws IOException {
        try (var probe = new java.net.ServerSocket(0)) {
            return probe.getLocalPort();
        }
    }

    private HttpResponse<String> get(int port, String path, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(3));
        for (int i = 0; i + 1 < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        return HttpClient.newHttpClient().send(b.GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    public void rejectsCrossSiteFetchAndForeignHost() throws Exception {
        Path root = Files.createTempDirectory("coursehub-api-sec");
        int port = freePort();
        api = new ApiServer(new Backend(root, null));
        api.start(port);

        assertEquals(403, get(port, "/api/health", "Sec-Fetch-Site", "cross-site").statusCode());

        // Host 头是 JDK HttpClient 的限制头，改用原始 socket 模拟 DNS rebinding。
        try (var socket = new java.net.Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            String req = "GET /api/health HTTP/1.1\r\nHost: evil.example\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(req.getBytes(StandardCharsets.UTF_8));
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(response.startsWith("HTTP/1.1 403") || response.startsWith("HTTP/1.0 403"));
        }
        assertEquals(200, get(port, "/api/health").statusCode());
    }

    @Test
    public void postRejectsOversizedBodyAndWrongContentType() throws Exception {
        Path root = Files.createTempDirectory("coursehub-api-post");
        int port = freePort();
        api = new ApiServer(new Backend(root, null));
        api.start(port);

        String huge = "x".repeat((1 << 20) + 1);
        HttpRequest big = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/profile/create"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(huge))
                .timeout(Duration.ofSeconds(3)).build();
        assertEquals(413, HttpClient.newHttpClient().send(big, HttpResponse.BodyHandlers.ofString()).statusCode());

        HttpRequest plain = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/profile/create"))
                .header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .timeout(Duration.ofSeconds(3)).build();
        assertEquals(415, HttpClient.newHttpClient().send(plain, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    public void internalErrorResponseDoesNotLeakExceptionDetails() {
        Exception e = new IOException("SECRET-PATH-DETAIL with /home/user/token");
        String msg = ApiServer.sanitizedErrorMessage(e);
        assertEquals("internal server error", msg);
        assertEquals(false, msg.contains("SECRET-PATH-DETAIL"));
    }
}
