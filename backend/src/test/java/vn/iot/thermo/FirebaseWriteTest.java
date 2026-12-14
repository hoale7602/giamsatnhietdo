package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.firebase.database.*;
import com.google.firebase.database.snapshot.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FirebaseWriteTest {
    /** SDK handler is real; remote nodes/ACK scheduling are simulated without credentials. */
    static class Remote {
        final Map<String,Object> values=new ConcurrentHashMap<>();
        final Map<String,DatabaseReference> references=new HashMap<>();
        final List<Runnable> pending=new CopyOnWriteArrayList<>();
        volatile boolean pause=false,fail=false;
        final DatabaseReference root=reference("");
        DatabaseReference reference(String path) {
            if(references.containsKey(path)) return references.get(path);
            var ref=mock(DatabaseReference.class);references.put(path,ref);
            when(ref.child(anyString())).thenAnswer(call->reference(path+"/"+call.getArgument(0)));
            doAnswer(call->{
                Transaction.Handler h=call.getArgument(0);
                h.doTransaction(data(null)); // initial local cache can be empty
                Runnable complete=()->{
                    if(fail){h.onComplete(DatabaseError.fromCode(DatabaseError.DISCONNECTED),false,null);return;}
                    synchronized(values){
                        MutableData node=data(values.get(path));h.doTransaction(node);
                        Object value=node.getValue();values.put(path,value);
                        var snapshot=mock(DataSnapshot.class);when(snapshot.exists()).thenReturn(true);when(snapshot.getValue()).thenReturn(value);
                        h.onComplete(null,true,snapshot);
                    }
                };
                if(pause)pending.add(complete);else complete.run();return null;
            }).when(ref).runTransaction(any(Transaction.Handler.class),eq(false));
            return ref;
        }
        static MutableData data(Object value) {
            try {
                var constructor=MutableData.class.getDeclaredConstructor(Node.class);constructor.setAccessible(true);
                return constructor.newInstance(NodeUtilities.NodeFromJSON(value));
            } catch(ReflectiveOperationException e){throw new AssertionError(e);}
        }
        long sampled(String path){return ((Number)((Map<?,?>)values.get(path)).get("sampledAt")).longValue();}
        FirebaseTemperatureStore store(long timeout){return new FirebaseTemperatureStore(root,new ObjectMapper(),timeout);}
    }
    private Dtos.Measurement reading(long at) {return new Dtos.Measurement("device",true,30.25,at,at,"sample-"+at,"a".repeat(32),at);}
    @Test void outOfOrderAndDuplicateWritesNeverRollBackLatestOrReplaceEarliestHistoryPoint() {
        Remote remote=new Remote();var store=remote.store(5000);
        store.save(reading(61_000));store.save(reading(121_000));store.save(reading(119_000));store.save(reading(125_000));store.save(reading(121_000));
        assertThat(remote.sampled("/device/latest")).isEqualTo(125_000);
        assertThat(remote.sampled("/device/history/1")).isEqualTo(61_000);
        assertThat(remote.sampled("/device/history/2")).isEqualTo(121_000);
    }
    @Test void newStoreInstanceUsesRemoteHistoryInsteadOfVolatileMinuteCache() {
        Remote remote=new Remote();remote.store(5000).save(reading(61_000));remote.store(5000).save(reading(62_000));
        assertThat(remote.sampled("/device/history/1")).isEqualTo(61_000);assertThat(remote.sampled("/device/latest")).isEqualTo(62_000);
    }
    @Test void earlierLatePointDeterministicallyBecomesMinuteHistoryWithoutRollingBackLatest() {
        Remote remote=new Remote();var store=remote.store(5000);store.save(reading(65_000));store.save(reading(61_000));
        assertThat(remote.sampled("/device/history/1")).isEqualTo(61_000);assertThat(remote.sampled("/device/latest")).isEqualTo(65_000);
    }
    @Test void waitsForBothServerAcksEvenIfLocalCacheAlreadyContainsTheSameSample() throws Exception {
        Remote remote=new Remote();remote.store(5000).save(reading(61_000));remote.pause=true;
        try(var executor=Executors.newSingleThreadExecutor()) {
            Future<?> task=executor.submit(()->remote.store(5000).save(reading(61_000)));
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            while(remote.pending.size()<2 && System.nanoTime()<until) Thread.sleep(5);
            assertThat(remote.pending).hasSize(2);assertThat(task.isDone()).isFalse();
            remote.pending.get(0).run();assertThat(task.isDone()).isFalse();remote.pending.get(1).run();task.get(2,TimeUnit.SECONDS);
        }
    }
    @Test void transactionErrorDoesNotReturnSuccessAndRetryIsSafe() {
        Remote remote=new Remote();remote.fail=true;var store=remote.store(5000);
        assertThatThrownBy(()->store.save(reading(61_000))).isInstanceOf(ApiException.class);
        remote.fail=false;store.save(reading(61_000));assertThat(remote.sampled("/device/latest")).isEqualTo(61_000);
    }
    @Test void timedOutOldTransactionsCannotOverwriteANewerSampleWhenTheyEventuallyComplete() {
        Remote remote=new Remote();remote.pause=true;
        assertThatThrownBy(()->remote.store(40).save(reading(61_000))).isInstanceOf(ApiException.class);
        remote.pause=false;remote.store(5000).save(reading(65_000));remote.pending.forEach(Runnable::run);
        assertThat(remote.sampled("/device/latest")).isEqualTo(65_000);assertThat(remote.sampled("/device/history/1")).isEqualTo(61_000);
    }
    @Test void sensorErrorCannotReplaceANewerReadingAndCreatesNoHistory() {
        Remote remote=new Remote();var store=remote.store(5000);store.save(reading(65_000));store.save(new Dtos.Measurement("device",false,null,61_000,61_000));
        assertThat(remote.sampled("/device/latest")).isEqualTo(65_000);assertThat(remote.values).hasSize(2);
    }
    @Test void disconnectedSdkDoesNotAccumulateNewWritesForEveryHttpRetry() {
        Remote remote=new Remote();remote.pause=true;var store=remote.store(40);
        assertThatThrownBy(()->store.save(reading(61_000))).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->store.save(reading(61_000))).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->store.save(reading(65_000))).isInstanceOf(ApiException.class);
        assertThat(remote.pending).hasSize(2);remote.pending.forEach(Runnable::run);
        remote.pause=false;store.save(reading(65_000));assertThat(remote.sampled("/device/latest")).isEqualTo(65_000);
    }
}
