package vn.iot.thermo;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor;

@Configuration @EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {
    private final TelemetryHub hub;
    public WebSocketConfig(TelemetryHub hub) { this.hub = hub; }
    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Spring's default same-origin check also works through the Angular proxy.
        registry.addHandler(hub, "/ws/telemetry").addInterceptors(new HttpSessionHandshakeInterceptor());
    }
}
