package vn.iot.thermo;

import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CanonicalDeviceIdTest {
    @Test void receiptAndAckUseAuthenticatedCanonicalIdInsteadOfHeaderAlias() {
        DeviceService auth=mock(DeviceService.class);Device device=new Device();device.id="canonical-device";
        when(auth.authenticate("HEADER-ALIAS","Bearer test",true)).thenReturn(device);
        TelemetryReceipts receipts=mock(TelemetryReceipts.class);
        var reading=new Dtos.Reading(true,29.0,1000,1,-50,"192.168.1.4","1.3.2");
        String hash=Secrets.hash("1000:true:"+Double.toHexString(29.0));
        when(receipts.find("canonical-device","legacy-1000")).thenReturn(Optional.of(new TelemetryReceipts.Receipt("legacy-1000",1000,1100,hash,true,true)));
        var service=new TelemetryService(auth,mock(DeviceRepository.class),mock(TemperatureStore.class),mock(ApplicationEventPublisher.class),mock(PlatformTransactionManager.class),receipts,Clock.systemUTC(),mock(TelemetryOutbox.class),mock(ConnectionAlertStore.class));
        var ack=service.accept("HEADER-ALIAS","Bearer test",reading);
        assertThat(ack.deviceId()).isEqualTo("canonical-device");assertThat(ack.receivedAt()).isEqualTo(1100);
        verify(receipts,never()).find(eq("HEADER-ALIAS"),anyString());
    }
}
