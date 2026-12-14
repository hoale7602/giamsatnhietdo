# Kết quả kiểm tra triển khai

Các kiểm tra sau đã hoàn thành trong workspace:

## Phục hồi Wi-Fi và bộ nhớ — firmware 1.3.4 (18/11/2026)

- Build PASS: app 2.012.629/2.097.152 byte; RAM tĩnh 77.952 byte.
- 6 nhóm kiểm thử C++ compile-time PASS, gồm mô phỏng lỗi 7 ngày và mốc
  tràn millis/uptime 1 năm; 3 test bộ phân tích heap PASS.
- Đã nạp COM4, esptool xác minh hash. Serial và SQL xác nhận 1.3.4, đúng
  device ID và nhận telemetry/ACK. Watchdog khởi tạo thành công.
- Phát hiện BROWNOUT trực tiếp trên bản 1.3.3 trước nạp. Chưa quy nguyên
  nhân mọi lỗi mạng cho nguồn; chưa chứng minh không có rò rỉ dài hạn.
- Chi tiết thời gian quan sát, giới hạn kiểm thử và bản ghi:
  [FIRMWARE-RECOVERY-AUDIT-2026-11-18.md](FIRMWARE-RECOVERY-AUDIT-2026-11-18.md).

## Danh tính mẫu, gửi lại và thời gian đo — firmware 1.3.3 (16/11/2026)

- Maven `verify`: **76 tests PASS**, gồm 16 tests mới so với bản ba mức kết
  nối. Bao gồm mất ACK, gửi trùng, sai payload cùng ID, request đồng thời,
  đến sai thứ tự, Firebase ACK muộn, SQL lỗi sau khi Firebase ghi, hết hạn,
  khởi động lại và chuẩn hóa deviceId theo thiết bị đã xác thực.
- Angular: **60 tests PASS**, gồm 5 tests mới bảo vệ latest, thời gian kết
  nối và trung bình khi mẫu cũ/heartbeat/API snapshot đến muộn. Production
  build PASS; đúng 20 asset có nội dung trùng bản build trong JAR.
- Firmware 1.3.3 compile PASS: sketch 2.006.749/2.097.152 byte (95%),
  static RAM 77.880 byte. Chưa nạp board.
- Chrome headless: 5 trường hợp Full HD, TV 4K, điện thoại, chi tiết ESP,
  danh sách quản trị. Không lỗi JavaScript hoặc tràn ngang toàn trang.
  Dashboard Full HD/4K nằm trong viewport; giờ đo/nhận hiển thị riêng.
- Tests dùng H2 và Firebase/Telegram giả lập. Chưa xác nhận trên SQL Server,
  Firebase hoặc đường radio thật; Firebase và SQL không có giao dịch chung.

JAR tại `.build/sample-integrity-backend/temperature-monitor-1.0.0.jar`,
firmware tại `.build/sample-integrity-firmware`; SHA-256 tại
`.build/sample-integrity-release.json`. Cập nhật backend trước (Flyway V4),
rồi firmware theo [SAMPLE-INTEGRITY.md](SAMPLE-INTEGRITY.md). Chưa thay hoặc
restart backend đang chạy, chưa áp dụng migration trên dữ liệu thật.

## Ba mức kết nối ESP (16/11/2026)

- 55 tests Angular PASS, thêm 5 tests cho mốc 10/60 giây, ngưỡng riêng 15/90,
  không che báo động/lỗi cảm biến, loại số đo chậm khỏi trung bình và phục hồi.
- 60 tests backend PASS, thêm 11 trường hợp cho phân loại theo tuổi dữ liệu,
  ESP chưa gửi/chưa duyệt/thu hồi, timeout mặc định và đồng bộ API/danh sách
  dùng cho WebSocket, kể cả khi tắt Telegram. Các tests cảnh báo hiện có đạt.
- Angular production build PASS. Không thay firmware, schema SQL hoặc logic
  gửi Telegram. API thêm metadata ngưỡng/trạng thái, không trả người nhận.
