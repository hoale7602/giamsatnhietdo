package vn.iot.thermo;

import com.fasterxml.jackson.databind.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.*;

@Configuration
class TelegramConfiguration {
    @Bean @ConditionalOnMissingBean(Clock.class) Clock alertClock() { return Clock.systemUTC(); }
    @Bean @ConditionalOnMissingBean(TelegramApi.class)
    TelegramApi telegramApi(@Value("${app.telegram.bot-token:}") String token, ObjectMapper json) {
        return new HttpTelegramApi(token, json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    }
}

final class HttpTelegramApi implements TelegramApi {
    private final String token;
    private final ObjectMapper json;
    private final HttpClient http;
    HttpTelegramApi(String token, ObjectMapper json, HttpClient http) { this.token = token.trim(); this.json = json; this.http = http; }
    public boolean configured() { return !token.isEmpty(); }
    public Bot identity() {
        JsonNode value = call("getMe", Map.of(), 10);
        if (!value.path("is_bot").asBoolean() || !value.path("username").asText().matches("[a-zA-Z0-9_]{5,64}")) throw new Failure(401, 0, null);
        return new Bot(value.path("id").asLong(), value.path("username").asText());
    }
    public List<Update> updates(long offset, int timeoutSeconds) {
        JsonNode values = call("getUpdates", Map.of("offset", offset, "timeout", timeoutSeconds,
            "allowed_updates", List.of("message", "my_chat_member")), timeoutSeconds + 10);
        List<Update> updates = new ArrayList<>();
        for (JsonNode value : values) {
            JsonNode message = value.path("message"), member = value.path("my_chat_member");
            JsonNode chat = message.has("chat") ? message.path("chat") : member.path("chat");
            String title = chat.path("title").asText("");
            if (title.isBlank()) title = (chat.path("first_name").asText("") + " " + chat.path("last_name").asText("")).trim();
            if (title.isBlank()) title = chat.path("username").asText("Telegram");
            String memberStatus = member.path("new_chat_member").path("status").asText();
            updates.add(new Update(value.path("update_id").asLong(), chat.has("id") ? chat.path("id").asLong() : null,
                chat.path("type").asText(), title, message.path("text").asText(""),
                message.has("migrate_to_chat_id") ? message.path("migrate_to_chat_id").asLong() : null,
                "kicked".equals(memberStatus) || "left".equals(memberStatus)));
        }
        return updates;
    }
    public long send(long chatId, String message) {
        return call("sendMessage", Map.of("chat_id", chatId, "text", message), 10).path("message_id").asLong();
    }
    private JsonNode call(String method, Object body, int timeoutSeconds) {
        if (!configured()) throw new Failure(401, 0, null);
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot" + token + "/" + method))
                .timeout(Duration.ofSeconds(timeoutSeconds)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode value = json.readTree(response.body());
            if (response.statusCode() != 200 || !value.path("ok").asBoolean()) {
                JsonNode parameters = value.path("parameters");
                throw new Failure(value.path("error_code").asInt(response.statusCode()), parameters.path("retry_after").asInt(0),
                    parameters.has("migrate_to_chat_id") ? parameters.path("migrate_to_chat_id").asLong() : null);
            }
            return value.path("result");
        } catch (Failure e) { throw e; }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new Failure(0, 0, null); }
        // Never expose the token-bearing URI, HTTP exception message, or Telegram response body.
        catch (Exception e) { throw new Failure(0, 0, null); }
    }
}
