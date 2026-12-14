# Dashboard giám sát dành cho TV 4K

Dashboard mới tại `/dashboard` dùng nền xanh đen, số đo lớn, màu trạng thái
và bố cục co giãn theo kích thước màn hình. Các ESP được hiển thị cùng một
trang; chọn một thẻ để xem biểu đồ và thông tin chi tiết bên dưới.

Bản sửa nhãn biểu đồ hiển thị nhiệt độ với 1 chữ số thập phân, ví dụ `31.4°`,
tránh chuỗi sai số như `31.400000000000006°`. Dữ liệu đo gốc được giữ nguyên.

## Cập nhật ứng dụng

Bản giao diện mới nhất đồng bộ cả dashboard và các trang chức năng. Xem
[giao diện quản trị mới](UI-REDESIGN.md) để xem các màn hình và cách cập nhật.

Riêng thay đổi dashboard không cần nạp lại firmware. Gói mới nhất còn có
sửa gửi lại mẫu và migration V4; để nhận đầy đủ tính năng, cập nhật backend
trước rồi firmware 1.3.3 theo [SAMPLE-INTEGRITY.md](SAMPLE-INTEGRITY.md).
Dừng backend bằng Ctrl+C, rồi chạy từ PowerShell:

```powershell
Copy-Item 'G:\IOT\CamBienNhietDo\.build\sample-integrity-backend\temperature-monitor-1.0.0.jar' 'G:\IOT\CamBienNhietDo\backend\target\temperature-monitor-1.0.0.jar'
powershell -NoProfile -ExecutionPolicy RemoteSigned -File 'G:\IOT\CamBienNhietDo\scripts\start-local.ps1'
```

Nhấn Ctrl+F5 trên trình duyệt để tải giao diện mới. Bản JAR có cả giao diện và
API snapshot mới; khi chạy Angular dev, cũng cần dùng backend mới.
Riêng dashboard không thêm schema SQL; gói hiện tại tự chạy V4 cho biên
nhận mẫu. Dữ liệu tài khoản, ESP, Telegram, ngưỡng nhiệt độ và cấu hình
cảnh báo mất liên lạc hiện có được giữ.

## Chiếu lên TV

1. Mở `http://localhost:8080/dashboard` trên máy chủ và đăng nhập như thường.
   Nếu dùng trình duyệt ngay trên TV/máy khác, thay localhost bằng IP LAN của
   máy chạy Spring Boot. TV phải truy cập được cổng 8080.
2. Bấm **Chế độ TV** để ẩn thanh điều hướng. Có thể lưu trực tiếp địa chỉ
   `http://localhost:8080/dashboard?wall=1` để mở lại chế độ này.
3. Bấm biểu tượng **Toàn màn hình** ở góc trên phải; nhấn Escape hoặc nút đó
   lần nữa để thoát. Có thể dùng F11 trên trình duyệt máy tính nếu cần.
4. Bật **Tự chuyển 15s** nếu muốn biểu đồ lần lượt chuyển qua các ESP. Chọn
   thẻ bằng tay sẽ dừng tự chuyển. Tất cả thẻ vẫn tiếp tục cập nhật.
5. Chọn **1 giờ / 24 giờ / 7 ngày** cho biểu đồ. Nút làm mới tải lại số đo,
   trạng thái và lịch sử của thiết bị đang chọn.

Đã kiểm tra bố cục ở 3840×2160 với 12 ESP và 1920×1080 với 1, 6, 12 ESP:
toàn bộ thẻ, biểu đồ, thông tin giám sát và footer nằm trong một màn hình
ở chế độ TV. Bản 12 ESP trên Full HD rút gọn dòng vị trí trên từng thẻ để ưu
tiên số đo; vị trí ESP đang chọn vẫn có tại tiêu đề biểu đồ.
Màn hình nhỏ/điện thoại hoặc số ESP lớn hơn có thể cần cuộn để giữ chữ dễ đọc.
Danh sách sự cố có vùng cuộn riêng khi có nhiều mục; tất cả trạng thái vẫn
hiện trên các thẻ. Độ zoom và chiều cao thanh trình duyệt ảnh hưởng diện tích
thực; dùng toàn màn hình và zoom 100% khi bắt đầu thiết lập TV.

## Thông tin trên dashboard