- Kiểm tra Chrome headless bằng dữ liệu mẫu trên 5 trường hợp: dashboard
  Full HD, TV 4K, điện thoại, trang chi tiết ESP có ngưỡng 90 giây và danh sách
  quản trị. Không có lỗi JavaScript hoặc tràn ngang toàn trang. Dashboard
  7 ESP được duyệt với nhiều trạng thái nằm trong 1920×1080 và 3840×2160;
  điện thoại và bảng quản trị dùng cuộn phù hợp.
- Đã điều chỉnh bố cục gọn từ 7 ESP để giữ toàn bộ dashboard trong màn hình
  ở các kích thước trên. Ảnh kiểm tra dùng dữ liệu mẫu, không phải production.

JAR tại `.build/connection-state-backend/temperature-monitor-1.0.0.jar`;
hướng dẫn tại [CONNECTION-STATUS.md](CONNECTION-STATUS.md). Chưa thay JAR đang
chạy, chưa restart backend hoặc nạp board. Đối chiếu asset/SHA-256 được ghi
tại `.build/connection-state-release.json`.

## Điều tra đường truyền ESP/API — firmware 1.3.2 (15/11/2026)

- Maven `verify` PASS: **49 tests backend**, gồm 15 tests mới cho ACK Firebase,
  giao dịch SQL, kiểm tra lại quyền, lỗi body HTTP thật và bảo vệ log.
- **9 tests Python PASS**, gồm 7 tests mới cho bộ dò HTTP/TCP. Cổng đóng có
  thể trả lỗi socket hoặc timeout tùy Windows; kiểm thử không giả định errno
  cố định giữa các hệ điều hành.
- Firmware 1.3.2 compile PASS với core ESP32 3.3.12, phân vùng no_ota: sketch
  2.005.149/2.097.152 byte, static RAM 77.824 byte. Chưa nạp board.
- Đã tái hiện body bị cắt thành BODY_IO/EOFException và body bị treo thành
  BODY_IO/SocketTimeoutException, Tomcat trả 408. Các request này không được
  nhận thành số đo hoặc đi qua bước lưu Firebase.
- Kiểm thử xác nhận bước Firebase không có giao dịch SQL đang hoạt động;
  Firebase lỗi không cập nhật lastSeen; lỗi ghi SQL rollback và không phát
  Accepted; thu hồi ESP trong lúc chờ bị từ chối; đổi tên không bị ghi đè.
- Bộ dò chỉ đọc trên API production hiện có: localhost 5/5 và IP LAN máy chủ
  5/5 nhận 401 như dự kiến, 0–16 ms. Không gửi số đo, không có khóa ESP, không
  gửi Telegram. Đây không kiểm tra đường radio ESP → router hoặc ghi Firebase.
- Frontend không đổi; giữ nguyên 20 asset của giao diện mới trong JAR. Không
  chạy lại 50 tests Angular đã đạt ở đợt giao diện trước.

JAR mới tại `.build/ingest-diagnostics-backend/temperature-monitor-1.0.0.jar`.
Firmware và ELF tại `.build/ingest-diagnostics-firmware`. Chưa thay JAR hoặc
restart production; chưa xác nhận các lần HTTP -1 trên board đã hết. Hướng dẫn
điều tra tại [INGEST-DIAGNOSTICS.md](INGEST-DIAGNOSTICS.md), artifact/SHA-256
tại `.build/ingest-diagnostics-release.json`.

## Đồng bộ giao diện các trang chức năng (15/11/2026)

- Angular production build PASS; **50 tests PASS**, gồm 6 tests mới cho tìm
  kiếm/lọc, bố trí trình sửa thiết bị, chuyển biểu mẫu tài khoản, validation,
  chuyển tab không mất dữ liệu và điều hướng tab bằng bàn phím.
- Chromium headless kiểm tra **21 trường hợp** trên desktop 1440×1000,
  điện thoại 390×844 và dashboard TV 3840×2160. Bao gồm tạo tài khoản, phân
  quyền, đặt lại mật khẩu, sửa/lọc thiết bị, tìm tài khoản, ba tab cảnh báo,
  Bluetooth, đăng nhập, đổi mật khẩu và chi tiết ESP.
