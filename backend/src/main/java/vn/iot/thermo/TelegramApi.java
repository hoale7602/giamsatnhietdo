package vn.iot.thermo;

import java.util.List;

interface TelegramApi {
    record Bot(long id, String username) {}
    record Update(long id, Long chatId, String chatType, String title, String text, Long migratedChatId, boolean removed) {}
    boolean configured();
    Bot identity();
    List<Update> updates(long offset, int timeoutSeconds);
    long send(long chatId, String message);

    final class Failure extends RuntimeException {
        final int code;
        final int retryAfter;
        final Long migratedChatId;
        Failure(int code, int retryAfter, Long migratedChatId) {
            super(safeMessage(code)); this.code = code; this.retryAfter = retryAfter; this.migratedChatId = migratedChatId;
        }
        static String safeMessage(int code) {
            return switch (code) {
                case 400 -> "Telegram từ chối yêu cầu hoặc không tìm thấy cuộc trò chuyện (400).";
                case 401 -> "Token bot Telegram không hợp lệ (401).";
                case 403 -> "Bot bị chặn, bị xóa khỏi nhóm hoặc không được phép gửi tin (403).";
                case 409 -> "Bot đang dùng webhook hoặc có tiến trình polling khác (409).";
                case 429 -> "Telegram giới hạn tốc độ (429); đang chờ thử lại.";
                default -> "Không kết nối được Telegram hoặc Telegram tạm thời gặp lỗi.";
            };
        }
    }
}
