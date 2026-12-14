package vn.iot.thermo;

import com.fasterxml.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:websocket;MODE=MSSQLServer;DB_CLOSE_DELAY=-1")
@Import(SystemIntegrationTest.Stores.class)
class WebSocketIntegrationTest {
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired AccountService accounts;
    @Autowired DeviceService devices;

    private class Browser {
        final HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
        String csrf;
        String call(String method, String path, Object data) throws Exception {
            var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(java.time.Duration.ofSeconds(10));
            if (csrf != null) builder.header("X-XSRF-TOKEN", csrf);
            if (data == null) builder.method(method, HttpRequest.BodyPublishers.noBody());
            else builder.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data)));
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(path + " " + response.body()).isBetween(200, 299);
            return response.body();
        }
        void login(String username, String password) throws Exception {
            csrf = json.readTree(call("GET", "/api/csrf", null)).get("token").asText();
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/login"))
                .header("Content-Type", "application/x-www-form-urlencoded").header("X-XSRF-TOKEN", csrf)
                .POST(HttpRequest.BodyPublishers.ofString("username=" + URLEncoder.encode(username, java.nio.charset.StandardCharsets.UTF_8) + "&password=" + URLEncoder.encode(password, java.nio.charset.StandardCharsets.UTF_8))).build();
            assertThat(client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
            csrf = json.readTree(call("GET", "/api/csrf", null)).get("token").asText();
        }
    }
    @Test void realSessionCookiesWebSocketAndImmediateGrantRevocation() throws Exception {
        var adminAccount = users.findByUsername("admin").orElseThrow(); adminAccount.mustChangePassword = false; users.save(adminAccount);
        var admin = new Browser(); admin.login("admin", "TestingAdminOnly!934");
        var code = json.readTree(admin.call("POST", "/api/admin/pairing-codes", Map.of())).get("code").asText();
        var registration = new Dtos.Registration(code, UUID.randomUUID().toString(), Secrets.randomHex(32), "02:11:22:33:44:60", "ESP32", "1.0.0");
        var id = devices.register(registration).deviceId(); devices.update(id, new Dtos.DeviceUpdate("Realtime test", "Test only"), adminAccount, true);
        // Match the small ESP transport: Spring must close-delimit HTTP/1.0 JSON,
        // never require a chunked response parser in the firmware.
        try (var raw = new java.net.Socket("localhost", port)) {
            raw.setSoTimeout(10_000);
            raw.getOutputStream().write(("GET /api/ingest/status HTTP/1.0\r\nHost: localhost:" + port
                + "\r\nConnection: close\r\nX-Device-Id: " + id + "\r\nAuthorization: Bearer " + registration.deviceSecret() + "\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            String response = new String(raw.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(response).contains("200").doesNotContain("Transfer-Encoding: chunked");
            assertThat(json.readTree(response.substring(response.indexOf("\r\n\r\n") + 4)).get("status").asText()).isEqualTo("APPROVED");
        }
        var viewer = accounts.create(new Dtos.CreateUser("websocket_reader", "ReaderTestPassword!123"));
        var viewerAccount = users.findById(viewer.id()).orElseThrow(); viewerAccount.mustChangePassword = false; users.save(viewerAccount);
        accounts.assign(viewer.id(), List.of(id));
        var browser = new Browser(); browser.login("websocket_reader", "ReaderTestPassword!123");
        var messages = new LinkedBlockingQueue<String>(); var closed = new CompletableFuture<Integer>();
        var socket = browser.client.newWebSocketBuilder().header("Origin", "http://localhost:" + port)
            .buildAsync(URI.create("ws://localhost:" + port + "/ws/telemetry"), new WebSocket.Listener() {
                final StringBuilder text = new StringBuilder();
                @Override public void onOpen(WebSocket ws) { ws.request(1); }
                @Override public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                    text.append(data); if (last) { messages.offer(text.toString()); text.setLength(0); } ws.request(1); return null;
                }
                @Override public CompletionStage<?> onClose(WebSocket ws, int status, String reason) { closed.complete(status); return null; }
            }).get(10, TimeUnit.SECONDS);
        try {
            assertThat(json.readTree(messages.poll(5, TimeUnit.SECONDS)).get("devices").size()).isEqualTo(1);
            postReading(browser, id, registration.deviceSecret(), 27.5);
            assertThat(nextTemperature(messages, 3000).get("measurement").get("temperatureC").asDouble()).isEqualTo(27.5);
            admin.call("PUT", "/api/admin/users/" + viewer.id() + "/devices", new Dtos.Grants(List.of()));
            messages.clear(); postReading(browser, id, registration.deviceSecret(), 28.0);
            assertThat(nextTemperature(messages, 800)).isNull();
            admin.call("PATCH", "/api/admin/users/" + viewer.id() + "/enabled", new Dtos.UserEnabled(false));
            assertThat(closed.get(5, TimeUnit.SECONDS)).isEqualTo(4401);
        } finally { socket.abort(); }
    }
    private void postReading(Browser browser, String id, String secret, double temperature) throws Exception {
        var reading = new Dtos.Reading(true, temperature, System.currentTimeMillis(), 20, -50, "192.168.1.5", "1.0.0");
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/ingest/temperature"))
            .header("X-Device-Id", id).header("Authorization", "Bearer " + secret).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(reading))).build();
        assertThat(browser.client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
    }
    private JsonNode nextTemperature(BlockingQueue<String> messages, long timeout) throws Exception {
        long until = System.currentTimeMillis() + timeout;
        while (System.currentTimeMillis() < until) {
            String value = messages.poll(Math.max(1, until - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            if (value == null) return null;
            JsonNode event = json.readTree(value); if (event.get("type").asText().equals("temperature")) return event;
        }
        return null;
    }
}
