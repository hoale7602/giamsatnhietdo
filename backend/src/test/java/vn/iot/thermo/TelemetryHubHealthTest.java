package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.session.*;
import org.springframework.web.socket.*;
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.mockito.ArgumentCaptor;

class TelemetryHubHealthTest {
    @Test void databaseFailureSignalsUncertaintyWithoutLeakingDataAndHealthyHeartbeatResumes() throws Exception {
        var users = mock(UserRepository.class);
        var devices = mock(DeviceService.class);
        var sessions = mock(SessionRepository.class);
        var socket = mock(WebSocketSession.class);
        var user = new UserAccount(); user.username = "viewer"; user.mustChangePassword = false;
        when(users.findByUsername("viewer")).thenReturn(Optional.of(user));
        when(devices.visible(user)).thenReturn(List.of());
        when(socket.getId()).thenReturn("health-socket"); when(socket.isOpen()).thenReturn(true);
        when(socket.getPrincipal()).thenReturn(() -> "viewer");
        when(socket.getAttributes()).thenReturn(Map.of(HttpSessionHandshakeInterceptor.HTTP_SESSION_ID_ATTR_NAME, "health-session"));
        doReturn(new MapSession("health-session")).when(sessions).findById("health-session");
        var hub = new TelemetryHub(users, mock(AccountService.class), devices, sessions, new ObjectMapper());
        hub.afterConnectionEstablished(socket);
        clearInvocations(socket);
        when(users.findByUsername("viewer")).thenThrow(new DataAccessResourceFailureException("test"));
        hub.heartbeat();
        var packet = ArgumentCaptor.forClass(WebSocketMessage.class);
        verify(socket).sendMessage(packet.capture());
        assertThat(packet.getValue().getPayload().toString()).contains("UNAVAILABLE").doesNotContain("devices", "viewer", "password");
        clearInvocations(socket);
        doReturn(Optional.of(user)).when(users).findByUsername("viewer");
        hub.heartbeat();
        verify(socket).sendMessage(packet.capture());
        assertThat(packet.getValue().getPayload().toString()).contains("devices");
        verify(socket, never()).close(any());
    }
}
