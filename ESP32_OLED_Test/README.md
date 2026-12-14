# OLED clock: ESP32 DevKit V1 + SSD1306 128x64

> **Firmware 1.6.2** dùng MQTT/TLS và HTTPS, kể cả đăng ký và đồng bộ giờ. Cần CA trong MqttCa.local.h và chứng chỉ máy chủ có IP tương ứng. Máy chủ của đợt triển khai này dùng `https://192.168.1.6:8444`. Khi cấu hình lại, nhập đúng URL HTTPS và cổng. URL HTTP 8080 cũ sẽ được chuyển sang cổng 8443. Xem [hướng dẫn máy chủ](../docs/FIRMWARE-1.6.0.md) và [bản vá cùng kết quả trên bo](../docs/TRIEN-KHAI-ESP-1.6.2-2026-12-13.md). Chưa nghiệm thu 72 giờ.

Lệnh USB `cloud mqtt-test fallback` tạm dừng riêng phiên MQTT của bo khi đã có ACK live mới, không đổi tài khoản hay cấu hình. Chỉ dùng khi chủ động thử gián đoạn. Lệnh giới hạn một lần mỗi 60 giây. Theo dõi ACK qua HTTPS (log `via=HTTP`) và lần trở lại `via=MQTT`.

Lệnh chẩn đoán qua USB `cloud wifi-test disconnect` chạy quy trình ngắt/nối lại
STA; `cloud wifi-test restart` chạy quy trình stop/start STA và xác minh cấu
hình/MAC. Chỉ dùng khi chủ động thử gián đoạn; firmware giới hạn khoảng cách
lệnh tối thiểu 8 giây. Hai lệnh không đổi thông tin đăng nhập hoặc danh tính.
Thử bằng lệnh USB không thay thế thử tắt AP hoặc lỗi bắt tay xác thực thực tế.

Firmware 1.3.1 sửa log chờ mẫu, điều chỉnh deadline TCP/HTTP và bổ sung chi tiết
lỗi; xem [phân tích lỗi gửi API](../docs/API-TROUBLESHOOTING.md).
Firmware giữ log Wi-Fi/API và lệnh `log show`, `log clear`; xem
[cảnh báo mất liên lạc và log](../docs/CONNECTION-ALERTS.md).
Firmware giữ lựa chọn Wi-Fi thường hoặc Enterprise PEAP/MSCHAPV2 từ web
Bluetooth. Xem [hướng dẫn Enterprise](../docs/WIFI-ENTERPRISE.md); cách cấu hình
Wi-Fi thông thường bằng ESP BLE Provisioning vẫn hoạt động.

Wiring: OLED GND -> GND, VCC -> 3V3, SDA -> GPIO21, SCL -> GPIO22.

Libraries: Adafruit SSD1306, Adafruit GFX Library,
U8g2_for_Adafruit_GFX (plus their dependencies).
Temperature libraries: OneWire and DallasTemperature.
Telemetry library: ArduinoJson 7.4.3. LAN transport uses ESP-TLS and ESP-MQTT from the ESP32 core.
WiFi, WiFiProv, Preferences and time support come with the ESP32 Arduino core.
This firmware targets the original ESP32 DevKit V1, with BOOT on GPIO0,
and uses the `network_provisioning` API from ESP32 Arduino core 3.3.12.

## Nạp chương trình

Không cần điền tên mạng hoặc mật khẩu vào code.

1. Trong Boards Manager, cài `esp32` của Espressif Systems, phiên bản 3.3.12.
2. Mở `ESP32_OLED_Test.ino`. Với board DevKit V1 trong dự án, chọn board
   **ESP32 Dev Module**, Flash Size **4MB**, Upload Speed **115200**.
3. Chọn Partition Scheme **Huge APP (3MB No OTA/1MB SPIFFS)**. BLE cần vùng
   chương trình lớn hơn cấu hình mặc định. Board `DOIT ESP32 DEVKIT V1`
   ở core này không có menu chọn phân vùng, nên dùng `ESP32 Dev Module`.
4. Giữ **Erase All Flash Before Sketch Upload = Disabled**, chọn đúng
   cổng COM rồi Upload. Nếu phải giữ BOOT để nạp, thả nút khi bắt đầu nạp.
