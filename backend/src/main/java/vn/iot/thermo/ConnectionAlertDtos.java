package vn.iot.thermo;

import jakarta.validation.constraints.*;
import java.util.List;

public final class ConnectionAlertDtos {
    private ConnectionAlertDtos() {}
    public record Update(boolean enabled, @Min(15) @Max(3600) int timeoutSeconds,
                         @NotNull @Size(max = 100) List<@NotBlank String> recipientIds) {}
    public record Rule(String deviceId, boolean enabled, int timeoutSeconds, long revision,
                       List<String> recipientIds, String state, Long lastSeenAt, Long offlineSince) {}
}