- Không có lỗi JavaScript trong lần chạy QA; chiều rộng tài liệu không vượt
  viewport ở cả 21 trường hợp. Bảng quản trị có thể cuộn ngang bên trong trên
  điện thoại. Đã xem ảnh để kiểm tra biểu mẫu, chữ, màu và bố cục.
- QA dùng dữ liệu mẫu tại localhost riêng, không gửi Telegram, không ghép
  Bluetooth hoặc đổi cấu hình ESP thật.
- JAR đóng gói PASS; **20 asset** trong JAR khớp từng byte với Angular dist;
  có đủ controller giám sát, engine cảnh báo và ba migration hiện có, không
  chứa test sources hoặc máy chủ QA.

Java backend không thay đổi trong đợt thiết kế này; không chạy lại 34 tests
backend đã đạt ở lần triển khai trước. Không đổi schema SQL hoặc firmware.
Chưa thay JAR production hoặc khởi động lại ứng dụng đang chạy. Artifact và
SHA-256 tại `.build/ui-redesign-release.json`; hướng dẫn và ảnh minh họa tại
[UI-REDESIGN.md](UI-REDESIGN.md).

## Sửa nhãn nhiệt độ dài trên trục biểu đồ (15/11/2026)

Nguyên nhân: callback trục Y in trực tiếp giá trị số thực của tick, làm lộ sai
số như `31.400000000000006°`. Đã định dạng nhãn và tooltip một chữ số thập phân,
chuẩn hóa âm 0, đặt precision tick bằng 1 để tránh các nhãn trùng khi bước chia
quá nhỏ. Không thay đổi nhiệt độ gốc, tọa độ điểm hoặc logic tính cảnh báo.

44 tests Angular PASS (thêm 2 trường hợp hồi quy), production build PASS.
Chromium headless với dữ liệu mẫu 30–31°C đã ghi nhận các nhãn Canvas
`30.0°`, `30.2°`, `31.0°`, `31.4°`; tất cả nhãn nhiệt độ chỉ có một chữ số lẻ,
không có lỗi JavaScript. Test xác nhận mẫu gốc `30.3125` không bị làm tròn.
Java backend không đổi; không chạy lại 34 tests backend đã đạt trước đó.

JAR sửa lỗi ở `.build/chart-label-backend/temperature-monitor-1.0.0.jar`;
chưa thay JAR production hoặc restart ứng dụng đang chạy. Cập nhật theo
[MONITOR-DASHBOARD.md](MONITOR-DASHBOARD.md), rồi Ctrl+F5. Không cần nạp ESP.
Kết quả đối chiếu asset, SHA-256 và nhãn Canvas nằm ở `.build/chart-label-release.json`.

## Dashboard giám sát TV 4K (15/11/2026)

- 42 tests Angular PASS; 34 tests backend PASS; Angular production build và
  đóng gói Spring Boot PASS. Không thay firmware hoặc schema SQL.
- API `/api/monitoring` kiểm tra đăng nhập, quyền tài khoản VIEWER, chỉ trả ESP
  được cấp và đã duyệt; thu hồi ESP loại khỏi snapshot; không trả người nhận,
  chat ID, khóa ESP hoặc token. Test dùng dữ liệu và Telegram giả lập.
- Kiểm tra UI/logic: số đo cũ/lỗi cảm biến không vào trung bình hiện tại,
  không báo động chỉ vì một số đo tức thời vượt ngưỡng, snapshot lỗi không
  hiển thị khỏe giả, ngắt dữ liệu giữ khoảng trống, history đến muộn không
  đè ESP vừa chọn, chế độ TV dọn trạng thái khi rời trang. ESP offline vẫn
  hiện nhãn đợt báo động nhiệt độ đang mở.
