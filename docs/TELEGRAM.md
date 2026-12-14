# Cảnh báo nhiệt độ qua Telegram

Bản cập nhật mới cũng hỗ trợ [cảnh báo ESP mất liên lạc và log](CONNECTION-ALERTS.md).
Cập nhật JAR theo hướng dẫn đó, rồi cấu hình bot theo các bước dưới.

Admin cấu hình riêng cho từng ESP: ngưỡng nhiệt độ, khoảng trung bình 1–60 phút
và danh sách cá nhân/nhóm nhận tin. Mặc định 30°C trong 5 phút; cấu hình mới ở
trạng thái tắt. Không cần nạp lại firmware ESP32.

## 1. Cập nhật ứng dụng

Bản đã đóng gói cho lần triển khai tính năng này nằm ở:
`G:\IOT\CamBienNhietDo\.build\connection-backend\temperature-monitor-1.0.0.jar`.

Nhấn Ctrl+C trong cửa sổ backend đang chạy, rồi chạy:

```powershell
Copy-Item 'G:\IOT\CamBienNhietDo\.build\connection-backend\temperature-monitor-1.0.0.jar' 'G:\IOT\CamBienNhietDo\backend\target\temperature-monitor-1.0.0.jar'
```

Khi tự build các lần sau, chạy script `scripts/build.ps1` như hướng dẫn SETUP.
Flyway tự áp dụng migration V2 khi backend mới khởi động: thêm 9 bảng phục vụ
cảnh báo, người nhận và hàng đợi gửi vào SQL Server. Nhiệt độ vẫn ở Firebase.

## 2. Tạo và cấu hình bot

