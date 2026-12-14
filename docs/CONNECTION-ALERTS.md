> Cập nhật 22/11/2026: phục hồi cần hai mẫu live mới cách nhau 3–15 giây;
> mặc định mới 120 giây, giữ quy tắc đã lưu. Chính sách hiển thị mới và
> ngữ nghĩa dữ liệu cũ xem [CONNECTION-STATUS.md](CONNECTION-STATUS.md).
> Các bước thử 60 giây bên dưới là ví dụ với ngưỡng cấu hình riêng.

# Cảnh báo ESP mất liên lạc và log trên ESP

Backend phát hiện ESP không còn gửi dữ liệu được chấp nhận, rồi gửi Telegram
đến danh sách người nhận đã chọn. Cấu hình độc lập với ngưỡng nhiệt độ.
Firmware 1.3.0 thêm log Wi-Fi/API và bộ đệm 40 dòng trong RAM.
Bản sửa firmware 1.3.1 giảm log nhiễu và điều chỉnh timeout TCP/HTTP; xem
[phân tích lỗi gửi API](API-TROUBLESHOOTING.md). Không cần cập nhật lại JAR
nếu đã dùng bản cảnh báo mất liên lạc.

## Cập nhật

1. Dừng backend bằng Ctrl+C, rồi chạy:

```powershell
Copy-Item 'G:\IOT\CamBienNhietDo\.build\connection-backend\temperature-monitor-1.0.0.jar' 'G:\IOT\CamBienNhietDo\backend\target\temperature-monitor-1.0.0.jar'
powershell -NoProfile -ExecutionPolicy RemoteSigned -File 'G:\IOT\CamBienNhietDo\scripts\start-local.ps1'
```

Flyway tự chạy migration V3: thêm ba bảng cấu hình/người nhận/đợt mất liên lạc
trong SQL Server và bổ sung loại cảnh báo vào lịch sử/hàng đợi hiện có.
Thông tin đăng nhập, ESP, Wi-Fi Enterprise, cảnh báo nhiệt độ và Telegram được giữ.

2. Nhấn Ctrl+F5 trên web.
3. Để có log mới, nạp lại `ESP32_OLED_Test/ESP32_OLED_Test.ino` bằng Arduino IDE.
   Giữ cả `CloudTelemetry.h`, `BleConfiguration.h`, `NetworkConfiguration.h` và
   `DeviceLog.h` trong thư mục sketch; không chép nội dung sketch vào file header.
   Chọn ESP32 Dev Module, Flash 4MB, **No OTA (2MB APP/2MB SPIFFS)**,
   **Erase All Flash Before Sketch Upload = Disabled**. Đóng Serial Monitor
   và công cụ cấu hình COM trước khi Upload.

Firmware đã build tại `.build/connection-firmware`. Cảnh báo mất liên lạc cũng
hoạt động với firmware cũ đang gửi số đo; chỉ phần log mới cần firmware 1.3.0.

## Bật cảnh báo

1. Đăng nhập admin, mở **Cảnh báo & Telegram**, chọn ESP đã duyệt.
2. Trong **Cảnh báo ESP mất liên lạc**, bật checkbox, nhập thời gian chờ
   (mặc định mới **120 giây**, cho phép **15–3600 giây**).
3. Chọn ít nhất một người/nhóm Telegram đã được xác nhận và đang hoạt động.
   Nếu chưa đăng ký bot/người nhận, xem [TELEGRAM.md](TELEGRAM.md).
4. Bấm **Lưu cảnh báo mất liên lạc**. Không cần bật cảnh báo nhiệt độ.

Cấu hình mới mặc định tắt. Mỗi ESP chọn thời gian và danh sách người nhận riêng.

## Hành vi thông báo

- Không có số đo được API chấp nhận trong đủ thời gian chờ: mở một đợt và xếp
  một tin **ESP MẤT LIÊN LẠC** cho mỗi người nhận. Nội dung có tên, ID, vị trí,
  lần liên lạc cuối, thời gian Việt Nam và mã đợt.
- Không nhắc lặp trong cùng đợt. Trạng thái và mã đợt được lưu SQL, không mở
  đợt trùng khi backend khởi động lại.
- Khi nhận dữ liệu trở lại: kết thúc đợt, hủy tin mất liên lạc chưa gửi và gửi
  **ESP ĐÃ KẾT NỐI LẠI** cho những người Telegram đã xác nhận nhận cảnh báo.
  Nếu xác nhận gửi đến muộn trong lúc ESP vừa phục hồi, vẫn xếp tin kết nối lại
  cho đúng người đó.
- Lỗi cảm biến có `sensorOk=false` nhưng dữ liệu được API chấp nhận vẫn là
  thiết bị đang liên lạc. Yêu cầu HTTP bị từ chối hoặc lỗi lưu Firebase không
  cập nhật thời gian liên lạc cuối.
