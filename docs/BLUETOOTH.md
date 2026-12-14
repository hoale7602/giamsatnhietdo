# Cấu hình địa chỉ API bằng Bluetooth

Firmware 1.3.0 hỗ trợ cấu hình trực tiếp từ web Angular và chọn Wi-Fi thường/
Enterprise PEAP/MSCHAPV2; xem [hướng dẫn loại mạng](WIFI-ENTERPRISE.md). Chỉ cần nạp firmware
mới một lần bằng USB; sau đó có thể đổi API qua Bluetooth. Bản web mới cũng
bao gồm cảnh báo Telegram và bản sửa biểu đồ đã triển khai trước đó.

## 1. Cập nhật firmware một lần

Mở `G:\IOT\CamBienNhietDo\ESP32_OLED_Test\ESP32_OLED_Test.ino` trong Arduino IDE.
Giữ `CloudTelemetry.h`, `BleConfiguration.h`, `NetworkConfiguration.h` và `DeviceLog.h` trong thư mục sketch.

- Board: ESP32 Dev Module (ESP32 DevKit V1 dùng BOOT/GPIO0).
- Flash Size: 4MB; Partition Scheme: No OTA (2MB APP/2MB SPIFFS).
- Erase All Flash Before Sketch Upload: **Disabled** để giữ thông tin đã lưu.
- Chọn đúng cổng COM, đóng Serial Monitor và Upload.

Bản build kiểm tra nằm ở `.build/connection-firmware`. Không cần tạo mã ghép mới
cho ESP đang hoạt động khi dùng cùng hệ thống/database.

## 2. Cập nhật web/backend

Nhấn Ctrl+C trong cửa sổ backend, rồi chạy:

```powershell
Copy-Item 'G:\IOT\CamBienNhietDo\.build\connection-backend\temperature-monitor-1.0.0.jar' 'G:\IOT\CamBienNhietDo\backend\target\temperature-monitor-1.0.0.jar'
powershell -NoProfile -ExecutionPolicy RemoteSigned -File 'G:\IOT\CamBienNhietDo\scripts\start-local.ps1'
```

Nhấn Ctrl+F5, đăng nhập admin, vào **Thiết bị ESP32 → Cấu hình Bluetooth**.
Nút Bluetooth trên một dòng ESP sẽ kiểm tra ID và từ chối cấu hình nhầm ESP khác.

## 3. Chỉ đổi API, giữ Wi-Fi

1. Khi ESP đang chạy, giữ BOOT khoảng **5 giây**. OLED hiện “Doi API, giu Wi-Fi”.
   Thả nút trước 10 giây. Không giữ BOOT trong lúc nhấn EN/reset.
2. ESP khởi động vào chế độ Bluetooth và hiện tên `PROV_NHIETDO_XXXXXX`, mã PoP mới.
3. Trên máy tính có Bluetooth, mở web bằng Chrome/Edge tại
   `http://localhost:8080/admin/ble` (hoặc localhost:4200 khi chạy Angular dev).
4. Nhập PoP trên OLED, bấm **Chọn ESP qua Bluetooth**, chọn đúng tên.
5. Web đọc địa chỉ đang lưu và ID thiết bị sau khi xác thực.
6. Nhập địa chỉ API mới, ví dụ `http://192.168.2.20:8080`.
7. Để trống mã ghép khi chỉ đổi địa chỉ của cùng hệ thống.
8. Bấm **Lưu cấu hình**, chờ ESP xác nhận đã ghi bộ nhớ.
9. Bấm **Hoàn tất, khởi động lại ESP**. ESP tiếp tục kết nối Wi-Fi đã lưu và gửi dữ liệu.

Chế độ API tự kết thúc bằng khởi động lại sau 3 phút. Nếu Wi-Fi cũ không còn
truy cập được, chọn chế độ 10 giây bên dưới để đổi mạng.

## 4. Đổi cả Wi-Fi và API

1. Giữ BOOT đủ **10 giây**, chờ OLED hiện “Doi Wi-Fi + API”, rồi thả.
2. Mở cùng trang web, nhập PoP mới và kết nối Bluetooth.
3. Chọn loại Wi-Fi. Với Wi-Fi thường, nhập API mới, tên mạng 2,4 GHz và mật khẩu; để trống mật khẩu nếu mạng mở. Với Enterprise, theo WIFI-ENTERPRISE.md.
4. Lưu. Web xác nhận API đã ghi trước, rồi gửi cấu hình Wi-Fi. Wi-Fi thường sẽ
   thử kết nối ngay; Enterprise chỉ xác nhận đã lưu thông tin.