1. Mở [BotFather](https://t.me/BotFather) chính thức trong Telegram.
2. Gửi `/newbot`, làm theo hướng dẫn đặt tên và username, rồi lấy bot token.
3. Dùng một bot riêng cho ThermoLink. Bot không được đồng thời dùng webhook
   hoặc có một ứng dụng khác chạy `getUpdates`.
4. Thêm hai dòng sau vào file `.env` ở thư mục dự án:

```dotenv
TELEGRAM_ENABLED=true
TELEGRAM_BOT_TOKEN=THAY_BANG_TOKEN_BOT_CUA_BAN
```

Token chỉ đặt ở máy chủ; không đưa vào Angular, firmware, ảnh chụp hay Git.
`.env` đã được bỏ qua bởi `.gitignore`.

Khởi động backend:

```powershell
powershell -NoProfile -ExecutionPolicy RemoteSigned -File 'G:\IOT\CamBienNhietDo\scripts\start-local.ps1'
```

Nhấn Ctrl+F5 trong trình duyệt. Đăng nhập admin, mở **Cảnh báo & Telegram**.
Bot cần khoảng một lượt polling để chuyển sang “Bot đã kết nối”. Nếu Telegram
chưa được bật hoặc token trống, ứng dụng vẫn chạy và nhận số đo bình thường.

## 3. Đăng ký cá nhân hoặc nhóm

1. Bấm **Tạo liên kết đăng ký**. Mỗi liên kết dùng một lần, hết hạn sau 10 phút.
2. Với cá nhân: người nhận mở liên kết cá nhân và nhấn **Start/Bắt đầu**.
3. Với nhóm: người có quyền thêm bot mở liên kết nhóm, chọn nhóm và thêm bot.
   Bot phải có quyền gửi tin trong nhóm. Nếu bot đã ở trong nhóm và liên kết
   không gửi lệnh, nhập `/start@USERNAME_BOT MA_DANG_KY` trong nhóm; mã hiện trên web.
4. Chờ tối đa khoảng 10 giây hoặc bấm **Làm mới** trên web.
5. Kiểm tra tên, loại trò chuyện và chat ID, rồi bấm **Xác nhận** đúng người/nhóm.
6. Bấm **Gửi thử**, kiểm tra Telegram và mở mục lịch sử để xem kết quả gửi.

Tạo liên kết mới cho từng người/nhóm. Người nhận không cần có tài khoản web.
Admin có thể đổi tên hiển thị, tắt hoặc bật lại người nhận đã được xác nhận.
Khi đổi sang một bot khác, phải đăng ký người nhận với bot mới.

## 4. Đặt ngưỡng cho ESP

1. Chọn ESP đã được duyệt.
2. Nhập ngưỡng, ví dụ **30°C**, và khoảng trung bình, ví dụ **5 phút**.
3. Chọn ít nhất một người nhận đang hoạt động, bật cảnh báo và lưu.
4. Chờ đủ khoảng đo; xem trung bình và trạng thái trên trang quản trị/dashboard.

Hệ thống tính trung bình cộng các số đo trực tiếp trong cửa sổ trượt theo
`sampledAt`, không lấy trung bình từ đường biểu đồ một điểm/phút.

- Trung bình **>30°C**: mở một đợt báo động, xếp hàng gửi tới danh sách đã chọn.
- Khi đợt còn hoạt động: nhắc lại **15 phút/lần**, không gửi cho mỗi số đo 2 giây.
- Trung bình **≤29,5°C**: kết thúc đợt và gửi phục hồi cho người đã nhận báo động.
- Trong khoảng **29,5–30°C**, trạng thái đợt trước được giữ để tránh đổi trạng thái liên tục.
- Mẫu trùng/đến muộn không làm cửa sổ tiến lùi. Lỗi cảm biến hoặc thiếu mẫu hợp lệ
  trong 10 giây yêu cầu thu thập lại một cửa sổ đầy đủ. Khi chưa đủ dữ liệu,
  không gửi nhắc hoặc kết luận phục hồi.
- Backend khởi động lại phải thu thập lại cửa sổ, nhưng đợt đang mở và mốc nhắc
  được giữ trong SQL Server. Không gửi dồn các lời nhắc bị bỏ lỡ.
- Đổi ngưỡng/khoảng đo hoặc tắt cảnh báo sẽ kết thúc đợt cũ với lý do thay đổi
  cấu hình. Thu hồi ESP kết thúc đợt với lý do thu hồi; không báo phục hồi giả.
- Thay danh sách người nhận không làm mất cửa sổ đang đo; người bị bỏ khỏi danh
  sách không nhận các tin còn chờ gửi.

## 5. Khi gửi thất bại

Mở sự kiện trong **Lịch sử cảnh báo & gửi tin** để xem trạng thái từng người:
chờ gửi, đang gửi, đã gửi, thất bại hoặc đã hủy. Gửi thử là thao tác xếp hàng;
chỉ trạng thái **Đã gửi** xác nhận Telegram đã chấp nhận tin.

Lỗi mạng/5xx thử tối đa 5 lượt, chờ lần lượt 30, 60, 120, 240 giây trước lượt tiếp
theo. Lỗi 429 chờ theo `retry_after`; bot bị chặn hoặc mất quyền gửi (403) được
ghi thất bại. Tin quá 15 phút hoặc hết hiệu lực bị hủy. Gửi thử giới hạn một
lần/phút/người nhận. Một người nhận lỗi không chặn người khác.

Nếu bot báo xung đột 409, kiểm tra ứng dụng khác/webhook đang dùng cùng bot;
hệ thống không tự xóa webhook của một ứng dụng khác. Tắt bot bằng
`TELEGRAM_ENABLED=false` và khởi động lại nếu muốn tạm dừng toàn bộ việc gửi.

Máy chạy backend phải hoạt động và có Internet. Telegram không cung cấp khóa
idempotency cho `sendMessage`: sau timeout có thể có tin trùng nếu Telegram đã
nhận tin nhưng phản hồi bị mất. Mã đợt trong nội dung giúp đối chiếu.

Tài liệu Telegram: [long polling](https://core.telegram.org/bots/api#getupdates),
[liên kết cá nhân/nhóm](https://core.telegram.org/bots/features#deep-linking).
