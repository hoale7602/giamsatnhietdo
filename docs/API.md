# API local v1

> Với kho SQL mặc định, API xác nhận sau commit SQL. Firmware 1.4 có thêm hai trường tùy chọn `reportIntervalSeconds` và `network`, endpoint `GET /api/ingest/time` và `POST /api/ingest/temperature/backfill` dùng cùng khóa ESP. Xem [triển khai SQL/MQTT](SQL-MQTT-ROLLOUT.md). Mô tả xác nhận Firebase bên dưới áp dụng khi chọn kho Firebase cũ.

DeviceView tại danh sách/chi tiết và WebSocket có thêm `connectionTimeoutSeconds`
và `connectionState` (`FRESH`, `AGING`, `DELAYED`, `RECOVERING`, `OFFLINE`, `WAITING`, `INACTIVE`).
`online` giữ nghĩa dữ liệu mới (12 giây với chu kỳ 5 giây, 10 giây cho thiết
bị cũ). `connectionState` bổ sung `AGING` (chờ từ freshness tới 30 giây) và
`RECOVERING` (chờ hai mẫu xác nhận). DeviceView bổ sung `dataState`,
`receptionState`, `serverNow`, `connectionPolicy`, tuổi dữ liệu/nhận và mốc
chuyển trạng thái. Ngưỡng mất dữ liệu mặc định mới 120 giây; cấu hình đã lưu
vẫn có hiệu lực, kể cả khi tắt Telegram. Xem [CONNECTION-STATUS.md](CONNECTION-STATUS.md).

Cấu hình ESP không dây dùng giao thức BLE riêng được mô tả trong
[BLUETOOTH.md](BLUETOOTH.md). Trang `/admin/ble` yêu cầu quyền admin ở Angular;
PoP, mật khẩu Wi-Fi và khóa phiên Bluetooth không được gửi đến API Spring Boot.

Browser dùng cookie `SESSION` (HttpOnly, SameSite=Lax). Gọi `GET /api/csrf` trước khi đăng nhập và sau đăng nhập; các request thay đổi trạng thái gửi header `X-XSRF-TOKEN` từ cookie `XSRF-TOKEN`. Angular thực hiện tự động.

| Method | Đường dẫn | Quyền / chức năng |
|---|---|---|
| GET | `/api/csrf` | Lấy cookie/token CSRF |
| POST | `/api/auth/login` | Form URL encoded: `username`, `password` |
| GET | `/api/auth/me` | Tài khoản hiện tại và deviceIds được cấp |
| POST | `/api/auth/logout` | Kết thúc phiên |
| POST | `/api/auth/password` | `currentPassword`, `newPassword`; kết thúc các phiên |
| GET | `/api/devices` | Danh sách đã lọc quyền |
| GET | `/api/devices/{id}` | Hồ sơ ESP được cấp |
| GET | `/api/devices/{id}/latest` | Số đo mới nhất hoặc null |
| GET | `/api/devices/{id}/history?range=24h` | `1h`, `24h`, `7d` |
| GET / POST | `/api/admin/users` | Admin xem/tạo user; POST: `username`, `password` |
| PATCH | `/api/admin/users/{id}/enabled` | `enabled`; không khóa admin mặc định |
| POST | `/api/admin/users/{id}/password` | `password` tạm mới |
| PUT | `/api/admin/users/{id}/devices` | Thay toàn bộ quyền bằng `deviceIds: string[]` |
| POST | `/api/admin/pairing-codes` | Mã dùng một lần, 10 phút |
| POST | `/api/admin/devices/{id}/approve` | `name`, `location`; chỉ duyệt PENDING |
| PATCH | `/api/admin/devices/{id}` | `name`, `location` |
| POST | `/api/admin/devices/{id}/revoke` | Thu hồi quyền gửi |

## ESP32

`POST /api/ingest/registrations` không dùng session/CSRF. Body:

```json
{"pairingCode":"MÃ_TRÊN_WEB","installationId":"UUID-lưu-trong-NVS","deviceSecret":"64-ký-tự-hex-ngẫu-nhiên","mac":"02:11:22:33:44:50","chip":"ESP32","firmwareVersion":"1.0.0"}
```

Trả `{"deviceId":"UUID-máy-chủ","status":"PENDING"}`. Gửi lại cùng installationId và secret trả cùng hồ sơ; đổi secret bị từ chối.

`GET /api/ingest/status` và `POST /api/ingest/temperature` gửi `X-Device-Id` và `Authorization: Bearer <deviceSecret>`.
Temperature yêu cầu APPROVED và body:

```json
{"sensorOk":true,"temperatureC":25.5,"sampledAt":1794630000000,"uptimeSeconds":100,"rssi":-55,"ipAddress":"192.168.1.50","firmwareVersion":"1.3.3","bootId":"0123456789abcdef0123456789abcdef","sampleSequence":1}
```

`sampledAt` là epoch milliseconds khi đọc xong cảm biến; ví dụ trên chỉ mô tả dạng dữ liệu. Nhiệt độ -55..125°C; lỗi cảm biến dùng `sensorOk:false, temperatureC:null`.
`bootId` gồm 32 ký tự hex, `sampleSequence` từ 1 đến 4294967295. Gửi cả hai
hoặc bỏ cả hai để tương thích firmware cũ. Backend tạo `sampleId` từ cặp này;
legacy dùng sampledAt. Khi gửi lại cùng mẫu, giữ ID, timestamp và giá trị.

