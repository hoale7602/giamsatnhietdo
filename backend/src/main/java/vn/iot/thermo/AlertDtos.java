package vn.iot.thermo;

import jakarta.validation.constraints.*;
import java.util.List;

public final class AlertDtos {
    private AlertDtos() {}
    public record Rule(String deviceId, boolean enabled, double thresholdC, int windowMinutes,
                       double recoveryThresholdC, int reminderMinutes, long revision, List<String> recipientIds) {}
    public record RuleUpdate(boolean enabled, @NotNull @DecimalMin("-55") @DecimalMax("125") Double thresholdC,
                             @Min(1) @Max(60) int windowMinutes, @NotNull @Size(max = 100) List<@NotBlank String> recipientIds) {}
    public record Status(String deviceId, boolean enabled, String dataStatus, String alarmState, Double averageC,
                         int windowMinutes, double thresholdC, double recoveryThresholdC, Long lastEvaluatedAt,
                         int sampleCount, long collectedSeconds) {}
    public record Recipient(String id, long botId, long chatId, String chatType, String title, String name,
                            String status, long createdAt, String lastError) {}
    public record RecipientUpdate(@NotBlank @Size(max = 100) String name, boolean enabled) {}
    public record Registration(String code, long expiresAt, String privateUrl, String groupUrl) {}
    public record BotStatus(boolean enabled, boolean configured, boolean ready, String username, Long lastPollAt, String lastError) {}
    public record Delivery(String id, String recipientId, String recipientName, String status, int attempts,
                           Long sentAt, String lastError) {}
    public record Event(String id, String episodeId, String deviceId, String deviceName, String kind, String category, long occurredAt,
                        Double averageC, String message, String endReason, List<Delivery> deliveries) {}
    public record History(List<Event> items, int page, int size, long total) {}
}
