# Triển khai ThermoLink với SQL và lựa chọn HTTP/MQTT

Firmware 1.4 dùng Wi-Fi + HTTP mặc định. Khi kết nối bình thường, thiết bị gửi
một mẫu mới khoảng mỗi 5 giây, còn OLED tiếp tục cập nhật theo vòng đo 2 giây.
Thiết bị đã ghép giữ ID, quyền xem và cấu hình Wi-Fi cũ. Firmware 1.3.x vẫn
được backend chấp nhận và tiếp tục dùng nhịp gửi của chính firmware đó.

## Backend và chuyển dữ liệu

1. Sao lưu SQL Server. Kiểm tra dự án Firebase và thông tin xác thực từ
   cấu hình cũ nếu cần chuyển lịch sử.
2. Build Angular và đóng gói Spring Boot bằng `scripts/build.ps1`.
3. Nếu có lịch sử Firebase, chạy `./scripts/start-local.ps1 -ImportFirebase`.
   Chế độ này chỉ mở cổng tạm trên loopback và đóng sau khi nhập. Flyway tạo schema SQL và trình nhập đối chiếu
   theo từng ESP. Có thể chạy lại, dùng thời điểm sớm nhất trong mỗi phút và
   thời điểm muộn nhất cho latest. Tạm dừng backend cũ và chạy lại lượt cuối
   trước khi bật bản mới. Một lần nhập thành công in “Firebase import complete”.
4. Đặt `TELEMETRY_STORE=sql` hoặc dùng mặc định SQL, rồi chạy
   `./scripts/start-local.ps1`. Bật MQTT sau khi broker đã khởi động và được
   kiểm tra. Có thể để `MQTT_ENABLED=false` và chạy HTTP trước.
5. Xem dashboard/lịch sử rồi tắt WAN để thử. Chạy thêm một lần khởi động nguội
   của ESP với LAN còn kết nối. Firmware có thể lấy giờ từ API LAN khi NTP chưa
   cấp giờ, sau khi đã đăng ký thiết bị. Kiểm tra bộ nhớ, lịch sử SQL, log commit
   và WebSocket trước khi mở rộng.

Sau chuyển đổi, SQL giữ latest và lịch sử một mẫu hợp lệ sớm nhất mỗi phút UTC,
truy vấn tới 7 ngày. Firebase có thể được giữ để đối chiếu. Đừng chuyển backend
sang kho Firebase cũ sau khi đã có mẫu mới trong SQL nếu chưa đối chiếu phần
dữ liệu phát sinh. Dừng lỗi MQTT bằng cách đổi từng ESP về HTTP hoặc tắt MQTT
ở backend sau khi các ESP đã quay về HTTP.

## Broker TLS và cấp tài khoản

Ví dụ máy chủ có IP LAN tĩnh 192.168.1.133. Chọn đúng DNS/IP mà ESP sẽ dùng
để chứng chỉ TLS có tên địa chỉ trùng khớp.

```powershell
./scripts/setup-mqtt.ps1 -BrokerHost 192.168.1.133
./scripts/setup-mqtt.ps1 -BrokerHost 192.168.1.133 -DeviceId <UUID-ESP-da-duyet>
```

Script dùng Docker Desktop, OpenSSL, cấu hình trong `mqtt/` và sinh file CA
công khai `ESP32_OLED_Test/MqttCa.local.h` trước khi biên dịch sketch. Mật
khẩu thiết bị được lưu trong `secrets/mqtt-ca/<UUID>.password`; username là
UUID của ESP. Cấp lại tài khoản bằng script sẽ đổi mật khẩu đó. Backend đọc
cấu hình broker từ `.env`, cần khởi động lại nếu vừa bật MQTT. Chỉ công bố
TCP 8883 trong LAN. Khi thu hồi, thu hồi trên giao diện trước rồi thêm
`-Revoke -DeviceId <UUID>` vào lệnh thiết lập broker để xóa quyền đăng nhập.

## Biên dịch và tự nạp ESP

