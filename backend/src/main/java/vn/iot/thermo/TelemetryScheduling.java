package vn.iot.thermo;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
class TelemetryScheduling {
    private static ThreadPoolTaskScheduler scheduler(String prefix, int size) {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix(prefix); scheduler.setPoolSize(size);
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }
    @Bean(name = "taskScheduler") @Primary ThreadPoolTaskScheduler general() { return scheduler("general-", 2); }
    @Bean ThreadPoolTaskScheduler connectivityScheduler() { return scheduler("connectivity-", 1); }
    @Bean ThreadPoolTaskScheduler maintenanceScheduler() { return scheduler("maintenance-", 1); }
    @Bean ThreadPoolTaskScheduler telemetryOutboxScheduler() { return scheduler("telemetry-outbox-", 3); }
}
