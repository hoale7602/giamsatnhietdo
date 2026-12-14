package vn.iot.thermo;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.*;
import com.google.firebase.database.*;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.telemetry-store", havingValue = "firebase", matchIfMissing = true)
public class FirebaseTemperatureStore implements TemperatureStore {
    private final FirebaseApp app;
    private final DatabaseReference root;
    private final ObjectMapper json;
    private long timeoutMillis = 8000;
    private record Write(String sampleId,long sampledAt,CompletableFuture<Dtos.Measurement> result) {}
    private final ConcurrentHashMap<String,Write> inFlight=new ConcurrentHashMap<>();
    @Autowired public FirebaseTemperatureStore(@Value("${app.firebase-url}") String url, ObjectMapper json) throws IOException {
        if (url.isBlank()) throw new IllegalStateException("Set FIREBASE_DATABASE_URL and GOOGLE_APPLICATION_CREDENTIALS. See docs/SETUP.md.");
        this.json = json;
        FirebaseOptions options = FirebaseOptions.builder().setCredentials(GoogleCredentials.getApplicationDefault()).setDatabaseUrl(url).build();
        app = FirebaseApp.initializeApp(options, "temperature-monitor");
        root = FirebaseDatabase.getInstance(app).getReference("telemetry");
    }
    // Test the actual SDK write/acknowledgement path without a live Firebase account.
    FirebaseTemperatureStore(DatabaseReference root, ObjectMapper json, long timeoutMillis) {
        this.app = null; this.root = root; this.json = json; this.timeoutMillis = timeoutMillis;
    }
    @Override public Dtos.Measurement save(Dtos.Measurement m) {
        // Independent conditional transactions run together under one ACK deadline.
        // Partial remote completion is safe: retry repeats the same guarded operations.
        Write write=inFlight.compute(m.deviceId(),(id,current)->{
            if(current!=null && !current.result().isDone()) {
                if(Objects.equals(current.sampleId(),m.sampleId()) && current.sampledAt()==m.sampledAt()) return current;
                IngestDiagnostics.failure("FIREBASE_WRITE_PENDING",new IllegalStateException());throw unavailable();
            }
            var latest=conditional(root.child(id).child("latest"),m,true);
            var history=m.sensorOk()?conditional(root.child(id).child("history").child(Long.toString(m.sampledAt()/60_000)),m,false):CompletableFuture.completedFuture(m);
            return new Write(m.sampleId(),m.sampledAt(),CompletableFuture.allOf(latest,history).thenApply(done->latest.join()));
        });
        write.result().whenComplete((value,error)->inFlight.remove(m.deviceId(),write));
        // An HTTP timeout must not cancel the shared ACK future and enqueue another SDK write.
        return await(write.result(),false);
    }
    private CompletableFuture<Dtos.Measurement> conditional(DatabaseReference reference,Dtos.Measurement m,boolean latest) {
        Map<String, Object> reading = json.convertValue(m, new TypeReference<>() {});
        var future=new CompletableFuture<Dtos.Measurement>();
        reference.runTransaction(new Transaction.Handler() {
            @Override public Transaction.Result doTransaction(MutableData current) {
                Object at=current.child("sampledAt").getValue();
                if (!(at instanceof Number n) || (latest?m.sampledAt()>n.longValue():m.sampledAt()<n.longValue())) current.setValue(reading);
                // Even unchanged data must complete a server-confirmed transaction.
                // abort() could accept an optimistic local cache before its ACK arrives.
                return Transaction.success(current);
            }
            @Override public void onComplete(DatabaseError error,boolean committed,DataSnapshot snapshot) {
                if(error!=null) future.completeExceptionally(error.toException());
                else if(!committed || snapshot==null || !snapshot.exists()) future.completeExceptionally(new IllegalStateException("Firebase transaction was not confirmed"));
                else {
                    try { future.complete(measurement(snapshot)); }
                    catch(RuntimeException e) { future.completeExceptionally(e); }
                }
            }
        },false);
        return future;
    }
    @Override public Optional<Dtos.Measurement> latest(String id) {
        DataSnapshot snapshot = read(root.child(id).child("latest"));
        return snapshot.exists() ? Optional.of(measurement(snapshot)) : Optional.empty();
    }
    @Override public List<Dtos.Measurement> history(String id, long since) {
        DataSnapshot snapshot = read(root.child(id).child("history").orderByChild("sampledAt").startAt(since));
        List<Dtos.Measurement> result = new ArrayList<>();
        snapshot.getChildren().forEach(s -> result.add(measurement(s)));
        result.sort(Comparator.comparingLong(Dtos.Measurement::sampledAt)); return result;
    }
    @Override public void prune(String id, long before) {
        // Bound every deletion batch; repeat next hour if a device has a large backlog.
        DataSnapshot old = read(root.child(id).child("history").orderByChild("sampledAt").endAt(before - 1).limitToFirst(2000));
        Map<String, Object> updates = new HashMap<>();
        old.getChildren().forEach(s -> updates.put(s.getKey(), null));
        if (!updates.isEmpty()) await(root.child(id).child("history").updateChildrenAsync(updates));
    }
    private Dtos.Measurement measurement(DataSnapshot snapshot) { return json.convertValue(snapshot.getValue(), Dtos.Measurement.class); }
    private DataSnapshot read(Query query) {
        CompletableFuture<DataSnapshot> future = new CompletableFuture<>();
        ValueEventListener listener = new ValueEventListener() {
            public void onDataChange(DataSnapshot snapshot) { future.complete(snapshot); }
            public void onCancelled(DatabaseError error) { future.completeExceptionally(error.toException()); }
        };
        query.addListenerForSingleValueEvent(listener);
        try { return await(future); }
        finally { query.removeEventListener(listener); }
    }
    private <T> T await(Future<T> future) {
        return await(future,true);
    }
    private <T> T await(Future<T> future,boolean cancelOnTimeout) {
        try { return future.get(timeoutMillis, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw unavailable(); }
        catch (ExecutionException | TimeoutException e) { IngestDiagnostics.failure(e instanceof TimeoutException ? "FIREBASE_ACK_TIMEOUT" : "FIREBASE_ACK_FAILED", e); if(cancelOnTimeout)future.cancel(true);throw unavailable(); }
    }
    private static ApiException unavailable() { return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Không thể truy cập Firebase. Kiểm tra Internet và cấu hình dịch vụ."); }
    @PreDestroy public void close() { if (app != null) app.delete(); }
}
