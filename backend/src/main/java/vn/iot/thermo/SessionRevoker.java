package vn.iot.thermo;

import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Component;

@Component
public class SessionRevoker {
    private final FindByIndexNameSessionRepository<? extends Session> sessions;
    private final TelemetryHub hub;
    public SessionRevoker(FindByIndexNameSessionRepository<? extends Session> sessions, TelemetryHub hub) { this.sessions = sessions; this.hub = hub; }
    public void revoke(String username) {
        sessions.findByPrincipalName(username).keySet().forEach(sessions::deleteById);
        hub.closeUser(username);
    }
}
