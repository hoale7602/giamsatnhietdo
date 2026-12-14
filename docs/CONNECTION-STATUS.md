# Trạng thái dữ liệu và nhận dữ liệu ESP

Cập nhật 22/11/2026. Độ mới của số đo và tình trạng nhận dữ liệu được tính
riêng; trạng thái không đo trực tiếp Wi-Fi trên ESP.

| Điều kiện | Hiển thị |
| --- | --- |
| Tuổi mẫu và lần nhận dưới 12 giây với chu kỳ 5 giây | Dữ liệu mới |
| Từ 12 đến dưới 30 giây | Đang chờ cập nhật, màu trung tính |
| Từ 30 giây | Dữ liệu chậm, màu vàng |
| Không nhận mẫu live mới đến ngưỡng thiết bị | Không nhận dữ liệu |
| Mẫu mới đầu tiên sau mất dữ liệu | Đang phục hồi |
| Hai mẫu mới đủ điều kiện phục hồi | Kết thúc đợt sự cố |

Chu kỳ cũ chưa khai báo dùng freshness 10 giây. Ngưỡng không nhận dữ liệu
mặc định mới là 120 giây, vẫn cho phép 15–3600 giây. Cấu hình đã lưu của
thiết bị khác được giữ nguyên; nếu đặt ngưỡng nhỏ hơn 30 giây thì trạng thái
không nhận dữ liệu có ưu tiên trước ngưỡng cảnh báo chậm.

Mẫu cũ quá freshness vẫn làm mờ và không tính vào trung bình/cao nhất hiện
hành, kể cả trong cửa sổ chờ trung tính. Lỗi cảm biến và đợt cảnh báo nhiệt độ
được giữ riêng; không trì hoãn số đo hợp lệ mới để chờ kết thúc đợt liên lạc.
`online` tiếp tục có nghĩa dữ liệu mới, không được hiểu `false` là offline.

Phục hồi yêu cầu hai ID mẫu live khác nhau, sampledAt tăng, cả mẫu và lần
nhận còn trong freshness khi commit. Hai lần nhận cách ít nhất 3 giây và
không quá 15 giây. Một đợt chỉ có một cảnh báo mở và một thông báo phục hồi.
Mẫu trùng, gửi bù, replay hoặc xử lý lại outbox không xác nhận phục hồi.
Ứng viên quá 15 giây không kết thúc sự cố; mẫu hợp lệ tiếp theo mở lại cửa
sổ xác nhận. Cảm biến báo lỗi vẫn có thể xác nhận thiết bị đang gửi dữ liệu.

SQL migration V8 thêm bốn trường trạng thái trên devices. Cập nhật trạng
thái phục hồi cùng transaction của mẫu live; không phụ thuộc độ trễ outbox.
Các đợt sự cố đã mở trước nâng cấp vẫn cần xác nhận bằng hai mẫu. Trạng thái
được giữ qua restart API. Không tự đổi toàn bộ quy tắc Telegram đã lưu.

DeviceView bổ sung `dataState`, `receptionState`, `serverNow`,
`connectionPolicy`, `dataAgeMs`, `receptionAgeMs`, `stateChangedAt`,
`receptionInterruptedAt`, `recoveryStartedAt`. `connectionState` bổ sung
`AGING`, `RECOVERING`. REST và snapshot WebSocket dùng cùng chính sách.
Frontend dùng thời gian máy chủ và đồng hồ monotonic để tiến thời gian;
không dùng giờ sai trên máy xem để kết luận ESP chậm. Snapshot SQL không
xác minh được hoặc không có heartbeat WebSocket 15 giây hiển thị Chưa xác
minh. Mất máy chủ không được đổi thành mọi ESP mất Wi-Fi.

Thay đổi này giảm dao động cảnh báo, không sửa lỗi TCP và không phục hồi
các mẫu bị thiếu. Ngưỡng 120 giây phát hiện chậm hơn 60 giây so với cấu hình
60 giây trước đây. Bằng chứng triển khai và kiểm thử xem
API-CONNECTION-POLICY-IMPLEMENTATION-2026-11-22.txt.