- Chromium headless riêng trên localhost, dữ liệu mô phỏng: 3840×2160 với 12 ESP;
  1920×1080 với 1, 6, 12 ESP; trang rỗng; có/không thanh điều hướng; điện thoại
  390×844. Màn hình 4K/Full HD nói trên có đủ thẻ, biểu đồ và footer trong viewport;
  điện thoại cuộn dọc, không tràn ngang. Không có lỗi JavaScript.
- Trình duyệt đã thử chọn ESP khác, đổi 24 giờ và bật tự chuyển; kiểm tra
  `aria-pressed`/thiết bị/biểu đồ đúng. Các nhãn dữ liệu mẫu chỉ có trong fixture
  QA tại `.build`, không đóng gói vào ứng dụng.
- Computer Use dừng vì không xác minh được URL; đã dừng điều khiển cửa sổ
  người dùng. Ảnh chụp được thực hiện bằng Chromium headless tách biệt.

JAR bàn giao tại `.build/monitor-backend/temperature-monitor-1.0.0.jar`.
Đối chiếu byte toàn bộ asset với Angular dist, kiểm tra có MonitoringController,
migration V1/V2/V3 và không có asset cũ, test classes hoặc `.env`. SHA-256 và
số đo layout nằm trong `.build/monitor-release.json`.
Ảnh minh họa tại `docs/screenshots/dashboard-4k.png` và `dashboard-fullhd.png`.
Chưa thay JAR/khởi động lại production, chưa kiểm tra trên TV thật.
Xem [MONITOR-DASHBOARD.md](MONITOR-DASHBOARD.md) để cập nhật.

## Lỗi TCP/HTTP và log nhiễu, firmware 1.3.1 (14/11/2026)

Đã phân tích file log có cả firmware cũ, mới và đoạn in lại bằng `log show`.
Đoạn timestamp đến giây 577 có 6 lần lỗi TCP riêng biệt, mỗi lần phục hồi sau
2–4 giây; 247 dòng chờ mẫu trong file làm tràn bộ đệm log. Địa chỉ API khớp IP
máy chủ hiện tại. Kiểm tra ngắn: ping ESP 10/10, API localhost/LAN trên chính
máy chủ 16/16 HTTP 200. Chưa bắt gói từ ESP hoặc đo mạng đúng lúc lỗi xảy ra.

Đã sửa bỏ log chờ mẫu bình thường, thêm lý do/thời gian yêu cầu/RSSI và đổi
TCP connect 2,5 → 5 giây, HTTP response 10 → 20 giây. SDK đang dùng RTO ban đầu
3000 ms; backend có thể chờ hai lần ghi Firebase, mỗi lần 8 giây. Các mốc cũ
có thể gây timeout sớm; chưa chứng minh là nguyên nhân của mọi lỗi đã ghi.

Firmware cuối cùng build PASS: 2.003.121 / 2.097.152 bytes APP (95%), global
variables 77.792 bytes (23%). Đã kiểm tra binary chứa deadline mới và không
còn chuỗi `waiting for sensor sample`. Hai tests công cụ Python PASS. Angular
và backend không đổi trong bản sửa này, không chạy lại các tests không liên quan.
Chưa nạp firmware hoặc xác minh mức giảm lỗi thực tế. SHA-256 nằm trong
`.build/network-diagnostics-release.json`; xem [API-TROUBLESHOOTING.md](API-TROUBLESHOOTING.md).

## Cảnh báo mất liên lạc và log ESP (14/11/2026)

- Angular: 36 tests PASS; production build PASS. Thêm form timeout/người nhận
  độc lập, bảo vệ khi chuyển ESP hoặc tự làm mới, nhãn lịch sử theo loại cảnh báo.
- Backend: 32 tests toàn bộ PASS, sau đó thêm và chạy đạt một test HTTP riêng:
  yêu cầu bị từ chối không phục hồi; ingest commit thành công, kể cả lỗi cảm biến,
  đóng đợt và gửi kết nối lại. Tổng 33 trường hợp đã chạy đạt.