- **Tổng quan:** số ESP trực tuyến/tổng được cấp, nhiệt độ trung bình và cao
  nhất từ số đo mới, số đợt báo động đang mở, số ESP mất liên lạc/lỗi cảm biến.
- **Mỗi ESP:** tên/vị trí, nhiệt độ, trạng thái, đường xu hướng 1 giờ gần nhất,
  ngưỡng và khoảng trung bình đã cấu hình, lần cập nhật, RSSI Wi-Fi.
- **Biểu đồ:** màu theo ESP, min/max của khoảng được chọn, đường ngưỡng tham
  chiếu, dữ liệu trực tiếp ghép với lịch sử; giữ khoảng trống khi mất dữ liệu.
- **Giám sát:** danh sách thiết bị cần chú ý, IP/firmware của ESP đang chọn,
  thời gian cảnh báo mất liên lạc, nhiệt độ trung bình đang đánh giá.
- **Vận hành:** đồng hồ UTC+7, kết nối WebSocket, trạng thái sẵn sàng Telegram,
  giờ nhận số đo gần nhất và giờ xác minh trạng thái.

Màu đỏ dành cho đợt cảnh báo nhiệt độ thực sự đang mở theo backend; nhiệt độ
tức thời vượt ngưỡng chưa tự coi là báo động nếu chưa đủ cửa sổ trung bình.
Nếu một ESP đang báo động rồi mất liên lạc, dashboard vẫn giữ nhãn đợt báo
động đang mở. Ngưỡng không được gán mặc định cho thiết bị chưa bật cảnh báo.

Số đo từ ESP offline được làm mờ và ghi là số đo cũ, không tính vào trung bình
hiện tại. Khi mất WebSocket, dashboard báo chưa xác minh trạng thái thiết bị;
không diễn giải mất kết nối máy chủ thành tất cả ESP cùng mất Wi-Fi. Nếu API
trạng thái lỗi hoặc snapshot quá 30 giây, giao diện không báo ổn định giả.
Với chu kỳ 5 giây: dữ liệu mới dưới 12 giây; từ 12 tới 30 giây hiển thị
Đang chờ cập nhật, sau đó Dữ liệu chậm; ngưỡng không nhận dữ liệu mặc định
mới là 120 giây. Phục hồi đòi hỏi hai mẫu mới xác nhận. Xem [CONNECTION-STATUS.md](CONNECTION-STATUS.md).

## Dữ liệu và quyền

Dashboard dùng các API/WebSocket đang có và thêm `GET /api/monitoring` để đọc
trạng thái trong một yêu cầu mỗi 10 giây. API chỉ trả ESP đã được duyệt thuộc
quyền tài khoản hiện tại, không trả bot token, khóa ESP, chat ID hoặc danh sách
người nhận. Tài khoản VIEWER có thể giám sát nhưng không sửa cấu hình.
Các liên kết thiết bị, đổi mật khẩu, đăng xuất và trang quản trị vẫn có trong
thanh điều hướng khi thoát chế độ TV.

Đường xu hướng nhỏ tải lịch sử thật lúc mở; yêu cầu dữ liệu ban đầu được giới
hạn theo nhóm để tránh dồn quá nhiều request. Không có dữ liệu mẫu tự chuyển
vào khi Firebase lỗi. Ảnh minh họa bên dưới dùng dữ liệu mẫu trong máy chủ QA
riêng; máy chủ đó và dữ liệu mẫu không nằm trong JAR production.

![Dashboard TV 4K với dữ liệu mẫu](screenshots/dashboard-4k.png)

## Kiểm tra đã chạy

55 tests Angular và 60 tests backend PASS ở bản ba mức kết nối;
production build và đóng gói JAR PASS.
Kiểm tra Chromium headless riêng: 4K/Full HD, một/nhiều/không có ESP, giao diện
điện thoại; chọn ESP, chọn khoảng biểu đồ, bật tự chuyển. Không có lỗi JavaScript
trong các lần chụp. Computer Use dừng do không xác minh được URL; không tiếp tục
điều khiển cửa sổ người dùng, kiểm tra hình ảnh được thực hiện bằng Chromium QA.

Đây là kiểm tra bằng dữ liệu mô phỏng và tests; chưa thay JAR hoặc khởi động
lại backend đang chạy, chưa kiểm tra tín hiệu HDMI/TV thật. Artifact, SHA-256
và các kích thước đã kiểm tra được ghi ở `.build/monitor-release.json`.