5. Mở Serial Monitor ở **115200 baud**.

Việc nạp sẽ thay firmware hiện có. Không xóa toàn bộ flash: địa chỉ MAC
thay thế đang được lưu trong NVS và cần được giữ lại.

## Cấu hình Wi-Fi bằng Bluetooth BLE

Cài ứng dụng **ESP BLE Provisioning** của **Espressif**:

- [Android](https://play.google.com/store/apps/details?id=com.espressif.provble)
- [iPhone](https://apps.apple.com/app/esp-ble-provisioning/id1473590141)

1. Lần đầu bật thiết bị, OLED hiện `CAU HINH WI-FI / BLE`, tên thiết bị
   dạng `PROV_NHIETDO_XXXXXX` và `Ma: XXXXXXXX`.
2. Bật Bluetooth trên điện thoại, mở ứng dụng và cấp quyền Bluetooth/
   thiết bị lân cận khi được yêu cầu. Kết nối ngay trong ứng dụng.
3. Chọn **I don't have a QR code**, chọn đúng tên thiết bị trên OLED.
4. Nhập mã trên OLED vào ô **Proof of Possession / PoP**. Mã gồm 8 ký tự
   số/chữ A–F viết hoa, phân biệt hoa thường, được tạo mới mỗi phiên cấu hình.
5. Chọn mạng **2,4 GHz**, nhập mật khẩu Wi-Fi và gửi cấu hình.
6. Khi thành công, OLED báo `WiFi da ket noi`, sau đó hiển thị đồng hồ
   và nhiệt độ. Thiết bị lưu mạng trong NVS và tự kết nối sau khi mất điện.

BLE chỉ truyền cấu hình; ESP32 kết nối Internet qua router Wi-Fi.
Security 1 dùng PoP để xác thực và mã hóa thông tin truyền đi. Chương trình
không in mật khẩu Wi-Fi ra Serial. Giữ Core Debug Level ở **None** hoặc
**Error**; log Verbose bên trong core có thể chứa thông tin đăng nhập.
NVS thông thường không đồng nghĩa với dữ liệu flash đã được mã hóa.

Sau khi điện thoại nhận kết quả thành công, hoặc tối đa khoảng 30 giây,
dịch vụ BLE dừng và giải phóng bộ nhớ Bluetooth. Những lần bật sau có mạng
đã lưu thì thiết bị kết nối trực tiếp, không bật BLE.

Nếu firmware cũ đã lưu một mạng trong NVS, thiết bị có thể tự kết nối mạng
đó ngay sau khi nạp. Dùng nút BOOT theo hướng dẫn dưới đây để đổi mạng.

## Đổi mạng hoặc nhập lại mật khẩu

- Firmware 1.1.0: khi chương trình đang chạy, **giữ BOOT đủ 10 giây**, chờ OLED hiện
  `THA NUT BOOT`, rồi **thả nút**. Thiết bị khởi động lại vào chế độ BLE.
  Không giữ BOOT trong lúc reset vì GPIO0 thấp sẽ đưa ESP32 vào chế độ nạp.
- Điện thoại kết nối lại và nhập mã PoP mới trên OLED.
- Sai mật khẩu hoặc không thấy mạng: OLED báo lỗi, chờ khoảng **4 giây**
  để thiết bị chuẩn bị nhận cấu hình mới, rồi chọn/gửi lại trong ứng dụng.
  Nếu ứng dụng đang ở màn hình lỗi, quay lại và kết nối lại thiết bị.
- Nếu việc thử lại vẫn lỗi, giữ BOOT 10 giây rồi thả để mở phiên BLE Wi-Fi mới.
- Mất điện giữa lúc cấu hình hoặc sau khi nhập sai mật khẩu: lần bật sau
  tự mở lại BLE. Chỉ đánh dấu hoàn tất sau khi kết nối thành công và có IP.
- Mất mạng sau khi đã cấu hình thành công: thiết bị tự thử kết nối lại,
  tiếp tục đo nhiệt độ và không tự xóa cấu hình. Đổi router/mật khẩu thì
  dùng BOOT để cấu hình lại.

Chế độ BOOT 10 giây chỉ đặt lại Wi-Fi, giữ MAC và danh tính ESP.
BOOT 5 giây mở chế độ chỉ đổi API, giữ Wi-Fi hiện có. Cấu hình từ trang
**Thiết bị ESP32 → Cấu hình Bluetooth**; xem [hướng dẫn](../docs/BLUETOOTH.md).
Không dùng `nvs_flash_erase()`.

## Biên dịch bằng Arduino CLI

Kiểm tra tệp CA và cấu hình máy chủ theo [hướng dẫn 1.6.0](../docs/FIRMWARE-1.6.0.md). Giữ mã mẫu và timestamp khi gửi lại.

Chạy từ thư mục gốc dự án, với core và các thư viện đã cài:

```powershell
arduino-cli compile --fqbn "esp32:esp32:esp32:PartitionScheme=huge_app,UploadSpeed=115200" --build-property "upload.maximum_size=2883584" --build-path ".build/oled-clock-ble" "ESP32_OLED_Test"
```

Nếu CLI dùng thư mục thư viện khác Arduino IDE, thêm
`--config-file "$env:USERPROFILE/.arduinoIDE/arduino-cli.yaml"`.

## Kiểm tra trên phần cứng sau khi nạp

1. Giữ BOOT 10 giây rồi thả: BLE Wi-Fi xuất hiện, tên/mã trên OLED khớp với app.
2. Nhập sai mật khẩu: app/OLED báo lỗi; sau 4 giây gửi lại mật khẩu đúng
   và kiểm tra nhận IP, BLE dừng, giờ và nhiệt độ tiếp tục cập nhật.
3. Tắt/bật nguồn sau khi thành công: tự kết nối, không hỏi lại cấu hình.
4. Tắt router rồi bật lại: nhiệt độ vẫn cập nhật, Wi-Fi tự kết nối lại.
5. Dùng BOOT đổi sang mạng khác; kiểm tra `Active STA MAC` không đổi.
6. Tắt/bật nguồn trong lúc đang cấu hình hoặc sau khi nhập sai: BLE mở lại.
7. Chọn Wi-Fi không có Internet: vẫn kết nối/lưu mạng; đồng hồ chờ NTP.
8. Bấm BOOT ngắn dưới 5 giây: cấu hình vẫn được giữ nguyên.

Biên dịch chỉ kiểm tra firmware có xây dựng được; các bước trên cần board
và điện thoại thật để xác nhận BLE, Wi-Fi và hoạt động của nút BOOT.

## Gửi nhiệt độ lên Spring Boot

Worker trong CloudTelemetry.h gửi mẫu trực tiếp khoảng 5 giây/lần, cảm biến đo khoảng 2 giây/lần. Bộ đệm lưu tối đa một điểm hợp lệ mỗi phút. Các lệnh cấu hình USB/BLE cũ vẫn dùng tên giao thức "http" cho API nhưng kết nối của firmware luôn dùng HTTPS. Máy chủ cần cấp chứng chỉ phù hợp với IP LAN.

Không nạp riêng file `.ino` mà bỏ các file đi kèm. Lệnh `cloud status`
trong Serial Monitor hiển thị cấu hình công khai và trạng thái kết nối.

## Đồng hồ và nhiệt độ

ESP chờ đồng bộ SNTP hoặc thời gian từ API HTTPS trong LAN. Đồng hồ tạm lưu cho PEAP chưa đủ để gửi số đo. Khi OLED vắng, ESP tiếp tục đo và gửi dữ liệu nếu đã cấu hình.

## Software workaround for invalid factory MAC

The reported factory MAC on this board was 00:00:00:00:00:00, including
in esptool. The sketch reads the factory MAC before Wi-Fi initialization.
For an invalid MAC or a read error, it generates a local unicast address,
saves it in NVS (Preferences namespace `oled-clock`, key `local-mac`), and
calls esp_base_mac_addr_set before initializing Wi-Fi. It does not write
eFuse or repair the factory-programmed address. A valid factory MAC is used
unchanged. Each board generates its own replacement address.

Look for these Serial messages:

```text
Software MAC override: ESP_OK
Replacement base MAC: 02:...
Active STA MAC: 02:...
Wi-Fi connected. IP: ...
Clock ready: Vietnam UTC+7.
```

Successful compilation does not prove the hardware can connect. If it
still fails, retain the full startup log and all disconnect reason codes.
Erasing all flash also erases the saved replacement MAC, so the sketch will
generate a new one on the next boot. The factory MAC remains unchanged.

## DS18B20 (external 3-wire power)

Disconnect USB before wiring. VDD -> 3V3, GND -> GND, DQ/DATA -> GPIO4.
Connect a 4.7 kohm resistor between DQ and 3V3 (not in series with DATA).
If a sensor module already has a pull-up, an additional resistor is not
normally needed. Identify probe wires using its supplier's documentation;
wire colors alone do not establish pin functions.

The display reads one DS18B20 every two seconds without blocking the clock
for conversion. It shows an error instead of the disconnected sentinel
value, and searches again every five seconds if the sensor is missing.
The Wi-Fi MAC workaround and Vietnam NTP clock are retained.

## Ghi chú lịch sử cho các phiên bản 1.3–1.4

Các ngưỡng và cơ chế sau đây mô tả bản cũ. Xem [1.6.2](../docs/TRIEN-KHAI-ESP-1.6.2-2026-12-13.md) để vận hành phiên bản hiện tại.

- Khi Wi-Fi vẫn connected nhưng ít nhất 3 lỗi truyền tải kéo dài 60 giây,
  worker yêu cầu nối lại Wi-Fi sau khi đóng socket. Khi Wi-Fi disconnected,
  chờ 60 giây trước khi yêu cầu nối lại. Khoảng cách giữa các lần tăng từ
  2 lên tối đa 10 phút; nhận HTTP 200 đưa khoảng chờ về 2 phút.
- HTTP 400/401/403/409/5xx chứng minh server còn phản hồi, nên không dùng
  các mã này để ép nối lại Wi-Fi. Giữ nguyên danh tính mẫu khi retry.
- Không phục hồi Wi-Fi trong chế độ cấu hình BLE. Không xóa NVS, danh tính,
  MAC thay thế hay thông tin mạng; dùng WiFi.reconnect().
- OLED hiển thị giao thức đang dùng và trạng thái gửi.
  ACK cho mẫu cũ không được coi là số đo mới. Không có ACK sau 60 giây
  cũng hiển thị mất liên lạc, dù Wi-Fi vẫn connected.
- Task watchdog giám sát loop với hạn 30 giây (panic/reset); heartbeat
  worker có hạn 120 giây, vượt hạn sẽ restart khi không ở chế độ cấu hình.
  HTTP lỗi thông thường và thời gian backoff vẫn cập nhật heartbeat.
- Từ 1.4.5, MQTT qua Wi‑Fi tạo lại client sau 15 giây chưa kết nối hoặc
  ba lần không có ACK. Sau 25 giây, ESP có thể tạm gửi qua API HTTP cùng
  mạng con. OLED hiện `HTTP DP`. ESP quay về MQTT sau hai phép thử và
  ACK của một số đo mới. Lỗi quyền hoặc chứng chỉ dừng HTTP dự phòng.
- Từ 1.4.6, ba lần chờ ACK MQTT quá hạn trong 60 giây có thể kích hoạt
  thử HTTP sớm, kể cả có ACK MQTT xen giữa. Một ACK hợp lệ cho số đo
  mới qua HTTP mới chuyển giao diện sang `HTTP DP`. Serial ghi ID mẫu,
  thời gian PUBACK và thời gian chờ ACK ứng dụng. `pubackMs=-1` nghĩa
  là firmware chưa ghi nhận PUBACK cho lượt gửi đó.
- Từ 1.4.7, khi chạy ngoài chế độ Bluetooth, ESP tắt modem sleep và áp
  dụng lại sau mỗi lần vào Wi-Fi. Cách này ưu tiên độ trễ và tăng điện
  năng tiêu thụ. Số đo trực tiếp chờ ACK tối đa 4 giây trong mỗi lượt.
  Firmware giữ tối đa bốn bản tin MQTT đang theo dõi trên heap. Khi thử
  lại cùng một mẫu, ESP tiếp tục chờ bản tin đã xếp hàng nếu chưa nhận
  PUBACK, đồng thời dùng được ACK ứng dụng tới muộn. Client MQTT được
  tạo lại sẽ xóa trạng thái theo dõi của phiên cũ. Các phép thử MQTT và
  gửi bù vẫn dùng thời hạn riêng để ưu tiên số đo trực tiếp.
  Log `reused=1` cho biết lượt gửi đã dùng trạng thái đang chờ hoặc ACK
  được giữ lại. `pubackMs` tính từ lần xếp hàng tương ứng, còn `ms` là
  thời gian chờ trong lượt hiện tại.
- Từ 1.4.8, trước khi gửi lại ESP kiểm tra ACK tới muộn dưới cùng khóa
  với thao tác đặt lại trạng thái. ACK thành công đã giữ lại được ưu tiên
  khi một phản hồi lỗi của lượt cũ tới sau. Ô theo dõi đã có PUBACK được
  tái sử dụng sau thời hạn chờ, tránh bị đầy bởi phép thử thiếu ACK ứng
  dụng. Nếu một bản tin thiếu PUBACK quá 60 giây, tác vụ gửi tạo lại
  client theo giới hạn phục hồi đang áp dụng.
- Bộ nhận ACK ứng dụng ghép các phần đúng thứ tự trong bộ đệm cố định
  768 byte, kiểm tra topic, mã mẫu, thiết bị và thời điểm đo trước khi
  giữ kết quả thành công. Các phản hồi retained và khung không hợp lệ
  được bỏ qua. Log `pending_slots_full` phân biệt hết ô theo dõi với
  `outbox_rejected` của thư viện MQTT.
- Từ 1.4.9, ESP gửi trực tiếp bản tin live nhỏ qua API publish của thư
  viện, giảm phần chờ tác vụ MQTT lấy bản tin từ outbox. QoS 1 và TLS vẫn
  được dùng. Gửi bù và probe dùng enqueue. ESP bật TCP_NODELAY cho socket
  MQTT sau mỗi lần kết nối, broker cũng được cấu hình set_tcp_nodelay.
  Trên đường mạng lỗi, publish có thể chặn tác vụ telemetry theo thời hạn
  mạng hiện tại 6 giây; cảm biến và OLED chạy ở tác vụ riêng.
- `callMs` đo thời gian bên trong API publish/enqueue, gồm thời gian chờ
  khóa và ghi mạng. `pubackMs` vẫn tính từ lúc đăng ký bản tin chờ đến
  sự kiện PUBACK, nên gồm cả phần chờ trong API. Nếu publish trả lỗi mà
  có thể đã lưu bản tin QoS 1 trong outbox, ESP tạo lại client trước khi
  gửi lại để tránh thêm bản sao mà thiếu mã gói theo dõi.
- Nếu cả hai đường đều không xác nhận số đo mới trong 20 phút, ESP tự
  khởi động lại một lần. Dấu trong NVS chỉ xóa sau ít nhất 30 giây gửi ổn
  định và ba ACK của các mẫu khác nhau. `cloud status` hiện đường gửi,
  thời gian chưa có ACK mới và trạng thái dấu đã khởi động lại.
- Log HEALTH mỗi phút: heap hiện tại, heap tối thiểu từ boot, block trống
  lớn nhất, stack còn trống thấp nhất. `cloud status` cũng in HEALTH.
  Cảnh báo khi largest < 8192 hoặc stackFree < 1024 byte. Không reset chỉ
  vì heap dao động. Bộ đếm lập lịch/uptime dùng đồng hồ monotonic 64 bit.
- Bộ nhớ JSON/HTTP có giới hạn và kiểm tra cấp phát; nhánh khởi tạo BLE
  thất bại giải phóng protocomm. Đây không phải bằng chứng đã loại trừ
  mọi rò rỉ trong thư viện: vẫn cần chạy dài trên thiết bị.

`tools/test_telemetry_health.cpp` chứa static_assert cho ngưỡng/cooldown,
HTTP lỗi, chế độ cấu hình, mất mạng 7 ngày, mốc 49,7 ngày và uptime 1 năm.
Biên dịch test bằng toolchain C++17 của ESP32. Sau khi ghi Serial bằng
`tools/watch_esp_serial.py`, phân tích bộ nhớ bằng:

```powershell
python tools/summarize_esp_health.py .build/<thu-muc-ghi>/serial.jsonl
```

Công cụ loại log in lại từ `log show`, tách các lần boot và không trộn
heap đo lúc nhận ACK với heap đo ở đầu vòng worker.
