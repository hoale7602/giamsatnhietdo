package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.*;
import java.time.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.system.*;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc @ActiveProfiles("test") @ExtendWith(OutputCaptureExtension.class) @RecordApplicationEvents
@TestPropertySource(properties = {"spring.datasource.url=jdbc:h2:mem:ingest-failures;MODE=MSSQLServer;DB_CLOSE_DELAY=-1", "logging.level.vn.iot.thermo.IngestDiagnostics=DEBUG", "server.tomcat.connection-timeout=2s"})
@Import(IngestFailureIntegrationTest.Stores.class)
class IngestFailureIntegrationTest {
    static class FaultStore extends TestTemperatureStore {
        Runnable onSave = () -> {};
        @Override public Dtos.Measurement save(Dtos.Measurement m) { onSave.run(); return super.save(m); }
    }
    static class TestClock extends Clock {
        volatile long now=System.currentTimeMillis();
        public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}
        public Instant instant(){return Instant.ofEpochMilli(now);}
    }
    @TestConfiguration static class Stores {
        @Bean FaultStore store() { return new FaultStore(); }
        @Bean @Primary TestClock retryClock(){return new TestClock();}
    }
    @Autowired MockMvc mvc; @Autowired ObjectMapper json; @Autowired FaultStore store;
    @Autowired DeviceService devices; @MockitoSpyBean DeviceRepository repository; @Autowired UserRepository users;
    @Autowired ApplicationEvents events;
    @Autowired TelemetryService telemetry;@Autowired TelemetryReceipts receipts;@Autowired TestClock clock;@Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;
    String id, secret;
    @BeforeEach void setup() {
        clock.now=System.currentTimeMillis();
        store.onSave = () -> {}; store.unavailable = false;
        secret = Secrets.randomHex(32); var admin = users.findByUsername("admin").orElseThrow();
        var code = devices.createCode(admin).code();
        id = devices.register(new Dtos.Registration(code, UUID.randomUUID().toString(), secret, "02:11:22:33:44:77", "ESP32", "1.3.2")).deviceId();
        devices.update(id, new Dtos.DeviceUpdate("Diagnostic ESP", "Test only"), admin, true);
    }
    @AfterEach void cleanup() { store.onSave = () -> {}; store.unavailable = false; }
    private Dtos.Reading identified(long at,long sequence,double value){return new Dtos.Reading(true,value,at,100,-50,"192.168.1.4","1.3.3","a".repeat(32),sequence);}
    private Dtos.Measurement accept(Dtos.Reading r){return telemetry.accept(id,"Bearer "+secret,r);}
    @Test void lostAckRetryReturnsOriginalIdentityAndTimeWithoutRefreshingOnlineOrAlertingTwice() {
        var r=identified(clock.millis()-1000,1,29.5);var first=accept(r);
        long seen=repository.findById(id).orElseThrow().lastSeenAt;clock.now+=120_000;
        var second=accept(r);
        assertThat(second).isEqualTo(first);assertThat(second.sampledAt()).isEqualTo(r.sampledAt());
        assertThat(repository.findById(id).orElseThrow().lastSeenAt).isEqualTo(seen);
        assertThat(events.stream(TelemetryService.Accepted.class).count()).isEqualTo(1);
    }
    @Test void oldValidSampleOnlyContributesHistoryAndCannotReplaceLatestOrDeviceMetadata() {
        long at=clock.millis();var newer=accept(identified(at-1000,2,32));
        clock.now+=1000;accept(identified(at-7000,1,28));
        assertThat(store.latest(id).orElseThrow()).isEqualTo(newer);
        var d=repository.findById(id).orElseThrow();assertThat(d.lastSampledAt).isEqualTo(newer.sampledAt());assertThat(d.lastSeenAt).isEqualTo(newer.receivedAt());
        assertThat(events.stream(TelemetryService.Accepted.class).count()).isEqualTo(1);
    }
    @Test void conflictingPayloadForSameIdentityIsRejectedBeforeFirebase() {
        long at=clock.millis()-1000;accept(identified(at,1,29));AtomicBoolean called=new AtomicBoolean();store.onSave=()->called.set(true);
        assertThatThrownBy(()->accept(identified(at,1,35))).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.status.value()).isEqualTo(409));
        assertThat(called).isFalse();assertThat(store.latest(id).orElseThrow().temperatureC()).isEqualTo(29);
    }
    @Test void retryAfterFirebaseWasWrittenButSqlFailedCompletesExactlyOnce() {
        var r=identified(clock.millis()-1000,1,29);doThrow(new org.springframework.dao.DataAccessResourceFailureException("test only")).when(repository).saveAndFlush(any(Device.class));
        assertThatThrownBy(()->accept(r)).isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class);
        assertThat(receipts.find(id,"a".repeat(32)+"-1").orElseThrow().completed()).isFalse();
        assertThat(repository.findById(id).orElseThrow().lastSeenAt).isNull();reset(repository);
        var result=accept(r);assertThat(result.sampledAt()).isEqualTo(r.sampledAt());
        assertThat(events.stream(TelemetryService.Accepted.class).count()).isEqualTo(1);
    }
    @Test void receiptSurvivesServiceRecreationAndLegacyRequestsAreIdempotent() {
        long at=clock.millis()-1000;var r=new Dtos.Reading(true,29.0,at,5,-50,"192.168.1.4","1.3.2");
        var first=accept(r);var reopened=new TelemetryReceipts(jdbc);
        assertThat(reopened.find(id,first.sampleId()).orElseThrow().completed()).isTrue();
        clock.now+=120_000;assertThat(accept(r)).isEqualTo(first);
    }
    @Test void concurrentRetriesPublishOneAcceptedSample() throws Exception {
        var r=identified(clock.millis()-1000,1,29);var start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(4)) {
            var tasks=new ArrayList<Future<Dtos.Measurement>>();
            for(int i=0;i<4;i++)tasks.add(executor.submit(()->{start.await();return accept(r);}));start.countDown();
            var first=tasks.getFirst().get(10,TimeUnit.SECONDS);
            for(var task:tasks)assertThat(task.get(10,TimeUnit.SECONDS)).isEqualTo(first);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM telemetry_receipts WHERE device_id=? AND completed=1",Integer.class,id)).isEqualTo(1);
        assertThat(events.stream(TelemetryService.Accepted.class).count()).isEqualTo(1);
    }
    @Test void unknownExpiredSampleIsRejectedAndReceiptCleanupDoesNotTouchRecentSamples() {
        assertThatThrownBy(()->accept(identified(clock.millis()-31000,1,29))).isInstanceOf(ApiException.class);
        var good=accept(identified(clock.millis()-1000,2,29));
        jdbc.update("UPDATE telemetry_receipts SET received_at=? WHERE device_id=?",clock.millis()-86_400_001,id);
        receipts.prune(clock.millis()-86_400_000);assertThat(receipts.find(id,good.sampleId())).isEmpty();
        accept(identified(clock.millis(),3,30));receipts.prune(clock.millis()-86_400_000);
        assertThat(receipts.find(id,"a".repeat(32)+"-3")).isPresent();
    }
    @Test void newBootMayRestartSequenceWithoutCollidingWithPriorBoot() {
        long at=clock.millis();var old=identified(at-1000,1,29);var first=accept(old);
        var rebooted=new Dtos.Reading(true,30.0,at,1,-50,"192.168.1.4","1.3.3","b".repeat(32),1L);
        var second=accept(rebooted);assertThat(second.sampleId()).isNotEqualTo(first.sampleId());
        assertThat(accept(old)).isEqualTo(first);assertThat(store.latest(id).orElseThrow()).isEqualTo(second);
    }
    @Test void invalidOrIncompleteIdentityIsRejectedWithoutCreatingReceipt() throws Exception {
        for(Long sequence:new Long[]{null,0L,4294967296L}) {
            var invalid=new Dtos.Reading(true,29.0,clock.millis(),1,-50,"192.168.1.4","1.3.3","a".repeat(32),sequence);
            mvc.perform(post("/api/ingest/temperature").header("X-Device-Id",id).header("Authorization","Bearer "+secret)
                .contentType("application/json").content(json.writeValueAsBytes(invalid))).andExpect(status().isBadRequest());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM telemetry_receipts WHERE device_id=?",Integer.class,id)).isZero();
    }
    @Test void concurrentConflictingPayloadsCannotCorruptTheWinningSample() throws Exception {
        long at=clock.millis()-1000;var start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)) {
            var tasks=new ArrayList<Future<Integer>>();
            for(double value:new double[]{29,35})tasks.add(executor.submit(()->{start.await();try{accept(identified(at,1,value));return 200;}catch(ApiException e){return e.status.value();}}));
            start.countDown();var codes=new ArrayList<Integer>();for(var t:tasks)codes.add(t.get(10,TimeUnit.SECONDS));
            assertThat(codes).containsExactlyInAnyOrder(200,409);
        }
        var latest=store.latest(id).orElseThrow();var ack=accept(identified(at,1,latest.temperatureC()));
        assertThat(ack).isEqualTo(latest);assertThat(events.stream(TelemetryService.Accepted.class).count()).isEqualTo(1);
    }
    @Test void olderRequestFinishingAfterNewerCannotRollBackDeviceOrLiveStream() throws Exception {
        long at=clock.millis();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var calls=new AtomicInteger();
        store.onSave=()->{if(calls.getAndIncrement()==0){entered.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException("test deadline");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new RuntimeException(e);}}};
        try(var executor=Executors.newSingleThreadExecutor()) {
            var old=executor.submit(()->accept(identified(at-7000,1,28)));
            assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
            var current=accept(identified(at-1000,2,32));release.countDown();old.get(5,TimeUnit.SECONDS);
            assertThat(store.latest(id).orElseThrow()).isEqualTo(current);
            assertThat(repository.findById(id).orElseThrow().lastSampledAt).isEqualTo(current.sampledAt());
        }finally{release.countDown();}
        assertThat(events.stream(TelemetryService.Accepted.class).count()).isEqualTo(1);
    }
    private Dtos.Reading reading() { return new Dtos.Reading(true, 29.5, System.currentTimeMillis(), 100, -50, "192.168.1.4", "1.3.2"); }
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder upload(String rid) throws Exception {
        return post("/api/ingest/temperature").header("Authorization", "Bearer " + secret).header("X-Device-Id", id).header("X-Request-Id", rid).contentType("application/json").content(json.writeValueAsBytes(reading()));
    }
    @Test void delayedFirebaseDoesNotHoldSqlTransactionAndTraceIdentifiesEachPhase(CapturedOutput logs) throws Exception {
        AtomicBoolean waitedWithoutTransaction = new AtomicBoolean();
        store.onSave = () -> {
            waitedWithoutTransaction.set(!TransactionSynchronizationManager.isActualTransactionActive());
            try { Thread.sleep(35); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new RuntimeException(e); }
        };
        mvc.perform(upload("diag-delayed-0001")).andExpect(status().isOk()).andExpect(header().string("X-Request-Id", "diag-delayed-0001"));
        assertThat(waitedWithoutTransaction).isTrue();
        assertThat(repository.findById(id).orElseThrow().lastSeenAt).isNotNull();
        assertThat(logs.getOut()).contains("rid=diag-delayed-0001", "SQL_AUTH=", "FIREBASE_WRITE=", "SQL_COMMIT_AND_EVENTS=", "lastPhase=RESPONSE");
    }
    @Test void failedFirebaseDoesNotAdvanceLastSeenAndRetryCanSucceed(CapturedOutput logs) throws Exception {
        store.unavailable = true;
        mvc.perform(upload("diag-firebase-fail")).andExpect(status().isServiceUnavailable());
        assertThat(repository.findById(id).orElseThrow().lastSeenAt).isNull();
        assertThat(events.stream(TelemetryService.Accepted.class)).isEmpty();
        assertThat(logs.getOut()).contains("rid=diag-firebase-fail", "lastPhase=FIREBASE_WRITE", "status=503");
        store.unavailable = false;
        mvc.perform(upload("diag-firebase-retry")).andExpect(status().isOk());
    }
    @Test void revokedWhileFirebaseWaitsCannotBeMarkedOnlineOrOverwriteAdminMetadata() throws Exception {
        store.onSave = () -> devices.revoke(id);
        mvc.perform(upload("diag-revoke-during-write")).andExpect(status().isForbidden());
        var d = repository.findById(id).orElseThrow();
        assertThat(d.lastSeenAt).isNull(); assertThat(d.status).isEqualTo("REVOKED");
    }
    @Test void renameWhileFirebaseWaitsIsPreserved() throws Exception {
        store.onSave = () -> devices.update(id, new Dtos.DeviceUpdate("Renamed by admin", "New location"), users.findByUsername("admin").orElseThrow(), false);
        mvc.perform(upload("diag-rename-during-write")).andExpect(status().isOk());
        assertThat(repository.findById(id).orElseThrow().name).isEqualTo("Renamed by admin");
    }
    @Test void sqlWriteFailureRollsBackLastSeenAndDoesNotPublishAcceptedReading(CapturedOutput logs) throws Exception {
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("PRIVATE-SQL-DETAIL"))
            .when(repository).saveAndFlush(any(Device.class));
        mvc.perform(upload("diag-sql-write-fail")).andExpect(status().isServiceUnavailable());
        assertThat(repository.findById(id).orElseThrow().lastSeenAt).isNull();
        assertThat(events.stream(TelemetryService.Accepted.class)).isEmpty();
        assertThat(logs.getOut()).contains("rid=diag-sql-write-fail", "lastPhase=SQL_COMMIT_AND_EVENTS", "failure=SQL_UNAVAILABLE").doesNotContain("PRIVATE-SQL-DETAIL");
    }
    @Test void invalidCredentialsAreRejectedBeforeFirebase(CapturedOutput logs) throws Exception {
        AtomicBoolean called = new AtomicBoolean(); store.onSave = () -> called.set(true);
        mvc.perform(upload("diag-auth-rejected").with(req -> { req.removeHeader("Authorization"); req.addHeader("Authorization", "Bearer wrong"); return req; }))
            .andExpect(status().isUnauthorized());
        assertThat(called).isFalse();
        assertThat(logs.getOut()).contains("rid=diag-auth-rejected", "lastPhase=SQL_AUTH");
    }
    @Test void malformedJsonIsReportedWithoutEchoingBodyOrCredentials(CapturedOutput logs) throws Exception {
        mvc.perform(post("/api/ingest/temperature").header("X-Request-Id", "diag-invalid-json").header("Authorization", "Bearer PRIVATE-TEST-CREDENTIAL")
            .contentType("application/json").content("PRIVATE-TEST-BODY malformed JSON"))
            .andExpect(status().isBadRequest()).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("PRIVATE-TEST"))));
        assertThat(logs.getOut()).contains("rid=diag-invalid-json", "failure=INVALID_JSON").doesNotContain("PRIVATE-TEST");
        assertThat(repository.findById(id).orElseThrow().lastSeenAt).isNull();
    }
    @Test void realHttp10RequestWithTruncatedBodyIsIdentifiableAndNeverAccepted(CapturedOutput logs) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            String headers = "POST /api/ingest/temperature HTTP/1.0\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: 500\r\nX-Request-Id: diag-truncated-body\r\nX-Device-Id: " + id + "\r\nAuthorization: Bearer " + secret + "\r\n\r\n{\"sensorOk\":true";
            socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII)); socket.getOutputStream().flush(); socket.shutdownOutput();
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(response).contains("400");
        }
        assertThat(repository.findById(id).orElseThrow().lastSeenAt).isNull();
        assertThat(logs.getOut()).contains("rid=diag-truncated-body", "failure=BODY_IO").doesNotContain(secret);
    }
    @Test void stalledRequestBodyTimesOutBeforeSqlOrFirebase(CapturedOutput logs) throws Exception {
        AtomicBoolean called = new AtomicBoolean(); store.onSave = () -> called.set(true);
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(6000);
            socket.getOutputStream().write(("POST /api/ingest/temperature HTTP/1.0\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: 500\r\nX-Request-Id: diag-stalled-body\r\n\r\n{").getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            // Tomcat already commits 408 on a body read timeout; preserve it.
            assertThat(response).contains("408");
        }
        assertThat(called).isFalse();
        assertThat(logs.getOut()).contains("rid=diag-stalled-body", "failure=BODY_IO", "SocketTimeoutException");
    }
}