- Các test mới kiểm tra timeout, khoảng gián đoạn ngắn, một tin mỗi đợt,
  ESP chưa gửi dữ liệu, khởi động lại giữ mã đợt/thời gian chờ, hủy tin chưa gửi,
  xác nhận Telegram đến muộn, tắt/thu hồi/người nhận và ADMIN/CSRF/input.
- SQL Server thực: V1/V2/V3 tạo 18 bảng trong database thử riêng, kiểm tra
  category mặc định tương thích, điều kiện gửi mất liên lạc/phục hồi, lịch sử.
  Database thử đã được dọn, không thay database production.
- Firmware 1.3.0 build PASS: 2.002.509 / 2.097.152 bytes APP (95%), global
  variables 77.792 bytes (23%); log ring RAM 40 dòng, `log show`, `log clear`,
  log Wi-Fi/IP/NTP và HTTP/retry/upload định kỳ; giữ cấu hình NVS hiện có.

JAR cập nhật nằm tại `.build/connection-backend/temperature-monitor-1.0.0.jar`.
Đã đối chiếu byte đủ 18 asset với Angular dist; có migration V3 và lớp engine
mới; không có asset cũ, test classes hoặc `.env` trong JAR.
Xem [CONNECTION-ALERTS.md](CONNECTION-ALERTS.md) để cập nhật và bật cảnh báo.
Chưa nạp firmware, ngắt nguồn/Wi-Fi board thật hoặc gửi Telegram thật trong lần
triển khai này. SHA-256 artifact được lưu trong `.build/connection-release.json`.

## Wi-Fi Enterprise PEAP/MSCHAPV2 (14/11/2026)

Firmware 1.2.0 và Angular đã build thành công. 33 tests Angular đã chạy đạt,
gồm 8 tests mới: kiểm tra input/UTF-8/domain/thời gian; chia gói BLE dài; firmware
cũ; chuyển Enterprise về Wi-Fi thường; lỗi NVS/chế độ chỉ đổi API; trạng thái
chỉ mới lưu chưa kết nối; kiểm tra trước khi ghi API; dropdown và trường Enterprise.

Cấu hình Enterprise dùng CA bundle, kiểm tra domain và thời hạn chứng chỉ,
khởi tạo thời gian từ trình duyệt rồi lưu mốc NTP. Mật khẩu không xuất hiện trong
status và không gửi về backend. Giao thức được kiểm tra với bộ giả lập tham chiếu;
firmware được biên dịch với ESP32 core 3.3.12, phân vùng no_ota 2MB APP.

JAR cập nhật đã được đóng gói riêng và đối chiếu 18 asset với bản Angular build.
Java backend không thay đổi trong tính năng này; lần đóng gói dùng skipTests.
25 backend tests trong bảng dưới là kết quả verify trước đó. Chưa nạp firmware,
chưa kiểm tra BLE/radio hoặc đăng nhập RADIUS thật. Cần kiểm tra sau khi nạp:
Wi-Fi thường, PEAP, sai mật khẩu/domain, mất điện, chuyển về Wi-Fi thường và
BOOT 5 giây chỉ đổi API. Xem [WIFI-ENTERPRISE.md](WIFI-ENTERPRISE.md).

SHA-256 và đường dẫn artifact được lưu trong `.build/enterprise-release.json`.

## Các kiểm tra đã hoàn thành

