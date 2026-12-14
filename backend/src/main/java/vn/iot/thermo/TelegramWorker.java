package vn.iot.thermo;

import jakarta.annotation.*;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
class TelegramWorker {
    private final TelegramApi api;
    private final TelegramDirectory directory;
    private final AlertStore store;
    private final AlertEngine engine;
    private final Clock clock;
    private final boolean enabled, workersEnabled;
    private volatile TelegramApi.Bot bot;
    private volatile Long lastPollAt;
    private volatile String error;
    private volatile boolean running;
    private Thread poller, sender;
    private final Map<Long, Long> nextChatSend = new HashMap<>();
    private final Map<Long, Long> nextAcknowledgement = new HashMap<>();
    TelegramWorker(TelegramApi api, TelegramDirectory directory, AlertStore store, AlertEngine engine, Clock clock,
                   @Value("${app.telegram.enabled:false}") boolean enabled, @Value("${app.telegram.workers-enabled:true}") boolean workersEnabled) {
        this.api = api; this.directory = directory; this.store = store; this.engine = engine; this.clock = clock; this.enabled = enabled; this.workersEnabled = workersEnabled;
    }
    AlertDtos.BotStatus status() {
        boolean ready = enabled && api.configured() && bot != null && error == null && lastPollAt != null && clock.millis() - lastPollAt < 60_000;
        return new AlertDtos.BotStatus(enabled, api.configured(), ready, bot == null ? null : bot.username(), lastPollAt, error);
    }
    TelegramApi.Bot requireReady() {
        if (!status().ready()) throw ApiException.badRequest("Bot Telegram chưa sẵn sàng. Kiểm tra TELEGRAM_ENABLED, TELEGRAM_BOT_TOKEN và trạng thái kết nối.");
        return bot;
    }
    Long botId() { return bot == null ? null : bot.id(); }
    @PostConstruct void start() {
        if (!enabled || !api.configured() || !workersEnabled) return;
        running = true;
        poller = Thread.ofVirtual().name("telegram-poll").start(() -> {
            while (running && !Thread.currentThread().isInterrupted()) {
                try { pollOnce(25); }
                catch (RuntimeException e) { error = e instanceof TelegramApi.Failure f ? f.getMessage() : "Không xử lý được đăng ký Telegram. Kiểm tra SQL Server và kết nối mạng."; pause(5000); }
            }
        });
        sender = Thread.ofVirtual().name("telegram-outbox").start(() -> {
            while (running && !Thread.currentThread().isInterrupted()) {
                try { dispatchOnce(); }
                catch (RuntimeException e) { org.slf4j.LoggerFactory.getLogger(getClass()).warn("Telegram outbox is temporarily unavailable; pending deliveries will be retried."); }
                pause(1000);
            }
        });
    }
    void pollOnce(int timeoutSeconds) {
        if (!enabled || !api.configured()) return;
        if (bot == null) bot = api.identity();
        nextAcknowledgement.entrySet().removeIf(e -> e.getValue() <= clock.millis());
        for (var update : api.updates(store.cursor(bot.id()), timeoutSeconds)) {
            String reply = directory.process(bot, update, clock.millis());
            // A registration acknowledgement is best effort; its loss must not repeat consumption of the code.
            if (reply != null && update.chatId() != null && nextAcknowledgement.getOrDefault(update.chatId(), 0L) <= clock.millis()) {
                nextAcknowledgement.put(update.chatId(), clock.millis() + 1000);
                try { api.send(update.chatId(), reply); } catch (TelegramApi.Failure ignored) {}
                if (workersEnabled) pause(100);
            }
        }
        lastPollAt = clock.millis(); error = null;
    }
    void dispatchOnce() {
        if (!enabled || bot == null) return;
        nextChatSend.entrySet().removeIf(e -> e.getValue() <= clock.millis());
        for (var job : store.due(clock.millis())) {
            long now = clock.millis();
            boolean eligible = store.eligible(job, bot.id());
            boolean expired = now - job.occurredAt() >= 900_000;
            if (!eligible || expired) {
                store.dismiss(job, now, "CANCELLED", expired ? "Tin đã quá 15 phút; không gửi cảnh báo cũ." : "Cấu hình, đợt cảnh báo hoặc người nhận không còn hiệu lực.");
                continue;
            }
            if (job.attempts() >= 5) { store.dismiss(job, now, "FAILED", "Đã hết 5 lượt gửi; không tự gửi lại."); continue; }
            if (!"CONNECTION".equals(job.category()) && ("ALERT".equals(job.kind()) || "REMINDER".equals(job.kind())) && !engine.readyToSend(job.deviceId())) { store.defer(job, now, now + 5000); continue; }
            if (nextChatSend.getOrDefault(job.chatId(), 0L) > now) { store.defer(job, now, nextChatSend.get(job.chatId())); continue; }
            if (!store.claim(job, now)) continue;
            nextChatSend.put(job.chatId(), now + 1000);
            try {
                long messageId = api.send(job.chatId(), job.message());
                store.sent(job, clock.millis(), messageId);
                store.recipientError(job.recipientId(), null);
            } catch (TelegramApi.Failure failure) {
                int attempt = job.attempts() + 1;
                boolean retry = failure.code == 0 || failure.code == 429 || failure.code >= 500 || failure.migratedChatId != null;
                long delay = failure.code == 429 ? Math.max(1, failure.retryAfter) * 1000L : 30_000L << Math.min(attempt - 1, 3);
                if (failure.migratedChatId != null) { store.migrateChat(bot.id(), job.chatId(), failure.migratedChatId); delay = 1000; }
                boolean pending = retry && attempt < 5 && now + delay - job.occurredAt() < 900_000;
                store.finish(job.id(), pending ? "PENDING" : "FAILED", now + delay, null, null, failure.getMessage());
                store.recipientError(job.recipientId(), failure.getMessage());
                if (failure.code == 429) nextChatSend.put(job.chatId(), now + delay);
            }
            // Stay below the global Telegram send rate; chat-level limiting is independent.
            if (workersEnabled) pause(100);
        }
    }
    private void pause(long millis) { try { Thread.sleep(millis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
    @PreDestroy void stop() { running = false; if (poller != null) poller.interrupt(); if (sender != null) sender.interrupt(); }
}