Mẫu chưa hoàn tất phải nằm trong -30/+5 giây so với giờ server. Mẫu đã có
biên nhận hoàn tất trả ACK gốc, không làm mới lastSeen hoặc phát Accepted
lần nữa. Cùng ID nhưng khác timestamp/giá trị trả 409. Response có thêm
sampleId/bootId/sampleSequence; sampledAt và receivedAt giữ nguyên khi ACK lại.
ACK xác nhận xử lý mẫu theo chính sách latest/history, không lưu mọi điểm thô.
Mẫu đến muộn có thể chỉ góp vào history theo phút và không phát live event.

API trả thành công sau Firebase acknowledgement và commit SQL; 401 sai khóa,
403 chưa duyệt/thu hồi, 503 lỗi kho dữ liệu. Nhiệt độ vẫn chỉ lưu Firebase;
SQL có biên nhận metadata giữ khoảng 24 giờ. Xem [SAMPLE-INTEGRITY.md](SAMPLE-INTEGRITY.md).
Không log Authorization hoặc deviceSecret.

## WebSocket

`/ws/telemetry` yêu cầu phiên browser hợp lệ và cùng origin. Không nhận danh sách subscription từ client: máy chủ tự lọc theo SQL.

- `{"type":"temperature","measurement":{...}}`: chỉ gửi sau khi lưu số đo thành công và commit metadata SQL.
- `{"type":"devices","devices":[...],"serverTime":...}`: snapshot thiết bị được cấp, khi kết nối và mỗi 5 giây.
- Close code `4401`: phiên hết hạn, logout, khóa tài khoản hoặc cần đổi mật khẩu.

Client tự kết nối lại sau lỗi mạng; sau 4401 chuyển về đăng nhập.

## Cảnh báo và Telegram

Các API sau dùng session và CSRF như API web hiện có. Toàn bộ `/api/admin/**`
chỉ dành cho ADMIN; người nhận Telegram không cần tài khoản web.

| Method | Đường dẫn | Chức năng |
|---|---|---|
| GET | `/api/admin/devices/{id}/alert-rule` | Cấu hình theo ESP; mặc định tắt, 30°C, 5 phút |
| PUT | `/api/admin/devices/{id}/alert-rule` | Lưu `{enabled, thresholdC, windowMinutes, recipientIds}` |
| GET | `/api/devices/{id}/alert-status` | Trạng thái; bắt buộc có quyền xem ESP |
| GET | `/api/admin/telegram/status` | `enabled`, `configured`, `ready`, `username`, `lastPollAt`, `lastError`; không có token |
| GET | `/api/admin/telegram/recipients` | Danh sách người/nhóm và lỗi gửi gần nhất |
| POST | `/api/admin/telegram/registrations` | Tạo `{code, expiresAt, privateUrl, groupUrl}` dùng một lần, hạn 10 phút |
| POST | `/api/admin/telegram/recipients/{id}/approve` | Xác nhận cuộc trò chuyện đã đăng ký qua bot |
| PATCH | `/api/admin/telegram/recipients/{id}` | Đổi `{name, enabled}`; bật lại yêu cầu đã được xác nhận |
| POST | `/api/admin/telegram/recipients/{id}/test` | Xếp hàng tin thử, trả `{eventId}`; tối đa 1 lần/phút/người nhận |
| GET | `/api/admin/alerts?deviceId=...&page=0` | Lịch sử phân trang 25 sự kiện; bỏ `deviceId` để lấy tất cả |

`thresholdC` hữu hạn từ -55 đến 125; `windowMinutes` là số nguyên 1–60;
`recipientIds` tối đa 100 ID không rỗng. Bật cấu hình yêu cầu ESP APPROVED,
bot sẵn sàng và danh sách người nhận ACTIVE của bot hiện tại. Số phút không
được ép từ số thập phân thành số nguyên.

Status gồm `deviceId`, `enabled`, `dataStatus` (`DISABLED`, `NO_DATA`,
`WARMING_UP`, `READY`), `alarmState` (`NORMAL`, `ACTIVE`), `averageC` (có thể null),
`windowMinutes`, `thresholdC`, `recoveryThresholdC`, `lastEvaluatedAt`,
`sampleCount`, `collectedSeconds`. Khi chưa READY, trung bình chỉ có ý nghĩa
tham khảo, không được dùng để kết luận phục hồi. Frontend tải trạng thái mỗi 10 giây.

History trả `{items, page, size, total}`. Mỗi sự kiện gồm mã đợt/ESP, tên ESP khi
phát sinh, loại `ALERT`/`REMINDER`/`RECOVERY`/`TEST`, thời điểm, trung bình,
nội dung, lý do kết thúc đợt và `deliveries`. Mỗi delivery có người nhận,
`PENDING`/`SENDING`/`SENT`/`FAILED`/`CANCELLED`, số lượt gửi, thời điểm thành công
và lỗi đã làm sạch. Không trả token hoặc nội dung lỗi HTTP thô.

Worker nhận đăng ký bằng `getUpdates` riêng, lưu offset sau khi giao dịch đăng ký
commit. Worker gửi sử dụng lease 60 giây, khóa cập nhật có điều kiện và kiểm tra
lại người nhận/cấu hình trước mỗi lần gửi. Các worker không dùng luồng scheduler
của heartbeat WebSocket; `TELEGRAM_ENABLED=false` mặc định không gọi Telegram.
