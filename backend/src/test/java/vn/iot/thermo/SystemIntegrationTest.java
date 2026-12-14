package vn.iot.thermo;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import jakarta.servlet.http.Cookie;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc @ActiveProfiles("test")
@Import(SystemIntegrationTest.Stores.class)
class SystemIntegrationTest {
    @TestConfiguration static class Stores { @Bean TestTemperatureStore store() { return new TestTemperatureStore(); } }
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean MqttCredentials mqttCredentials;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired DeviceRepository devices;
    @Autowired PairingRepository pairing;
    @Autowired GrantRepository grants;
    @Autowired AccountService accounts;
    @Autowired TestTemperatureStore store;
    @Autowired DeviceService service;
    @Autowired ConnectionAlertStore connectionRules;

    @Test void mqttCredentialRequiresAdminAndCsrfAndIsReturnedWithoutCaching() throws Exception {
        var admin = admin();
        var registration = pending(admin);
        String id = enroll(registration).get("deviceId").asText();
        String path = "/api/admin/devices/" + id + "/mqtt-credentials";
        mvc.perform(post(path).cookie(admin)).andExpect(status().isForbidden());
        var viewer = accounts.create(new Dtos.CreateUser("mqtt_viewer_test", "TemporaryPass!123"));
        var viewerAccount = users.findById(viewer.id()).orElseThrow();
        viewerAccount.mustChangePassword = false;
        users.saveAndFlush(viewerAccount);
        mvc.perform(post(path).with(csrf()).with(user(viewer.username()).roles("VIEWER"))).andExpect(status().isForbidden());
        mvc.perform(post(path).cookie(admin).with(csrf())).andExpect(status().isBadRequest());

        mvc.perform(request("POST", "/api/admin/devices/" + id + "/approve", new Dtos.DeviceUpdate("MQTT thử nghiệm", ""), admin))
            .andExpect(status().isOk());
        var issued = new MqttCredentials.Issued(id, "mqtt.local", 8883, "test-credential");
        org.mockito.Mockito.doReturn(issued).when(mqttCredentials).issue(id);
        mvc.perform(post(path).cookie(admin).with(csrf())).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.deviceId").value(id)).andExpect(jsonPath("$.password").value("test-credential"))
            .andExpect(jsonPath("$.host").value("mqtt.local")).andExpect(jsonPath("$.port").value(8883));
    }

    @Test void deviceApiAndWebSocketViewsShareConfiguredFreshnessEvenWhenTelegramIsDisabled() throws Exception {
        Cookie session=admin();
        Device d=new Device();d.id=UUID.randomUUID().toString();d.installationId=UUID.randomUUID().toString();d.secretHash=Secrets.hash(Secrets.randomHex(32));
        d.name="Freshness test";d.mac="02:11:22:33:44:90";d.chip="ESP32";d.firmwareVersion="1.3.2";d.status="APPROVED";d.lastSeenAt=System.currentTimeMillis()-20_000;
        devices.saveAndFlush(d);
        mvc.perform(get("/api/devices/"+d.id).cookie(session)).andExpect(status().isOk())
            .andExpect(jsonPath("$.connectionTimeoutSeconds").value(120)).andExpect(jsonPath("$.connectionState").value("AGING")).andExpect(jsonPath("$.online").value(false));
        connectionRules.save(d.id,new ConnectionAlertDtos.Update(false,15,List.of()),1,System.currentTimeMillis());
        mvc.perform(get("/api/devices/"+d.id).cookie(session)).andExpect(jsonPath("$.connectionState").value("OFFLINE"));
        connectionRules.save(d.id,new ConnectionAlertDtos.Update(false,90,List.of()),2,System.currentTimeMillis());
        var visible=service.visible(users.findByUsername("admin").orElseThrow()).stream().filter(v->v.id().equals(d.id)).findFirst().orElseThrow();
        assertThat(visible.connectionTimeoutSeconds()).isEqualTo(90);assertThat(visible.connectionState()).isEqualTo("AGING");
        var list=body(mvc.perform(get("/api/devices").cookie(session)).andExpect(status().isOk()).andReturn());
        JsonNode item=null;for(JsonNode value:list) if(value.get("id").asText().equals(d.id)) item=value;
        assertThat(item).isNotNull();assertThat(item.get("connectionTimeoutSeconds").asInt()).isEqualTo(90);assertThat(item.get("connectionState").asText()).isEqualTo("AGING");
        assertThat(connectionRules.active(d.id)).isEmpty();
    }