- ESP chưa từng gửi dữ liệu: đếm thời gian từ lúc bật/cập nhật cấu hình. Sau
  khi backend vừa khởi động, chờ thêm một khoảng timeout để ESP kịp gửi lại.
- Đổi cấu hình/người nhận sẽ kết thúc đợt cũ, hủy các tin đang chờ và bắt đầu
  thời gian theo dõi mới; không tạo tin phục hồi giả. Lưu lại cấu hình giống hệt
  không đặt lại thời gian theo dõi. Thu hồi ESP hoặc tắt người nhận sẽ chặn tin.
- Cùng cơ chế hàng đợi Telegram hiện có: tối đa 5 lần gửi, xử lý 429 và lỗi
  mạng, tin quá 15 phút bị hủy. Xem kết quả trong **Lịch sử cảnh báo & gửi tin**;
  nhãn mất liên lạc/kết nối lại phân biệt với báo động/phục hồi nhiệt độ.

Backend kiểm tra mỗi 2 giây; thời gian tin đến còn phụ thuộc hàng đợi và mạng.
Dashboard phân biệt dữ liệu mới dưới 10 giây, dữ liệu chậm từ 10 giây đến
ngưỡng riêng và mất liên lạc khi đạt ngưỡng đó (mặc định 60 giây). Telegram
vẫn theo timeout/cấu hình bật riêng. Xem [CONNECTION-STATUS.md](CONNECTION-STATUS.md).

“Mất liên lạc” nghĩa là máy chủ không nhận được số đo được chấp nhận; không tự
kết luận ESP mất điện hay mất Wi-Fi. Lỗi API/Firebase, NTP hoặc firewall cũng
có thể gây tình trạng này. Máy chạy backend phải bật và truy cập được Telegram
để phát hiện/gửi tin. Nếu chính máy chủ tắt hoặc mất Internet, không thể báo
Telegram ngay thời điểm đó.

## Xem log ESP

Mở Serial Monitor **115200 baud**, chọn line ending **Newline** hoặc **Both NL & CR**.

```text
log show
log clear
cloud status
```

- `log show`: in 40 dòng sự kiện gần nhất giữa `LOG_BEGIN` / `LOG_END`.
- `log clear`: xóa bộ đệm log, không xóa cấu hình Wi-Fi/API hay danh tính ESP.
- `cloud status`: địa chỉ API, ID, trạng thái duyệt, tuổi của lần upload được
  xác nhận gần nhất và số yêu cầu lỗi liên tiếp.

Ví dụ định dạng log:

```text
[+85s][WARN][WIFI] disconnected; reason=201; driver will retry when auto-reconnect is enabled
[+86s][INFO][API] Wi-Fi disconnected; upload paused
[+102s][INFO][WIFI] connected/restored; IP=192.168.1.50; RSSI=-58 dBm; type=personal
[+105s][WARN][API] temperature upload failed: HTTP -1; TCP connect failed: check server/IP/port/firewall; attempt=1
[+107s][INFO][API] temperature upload OK; connection established/restored (HTTP 200)
```

Thời gian `+Ns` tính từ lúc khởi động, dùng được cả trước khi có NTP. Log mới
gồm mất/kết nối lại Wi-Fi, mất IP, NTP, lỗi TCP/HTTP, thời gian thử gửi lại và
xác nhận upload định kỳ 60 giây. Không ghi mật khẩu, token hay mã ghép vào log.
Lỗi HTTP âm: `-1` không mở được TCP, `-2` gửi/đọc thiếu hoặc timeout, `-3`
phản hồi HTTP không hợp lệ/không hỗ trợ; mã HTTP dương do server trả về.

Bộ đệm trong RAM mất khi reset/mất điện, không ghi flash liên tục. Mở cổng
Serial có thể làm một số board tự reset; muốn giữ log trước sự cố, mở Monitor
trước khi thử và lưu output. `log show` được xử lý bởi worker; nếu worker đang
chờ HTTP có thể cần đợi tối đa khoảng 25 giây ở firmware 1.3.1. Không mở nhiều chương trình trên
cùng cổng COM; đóng Monitor trước khi nạp firmware hoặc chạy công cụ USB.

## Thử trên thiết bị thật

1. Xác nhận ESP đang gửi số đo và gửi thử Telegram thành công.
2. Bật cảnh báo timeout 60 giây. Tắt nguồn ESP hoặc tắt điểm phát Wi-Fi, giữ
   backend và Internet hoạt động. Chờ hơn 60 giây: nhận một tin mất liên lạc.
3. Chờ thêm để xác nhận không gửi lặp, rồi bật lại ESP/Wi-Fi: nhận tin kết nối lại.
4. Mất Wi-Fi ngắn hơn timeout: không nhận cảnh báo. Đọc `log show` để xem mã
   ngắt Wi-Fi; chặn riêng API để kiểm tra log TCP khi Wi-Fi vẫn có IP.

Đã kiểm tra tự động và build; chưa tự gửi bot thật, ngắt nguồn board hoặc nạp firmware.