| Hạng mục | Kết quả |
|---|---|
| Angular production build | PASS; bundle đầu khoảng 336 KB raw; trang BLE lazy-load khoảng 29 KB |
| Angular/Vitest | 44 tests PASS: nhãn trục/tooltip, dashboard TV, biểu đồ, cảnh báo nhiệt độ/mất liên lạc, Bluetooth và lựa chọn Wi-Fi thường/Enterprise; Security 1 với OpenSSL độc lập |
| Spring Boot Maven tests | 34 tests toàn bộ PASS: quyền snapshot dashboard, API, HTTP/WebSocket, cảnh báo nhiệt độ/mất liên lạc/Telegram và trang Bluetooth |
| API | Đăng nhập, CSRF, đổi mật khẩu lần đầu, phân quyền, khóa tài khoản, ghép ESP, mã hết hạn/dùng lại, yêu cầu lặp, Firebase lỗi |
| WebSocket | Cookie JDBC thực; nhận số đo; thu hồi grant chặn số đo tiếp theo; khóa tài khoản đóng phiên |
| HTTP/1.0 | Response JSON của Spring/Tomcat tương thích transport ESP, không bắt buộc chunked encoding |
| SQL Server 2025 thực | Migration V1/V2/V3 tạo đủ 18 bảng trong database thử riêng; đã kiểm tra truy vấn mất liên lạc/phục hồi/lịch sử, tương thích sự kiện cũ; các kiểm tra Telegram V1/V2 trước đó vẫn được ghi bên dưới; database thử đã được dọn |
| Firmware ESP32 core 3.3.12 | 1.3.1 PASS; 2.003.121 bytes / 2.097.152 bytes APP (95%); global variables 77.792 bytes |
| Công cụ Python | 2 tests PASS; từ chối URL localhost/public/URL chứa credentials và đường dẫn không hợp lệ |
| PowerShell | Script UTF-8 có BOM, kiểm tra parser Windows PowerShell 5.1 và PowerShell 7; helper JDK/npm và tải DLL Windows Authentication PASS |
| JAR dashboard + kết nối + Enterprise + Bluetooth + Telegram | `.build/chart-label-backend/temperature-monitor-1.0.0.jar`; đối chiếu byte toàn bộ asset Angular; có migration V1/V2/V3; không có asset cũ, test classes hoặc .env; chưa thay JAR production đang chạy |
| Giao diện trình duyệt | Đã xác nhận đăng nhập, yêu cầu đổi mật khẩu lần đầu, dashboard rỗng và kết nối WebSocket trên máy chủ test |

Backend tests/preview dùng H2 và kho số đo nằm trong **test sources**. Bản JAR
production không chứa kho giả này và không tự chuyển khỏi Firebase khi có lỗi.

Chưa xác nhận kết nối Firebase production hoặc truyền số đo trên board thật.
Chưa tự nạp firmware. Cần khóa dịch vụ/Database URL Firebase của bạn và các bước
ghép/duyệt board trong SETUP.md.

SQL Server cài sẵn trên máy dùng Windows Authentication và đang tắt TCP/IP.
Hướng dẫn profile `windows` có trong SETUP.md; công cụ không tự đổi cấu hình
hoặc restart dịch vụ đang có. Docker hiện thiếu thành phần WSL; không cần Docker
nếu dùng SQL Server cài sẵn.

## Sửa biểu đồ dừng cập nhật (14/11/2026)

Bản Telegram mới cũng đã bao gồm bản sửa biểu đồ. Khi cập nhật hiện tại,
dùng hướng dẫn trong [TELEGRAM.md](TELEGRAM.md).

Bản Enterprise mới nhất cũng bao gồm cả hai tính năng; dùng JAR và hướng dẫn
tại [WIFI-ENTERPRISE.md](WIFI-ENTERPRISE.md) khi cập nhật hiện tại.

Nguyên nhân: dashboard chỉ giữ lịch sử tải lúc mở trang và một số đo mới nhất.
Khi hai phần cách nhau hơn 90 giây, biểu đồ chèn khoảng trống; điểm mới nhất
có bán kính bằng 0 nên không nhìn thấy. Dữ liệu ESP vẫn tiếp tục được nhận.

Dashboard hiện tích lũy điểm trực tiếp theo phút (tối đa 7 ngày), gộp với lịch sử
và số đo mới nhất, tải bù lịch sử khi WebSocket kết nối lại, và đánh dấu điểm cuối.
Kiểm thử mô phỏng hơn 5 phút nhận số đo mỗi 2 giây xác nhận đường biểu đồ
liên tục; kiểm thử kết nối lại xác nhận giữ cả điểm nhận trong lúc tải lịch sử.
Khoảng mất dữ liệu thực vẫn hiển thị khoảng trống.