Mở `ESP32_OLED_Test.ino` trong Arduino IDE. Cấu hình bo gốc là ESP32 Dev
Module, core ESP32 3.3.12 và flash tối thiểu 4 MiB. Chọn Huge APP để giới hạn
kích thước của IDE tương thích. Sketch có `partitions.csv` với app 2,75 MiB
và LittleFS 1,125 MiB, giữ vị trí phân vùng NVS. Tắt tùy chọn xóa toàn bộ flash
nếu muốn giữ Wi-Fi và danh tính. Lần đầu firmware dùng LittleFS, nếu chưa có
filesystem phù hợp ở phân vùng dữ liệu mới, firmware khởi tạo phân vùng đó.

Nếu dùng MQTT, đảm bảo `MqttCa.local.h` đã có trước khi compile. Nếu dùng
Ethernet, dùng bo ESP32 có PHY LAN8720 RMII và đối chiếu chân, địa chỉ PHY,
hướng xung REF_CLK trước khi sao chép `EthernetPins.example.h` thành
`EthernetPins.local.h`. Mẫu cấu hình dùng xung từ GPIO17 và chuyển OLED sang
GPIO32/33 để tránh chân RMII. Bản W5500 thử nghiệm vượt IRAM của core hiện tại.
Wi-Fi đã lưu vẫn dùng được
khi quay về HTTP. Sau nạp, xem Serial Monitor 115200 với `cloud status`.

Đổi giao thức từ trang quản trị Bluetooth đã kết nối ESP hoặc qua USB.

```powershell
python tools/configure_esp.py --port COM5 --transport mqtt --broker-host 192.168.1.133
python tools/configure_esp.py --port COM5 --transport mqtt --network ethernet --broker-host 192.168.1.133
python tools/configure_esp.py --port COM5 --transport http
```

Mật khẩu MQTT được nhập riêng. Chọn MQTT chỉ thành công sau khi broker, TLS
và backend xác nhận probe. Chọn HTTP là đường quay lui thủ công. Mẫu gửi bù
giữ thời điểm đo thật, chỉ dùng cho lịch sử. Độ phủ mục tiêu là 24 giờ ở một
mẫu/phút khi ESP còn nguồn và đã có giờ chính xác. Bộ đệm quá tuổi sẽ bị ghi
đè. Thử mất Wi-Fi, dừng broker/API/SQL, ngắt WAN, mất nguồn giữa chừng và chạy
72 giờ trên một bo trước khi mở rộng. Kiểm tra số phút lịch sử truy hồi và
thời gian có lại mẫu trực tiếp sau mỗi lần khôi phục.

## Xác minh trên máy triển khai

- SQL Server thật đã qua backup và RESTORE VERIFYONLY trước migration Flyway V5.
- Đã nhập 3.728 điểm lịch sử từ Firebase và đối chiếu theo thiết bị. Sau khi bật
  API, đã quan sát ESP đang chạy gửi số đo HTTP và bảng latest trong SQL cập nhật.
- Angular phục vụ HTTP 200 qua IP LAN. Broker TLS trả ACK 200 cho probe qua
  Spring Boot và từ chối xuất bản bằng danh tính của ESP lên topic thiết bị khác.
- 80 bài kiểm thử backend, 63 bài kiểm thử Angular và 12 bài kiểm thử Python đã qua.
- Các thử nghiệm chu kỳ gửi, rút mạng, flash sau mất nguồn và chạy 72 giờ cần
  firmware mới chạy trên bo thật.
- Đã biên dịch cả hai cấu hình cho ESP32 core 3.3.12. Bản Wi-Fi dùng
  2.107.509 byte app, bản LAN8720 RMII dùng 2.162.893 byte, dưới giới hạn
  2.883.584 byte của phân vùng ứng dụng.

## Cấp mật khẩu MQTT từ trang quản trị

