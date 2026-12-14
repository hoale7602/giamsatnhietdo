package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class TelegramHttpTest {
    @SuppressWarnings("unchecked")
    private HttpClient http(String body, int status) throws Exception {
        var client = mock(HttpClient.class); HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status); when(response.body()).thenReturn(body);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        return client;
    }
    @Test void extractsGroupChatRatherThanCommandSenderAndHandlesMigration() throws Exception {
        var client = http("""
            {"ok":true,"result":[{"update_id":40,"message":{"from":{"id":123},"chat":{"id":-1001234567890,"type":"supergroup","title":"Nhóm cảnh báo"},"text":"/start abc","migrate_to_chat_id":-1009876543210}}]}
            """, 200);
        var api = new HttpTelegramApi("secret_token", new ObjectMapper(), client);
        var update = api.updates(40, 25).getFirst();
        assertThat(update.chatId()).isEqualTo(-1001234567890L);
        assertThat(update.migratedChatId()).isEqualTo(-1009876543210L);
        assertThat(update.title()).isEqualTo("Nhóm cảnh báo");
        verify(client).send(argThat((HttpRequest r) -> r.timeout().orElseThrow().toSeconds() == 35 && r.method().equals("POST")), any(HttpResponse.BodyHandler.class));
    }
    @Test void mapsRateLimitWithoutExposingRawTelegramDescriptionsOrToken() throws Exception {
        var api = new HttpTelegramApi("TOP_SECRET", new ObjectMapper(), http("{\"ok\":false,\"error_code\":429,\"description\":\"sensitive response TOP_SECRET\",\"parameters\":{\"retry_after\":37}}", 429));
        var failure = catchThrowableOfType(() -> api.send(42, "Temperature"), TelegramApi.Failure.class);
        assertThat(failure.code).isEqualTo(429); assertThat(failure.retryAfter).isEqualTo(37);
        assertThat(failure.getMessage()).doesNotContain("TOP_SECRET", "sensitive");
    }
    @Test @SuppressWarnings("unchecked") void sanitizesNetworkErrorsContainingTheTokenUrl() throws Exception {
        var client = mock(HttpClient.class);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenThrow(new IOException("https://api.telegram.org/botTOP_SECRET/sendMessage"));
        var api = new HttpTelegramApi("TOP_SECRET", new ObjectMapper(), client);
        assertThatThrownBy(() -> api.send(42, "test")).isInstanceOf(TelegramApi.Failure.class).hasMessageNotContaining("TOP_SECRET").hasMessageNotContaining("https://");
    }
}