Angular production build và 7 tests đã PASS. Máy chủ production đang chạy
từ JAR trong `backend/target`, nên bản cập nhật được đóng gói riêng tại
`.build/chart-fix-backend/temperature-monitor-1.0.0.jar`. Có thể chọn thư mục
build Maven khác bằng `-Dthermolink.buildDirectory=...`; mặc định vẫn là `backend/target`.

Để áp dụng bản sửa, nhấn Ctrl+C tại cửa sổ backend, rồi chạy từ thư mục dự án:

```powershell
Copy-Item .\.build\chart-fix-backend\temperature-monitor-1.0.0.jar .\backend\target\temperature-monitor-1.0.0.jar
powershell -NoProfile -ExecutionPolicy RemoteSigned -File .\scripts\start-local.ps1
```

Sau khi backend khởi động xong, nhấn Ctrl+F5 trên trình duyệt để tải giao diện mới.
Không cần nạp lại firmware hay ghép lại ESP.

## Kiểm tra cảnh báo Telegram (14/11/2026)

- Trung bình đủ 5 phút ở chu kỳ 2 giây, cửa sổ tối đa 60 phút, loại mẫu trùng/đến muộn,
  lỗi cảm biến và mất dữ liệu yêu cầu thu thập lại.
- Mở đợt, nhắc sau 15 phút, phục hồi ở ngưỡng trừ 0,5°C; restart giữ mã đợt,
  đổi cấu hình/thu hồi ESP hủy tin cũ, không báo phục hồi giả.
- Đăng ký cá nhân/nhóm, mã một lần/hết hạn, yêu cầu admin duyệt, chặn bật người
  chưa được xác nhận qua thao tác đổi tên, hỗ trợ chuyển nhóm sang supergroup.
- 403 thất bại riêng từng người, 429 chờ đúng retry_after, lỗi mạng dừng sau 5 lượt,
  lease chống claim trùng và tin quá 15 phút bị hủy.
- Hàng đợi ESP offline không chặn tin mới; bỏ người nhận khỏi cấu hình chặn tin
  chưa gửi; phục hồi đúng người khi Telegram xác nhận báo động sau lúc đợt kết thúc.
- Kiểm tra quyền ADMIN/VIEWER, quyền từng ESP, CSRF, từ chối số phút thập phân,
  truy cập trực tiếp trang `/admin/alerts`, token không bị đưa vào lỗi HTTP công khai.

Telegram trong tests là giả lập; chưa gửi tin qua bot thật. Cần cấu hình token
riêng và dùng nút Gửi thử theo TELEGRAM.md. Không tự thay `.env`, khởi động lại
backend production hoặc nạp firmware trong lần triển khai tính năng này.

## Cấu hình Bluetooth từ Angular (14/11/2026)

- Firmware 1.1.0: BOOT 5 giây chỉ đổi API bằng protocomm BLE riêng, giữ Wi-Fi;
  BOOT 10 giây mở Wi-Fi provisioning và endpoint cloud-config.
- Config NVS version 1 giữ tương thích; worker ghi NVS và chỉ xác nhận saved
  sau khi ghi thành công. Không gửi khóa thiết bị về trình duyệt.
- Web dùng X25519 + PoP + AES-CTR qua Web Crypto, đọc descriptor để chọn đúng
  endpoint, chặn HTTP qua IP LAN và trình duyệt thiếu Bluetooth.
- 13 tests Bluetooth mới cộng 12 tests trước = 25 tests Angular. Server tham
  chiếu dùng Node/OpenSSL, không dùng lại CtrStream của phía client.
- JAR đã kiểm tra khớp byte cả 17 asset; firmware đã build đúng phân vùng no_ota.

Chưa nạp firmware hoặc xác nhận GATT/radio trên board thật. Cần nạp bản mới
một lần rồi kiểm tra: đổi API giữ SSID/ID; đổi Wi-Fi + API; sai PoP/mật khẩu;
mất nguồn sau khi lưu; kết nối lại đọc API sau mất ACK; hoàn tất và xác nhận
backend tiếp tục nhận số đo với cùng ID ESP. Xem BLUETOOTH.md.
