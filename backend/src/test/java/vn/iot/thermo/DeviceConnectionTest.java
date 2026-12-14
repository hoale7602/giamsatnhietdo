package vn.iot.thermo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.*;

class DeviceConnectionTest {
    @ParameterizedTest @CsvSource({"9999,60,FRESH", "10000,60,AGING", "29999,60,AGING", "30000,60,DELAYED", "59999,60,DELAYED", "60000,60,OFFLINE", "65000,90,DELAYED", "90000,90,OFFLINE", "14999,15,AGING", "15000,15,OFFLINE"})
    void classifiesAgeUsingDeviceThreshold(long age, int timeout, String expected) {
        Device d=new Device();d.status="APPROVED";d.lastSeenAt=100_000L-age;
        assertThat(DeviceConnection.state(d,100_000,timeout)).isEqualTo(expected);
    }
    @Test void neverTreatsUnapprovedOrNeverSeenAsLostConnection() {
        Device d=new Device();d.status="APPROVED";
        assertThat(DeviceConnection.state(d,100_000,60)).isEqualTo("WAITING");
        d.status="REVOKED";d.lastSeenAt=0L;
        assertThat(DeviceConnection.state(d,100_000,60)).isEqualTo("INACTIVE");
    }
    @Test void invalidTimeoutFallsBackTo120Seconds() {
        Device d=new Device();d.status="APPROVED";d.lastSeenAt=0L;
        assertThat(DeviceConnection.state(d,20_000,0)).isEqualTo("AGING");
        assertThat(DeviceConnection.timeout(3601)).isEqualTo(120);
    }

    private Device recovering() {
        Device d = new Device(); d.status="APPROVED"; d.reportIntervalSeconds=5;
        d.lastSeenAt=1_000L; d.lastSampledAt=1_000L; return d;
    }
    private void accept(Device d, long at, long sampled, String id) {
        DeviceConnection.accepted(d, new Dtos.Measurement(d.id,true,25.0,sampled,at,id,null,null),120,at);
        d.lastSeenAt=at; d.lastSampledAt=sampled;
    }
    @Test void twoSpacedFreshSamplesRecoverButDuplicatesBurstsAndOldDataDoNot() {
        Device d=recovering();
        accept(d,121_000,121_000,"a");
        assertThat(DeviceConnection.state(d,121_000,120)).isEqualTo("RECOVERING");
        accept(d,122_000,122_000,"burst");
        assertThat(d.receptionInterruptedAt).isNotNull();
        accept(d,124_000,124_000,"a");
        assertThat(d.receptionInterruptedAt).isNotNull();
        accept(d,125_000,125_000,"b");
        assertThat(d.receptionInterruptedAt).isNull();
        assertThat(DeviceConnection.state(d,125_000,120)).isEqualTo("FRESH");
    }
    @Test void expiredOrOldRecoveryStartsAgainWithoutMakingOldValuesFresh() {
        Device d=recovering(); accept(d,121_000,121_000,"a");
        assertThat(DeviceConnection.state(d,136_001,120)).isEqualTo("OFFLINE");
        accept(d,137_000,137_000,"b");
        assertThat(d.recoveryStartedAt).isEqualTo(137_000L);
        accept(d,142_000,125_000,"old");
        assertThat(d.recoveryStartedAt).isNull();
        assertThat(d.receptionInterruptedAt).isNotNull();
        assertThat(DeviceConnection.dataState(d,142_000)).isEqualTo("AGING");
    }
    @Test void sampleAgeAndReceptionAgeRemainIndependentAtPolicyBoundaries() {
        Device d=recovering(); d.lastSeenAt=200_000L; d.lastSampledAt=188_000L;
        assertThat(DeviceConnection.state(d,200_000,120)).isEqualTo("AGING");
        assertThat(DeviceConnection.receptionState(d,200_000,120)).isEqualTo("RECEIVING");
        assertThat(DeviceConnection.state(d,218_000,120)).isEqualTo("DELAYED");
        assertThat(DeviceConnection.state(d,320_000,120)).isEqualTo("OFFLINE");
    }
}
