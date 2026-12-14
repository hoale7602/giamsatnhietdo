package vn.iot.thermo;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TelegramDirectory {
    private final AlertStore store;
    TelegramDirectory(AlertStore store) { this.store = store; }
    @Transactional
    AlertDtos.Registration createCode(UserAccount admin, TelegramApi.Bot bot, long now) {
        String code = Secrets.randomHex(24);
        store.jdbc().update("INSERT INTO telegram_registration_codes(hash,created_by,expires_at) VALUES(?,?,?)", Secrets.hash(code), admin.id, now + 600_000);
        return new AlertDtos.Registration(code, now + 600_000, "https://t.me/" + bot.username() + "?start=" + code, "https://t.me/" + bot.username() + "?startgroup=" + code);
    }
    @Transactional
    String process(TelegramApi.Bot bot, TelegramApi.Update update, long now) {
        if (update.id() < store.cursor(bot.id())) return null;
        String reply = null;
        if (update.chatId() != null) {
            if (update.migratedChatId() != null) store.migrateChat(bot.id(), update.chatId(), update.migratedChatId());
            if (update.removed()) store.jdbc().update("UPDATE telegram_recipients SET status='DISABLED',last_error=? WHERE bot_id=? AND chat_id=?", "Bot đã bị xóa hoặc chặn.", bot.id(), update.chatId());
            String[] command = update.text().trim().split("\\s+", 2);
            if (command.length > 0 && (command[0].equalsIgnoreCase("/start") || command[0].equalsIgnoreCase("/start@" + bot.username()))) {
                reply = "Mở trang Cảnh báo & Telegram và dùng liên kết đăng ký do admin cung cấp.";
                if (command.length == 2 && command[1].matches("[a-f0-9]{48}") && Set.of("private", "group", "supergroup").contains(update.chatType())) {
                    int used = store.jdbc().update("UPDATE telegram_registration_codes SET used_at=? WHERE hash=? AND used_at IS NULL AND expires_at>?", now, Secrets.hash(command[1]), now);
                    if (used == 1) {
                        var found = store.jdbc().queryForList("SELECT id FROM telegram_recipients WHERE bot_id=? AND chat_id=?", String.class, bot.id(), update.chatId());
                        String title = truncate(update.title(), 200);
                        if (found.isEmpty()) store.jdbc().update("INSERT INTO telegram_recipients(id,bot_id,chat_id,chat_type,title,name,status,created_at) VALUES(?,?,?,?,?,?,'PENDING',?)",
                            UUID.randomUUID().toString(), bot.id(), update.chatId(), update.chatType(), title, truncate(title, 100), now);
                        else store.jdbc().update("UPDATE telegram_recipients SET title=?,chat_type=?,status=CASE WHEN status='ACTIVE' THEN 'ACTIVE' ELSE 'PENDING' END,last_error=NULL WHERE id=?", title, update.chatType(), found.getFirst());
                        reply = "Đã nhận yêu cầu đăng ký. Admin cần xác nhận cuộc trò chuyện này trên web trước khi nhận cảnh báo.";
                    } else reply = "Mã đăng ký đã hết hạn hoặc đã được sử dụng. Hãy nhờ admin tạo liên kết mới.";
                }
            }
        }
        store.cursor(bot.id(), update.id() + 1);
        return reply;
    }
    @Transactional
    AlertDtos.Recipient approve(String id, long botId) {
        var recipient = store.recipient(id);
        if (recipient.botId() != botId) throw ApiException.badRequest("Người nhận thuộc bot cũ. Vui lòng đăng ký lại với bot hiện tại.");
        store.jdbc().update("UPDATE telegram_recipients SET status='ACTIVE',approved_at=COALESCE(approved_at,?),last_error=NULL WHERE id=?", System.currentTimeMillis(), id);
        return store.recipient(id);
    }
    @Transactional
    AlertDtos.Recipient update(String id, AlertDtos.RecipientUpdate request, Long botId) {
        var previous = store.recipient(id);
        boolean approved = store.jdbc().queryForObject("SELECT COUNT(*) FROM telegram_recipients WHERE id=? AND approved_at IS NOT NULL", Integer.class, id) > 0;
        if (request.enabled() && (!approved || "PENDING".equals(previous.status()) || botId == null || previous.botId() != botId))
            throw ApiException.badRequest("Cần xác nhận đăng ký với bot hiện tại trước khi bật người nhận.");
        if (request.name().trim().isEmpty()) throw ApiException.badRequest("Tên người nhận không được để trống.");
        store.jdbc().update("UPDATE telegram_recipients SET name=?,status=? WHERE id=?", request.name().trim(), request.enabled() ? "ACTIVE" : "DISABLED", id);
        if (!request.enabled()) store.jdbc().update("UPDATE telegram_deliveries SET status='CANCELLED',last_error=? WHERE recipient_id=? AND status IN ('PENDING','SENDING')", "Người nhận đã bị tắt.", id);
        return store.recipient(id);
    }
    @Transactional
    String test(String id, long botId, long now) {
        var recipient = store.recipient(id);
        if (!"ACTIVE".equals(recipient.status()) || recipient.botId() != botId) throw ApiException.badRequest("Người nhận chưa hoạt động với bot hiện tại.");
        var recent = store.jdbc().queryForObject("SELECT COUNT(*) FROM telegram_deliveries d JOIN alert_events e ON e.id=d.event_id WHERE d.recipient_id=? AND e.kind='TEST' AND e.occurred_at>?", Integer.class, id, now - 60_000);
        if (recent > 0) throw ApiException.badRequest("Chỉ gửi thử tối đa một lần mỗi phút cho mỗi người nhận.");
        return store.event("TEST:" + UUID.randomUUID(), null, "TEST", now, null, "ThermoLink · Tin nhắn thử\nKết nối Telegram đã sẵn sàng. Đây là tin nhắn thử do admin yêu cầu.", List.of(id));
    }
    private static String truncate(String value, int length) { return value.length() <= length ? value : value.substring(0, length); }
}
