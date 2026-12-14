# Chạy ThermoLink trên máy Windows

> Bản triển khai mặc định hiện dùng SQL cho số đo. Xem [triển khai SQL/MQTT](SQL-MQTT-ROLLOUT.md) trước khi bắt đầu. Phần Firebase bên dưới mô tả cấu hình cũ và nguồn nhập lịch sử.

Mô hình: ESP32 → Spring Boot → Firebase; Angular gọi REST/WebSocket của Spring Boot.
SQL Server giữ tài khoản, phiên đăng nhập, hồ sơ ESP và phân quyền. Firebase chỉ giữ số đo.
Hệ thống hiện chạy trong mạng LAN; máy chủ cần bật và có Internet để ghi Firebase.

## 1. Chuẩn bị

- JDK 21 (không dùng Java 8), Node.js nhánh 24 từ 24.15 trở lên.
- Docker Desktop đang chạy Linux containers, có WSL2 hoạt động. SQL Server Developer dùng cho phát triển/thử nghiệm.
- ESP32 Arduino core 3.3.12 và các thư viện trong `ESP32_OLED_Test/README.md`, thêm ArduinoJson 7.4.3.
- Một dự án Firebase, bật **Realtime Database**. Không cần Google Sign-in, Firebase Authentication hay Cloud Functions.

Chạy các lệnh dưới đây từ thư mục gốc dự án bằng PowerShell.
Nếu Windows chặn chạy `.ps1`, có thể chạy từng script bằng
`pwsh -NoProfile -ExecutionPolicy RemoteSigned -File .\scripts\build.ps1`
(thay tên script tương ứng). Tùy chọn chỉ áp dụng cho tiến trình đó, không đổi policy toàn máy.
Các script `.ps1` được lưu UTF-8 **có BOM** để Windows PowerShell 5.1 đọc đúng
tiếng Việt. Khi chỉnh sửa, giữ mã hóa này; `.editorconfig` đã khai báo sẵn.

## 2. Firebase

1. Tạo Realtime Database trong Firebase Console, ưu tiên khu vực Singapore.
2. Tab **Rules**: chép nội dung `firebase/database.rules.json` và Publish. Client không có quyền đọc/ghi trực tiếp; backend Admin SDK dùng quyền dịch vụ.
3. Project settings → Service accounts → Firebase Admin SDK → Generate new private key.
4. Đặt file tải về tại `secrets/firebase-service-account.json`. Thư mục `secrets` được bỏ qua bởi Git; không chép file vào frontend hoặc ESP.
5. Copy URL đầy đủ của Realtime Database, ví dụ `https://your-project-default-rtdb.asia-southeast1.firebasedatabase.app`.

Firebase Spark đủ cho bước thử nghiệm trong hạn mức; theo dõi Usage trong Console. Firebase vẫn cần Internet dù web/API chạy local.

## 3. Thiết lập local và SQL Server

### SQL Server cài sẵn với Windows Authentication

Máy hiện có SQL Server 2025, instance mặc định `MSSQLSERVER`, đang chạy
Windows Authentication. Có thể dùng trực tiếp, không cần Docker/WSL:

```powershell
.\scripts\setup-local.ps1 -WindowsAuthentication
```

Script tạo database `TemperatureMonitor` nếu chưa tồn tại, chuẩn bị DLL
Windows Authentication chính thức của Microsoft trong `.tools/sql-auth`,
và chọn profile `windows`. Không thay đổi tài khoản SQL hoặc chế độ đăng nhập.
User Windows chạy API cần quyền trên database này.

Nếu TCP/IP đang tắt: mở **SQL Server 2025 Configuration Manager → SQL Server
Network Configuration → Protocols for MSSQLSERVER → TCP/IP → Enabled = Yes**.
Trong **IP Addresses → IPAll**, đặt **TCP Port = 1433**, bỏ giá trị Dynamic Ports.
Áp dụng rồi khởi động lại dịch vụ SQL Server khi bạn có thể ngắt các kết nối hiện tại.
Đây là bước thao tác của bạn; công cụ setup không tự đổi hoặc restart dịch vụ có sẵn.

### SQL Server bằng Docker

```powershell
.\scripts\setup-local.ps1 -StartDatabase
docker compose ps -a
```

Script yêu cầu đặt mật khẩu ban đầu cho `admin`, nhập Firebase Database URL, tự tạo mật khẩu SQL và lưu trong `.env` riêng trên máy.
Không có mật khẩu `admin/admin`. Nếu `.env` đã có, script giữ nguyên. File `.env.example` mô tả các biến.
SQL Server dùng volume bền vững; service `init` tạo database `TemperatureMonitor` khi database chưa tồn tại.
Chờ `sqlserver` báo healthy và `init` kết thúc với exit code 0 trước khi chạy backend.