5. Với Enterprise, bấm Hoàn tất để khởi động lại và bắt đầu kết nối PEAP. Với
   Wi-Fi thường, hoàn tất hoặc chờ provisioning tự kết thúc sau khi kết nối thành công.

Ở chế độ 10 giây, Wi-Fi cũ được đặt lại theo quy trình provisioning; ID, khóa
ESP và MAC thay thế được giữ. Ứng dụng điện thoại ESP BLE Provisioning vẫn có
thể dùng để cài Wi-Fi trong chế độ này; thay địa chỉ API được thực hiện từ web.

ESP mới chưa được ghép: tạo mã ở trang Thiết bị ESP32, nhập mã 16 ký tự trên
trang Bluetooth, lưu cấu hình rồi duyệt ESP khi xuất hiện trong danh sách.
Chuyển sang database/hệ thống khác hoặc ESP đã bị thu hồi cần quy trình đặt lại
danh tính qua công cụ USB; chức năng Bluetooth không tự reset danh tính.

## 5. Trình duyệt và xử lý sự cố

- Windows: dùng Chrome/Edge mới, bật Bluetooth, mở web qua localhost trên máy chạy ứng dụng.
- Android: dùng Chrome và trang **HTTPS có chứng chỉ được thiết bị tin cậy**.
  HTTP qua IP LAN như `http://192.168.x.x:8080` không phải secure context và
  không dùng được Web Bluetooth. Bản này không tự cấu hình HTTPS/chứng chỉ.
- Trình duyệt thiếu Web Bluetooth/Web Crypto sẽ hiển thị hướng dẫn và khóa nút kết nối.
- Phiên bản trình duyệt phải có Web Crypto X25519; nếu thiếu, cập nhật trình duyệt.
- Web Bluetooth chưa được hỗ trợ đồng đều trên các trình duyệt; không dùng Safari/iPhone
  làm luồng cấu hình chính của bản này.
- PoP được tạo lại mỗi lần mở cấu hình; không dùng mã từ phiên trước.
- Không thấy endpoint `cloud-config`: cần nạp firmware 1.1.0 mới.
- Mất Bluetooth trong lúc lưu: không kết luận là chưa lưu. Kết nối lại, đọc địa chỉ
  đang lưu trước khi gửi lại. Web chỉ báo thành công sau xác nhận ghi NVS.
- Nếu Wi-Fi sai mật khẩu, API có thể đã lưu thành công. Kiểm tra OLED và nhập lại Wi-Fi.
- Chế độ cấu hình tạm dừng gửi số đo; bộ cảnh báo sẽ chờ đủ dữ liệu mới sau gián đoạn.

## 6. Giao thức và kiểm tra

Bluetooth dùng protocomm Security 1 (X25519 + SHA-256 PoP + AES-256-CTR) của
Espressif. Web khám phá endpoint bằng descriptor 0x2901 trong service
`021a9004-0382-4aea-bff4-6b3f1c5adfb4`; endpoint `prov-session` xác thực,
`cloud-config` đọc/ghi API, `prov-config` cài Wi-Fi ở chế độ 10 giây.

`cloud-config` nhận JSON đã mã hóa, tối đa 512 byte:

- `{op:"status"}` đọc cấu hình công khai và trạng thái lưu.
- `{op:"set",requestId,apiUrl,pairingCode}` đưa yêu cầu vào worker. Không nhận reset danh tính.
- `{op:"finish"}` yêu cầu kết thúc sau khi gửi phản hồi.

Phản hồi gồm version 1, mode api/wifi, ready, requestId, status
idle/saving/saved/error, apiUrl, deviceId, wifiConnected và lỗi nếu có.
Không trả khóa thiết bị hoặc mật khẩu Wi-Fi. Cấu hình được lưu trong namespace
NVS đang dùng; định dạng Config version 1 được giữ tương thích firmware trước.

Tests đối chiếu bắt tay với server tham chiếu OpenSSL độc lập, AES-CTR liên tục
qua các đoạn không tròn block, PoP sai, packet lỗi, lưu thất bại, mất ACK/kết nối
lại và Wi-Fi thành công/thất bại. Cần kiểm tra trực tiếp với board và Bluetooth
thật để xác nhận tương thích radio/GATT của máy đang dùng.

Nguồn giao thức: [Security 1 của Espressif](https://github.com/espressif/esp-idf/blob/v5.5.1/tools/esp_prov/security/security1.py),
[network_config.proto](https://github.com/espressif/esp-idf-provisioning-android/blob/master/provisioning/src/main/proto/network_config.proto),
[Web Bluetooth](https://developer.chrome.com/docs/capabilities/bluetooth).
