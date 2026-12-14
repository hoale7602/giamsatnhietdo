# Chọn Wi-Fi thông thường hoặc Wi-Fi Enterprise

Firmware 1.2.0 bổ sung **PEAP/MSCHAPV2**. Wi-Fi thông thường và ứng dụng
ESP BLE Provisioning hiện có vẫn được giữ. API, danh tính ESP, tài khoản web
và cảnh báo Telegram dùng cùng hệ thống hiện tại.

## Cập nhật một lần

1. Mở lại `G:\IOT\CamBienNhietDo\ESP32_OLED_Test\ESP32_OLED_Test.ino` trong Arduino IDE.
   Giữ nguyên bốn file header `CloudTelemetry.h`, `BleConfiguration.h`,
   `NetworkConfiguration.h`, `DeviceLog.h` trong thư mục sketch. Mỗi file có nội dung riêng;
   không chép toàn bộ sketch vào một tab header.
2. Chọn ESP32 Dev Module, Flash 4MB, **No OTA (2MB APP/2MB SPIFFS)**,
   **Erase All Flash Before Sketch Upload = Disabled**, chọn COM và nạp.
3. Dừng backend bằng Ctrl+C, cập nhật JAR rồi chạy lại:

```powershell
Copy-Item 'G:\IOT\CamBienNhietDo\.build\connection-backend\temperature-monitor-1.0.0.jar' 'G:\IOT\CamBienNhietDo\backend\target\temperature-monitor-1.0.0.jar'
powershell -NoProfile -ExecutionPolicy RemoteSigned -File 'G:\IOT\CamBienNhietDo\scripts\start-local.ps1'
```

4. Nhấn Ctrl+F5 trên web. Mở bằng Chrome/Edge tại `http://localhost:8080`
   trên máy có Bluetooth, đăng nhập admin và vào **Thiết bị ESP32 → Cấu hình Bluetooth**.
   Điện thoại dùng Chrome qua HTTPS được thiết bị tin cậy; HTTP qua IP LAN không dùng được Web Bluetooth.

Firmware build nằm ở `.build/connection-firmware`. Bản JAR mới bao gồm cả
Telegram, biểu đồ trực tiếp và cấu hình Bluetooth đã triển khai trước đó.

## Cấu hình Wi-Fi thông thường

1. Giữ BOOT đủ **10 giây**, rồi thả khi OLED hiện chế độ đổi Wi-Fi + API.
2. Nhập PoP mới trên OLED vào trang Bluetooth, chọn đúng ESP.
3. Chọn **Wi-Fi thông thường**, nhập tên mạng 2,4 GHz và mật khẩu như trước.
4. Nhập địa chỉ API; để trống mã ghép nếu ESP đã thuộc hệ thống này.
5. Lưu và chờ ESP kết nối. Có thể bấm Hoàn tất hoặc chờ provisioning tự kết thúc.

Ứng dụng điện thoại **ESP BLE Provisioning** vẫn dùng được cho mạng thông thường.
Khi nhận cấu hình từ ứng dụng cũ, ESP cũng chuyển về loại mạng thông thường,
để lần khởi động sau không dùng lại tài khoản Enterprise cũ.

## Cấu hình Wi-Fi Enterprise

1. Giữ BOOT **10 giây**, rồi kết nối Bluetooth bằng PoP trên OLED.
2. Chọn **Wi-Fi Enterprise · PEAP/MSCHAPV2**.
3. Nhập các thông tin:

| Trường | Cách nhập |
|---|---|
| Tên mạng | SSID 2,4 GHz thực tế, tối đa 32 byte UTF-8 |
| Tài khoản | Username đúng định dạng quản trị mạng cấp, tối đa 127 byte |
| Mật khẩu tài khoản | Mật khẩu Enterprise, tối đa 127 byte; giữ nguyên khoảng trắng nếu có |
| Tên miền máy chủ xác thực | Mặc định `radius.tpcduyenhai.com.vn`; có thể thay theo mạng |
| Identity bên ngoài | Tùy chọn; để trống sẽ dùng username. Chỉ nhập anonymous identity khác nếu mạng yêu cầu |
| CA | Bộ chứng chỉ tích hợp của ESP32; không có lựa chọn bỏ xác minh |