    private Cookie login(String username, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").with(csrf()).param("username", username).param("password", password))
            .andExpect(status().isOk()).andReturn().getResponse().getCookie("SESSION");
    }
    @Test void bluetoothPageSupportsDirectNavigation() throws Exception {
        mvc.perform(get("/admin/ble")).andExpect(status().isOk()).andExpect(forwardedUrl("/index.html"));
    }
    private JsonNode body(MvcResult result) throws Exception { return json.readTree(result.getResponse().getContentAsString()); }
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request(String method, String path, Object value, Cookie session) throws Exception {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(org.springframework.http.HttpMethod.valueOf(method), path)
            .cookie(session).with(csrf()).contentType("application/json").content(json.writeValueAsBytes(value));
    }
    private Cookie admin() throws Exception {
        UserAccount admin = users.findByUsername("admin").orElseThrow(); admin.mustChangePassword = false; users.save(admin);
        return login("admin", "TestingAdminOnly!934");
    }
    private Dtos.Registration registration(String code) { return new Dtos.Registration(code, UUID.randomUUID().toString(), Secrets.randomHex(32), "02:11:22:33:44:50", "ESP32", "1.0.0"); }
    private JsonNode enroll(Dtos.Registration r) throws Exception { return body(mvc.perform(post("/api/ingest/registrations").contentType("application/json").content(json.writeValueAsBytes(r))).andExpect(status().isOk()).andReturn()); }
    private Dtos.Registration pending(Cookie admin) throws Exception {
        String code = body(mvc.perform(post("/api/admin/pairing-codes").cookie(admin).with(csrf())).andExpect(status().isOk()).andReturn()).get("code").asText();
        return registration(code);
    }