Đăng nhập bằng tài khoản admin, vào trang **Thiết bị ESP32** và chọn
**Cấp mật khẩu MQTT** ở dòng thiết bị đã duyệt. Xác nhận cấp, sau đó sao chép
mật khẩu và dùng nút **Mở cấu hình Bluetooth** để tới đúng thiết bị. Web hiển
thị broker, cổng và mật khẩu trong lần cấp. Mật khẩu vừa cấp hết hiển thị khi
đóng thẻ cấu hình hoặc rời trang. Mỗi lần cấp thay thế mật khẩu trước đó, nên
cần lưu mật khẩu mới vào ESP trước lần kết nối MQTT tiếp theo.

Spring Boot cần chạy trên máy có Docker CLI và quyền quản lý container
Mosquitto hiện tại. Bộ cấp trên web cập nhật file hash của broker, nạp lại
cấu hình rồi thử đăng nhập MQTT/TLS trước khi trả mật khẩu. File
`secrets/mqtt-ca/<UUID>.password` từ lần cấp qua script lưu mật khẩu tại thời
điểm đó và có thể đã cũ sau khi cấp qua web.

## Khi không xác nhận được đường gửi qua Bluetooth

Firmware 1.4.1 chờ Wi-Fi hoặc Ethernet sẵn sàng trước khi thử MQTT, cho broker
thêm thời gian bắt tay và báo bước thất bại trên trang Bluetooth. Trong
Serial Monitor 115200 baud, tìm dòng `CLOUD_TRANSPORT_ERROR` và dòng `[MQTT]`
ngay trước đó để xem mã TCP, TLS, đăng nhập hoặc xác nhận từ ứng dụng.
Bạn có thể thử lệnh USB sau khi thoát chế độ Bluetooth để đối chiếu hai cách
cấu hình. Nếu đã cấp mật khẩu MQTT mới trên web, dùng mật khẩu của lần cấp
gần nhất.

Từ firmware 1.4.2, cấu hình MQTT gửi qua Bluetooth được lưu vào vùng chờ.
Bấm **Hoàn tất và khởi động lại** để ESP thử xác thực MQTT/TLS khi Bluetooth
đã tắt. Sau ACK ứng dụng, ESP kích hoạt phương thức mới. Nếu thử thất bại,
ESP dùng cấu hình trước đó và ghi lý do qua Serial. Kiểm tra nhãn đường gửi
trên dashboard sau khi có số đo mới. USB vẫn thử trực tiếp khi ESP đang chạy
bình thường.

### Đổi mạng LAN trên Windows

Sau khi thiết lập broker nội bộ một lần, khởi động dịch vụ bằng
`./scripts/start-local.ps1`. Nếu cấu hình MQTT dùng IPv4 LAN của chính máy
Windows, script theo dõi thay đổi mạng khi dịch vụ đang chạy và cập nhật
địa chỉ lắng nghe cùng chứng chỉ của Mosquitto. CA và tài khoản ESP được
giữ nguyên. Backend dùng cổng nội bộ `127.0.0.1:8884`; ESP dùng cổng
`8883` trên LAN. Broker cần vài giây để mở lại cổng sau khi đổi IP.

Từ firmware **1.4.3**, ESP đã cấu hình **MQTT qua Wi‑Fi** với IP LAN và
cổng 8883 có thể tự tìm lại broker trong cùng mạng con. ESP chỉ dùng IP
mới sau khi kiểm tra chứng chỉ TLS và nhận ACK từ backend. Nếu API HTTP
được cấu hình cùng IP với broker cũ, ESP cập nhật IP API đang sử dụng sau
khi broker mới được xác thực. Thiết bị vẫn cần có sẵn cấu hình Wi‑Fi của
mạng mà nó sẽ kết nối. Chế độ HTTP độc lập và broker tùy chỉnh vẫn dùng
địa chỉ đã cài.

Windows có thể chặn Docker trên profile Public. Để script tự chuyển sang
Private, khai báo chính xác tên profile mạng tin cậy trong
`THERMOLINK_TRUSTED_NETWORK` tại `.env` và chạy script với quyền quản trị
ở lần thiết lập profile. Windows ghi nhớ lựa chọn cho mạng đó. Đặt
`MQTT_AUTO_LAN=false` để dùng cấu hình MQTT cố định.