Nếu có SQL Server sẵn, không cần container. Tạo database `TemperatureMonitor`, bật TCP/IP rồi thêm vào `.env`:

```dotenv
SQL_URL=jdbc:sqlserver://localhost:1433;databaseName=TemperatureMonitor;encrypt=true;trustServerCertificate=true
SQL_USERNAME=your_application_login
```

Đặt `SQL_PASSWORD` tương ứng. Cấu hình chấp nhận chứng chỉ SQL tự ký chỉ phục vụ môi trường local này.

## 4. Build và chạy

```powershell
.\scripts\build.ps1
.\scripts\start-local.ps1
```

Build chạy kiểm thử Angular, API và đóng gói Angular vào JAR. Maven Wrapper tự tải Maven khi thiếu.
Script tìm JDK 21 và hỗ trợ npm của Node cài trên máy; nếu runtime chỉ có Node, script tải npm vào `.tools`.

Mở `http://localhost:8080`, đăng nhập `admin` với mật khẩu đã đặt. Lần đầu phải đổi mật khẩu rồi đăng nhập lại.
Mật khẩu cần ít nhất 12 ký tự và tối đa 72 byte UTF-8. Mật khẩu trong `.env` chỉ dùng tạo admin lần đầu, không ghi đè tài khoản đã tồn tại.

Để phát triển Angular riêng, giữ backend chạy và mở terminal khác:

```powershell
.\scripts\dev-frontend.ps1
```

Mở `http://localhost:4200`. Angular proxy `/api` và `/ws` sang cổng 8080, không cấu hình CORS `*`.

Dashboard mới có chế độ TV/toàn màn hình, theo dõi cùng lúc các ESP và trạng
thái cảnh báo. Xem [hướng dẫn màn hình giám sát 4K](MONITOR-DASHBOARD.md)
để cập nhật bản JAR mới và dùng `/dashboard?wall=1`.

## 5. Điện thoại và ESP truy cập cùng Wi-Fi

1. Dùng `ipconfig` lấy IPv4 của card Wi-Fi, ví dụ `192.168.1.10`.
2. Mở `http://192.168.1.10:8080` trên điện thoại cùng mạng. `localhost` trên điện thoại/ESP chỉ chính thiết bị đó.
3. Nếu Windows hỏi firewall, cho Java truy cập **Private networks**. Nếu vẫn không truy cập được, mở TCP 8080 cho local subnet trên mạng Private; không mở SQL 1433 ra mạng ngoài.
4. Nên đặt DHCP reservation cho máy chủ để IP không đổi. Nếu IP đổi, dùng Bluetooth hoặc công cụ USB cập nhật địa chỉ API; không cần nạp lại firmware.

Firmware 1.2.0 cho phép chọn Wi-Fi thông thường hoặc Enterprise PEAP/MSCHAPV2
trên trang cấu hình Bluetooth. Xem [hướng dẫn chọn loại Wi-Fi](WIFI-ENTERPRISE.md)
để cập nhật và nhập username/password, domain cho mạng RADIUS.

Profile local sử dụng HTTP trong mạng thử nghiệm tin cậy. Không đưa cổng local này ra Internet; khi mở rộng sẽ cần HTTPS và cấu hình triển khai riêng.

## 6. Nạp và ghép ESP32

1. Mở `ESP32_OLED_Test/ESP32_OLED_Test.ino` trong Arduino IDE.
2. Chọn **ESP32 Dev Module**, Flash Size **4MB**, Partition Scheme **No OTA (2MB APP/2MB SPIFFS)**, Upload Speed **115200**.
3. Giữ **Erase All Flash Before Sketch Upload = Disabled** để giữ MAC thay thế và cấu hình đã lưu. Nạp firmware.
   Giữ nguyên `CloudTelemetry.h` trong thư mục sketch. Transport HTTP/1.0 qua WiFiClient giữ IRAM đủ cho BLE/OneWire; kết nối Firebase HTTPS được thực hiện ở Spring Boot.
4. Nếu chưa có Wi-Fi, dùng ESP BLE Provisioning hoặc trang cấu hình Bluetooth. Firmware 1.1.0: giữ BOOT 5 giây để chỉ đổi API, giữ 10 giây để đổi mạng Wi-Fi. Xem [Bluetooth từ web](BLUETOOTH.md).
5. Trên web vào **Thiết bị ESP32 → Tạo mã ghép ESP**. Mã có 16 ký tự hex, dùng một lần, hết hạn sau 10 phút.
6. Đóng Arduino Serial Monitor rồi chạy:

```powershell
python -m pip install -r tools/requirements.txt
python tools/configure_esp.py --port COM5 --api http://192.168.1.10:8080
```

