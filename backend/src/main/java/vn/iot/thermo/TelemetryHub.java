package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.session.SessionRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.*;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.*;
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

@Component
public class TelemetryHub extends TextWebSocketHandler {
    private final Map<String, WebSocketSession> sockets = new ConcurrentHashMap<>();
    private final UserRepository users;
    private final AccountService accounts;
    private final DeviceService devices;
    private final SessionRepository<?> sessions;
    private final ObjectMapper json;
    public TelemetryHub(UserRepository users, AccountService accounts, DeviceService devices, SessionRepository<?> sessions, ObjectMapper json) {
        this.users = users; this.accounts = accounts; this.devices = devices; this.sessions = sessions; this.json = json;
    }
    @Override public void afterConnectionEstablished(WebSocketSession socket) throws Exception {
        sockets.put(socket.getId(), new ConcurrentWebSocketSessionDecorator(socket, 5000, 64 * 1024));
        UserAccount user = authorized(sockets.get(socket.getId()));
        if (user == null) return;
        send(sockets.get(socket.getId()), Map.of("type", "devices", "devices", devices.visible(user), "serverTime", System.currentTimeMillis()));
    }
    @Override public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) { sockets.remove(socket.getId()); }
    @Override protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
        // No client-supplied device subscriptions: authorization always comes from SQL.
    }
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void measurement(TelemetryService.Accepted event) {
        for (WebSocketSession socket : sockets.values()) {
            UserAccount user = authorized(socket);
            if (user != null && accounts.canView(user, event.measurement().deviceId()))
                send(socket, Map.of("type", "temperature", "measurement", event.measurement()));
        }
    }
    @Scheduled(fixedDelay = 5000)
    public void heartbeat() {
        try {
            for (WebSocketSession socket : sockets.values()) {
                UserAccount user = authorized(socket);
                if (user != null) send(socket, Map.of("type", "devices", "devices", devices.visible(user), "serverTime", System.currentTimeMillis()));
            }
        } catch (DataAccessException | TransactionException unavailable) {
            // No device data or permission assumptions while SQL is unavailable.
            // Tell existing sockets that their cached connection state is uncertain.
            for (WebSocketSession socket : sockets.values())
                send(socket, Map.of("type", "system", "state", "UNAVAILABLE", "serverTime", System.currentTimeMillis()));
        }
    }
    public void closeUser(String username) {
        for (WebSocketSession socket : sockets.values())
            if (socket.getPrincipal() != null && username.equals(socket.getPrincipal().getName())) close(socket);
    }
    private UserAccount authorized(WebSocketSession socket) {
        Object id = socket.getAttributes().get(HttpSessionHandshakeInterceptor.HTTP_SESSION_ID_ATTR_NAME);
        if (!socket.isOpen() || socket.getPrincipal() == null || id == null || sessions.findById(id.toString()) == null) { close(socket); return null; }
        UserAccount user = users.findByUsername(socket.getPrincipal().getName()).orElse(null);
        if (user == null || !user.enabled || user.mustChangePassword) { close(socket); return null; }
        return user;
    }
    private void send(WebSocketSession socket, Object payload) {
        try { socket.sendMessage(new TextMessage(json.writeValueAsString(payload))); }
        catch (Exception e) { close(socket); }
    }
    private void close(WebSocketSession socket) {
        sockets.remove(socket.getId());
        try { socket.close(new CloseStatus(4401, "Session ended")); } catch (Exception ignored) {}
    }
}
