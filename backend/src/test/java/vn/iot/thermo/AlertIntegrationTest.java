package vn.iot.thermo;

import java.time.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:alerts;MODE=MSSQLServer;DB_CLOSE_DELAY=-1", "app.telegram.enabled=true", "app.telegram.workers-enabled=false"})
@AutoConfigureMockMvc @ActiveProfiles("test")
@Import({SystemIntegrationTest.Stores.class, AlertIntegrationTest.Config.class})
class AlertIntegrationTest {
    static final long BOT = 123456789L;
    static final AtomicLong UPDATE_IDS = new AtomicLong(System.currentTimeMillis());
    static class MutableClock extends Clock {
        volatile long now;
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return Instant.ofEpochMilli(now); }
        public long millis() { return now; }
    }
    static class FakeTelegram implements TelegramApi {
        record Sent(long chatId, String message) {}
        final List<Sent> sent = new ArrayList<>();
        final Map<Long, Failure> failures = new HashMap<>();
        final List<Update> incoming = new ArrayList<>();
        public boolean configured() { return true; }
        public Bot identity() { return new Bot(BOT, "thermolink_test_bot"); }
        public List<Update> updates(long offset, int timeout) { var batch = incoming.stream().filter(u -> u.id() >= offset).toList(); incoming.clear(); return batch; }
        public long send(long chatId, String message) { if (failures.containsKey(chatId)) throw failures.remove(chatId); sent.add(new Sent(chatId, message)); return sent.size(); }
        void reset() { sent.clear(); failures.clear(); incoming.clear(); }
    }
    @TestConfiguration static class Config {
        @Bean @Primary MutableClock testClock() { return new MutableClock(); }
        @Bean @Primary FakeTelegram fakeTelegram() { return new FakeTelegram(); }
    }
    @Autowired AlertEngine engine;
    @Autowired AlertStore store;
    @Autowired ConnectionAlertEngine connection;
    @Autowired ConnectionAlertStore connectionStore;
    @Autowired TelegramDirectory directory;
    @Autowired TelegramWorker worker;
    @Autowired FakeTelegram telegram;
    @Autowired MutableClock clock;
    @Autowired DeviceRepository devices;
    @Autowired UserRepository users;
    @Autowired AccountService accounts;
    @Autowired PlatformTransactionManager transactions;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("connectivityScheduler") org.springframework.scheduling.TaskScheduler scheduler;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    private long sequence;
    @BeforeEach void prepare() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            for (String table : List.of("telegram_deliveries", "alert_events", "connection_alert_recipients", "connection_alert_rules", "connection_alert_episodes", "alert_states", "alert_episodes", "alert_rule_recipients", "alert_rules", "telegram_registration_codes", "telegram_cursors", "telegram_recipients"))
                store.jdbc().update("DELETE FROM " + table);
        });
        clock.now = System.currentTimeMillis(); telegram.reset(); worker.pollOnce(0);
        sequence = UPDATE_IDS.addAndGet(100_000);
        var admin = users.findByUsername("admin").orElseThrow(); admin.mustChangePassword = false; users.save(admin);
    }
    private Device device() {
        var d = new Device(); d.installationId = UUID.randomUUID().toString(); d.secretHash = Secrets.hash("a".repeat(64)); d.mac = "02:11:22:33:44:55";
        d.chip = "ESP32"; d.firmwareVersion = "1.0.0"; d.status = "APPROVED"; d.name = "Phòng thử"; return devices.saveAndFlush(d);
    }
    private AlertDtos.Recipient recipient(long chatId) {
        var code = directory.createCode(users.findByUsername("admin").orElseThrow(), telegram.identity(), clock.now);
        directory.process(telegram.identity(), new TelegramApi.Update(++sequence, chatId, chatId > 0 ? "private" : "supergroup", "Người nhận thử", "/start " + code.code(), null, false), clock.now);
        var r = store.recipients().stream().filter(v -> v.chatId() == chatId).findFirst().orElseThrow();
        return directory.approve(r.id(), BOT);
    }
    private void configure(Device d, int minutes, List<String> ids) { engine.saveRule(d.id, new AlertDtos.RuleUpdate(true, 30.0, minutes, ids), BOT); }
    private void measure(AlertEngine target, Device d, long at, Double temperature) {
        clock.now = at;
        target.accept(new Dtos.Measurement(d.id, temperature != null, temperature, at, at));
    }
    private long feed(AlertEngine target, Device d, long start, long duration, double temperature) {
        for (long at = start; at <= start + duration; at += 2000) measure(target, d, at, temperature);
        return start + duration;
    }

    @Test void privateAndGroupRegistrationIsSingleUseRequiresApprovalAndPersistsCursor() {
        var admin = users.findByUsername("admin").orElseThrow();
        var code = directory.createCode(admin, telegram.identity(), clock.now);
        assertThat(code.privateUrl()).contains("?start="); assertThat(code.groupUrl()).contains("?startgroup=");
        long chat = -1000000000000L - sequence;
        var update = new TelegramApi.Update(++sequence, chat, "supergroup", "Nhóm nhiệt độ", "/start@thermolink_test_bot " + code.code(), null, false);
        assertThat(directory.process(telegram.identity(), update, clock.now)).contains("Admin");
        var r = store.recipients().stream().filter(v -> v.chatId() == chat).findFirst().orElseThrow();
        assertThat(r.status()).isEqualTo("PENDING");
        assertThat(store.cursor(BOT)).isEqualTo(update.id() + 1);
        assertThat(directory.process(telegram.identity(), update, clock.now)).isNull();
        assertThat(directory.process(telegram.identity(), new TelegramApi.Update(++sequence, chat - 1, "private", "Other", "/start " + code.code(), null, false), clock.now)).contains("hết hạn");
        assertThat(directory.approve(r.id(), BOT).status()).isEqualTo("ACTIVE");
        var expired = directory.createCode(admin, telegram.identity(), clock.now);
        assertThat(directory.process(telegram.identity(), new TelegramApi.Update(++sequence, 987L, "private", "Expired", "/start " + expired.code(), null, false), clock.now + 600_000)).contains("hết hạn");
    }

    @Test void fiveMinuteAverageAlertsOnceRemindsAndRecoversWithHysteresis() {
        var first = recipient(sequence + 200); var group = recipient(-sequence - 200);
        var d = device(); configure(d, 5, List.of(first.id(), group.id()));
        long begin = clock.now;
        long at = feed(engine, d, begin, 298_000, 31);
        assertThat(store.active(d.id)).isEmpty();
        at += 2000; measure(engine, d, at, 31.0);
        var episode = store.active(d.id).orElseThrow();
        assertThat(engine.status(d.id).averageC()).isEqualTo(31.0);
        worker.dispatchOnce(); assertThat(telegram.sent).hasSize(2);
        at = feed(engine, d, at + 2000, 898_000, 31);
        assertThat(store.history(d.id, 0).items()).extracting(AlertDtos.Event::kind).containsExactly("REMINDER", "ALERT");
        worker.dispatchOnce(); assertThat(telegram.sent).hasSize(4);
        at = feed(engine, d, at + 2000, 300_000, 29.7);
        assertThat(store.active(d.id).orElseThrow().id()).isEqualTo(episode.id());
        at = feed(engine, d, at + 2000, 300_000, 29);
        assertThat(store.active(d.id)).isEmpty();
        worker.dispatchOnce(); assertThat(telegram.sent).hasSize(6);
        assertThat(store.history(d.id, 0).items()).extracting(AlertDtos.Event::kind).containsExactly("RECOVERY", "REMINDER", "ALERT");
        assertThat(telegram.sent.getLast().message()).contains("ĐÃ PHỤC HỒI", "UTC+7", episode.id());
    }

    @Test void restartAndDataGapWarmUpWithoutOpeningADuplicateEpisode() {
        var r = recipient(sequence + 300); var d = device(); configure(d, 1, List.of(r.id()));
        long at = feed(engine, d, clock.now, 60_000, 31);
        String episode = store.active(d.id).orElseThrow().id();
        var restarted = new AlertEngine(store, devices, clock, transactions);
        measure(restarted, d, at + 2000, 31.0);
        assertThat(restarted.status(d.id).dataStatus()).isEqualTo("WARMING_UP");
        at = feed(restarted, d, at + 4000, 60_000, 31);
        assertThat(store.active(d.id).orElseThrow().id()).isEqualTo(episode);
        clock.now = at + 10_000;
        assertThat(restarted.status(d.id).dataStatus()).isEqualTo("NO_DATA");
        assertThat(restarted.status(d.id).alarmState()).isEqualTo("ACTIVE");
        measure(restarted, d, at + 12_000, 20.0);
        assertThat(store.active(d.id)).isPresent();
        assertThat(store.history(d.id, 0).items()).hasSize(1);
    }

    @Test void perRecipientFailuresAndRateLimitRetryDoNotResendSuccessfulJobs() {
        var success = recipient(sequence + 401); var blocked = recipient(sequence + 402); var limited = recipient(sequence + 403);
        for (var r : List.of(success, blocked, limited)) directory.test(r.id(), BOT, clock.now);
        telegram.failures.put(blocked.chatId(), new TelegramApi.Failure(403, 0, null));
        telegram.failures.put(limited.chatId(), new TelegramApi.Failure(429, 45, null));
        worker.dispatchOnce();
        assertThat(store.jdbc().queryForObject("SELECT status FROM telegram_deliveries WHERE recipient_id=?", String.class, success.id())).isEqualTo("SENT");
        assertThat(store.jdbc().queryForObject("SELECT status FROM telegram_deliveries WHERE recipient_id=?", String.class, blocked.id())).isEqualTo("FAILED");
        assertThat(store.jdbc().queryForObject("SELECT status FROM telegram_deliveries WHERE recipient_id=?", String.class, limited.id())).isEqualTo("PENDING");
        clock.now += 44_000; worker.dispatchOnce(); assertThat(telegram.sent).hasSize(1);
        clock.now += 1000; worker.dispatchOnce(); worker.dispatchOnce();
        assertThat(telegram.sent).hasSize(2);
        assertThat(store.recipient(blocked.id()).lastError()).contains("403");
    }

    @Test void configurationChangesAndRevocationCancelQueuedAlertsWithoutRecoveryMessages() {
        var r = recipient(sequence + 500); var d = device(); configure(d, 1, List.of(r.id()));
        long at = feed(engine, d, clock.now, 60_000, 31);
        engine.saveRule(d.id, new AlertDtos.RuleUpdate(false, 30.0, 1, List.of(r.id())), null);
        assertThat(store.active(d.id)).isEmpty(); worker.dispatchOnce(); assertThat(telegram.sent).isEmpty();
        assertThat(store.history(d.id, 0).items().getFirst().endReason()).isEqualTo("CONFIGURATION_CHANGED");
        configure(d, 1, List.of(r.id())); at = feed(engine, d, at + 2000, 60_000, 31);
        d.status = "REVOKED"; devices.saveAndFlush(d); engine.sweep(); worker.dispatchOnce();
        assertThat(store.active(d.id)).isEmpty(); assertThat(telegram.sent).isEmpty();
        assertThat(store.history(d.id, 0).items()).noneMatch(e -> "RECOVERY".equals(e.kind()));
    }

    @Test void expiredJobsAndDisabledRecipientsAreNotSent() {
        var r = recipient(sequence + 600); directory.test(r.id(), BOT, clock.now);
        clock.now += 900_000; worker.dispatchOnce();
        assertThat(store.jdbc().queryForObject("SELECT status FROM telegram_deliveries WHERE recipient_id=?", String.class, r.id())).isEqualTo("CANCELLED");
        var other = recipient(sequence + 601); directory.test(other.id(), BOT, clock.now);
        directory.update(other.id(), new AlertDtos.RecipientUpdate("Disabled", false), BOT);
        worker.dispatchOnce(); assertThat(telegram.sent).isEmpty();
    }

    @Test void endpointsEnforceAdminCsrfDeviceGrantsAndValidation() throws Exception {
        var d = device(); var r = recipient(sequence + 700);
        String username = "alert_" + UUID.randomUUID().toString().substring(0, 8);
        var viewer = accounts.create(new Dtos.CreateUser(username, "TemporaryPass!123"));
        var u = users.findById(viewer.id()).orElseThrow(); u.mustChangePassword = false; users.saveAndFlush(u);
        mvc.perform(get("/api/admin/telegram/recipients").with(user(username).roles("VIEWER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/devices/" + d.id + "/alert-status").with(user(username).roles("VIEWER"))).andExpect(status().isForbidden());
        accounts.assign(u.id, List.of(d.id));
        mvc.perform(get("/api/devices/" + d.id + "/alert-status").with(user(username).roles("VIEWER"))).andExpect(status().isOk()).andExpect(jsonPath("$.dataStatus").value("DISABLED"));
        String path = "/api/admin/devices/" + d.id + "/alert-rule";
        String valid = json.writeValueAsString(new AlertDtos.RuleUpdate(true, 30.0, 5, List.of(r.id())));
        mvc.perform(put(path).with(user("admin").roles("ADMIN")).contentType("application/json").content(valid)).andExpect(status().isForbidden());
        mvc.perform(put(path).with(user("admin").roles("ADMIN")).with(csrf()).contentType("application/json").content(valid)).andExpect(status().isOk()).andExpect(jsonPath("$.recoveryThresholdC").value(29.5));
        mvc.perform(put(path).with(user("admin").roles("ADMIN")).with(csrf()).contentType("application/json").content(valid.replace("\"windowMinutes\":5", "\"windowMinutes\":0"))).andExpect(status().isBadRequest());
        mvc.perform(put(path).with(user("admin").roles("ADMIN")).with(csrf()).contentType("application/json").content(valid.replace("\"windowMinutes\":5", "\"windowMinutes\":1.5"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/alerts?page=0&deviceId=" + d.id).with(user("admin").roles("ADMIN"))).andExpect(status().isOk()).andExpect(jsonPath("$.size").value(25));
        mvc.perform(get("/admin/alerts")).andExpect(status().isOk()).andExpect(forwardedUrl("/index.html"));
        assertThatThrownBy(() -> engine.saveRule(d.id, new AlertDtos.RuleUpdate(true, 30.0, 5, List.of(r.id())), BOT + 1)).isInstanceOf(ApiException.class);
    }

    @Test void httpIngestStillSucceedsWithoutAnyTelegramCall() throws Exception {
        var d = device(); var r = recipient(sequence + 800); configure(d, 1, List.of(r.id()));
        telegram.failures.put(r.chatId(), new TelegramApi.Failure(500, 0, null));
        var reading = new Dtos.Reading(true, 31.0, System.currentTimeMillis(), 5, -50, "192.168.1.55", "1.0.0");
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", d.id).header("Authorization", "Bearer " + "a".repeat(64)).contentType("application/json").content(json.writeValueAsString(reading)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.temperatureC").value(31.0));
        assertThat(telegram.sent).isEmpty();
    }

    @Test void unapprovedRecipientCannotBeEnabledByRenamingAndGroupMigrationKeepsTheRegistration() {
        var code = directory.createCode(users.findByUsername("admin").orElseThrow(), telegram.identity(), clock.now);
        long chat = -sequence - 900;
        var wrongBot = new TelegramApi.Update(++sequence, chat, "group", "Nhóm", "/start@another_bot " + code.code(), null, false);
        assertThat(directory.process(telegram.identity(), wrongBot, clock.now)).isNull();
        directory.process(telegram.identity(), new TelegramApi.Update(++sequence, chat, "group", "Nhóm", "/start " + code.code(), null, false), clock.now);
        var r = store.recipients().stream().filter(v -> v.chatId() == chat).findFirst().orElseThrow();
        directory.update(r.id(), new AlertDtos.RecipientUpdate("Đổi tên", false), BOT);
        assertThatThrownBy(() -> directory.update(r.id(), new AlertDtos.RecipientUpdate("Đổi tên", true), BOT)).isInstanceOf(ApiException.class);
        directory.approve(r.id(), BOT);
        directory.process(telegram.identity(), new TelegramApi.Update(++sequence, chat, "group", "Nhóm", "", chat - 1000, false), clock.now);
        assertThat(store.recipient(r.id()).chatId()).isEqualTo(chat - 1000);
        assertThat(store.recipient(r.id()).status()).isEqualTo("ACTIVE");
    }

    @Test void offlineAlarmBacklogDoesNotStarveNewTestMessagesAndClaimsAreExclusive() {
        var ids = new ArrayList<String>();
        for (int i = 0; i < 26; i++) ids.add(recipient(sequence + 1000 + i).id());
        var d = device(); configure(d, 1, ids);
        long at = feed(engine, d, clock.now, 60_000, 31);
        clock.now = at + 10_000;
        var testRecipient = recipient(sequence + 2000);
        directory.test(testRecipient.id(), BOT, clock.now);
        worker.dispatchOnce(); worker.dispatchOnce();
        assertThat(telegram.sent).hasSize(1); assertThat(telegram.sent.getFirst().message()).contains("Tin nhắn thử");
        var next = recipient(sequence + 3000); directory.test(next.id(), BOT, clock.now);
        var job = store.due(clock.now).stream().filter(j -> j.recipientId().equals(next.id())).findFirst().orElseThrow();
        assertThat(store.claim(job, clock.now)).isTrue(); assertThat(store.claim(job, clock.now)).isFalse();
        clock.now += 60_000;
        assertThat(store.due(clock.now)).anyMatch(j -> j.id().equals(job.id()));
    }

    @Test void networkFailuresStopAfterFiveAttemptsAndDoNotLeakTheToken() {
        var r = recipient(sequence + 4000); directory.test(r.id(), BOT, clock.now);
        for (int attempt = 1; attempt <= 5; attempt++) {
            telegram.failures.put(r.chatId(), new TelegramApi.Failure(0, 0, null));
            worker.dispatchOnce();
            if (attempt < 5) clock.now += 30_000L << (attempt - 1);
        }
        assertThat(store.jdbc().queryForObject("SELECT status FROM telegram_deliveries WHERE recipient_id=?", String.class, r.id())).isEqualTo("FAILED");
        assertThat(store.jdbc().queryForObject("SELECT attempts FROM telegram_deliveries WHERE recipient_id=?", Integer.class, r.id())).isEqualTo(5);
        worker.dispatchOnce(); assertThat(telegram.sent).isEmpty();
    }

    @Test void removingARecipientCancelsTheirUnsentAlertWithoutResettingTheWindow() {
        var first = recipient(sequence + 5000); var second = recipient(sequence + 6000); var d = device();
        configure(d, 1, List.of(first.id(), second.id())); feed(engine, d, clock.now, 60_000, 31);
        long revision = store.rule(d.id).revision();
        engine.saveRule(d.id, new AlertDtos.RuleUpdate(true, 30.0, 1, List.of(second.id())), BOT);
        assertThat(store.rule(d.id).revision()).isEqualTo(revision); assertThat(engine.status(d.id).dataStatus()).isEqualTo("READY");
        worker.dispatchOnce(); assertThat(telegram.sent).hasSize(1); assertThat(telegram.sent.getFirst().chatId()).isEqualTo(second.chatId());
        assertThat(store.jdbc().queryForObject("SELECT status FROM telegram_deliveries WHERE recipient_id=?", String.class, first.id())).isEqualTo("CANCELLED");
    }

    @Test void recoveryDuringAnInFlightSendStillReachesTheConfirmedRecipient() {
        var r = recipient(sequence + 7000); var d = device(); configure(d, 1, List.of(r.id()));
        long at = feed(engine, d, clock.now, 60_000, 31);
        var job = store.due(clock.now).getFirst(); assertThat(store.claim(job, clock.now)).isTrue();
        feed(engine, d, at + 2000, 60_000, 20);
        assertThat(store.active(d.id)).isEmpty();
        store.sent(job, clock.now, 42);
        assertThat(store.jdbc().queryForObject("SELECT status FROM telegram_deliveries WHERE id=?", String.class, job.id())).isEqualTo("SENT");
        worker.dispatchOnce();
        assertThat(telegram.sent).hasSize(1); assertThat(telegram.sent.getFirst().message()).contains("ĐÃ PHỤC HỒI");
    }

    private void contact(Device d) {
        var saved=devices.findById(d.id).orElseThrow();
        var m=new Dtos.Measurement(d.id,true,25.0,clock.now,clock.now,"test-"+UUID.randomUUID(),null,null);
        DeviceConnection.accepted(saved,m,connectionStore.timeout(d.id),clock.now);
        saved.lastSeenAt=clock.now; saved.lastSampledAt=clock.now; saved.lastSampleId=m.sampleId();
        devices.saveAndFlush(saved);
        d.lastSeenAt=saved.lastSeenAt; d.lastSampledAt=saved.lastSampledAt;
        d.receptionInterruptedAt=saved.receptionInterruptedAt; d.recoveryStartedAt=saved.recoveryStartedAt;
        d.recoverySampledAt=saved.recoverySampledAt; d.recoverySampleId=saved.recoverySampleId;
    }
    private void recover(Device d) {
        contact(d); connection.evaluate(d.id,false);
        assertThat(connectionStore.active(d.id)).isPresent();
        assertThat(connection.rule(d.id).state()).isEqualTo("RECOVERING");
        clock.now+=5000; contact(d); connection.evaluate(d.id,false);
    }
    private void monitor(Device d, List<String> recipients) { connection.save(d.id, new ConnectionAlertDtos.Update(true, 60, recipients), BOT); }

    @Test void recoveryCandidateSurvivesEngineRestartAndExpiresWithoutClosingIncident() {
        var r=recipient(sequence+8990); var d=device(); contact(d); monitor(d,List.of(r.id()));
        clock.now+=60_000; connection.sweep(); worker.dispatchOnce();
        var episode=connectionStore.active(d.id).orElseThrow().id();
        clock.now+=1000; contact(d); connection.evaluate(d.id,false);
        var first=devices.findById(d.id).orElseThrow().recoveryStartedAt;
        assertThat(first).isNotNull();
        var restarted=new ConnectionAlertEngine(connectionStore,store,devices,clock,transactions);
        restarted.sweep(); assertThat(restarted.rule(d.id).state()).isEqualTo("RECOVERING");
        assertThat(connectionStore.active(d.id).orElseThrow().id()).isEqualTo(episode);
        clock.now+=15_001; restarted.sweep();
        assertThat(restarted.rule(d.id).state()).isEqualTo("OFFLINE");
        contact(d); restarted.evaluate(d.id,false);
        assertThat(devices.findById(d.id).orElseThrow().recoveryStartedAt).isGreaterThan(first);
        assertThat(connectionStore.active(d.id)).isPresent();
        clock.now+=5000; contact(d); restarted.evaluate(d.id,false); restarted.sweep();
        worker.dispatchOnce();
        assertThat(connectionStore.active(d.id)).isEmpty();
        assertThat(telegram.sent).hasSize(2);
    }

    @Test void disconnectAlertsAreIndependentOfTemperatureAndSendOncePerOutage() {
        var r = recipient(sequence + 8000); var d = device(); contact(d); monitor(d, List.of(r.id()));
        assertThat(store.rule(d.id).enabled()).isFalse();
        clock.now += 59_999; connection.sweep(); assertThat(connectionStore.active(d.id)).isEmpty();
        clock.now++; connection.sweep(); connection.sweep(); worker.dispatchOnce();
        assertThat(telegram.sent).hasSize(1); assertThat(telegram.sent.getFirst().message()).contains("ESP MẤT LIÊN LẠC", d.id, "60 giây", "UTC+7");
        assertThat(connection.rule(d.id).state()).isEqualTo("OFFLINE");
        var event = store.history(d.id, 0).items().getFirst();
        assertThat(event.category()).isEqualTo("CONNECTION"); assertThat(event.deviceName()).isEqualTo(d.name); assertThat(event.averageC()).isNull();
        clock.now += 2000; recover(d); worker.dispatchOnce();
        assertThat(telegram.sent).hasSize(2); assertThat(telegram.sent.getLast().message()).contains("ESP ĐÃ KẾT NỐI LẠI");
        assertThat(connection.rule(d.id).state()).isEqualTo("ONLINE");
        connection.sweep(); assertThat(store.history(d.id, 0).items()).hasSize(2);
        clock.now += 60_000; connection.sweep(); worker.dispatchOnce();
        assertThat(telegram.sent).hasSize(3); assertThat(connectionStore.active(d.id)).isPresent();
    }

    @Test void briefGapsAndSensorErrorsDoNotCreateDisconnectAlerts() throws Exception {
        var r = recipient(sequence + 8100); var d = device(); contact(d); monitor(d, List.of(r.id()));
        clock.now += 59_000; connection.sweep(); contact(d); connection.evaluate(d.id, false);
        assertThat(store.history(d.id, 0).items()).isEmpty();
        var reading = new Dtos.Reading(false, null, clock.millis(), 5, -60, "192.168.1.55", "1.3.0");
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", d.id).header("Authorization", "Bearer " + "a".repeat(64))
            .contentType("application/json").content(json.writeValueAsString(reading))).andExpect(status().isOk());
        assertThat(devices.findById(d.id).orElseThrow().lastSeenAt).isNotNull();
        worker.dispatchOnce(); assertThat(telegram.sent).isEmpty();
    }

    @Test void scheduledSweepDetectsSilenceWithoutAnotherIngestRequest() {
        var r = recipient(sequence + 8110); var d = device(); contact(d); monitor(d, List.of(r.id()));
        clock.now += 60_000;
        // Exercise the real Spring scheduler: no explicit sweep or received event.
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(connectionStore.active(d.id)).isPresent());
        worker.dispatchOnce();
        assertThat(telegram.sent).hasSize(1);
        assertThat(telegram.sent.getFirst().message()).contains("ESP MẤT LIÊN LẠC");
    }

    @Test void reconnectMessagesKeepThePreviousContactButUseSeparateEventTimes() {
        var r = recipient(sequence + 8120); var d = device(); contact(d); monitor(d, List.of(r.id()));
        clock.now += 60_000; connection.sweep(); worker.dispatchOnce();
        clock.now += 5000; recover(d); worker.dispatchOnce();
        assertThat(telegram.sent).hasSize(2);
        var lost = telegram.sent.getFirst().message().lines().toList();
        var restored = telegram.sent.getLast().message().lines().toList();
        assertThat(lost.stream().filter(line -> line.startsWith("Liên lạc cuối trước sự cố:")).findFirst().orElseThrow())
            .isEqualTo(restored.stream().filter(line -> line.startsWith("Liên lạc cuối trước sự cố:")).findFirst().orElseThrow());
        assertThat(lost.stream().filter(line -> line.startsWith("Thời gian:")).findFirst().orElseThrow())
            .isNotEqualTo(restored.stream().filter(line -> line.startsWith("Thời gian:")).findFirst().orElseThrow());
    }

    @Test void delayedSchedulerPreservesLossTimeAndWaitsForSpacedRecovery() throws Exception {
        var r = recipient(sequence + 8130); var d = device(); contact(d); monitor(d, List.of(r.id()));
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var blocker = scheduler.schedule(() -> {
            entered.countDown();
            try { release.await(10, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }, Instant.now());
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            clock.now += 180_000;
            assertThat(connectionStore.active(d.id)).isEmpty();
            release.countDown();
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(connectionStore.active(d.id)).isPresent());
            worker.dispatchOnce();
            // A fresh accepted contact arrives immediately after the delayed sweep.
            recover(d);
            clock.now += 1000; worker.dispatchOnce();
            assertThat(telegram.sent).hasSize(2);
            var lostTime = telegram.sent.getFirst().message().lines().filter(line -> line.startsWith("Thời gian:")).findFirst().orElseThrow();
            var restoredTime = telegram.sent.getLast().message().lines().filter(line -> line.startsWith("Thời gian:")).findFirst().orElseThrow();
            assertThat(restoredTime).isNotEqualTo(lostTime);
            var episode = store.jdbc().queryForMap("SELECT started_at,ended_at,last_seen_at FROM connection_alert_episodes WHERE device_id=?", d.id);
            assertThat(((Number) episode.get("ended_at")).longValue()).isEqualTo(((Number) episode.get("started_at")).longValue()+5000);
            assertThat(((Number) episode.get("started_at")).longValue() - ((Number) episode.get("last_seen_at")).longValue()).isEqualTo(180_000);
        } finally { release.countDown(); blocker.cancel(true); }
    }

    @Test void monitoringAnEspWithNoReadingsStartsAtEnableTime() {
        var r = recipient(sequence + 8200); var d = device(); monitor(d, List.of(r.id()));
        assertThat(connection.rule(d.id).state()).isEqualTo("WAITING");
        clock.now += 60_000; connection.sweep(); worker.dispatchOnce();
        assertThat(telegram.sent).hasSize(1); assertThat(telegram.sent.getFirst().message()).contains("Chưa nhận dữ liệu");
        var previous = connectionStore.active(d.id).orElseThrow().id();
        var restarted = new ConnectionAlertEngine(connectionStore, store, devices, clock, transactions);
        restarted.sweep(); clock.now += 60_000; restarted.sweep(); worker.dispatchOnce();
        assertThat(connectionStore.active(d.id).orElseThrow().id()).isEqualTo(previous); assertThat(telegram.sent).hasSize(1);
    }

    @Test void backendRestartAllowsOneTimeoutForDevicesToResumeBeforeDeclaringOffline() {
        var r = recipient(sequence + 8300); var d = device(); contact(d); monitor(d, List.of(r.id()));
        clock.now += 600_000;
        var restarted = new ConnectionAlertEngine(connectionStore, store, devices, clock, transactions);
        restarted.sweep(); assertThat(connectionStore.active(d.id)).isEmpty();
        clock.now += 59_999; restarted.sweep(); assertThat(connectionStore.active(d.id)).isEmpty();
        clock.now++; restarted.sweep(); assertThat(connectionStore.active(d.id)).isPresent();
    }

    @Test void reconnectCancelsUnsentAlertsAndLateAcknowledgementsStillReceiveRecovery() {
        var sentLate = recipient(sequence + 8400); var unsent = recipient(sequence + 8500); var d = device(); contact(d);
        monitor(d, List.of(sentLate.id(), unsent.id())); clock.now += 60_000; connection.sweep();
        var job = store.due(clock.now).stream().filter(j -> j.recipientId().equals(sentLate.id())).findFirst().orElseThrow();
        assertThat(store.claim(job, clock.now)).isTrue();
        clock.now += 1000; recover(d);
        worker.dispatchOnce(); assertThat(telegram.sent).isEmpty();
        store.sent(job, clock.now, 42); worker.dispatchOnce();
        assertThat(telegram.sent).hasSize(1); assertThat(telegram.sent.getFirst().chatId()).isEqualTo(sentLate.chatId());
        assertThat(telegram.sent.getFirst().message()).contains("ESP ĐÃ KẾT NỐI LẠI");
        assertThat(store.jdbc().queryForObject("SELECT status FROM telegram_deliveries WHERE recipient_id=?", String.class, unsent.id())).isEqualTo("CANCELLED");
    }

    @Test void disconnectConfigurationChangesRevocationAndRecipientDisableCancelPendingMessages() {
        var r = recipient(sequence + 8600); var d = device(); contact(d); monitor(d, List.of(r.id()));
        clock.now += 60_000; connection.sweep();
        connection.save(d.id, new ConnectionAlertDtos.Update(false, 60, List.of(r.id())), null);
        worker.dispatchOnce(); assertThat(telegram.sent).isEmpty(); assertThat(connectionStore.active(d.id)).isEmpty();
        monitor(d, List.of(r.id())); clock.now += 60_000; connection.sweep();
        directory.update(r.id(), new AlertDtos.RecipientUpdate("Disabled", false), BOT);
        worker.dispatchOnce(); assertThat(telegram.sent).isEmpty();
        d.status = "REVOKED"; devices.saveAndFlush(d); connection.sweep();
        assertThat(connectionStore.active(d.id)).isEmpty(); assertThat(connection.rule(d.id).state()).isEqualTo("DISABLED");
        assertThat(store.history(d.id, 0).items()).noneMatch(e -> "RECOVERY".equals(e.kind()));
    }

    @Test void disconnectEndpointsRequireAdminCsrfActiveRecipientsAndIntegerTimeout() throws Exception {
        var d = device(); var r = recipient(sequence + 8700); String path = "/api/admin/devices/" + d.id + "/connection-alert";
        var valid = new ConnectionAlertDtos.Update(true, 60, List.of(r.id())); String body = json.writeValueAsString(valid);
        var viewer = accounts.create(new Dtos.CreateUser("connection_" + UUID.randomUUID().toString().substring(0, 8), "TemporaryPass!123"));
        var account = users.findById(viewer.id()).orElseThrow(); account.mustChangePassword = false; users.saveAndFlush(account);
        mvc.perform(get(path).with(user(account.username).roles("VIEWER"))).andExpect(status().isForbidden());
        mvc.perform(put(path).with(user("admin").roles("ADMIN")).contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(put(path).with(user("admin").roles("ADMIN")).with(csrf()).contentType("application/json").content(body))
            .andExpect(status().isOk()).andExpect(jsonPath("$.timeoutSeconds").value(60));
        mvc.perform(put(path).with(user("admin").roles("ADMIN")).with(csrf()).contentType("application/json").content(body.replace("\"timeoutSeconds\":60", "\"timeoutSeconds\":14"))).andExpect(status().isBadRequest());
        mvc.perform(put(path).with(user("admin").roles("ADMIN")).with(csrf()).contentType("application/json").content(body.replace("\"timeoutSeconds\":60", "\"timeoutSeconds\":60.5"))).andExpect(status().isBadRequest());
        mvc.perform(put(path).with(user("admin").roles("ADMIN")).with(csrf()).contentType("application/json").content(body.replace(r.id(), UUID.randomUUID().toString()))).andExpect(status().isNotFound());
        assertThatThrownBy(() -> connection.save(d.id, valid, BOT + 1)).isInstanceOf(ApiException.class);
    }

    @Test void onlyCommittedIngestRecoversTheConnectionIncludingAnErroringSensor() throws Exception {
        var r = recipient(sequence + 8800); var d = device(); d.lastSeenAt = clock.now - 120_000; devices.saveAndFlush(d); monitor(d, List.of(r.id()));
        store.jdbc().update("UPDATE connection_alert_rules SET monitoring_since=? WHERE device_id=?", clock.now - 60_000, d.id);
        connection.sweep(); worker.dispatchOnce(); assertThat(connectionStore.active(d.id)).isPresent();
        var invalid = new Dtos.Reading(true, null, clock.millis(), 5, -60, "192.168.1.55", "1.3.0");
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", d.id).header("Authorization", "Bearer " + "a".repeat(64))
            .contentType("application/json").content(json.writeValueAsString(invalid))).andExpect(status().isBadRequest());
        assertThat(connectionStore.active(d.id)).isPresent();
        var valid = new Dtos.Reading(false, null, clock.millis(), 5, -60, "192.168.1.55", "1.3.0");
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", d.id).header("Authorization", "Bearer " + "a".repeat(64))
            .contentType("application/json").content(json.writeValueAsString(valid))).andExpect(status().isOk());
        assertThat(connectionStore.active(d.id)).isPresent();
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", d.id).header("Authorization", "Bearer " + "a".repeat(64))
            .contentType("application/json").content(json.writeValueAsString(valid))).andExpect(status().isOk());
        assertThat(connectionStore.active(d.id)).isPresent(); // Duplicate cannot recover.
        clock.now += 5000;
        var second = new Dtos.Reading(false,null,clock.millis(),10,-60,"192.168.1.55","1.3.0");
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", d.id).header("Authorization", "Bearer " + "a".repeat(64))
            .contentType("application/json").content(json.writeValueAsString(second))).andExpect(status().isOk());
        assertThat(connectionStore.active(d.id)).isEmpty(); clock.now += 2000; worker.dispatchOnce();
        assertThat(telegram.sent).hasSize(2); assertThat(telegram.sent.getLast().message()).contains("ESP ĐÃ KẾT NỐI LẠI");
    }

    @Test void monitoringSnapshotOnlyExposesGrantedApprovedDevicesWithoutRecipientDetails() throws Exception {
        var allowed = device(); var hidden = device(); var r = recipient(sequence + 8900);
        configure(allowed, 5, List.of(r.id())); monitor(allowed, List.of(r.id()));
        var viewer = accounts.create(new Dtos.CreateUser("monitor_" + UUID.randomUUID().toString().substring(0, 8), "TemporaryPass!123"));
        var account = users.findById(viewer.id()).orElseThrow(); account.mustChangePassword = false; users.saveAndFlush(account);
        mvc.perform(get("/api/monitoring")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/monitoring").with(user(account.username).roles("VIEWER"))).andExpect(status().isOk()).andExpect(jsonPath("$.devices.length()").value(0));
        accounts.assign(account.id, List.of(allowed.id));
        var response = mvc.perform(get("/api/monitoring").with(user(account.username).roles("VIEWER"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.devices.length()").value(1)).andExpect(jsonPath("$.devices[0].deviceId").value(allowed.id))
            .andExpect(jsonPath("$.devices[0].temperature.thresholdC").value(30)).andExpect(jsonPath("$.devices[0].connection.timeoutSeconds").value(60))
            .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain(hidden.id, r.id(), "recipientIds", "chatId", "secret", "token");
        allowed.status = "REVOKED"; devices.saveAndFlush(allowed);
        mvc.perform(get("/api/monitoring").with(user(account.username).roles("VIEWER"))).andExpect(status().isOk()).andExpect(jsonPath("$.devices.length()").value(0));
    }
}