Nhập mã ghép khi được hỏi. Chọn đúng COM và IP máy của bạn. Chỉ phiên bản firmware mới có lệnh `cloud configure`.
Sau khi công cụ báo đã lưu và BLE kết thúc, ESP đăng ký qua Wi-Fi rồi xuất hiện **Chờ duyệt** trên web.
7. Bấm **Duyệt ESP**, đặt tên/vị trí. ESP bắt đầu gửi sau vài giây; Dashboard hiển thị số đo.
8. Tạo tài khoản người xem trong **Tài khoản & quyền**, rồi gán thiết bị. Người xem chỉ đọc được ESP đã cấp.

Đổi IP API: chạy lại công cụ và để trống mã ghép; danh tính/khóa thiết bị được giữ.
Sau khi thu hồi hoặc chuyển sang hệ thống khác, tạo mã mới và dùng `--reset-identity`. Khi đó tạo hồ sơ ESP mới, hồ sơ cũ không tự xóa.
Lệnh Serial `cloud status` hiển thị URL/ID/trạng thái, không hiển thị khóa bí mật.
Wi-Fi và MAC ở namespace cũ; thông tin API ở namespace `cloud-telemetry` riêng.

## 7. Dữ liệu và hành vi khi lỗi

- Firebase: `/telemetry/{deviceId}/latest` và `/telemetry/{deviceId}/history/{utcMinute}`.
- Số đo gồm `deviceId`, `sensorOk`, `temperatureC`, `sampledAt`, `receivedAt`. Lỗi cảm biến dùng nhiệt độ null, không dùng sentinel -127.
- ESP gửi khoảng 2 giây/lần; lịch sử có một điểm hợp lệ mỗi phút. API dọn tối đa 2.000 bản ghi cũ/thiết bị mỗi giờ; dữ liệu 7 ngày được lọc ngay khi truy vấn.
- Chỉ sau Firebase xác nhận lưu thành công, API phản hồi thành công và phát WebSocket. Firebase lỗi trả 503, không chuyển nhiệt độ sang SQL Server.
- Quá 10 giây không lưu được bản tin mới: thiết bị offline; web đánh dấu số đo cũ. Kết nối trình duyệt/API có trạng thái riêng.
- Mất API/Internet: OLED vẫn hoạt động, worker thử lại có backoff và chỉ giữ số đo mới nhất. Không gửi bù lịch sử offline.
- Giờ ESP cần đồng bộ NTP. Bản tin quá cũ/trong tương lai bị từ chối. Máy chủ không thể ghi Firebase nếu mất Internet.
- Đặt lại mật khẩu/khóa tài khoản kết thúc các phiên cũ. Thu hồi quyền xem chặn REST và số đo WebSocket tiếp theo.

## 8. Kiểm tra

```powershell
cd frontend
npm ci
npm test
npm run build
cd ../backend
.\mvnw.cmd verify
cd ..
python -m unittest discover -s tools -p 'test_*.py'
```

Backend tests dùng H2 ở chế độ SQL Server và kho số đo chỉ có trong test sources. Có kiểm tra cookie phiên thật, CSRF, đăng ký/idempotency, quyền thiết bị, Firebase lỗi và WebSocket qua HTTP server thực.
Migration V1 cũng đã được chạy trên SQL Server 2025 thật bằng Windows Authentication trong một database thử riêng, sau đó dọn đúng database thử.
Các tests này không thay cho xác nhận SQL Server/Firebase/board thật. Kiểm tra thủ công: nạp firmware, ghép/duyệt, so OLED với web, rút cảm biến, ngắt mạng, khởi động lại, thu hồi ESP và thử tài khoản chưa có quyền.

SQL migrations nằm trong `backend/src/main/resources/db/migration`; dữ liệu SQL dùng volume Docker. Không chạy `docker compose down -v` nếu muốn giữ dữ liệu.

## 9. Cảnh báo Telegram

Tính năng tùy chọn: đặt `TELEGRAM_ENABLED=true` và `TELEGRAM_BOT_TOKEN` trong
`.env`, khởi động lại backend và mở **Cảnh báo & Telegram** bằng tài khoản admin.
Admin đăng ký/xác nhận người nhận, gửi thử rồi đặt ngưỡng theo từng ESP.
Xem [hướng dẫn Telegram](TELEGRAM.md) để cập nhật JAR và cấu hình đầy đủ.

Migration V2 bổ sung 9 bảng SQL; cấu hình ban đầu tắt. Bộ tính sử dụng số đo
trực tiếp, chờ đủ 1–60 phút ổn định, nhắc mỗi 15 phút và phục hồi ở ngưỡng trừ
0,5°C. Không cần đổi Firebase rules hoặc firmware để bật tính năng này.