    @Test void fullEnrollmentPermissionsTelemetryAndRevocation() throws Exception {
        var admin = admin();
        var registration = pending(admin); String id = enroll(registration).get("deviceId").asText();
        assertThat(enroll(registration).get("deviceId").asText()).isEqualTo(id);
        mvc.perform(post("/api/ingest/registrations").contentType("application/json").content(json.writeValueAsBytes(registration(registration.pairingCode())))).andExpect(status().isUnauthorized());
        var reading = new Dtos.Reading(true, 26.25, System.currentTimeMillis(), 100, -55, "192.168.1.50", "1.0.0");
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", id).header("Authorization", "Bearer " + registration.deviceSecret()).contentType("application/json").content(json.writeValueAsBytes(reading))).andExpect(status().isForbidden());
        mvc.perform(request("POST", "/api/admin/devices/" + id + "/approve", new Dtos.DeviceUpdate("Phòng làm việc", "Tầng 1"), admin)).andExpect(status().isOk());
        var viewer = accounts.create(new Dtos.CreateUser("viewer_flow", "TemporaryPass!123"));
        var viewerSession = login("viewer_flow", "TemporaryPass!123");
        mvc.perform(get("/api/devices").cookie(viewerSession)).andExpect(status().isForbidden());
        mvc.perform(request("POST", "/api/auth/password", new Dtos.ChangePassword("TemporaryPass!123", "ReplacementPass!456"), viewerSession)).andExpect(status().isOk());
        viewerSession = login("viewer_flow", "ReplacementPass!456");
        mvc.perform(get("/api/admin/users").cookie(viewerSession)).andExpect(status().isForbidden());
        mvc.perform(get("/api/devices/" + id + "/latest").cookie(viewerSession)).andExpect(status().isForbidden());
        mvc.perform(request("PUT", "/api/admin/users/" + viewer.id() + "/devices", new Dtos.Grants(List.of(id)), admin)).andExpect(status().isOk());
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", id).header("Authorization", "Bearer " + registration.deviceSecret()).contentType("application/json").content(json.writeValueAsBytes(reading))).andExpect(status().isOk());
        mvc.perform(get("/api/devices/" + id + "/latest").cookie(viewerSession)).andExpect(status().isOk()).andExpect(jsonPath("$.temperatureC").value(26.25));
        mvc.perform(get("/api/devices/" + id + "/history").cookie(viewerSession)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(request("PUT", "/api/admin/users/" + viewer.id() + "/devices", new Dtos.Grants(List.of()), admin)).andExpect(status().isOk());
        mvc.perform(get("/api/devices/" + id + "/latest").cookie(viewerSession)).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/devices/" + id + "/revoke").cookie(admin).with(csrf())).andExpect(status().isOk());
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", id).header("Authorization", "Bearer " + registration.deviceSecret()).contentType("application/json").content(json.writeValueAsBytes(reading))).andExpect(status().isForbidden());
        assertThat(json.writeValueAsString(Dtos.device(devices.findById(id).orElseThrow()))).doesNotContain(registration.deviceSecret(), "secretHash");
    }

    @Test void rejectExpiredCodeInvalidSecretCsrfAndStaleOrInvalidMeasurements() throws Exception {
        var admin = admin(); var r = pending(admin);
        PairingCode code = pairing.findById(Secrets.hash(r.pairingCode())).orElseThrow(); code.expiresAt = 1; pairing.save(code);
        mvc.perform(post("/api/ingest/registrations").contentType("application/json").content(json.writeValueAsBytes(r))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/pairing-codes").cookie(admin)).andExpect(status().isForbidden());
        r = pending(admin); String id = enroll(r).get("deviceId").asText();
        mvc.perform(request("POST", "/api/admin/devices/" + id + "/approve", new Dtos.DeviceUpdate("Probe", "Lab"), admin)).andExpect(status().isOk());
        mvc.perform(get("/api/ingest/status").header("X-Device-Id", id).header("Authorization", "Bearer wrong")).andExpect(status().isUnauthorized());
        var stale = new Dtos.Reading(true, 20.0, System.currentTimeMillis() - 120_000, 1, -55, "192.168.1.1", "1.0.0");
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", id).header("Authorization", "Bearer " + r.deviceSecret()).contentType("application/json").content(json.writeValueAsBytes(stale))).andExpect(status().isBadRequest());
        var bad = new Dtos.Reading(false, -127.0, System.currentTimeMillis(), 1, -55, "192.168.1.1", "1.0.0");
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", id).header("Authorization", "Bearer " + r.deviceSecret()).contentType("application/json").content(json.writeValueAsBytes(bad))).andExpect(status().isBadRequest());
        store.unavailable = true;
        try {
            var current = new Dtos.Reading(true, 20.0, System.currentTimeMillis(), 1, -55, "192.168.1.1", "1.0.0");
            mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", id).header("Authorization", "Bearer " + r.deviceSecret()).contentType("application/json").content(json.writeValueAsBytes(current))).andExpect(status().isServiceUnavailable());
            assertThat(devices.findById(id).orElseThrow().lastSeenAt).isNull();
        } finally { store.unavailable = false; }
    }

    @Test void accountLockAndUsernameUniquenessAndNoPlainPasswords() throws Exception {
        var admin = admin(); var user = accounts.create(new Dtos.CreateUser("Viewer_Lock", "TemporaryPass!123"));
        assertThat(users.findById(user.id()).orElseThrow().passwordHash).startsWith("$2a$").doesNotContain("Temporary");
        mvc.perform(request("POST", "/api/admin/users", new Dtos.CreateUser("VIEWER_LOCK", "TemporaryPass!123"), admin)).andExpect(status().isConflict());
        var viewer = login("viewer_lock", "TemporaryPass!123");
        mvc.perform(request("PATCH", "/api/admin/users/" + user.id() + "/enabled", new Dtos.UserEnabled(false), admin)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(viewer)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").with(csrf()).param("username", "viewer_lock").param("password", "TemporaryPass!123")).andExpect(status().isUnauthorized());
        mvc.perform(request("PATCH", "/api/admin/users/" + users.findByUsername("admin").orElseThrow().id + "/enabled", new Dtos.UserEnabled(false), admin)).andExpect(status().isBadRequest());
    }
}