4. Nhập địa chỉ API mới nếu cần; giữ trống mã ghép để giữ danh tính ESP.
5. Bấm **Lưu cấu hình**, chờ xác nhận đã ghi cả API và cấu hình Enterprise.
6. Bấm **Hoàn tất**. ESP khởi động lại, nạp cấu hình đã lưu và bắt đầu kết nối PEAP.
7. Kiểm tra OLED có IP/kết nối và dashboard tiếp tục nhận dữ liệu với cùng ID.

**Đã lưu cấu hình không đồng nghĩa đã đăng nhập thành công mạng Enterprise.**
Nếu Bluetooth bị ngắt sau khi lưu, kết nối lại để bấm Hoàn tất hoặc nhấn EN để
khởi động lại. Không cần tạo danh tính ESP mới.

Tài khoản/mật khẩu được nhập trên web rồi gửi trực tiếp đến ESP qua phiên BLE
Security 1 đã mã hóa. Chúng được giữ trong namespace NVS `wifi-enterprise`
để tự kết nối sau mất điện; không lưu vào SQL Server/Firebase, không gửi ngược
về web và không được in ra Serial. Giữ Core Debug Level ở None/Error khi sử dụng.

## Chỉ đổi API

Giữ BOOT **5 giây** rồi thả. Chế độ này giữ nguyên loại Wi-Fi và thông tin
đăng nhập đã lưu, kể cả Enterprise. Không có trường đổi loại Wi-Fi trong chế độ
chỉ đổi API. Nếu cần đổi loại hoặc tài khoản, dùng chế độ BOOT 10 giây.

## Chứng chỉ, tên miền và ngày giờ

ESP bật kiểm tra chuỗi chứng chỉ CA, tên miền máy chủ và thời hạn chứng chỉ.
“Chứng chỉ hệ thống” trên điện thoại không bảo đảm giống bộ CA tích hợp trên ESP.
Nếu CA hoặc chuỗi trung gian của máy chủ không được tin cậy, cần làm việc với
quản trị mạng để có chuỗi chứng chỉ phù hợp; bản này chưa có trình tải CA riêng.

Web gửi thời gian hiện tại trong cấu hình Enterprise. ESP dùng thời gian đó,
hoặc lần đồng bộ NTP cuối đã lưu, để khởi tạo đồng hồ trước khi xác thực; sau
khi có mạng, NTP cập nhật giờ thực và lưu mốc mới. Ngày giờ máy tính cần đúng.
Thiết bị không có RTC chạy pin: sau thời gian tắt nguồn dài và chứng chỉ máy
chủ đã thay đổi, có thể cần cấu hình lại Enterprise qua Bluetooth để cập nhật giờ.

Mạng cần cho phép ESP truy cập máy chạy Spring Boot qua TCP 8080 và dịch vụ
NTP khi dùng giờ Internet. Nếu Wi-Fi đã có IP nhưng web không nhận nhiệt độ,
kiểm tra IP API mới, chính sách VLAN/client isolation và firewall.

## Tương thích và kiểm tra

- Firmware cũ: lựa chọn Enterprise bị khóa, Wi-Fi thông thường vẫn dùng luồng cũ.
- PEAP/MSCHAPV2 là phương thức Enterprise duy nhất của bản này; không chọn TTLS/EAP-TLS.
- Cấu hình dài được chia thành các gói Bluetooth dưới 512 byte, giới hạn tổng 2048 byte.
  ESP kiểm tra thứ tự, phiên nhận và dữ liệu đầy đủ trước khi ghi NVS.
- Bộ đệm truyền tạm bị xóa sau commit hoặc 30 giây không hoạt động.
- Phản hồi chỉ chứa loại Wi-Fi và trạng thái ghi, không có username/password/identity.

Đã kiểm tra build firmware trên ESP32 core 3.3.12 và tests Angular về lựa chọn
loại mạng, chuyển Enterprise → thông thường, truyền UTF-8 dài, tương thích
firmware cũ, lỗi ghi bộ nhớ và không báo nhầm đã kết nối khi chỉ mới lưu profile.
Chưa đăng nhập trực tiếp mạng RADIUS thật; nhập tài khoản trên giao diện, không gửi mật khẩu qua chat.

Tham khảo: [Wi-Fi Enterprise của Espressif](https://docs.espressif.com/projects/esp-idf/en/v5.5/esp32/api-guides/wifi-security.html),
[EAP client, CA bundle và domain](https://docs.espressif.com/projects/esp-idf/en/v5.5.2/esp32/api-reference/network/esp_wifi.html).
