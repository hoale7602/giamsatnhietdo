# Điều tra ESP gửi nhiệt độ bị gián đoạn — firmware 1.3.2

Bản **1.3.3** giữ các log chẩn đoán và thêm gửi lại có mã mẫu, transaction
Firebase cùng biên nhận SQL V4. Cập nhật theo [SAMPLE-INTEGRITY.md](SAMPLE-INTEGRITY.md).
Mô tả gộp latest/history bên dưới là bản sửa 1.3.2; bản hiện tại thay bằng
hai transaction có điều kiện chạy song song trong cùng ngân sách ACK.

Đã có kết quả đối chiếu hai log thực tế sau cập nhật: xem
[phân tích ngày 15/11/2026](INGEST-LOG-ANALYSIS-2026-11-15.md). Một số request
ESP timeout nhưng backend cùng rid xử lý dưới 100 ms; cần điều tra thời gian
ngoài filter và đường truyền, chưa xác nhận nguyên nhân mạng cụ thể.

Bản này bổ sung kiểm thử và thông tin để phân biệt lỗi kết nối TCP, gửi/đọc
HTTP, Firebase, SQL và xử lý sau commit. Chưa thay ứng dụng đang chạy hoặc nạp
board tự động. Không bổ sung trang xem log ESP trên web trong đợt này.

## Những điểm đã sửa

1. **Không giữ giao dịch SQL khi chờ Firebase.** Xác thực trước khi ghi số đo;
   sau khi Firebase xác nhận, mở giao dịch SQL ngắn để đọc lại quyền/trạng thái
   ESP, lưu metadata và phát sự kiện. Kiểm thử xác nhận không còn giao dịch
   SQL hoạt động tại bước chờ Firebase. Kiểm tra quyền lần hai ngăn đánh dấu
   ESP đã bị thu hồi là trực tuyến, đồng thời giữ tên/vị trí admin vừa sửa.
2. **Ghi latest và history bằng một lần cập nhật Firebase.** Với mẫu cảm biến
   hợp lệ đầu tiên của phút, cập nhật hai đường dẫn bằng `updateChildrenAsync`
   và chờ một ACK, thay cho hai lần chờ nối tiếp. History vẫn một điểm/phút;
   chỉ cập nhật bộ nhớ đánh dấu phút sau ACK thành công. Lỗi cảm biến chỉ ghi
   latest, không tạo history. Xem [Firebase Admin: saving data](https://firebase.google.com/docs/database/admin/save-data).
3. **Lỗi body đọc dở có thông tin chẩn đoán riêng.** Trả lỗi chung, không lộ
   JSON/credentials, và không ghi phản hồi lần hai nếu Tomcat đã commit.
   Trường hợp Tomcat chốt 408 được giữ nguyên, không coi là gửi thành công.

Firebase và SQL vẫn là hai hệ thống độc lập: nếu Firebase ghi được nhưng SQL
lỗi hoặc ESP bị thu hồi trong lúc chờ, request bị từ chối, không phát sự kiện
Accepted/không cập nhật lastSeen. Dữ liệu có thể đã tồn tại ở Firebase. Timeout
cũng không chứng minh remote write chưa xảy ra; không coi `cancel` là rollback.
Thay đổi này không bảo đảm chữa mọi lỗi mạng hoặc lỗi sụt nguồn.

## Cập nhật backend và bật thu thập log

Nhấn **Ctrl+C** ở cửa sổ backend, chờ dừng, rồi từ thư mục gốc dự án chạy:

```powershell
Copy-Item 'G:\IOT\CamBienNhietDo\.build\sample-integrity-backend\temperature-monitor-1.0.0.jar' 'G:\IOT\CamBienNhietDo\backend\target\temperature-monitor-1.0.0.jar'
$env:INGEST_LOG_LEVEL='DEBUG'
powershell -NoProfile -ExecutionPolicy RemoteSigned -File 'G:\IOT\CamBienNhietDo\scripts\start-local.ps1'
```

JAR có cả giao diện mới đã thiết kế lại. Không có migration SQL mới. Nếu `.env`
đã có `INGEST_LOG_LEVEL`, chỉnh giá trị ở đó vì script nạp lại `.env` khi chạy.

Mặc định file log là `logs/temperature-monitor.log`, tính từ thư mục khởi chạy.
Có thể đặt `APP_LOG_FILE` bằng đường dẫn tuyệt đối. Log xoay theo kích thước
10 MB, giữ tối đa 7 kỳ ngày và tổng dung lượng tối đa 100 MB. DEBUG ghi
start/end từng request; INFO chỉ ghi chẩn đoán khi lỗi hoặc chậm từ 2 giây.
Sau khi điều tra, chuyển `INGEST_LOG_LEVEL` về INFO và restart backend.

## Nạp firmware 1.3.2

Đóng công cụ đang chiếm COM, mở `ESP32_OLED_Test/ESP32_OLED_Test.ino` và nạp
bằng Arduino IDE như trước: ESP32 Dev Module, Flash 4 MB,
**No OTA (2MB APP/2MB SPIFFS)**, **Erase All Flash Before Sketch Upload = Disabled**.
Không cần xóa Wi-Fi, ghép lại ESP hoặc đổi khóa thiết bị.

Sau boot phải thấy `Firmware 1.3.2` và `reset=... (BROWNOUT/PANIC/POWER_ON/...)`.
Firmware không đổi timeout 5 giây TCP, 20 giây HTTP hoặc chế độ tiết kiệm điện
Wi-Fi. Không tắt Brownout. Bản build kiểm tra nằm trong
`.build/ingest-diagnostics-firmware`; ELF được giữ để giải mã crash của đúng
bản binary đó. Nếu build/nạp lại bằng IDE, cần giữ ELF của chính lần build IDE.

Khi lỗi, phục hồi và mỗi lần health log, có thêm:

```text
[INFO][DIAG] rid=12345678-00000009 phase=STATUS tcpMs=12 firstByteMs=0 errno=0 stackMin=...
```

- `rid`: mã request gồm mã ngẫu nhiên từ lúc boot và số thứ tự; gửi qua header
  `X-Request-Id`, backend dùng cùng mã. Đây không phải khóa xác thực.
- `phase`: CONNECT, WRITE, STATUS, HEADERS, BODY hoặc DONE.
- `tcpMs`: thời gian bước kết nối; `firstByteMs`: thời gian từ lúc bắt đầu
  request đến byte đầu tiên đã đọc. Giá trị 0 không chứng minh server không
  nhận request; có thể chưa nhận byte hoặc độ phân giải mili giây.
- `errno`: mã OS thu được ngay sau TCP connect thất bại; 0 có thể là không có
  thông tin hữu ích, không coi nó là xác nhận mạng bình thường.
- `stackMin`: high-water mark của task telemetry, giúp theo dõi phần stack
  còn lại ít nhất; không thay thế backtrace và không chứng minh mọi task an toàn.

Log RAM vẫn giới hạn 40 dòng và mất sau reset. Các dòng `Temperature:` không
được đưa hết vào bộ đệm. Dùng `log show` để lấy lịch sử gần nhất khi cần.

## Cách đối chiếu nguyên nhân

Tìm `rid` ở dòng DIAG của ESP trong file backend. Ví dụ:

```powershell
Select-String -Path '.\logs\temperature-monitor.log' -SimpleMatch '12345678-00000009'
```

| Dấu hiệu | Kết luận và bước tiếp theo |
| --- | --- |
| ESP CONNECT lỗi, không có start trong log DEBUG của đúng server | Chưa có bằng chứng request đến tầng ứng dụng. Kiểm tra IP/cổng, router, firewall, máy chủ ngủ hoặc hàng đợi TCP; không quy cho Firebase. |
| BODY_IO, EOFException | Backend nhận kết nối nhưng body bị cắt. Đối chiếu ESP reset/đóng kết nối và đường truyền. |
| BODY_IO, SocketTimeoutException, 408 | Backend chờ body quá hạn. Kiểm tra chặng gửi dữ liệu; chưa tới SQL/Firebase. |
| SQL_AUTH mất nhiều thời gian | Điều tra kết nối/pool SQL, khóa truy vấn hoặc SQL Server. |
| FIREBASE_WRITE chậm, FIREBASE_ACK_TIMEOUT/FAILED | Điều tra mạng từ máy chủ đến Firebase và cấu hình dịch vụ. Thời gian có thể gồm chờ request cùng ESP đang ghi. |
| SQL_COMMIT_AND_EVENTS chậm | Bao gồm giao dịch SQL và callback sau commit như cảnh báo/WebSocket; chưa thể quy toàn bộ thời gian cho SQL. |
| SQL_UNAVAILABLE | Lỗi tài nguyên SQL được nhận dạng, trả 503; lastSeen không cập nhật. |
| Backend kết thúc 200 nhanh, ESP STATUS/HEADERS/BODY timeout | So sánh cùng rid; điều tra đường phản hồi về ESP. Status/committed trên server không chứng minh ESP đã nhận đủ phản hồi. |
| BOOT reset=BROWNOUT | Kiểm tra nguồn/cáp/dây cấp, giữ bộ phát hiện sụt nguồn hoạt động. |
| BOOT reset=PANIC | Giữ panic/backtrace và đúng ELF; không kết luận thiếu RAM chỉ từ một mã reset. |

`phasesMs` chia thời gian thành READ_BODY_OR_DISPATCH, SQL_AUTH, VALIDATE,
FIREBASE_WRITE, SQL_COMMIT_AND_EVENTS và RESPONSE. READ_BODY_OR_DISPATCH còn
bao gồm filter/security/binding, không chỉ thời gian truyền body. Nội dung
JSON, Authorization, mật khẩu, query string và thông báo exception gốc không
được đưa vào log chẩn đoán. `claimedDevice` là header chưa xác thực, không
dùng nó làm bằng chứng rằng request thật sự thuộc ESP đó.

## Bộ dò mạng không cần khóa ESP

`tools/probe_api.py` mở TCP mới và gọi GET status bằng HTTP/1.0 giống kiểu kết
nối của firmware. Không gửi nhiệt độ hoặc thay dữ liệu. Vì không có khóa,
**401 là phản hồi đúng**, cho biết server đã xử lý HTTP. Công cụ không kiểm
tra ghi Firebase/SQL, không xác nhận quyền ESP và không thay thế đường radio
ESP → router. Nên chạy thêm từ một máy khác trong cùng mạng LAN.

```powershell
python .\tools\probe_api.py --api http://192.168.1.133:8080 --samples 300 --interval 2 --timeout 5 --output .\.build\api-probe.jsonl
```

Thay IP bằng địa chỉ API hiện tại ESP đang dùng. File có giờ UTC, rid, giai
đoạn, thời gian TCP/header/tổng, mã HTTP và errno. Thời gian `headersMs` là đến
khi đọc đủ header; timeout áp dụng cho thao tác socket, không là deadline
tổng tuyệt đối của toàn bộ phép đo. Không truyền khóa thiết bị vào lệnh.

Đo ngắn ngày 15/11/2026 trên máy chủ hiện tại: localhost 5/5 và IP LAN
192.168.1.133 5/5 nhận 401, tổng 0–16 ms. Đây là kiểm tra truy cập máy chủ ở
thời điểm khác lỗi, không chứng minh mạng ESP ổn định. `serverRid` còn null
vì backend production chưa được cập nhật bản chẩn đoán.

## Kiểm thử đã bổ sung

- SDK Firebase giả lập ACK thành công/thất bại/quá hạn, atomic latest/history,
  không đánh dấu phút đã lưu khi thất bại, và mẫu lỗi cảm biến.
- Không giữ giao dịch SQL trong bước Firebase; recheck thu hồi ESP và giữ
  metadata admin sửa trong lúc chờ; rollback khi SQL ghi lỗi, không phát Accepted.
- JSON sai không lộ body/credentials; trace được làm sạch và giải phóng sau lỗi.
- Socket HTTP thật: body bị cắt, body gửi dở đến timeout 408; không lưu số đo.
- Bộ dò Python: 401 đúng, chờ header quá hạn, body thiếu, đóng kết nối sớm,
  HTTP sai, cổng không nhận kết nối và kiểm tra URL.

Tests dùng H2 và Firebase/Telegram giả lập. Không gửi Telegram thật, không
ghi số đo thử vào production. Các lần kiểm tra và artifact được ghi tại
`.build/ingest-diagnostics-release.json` sau khi hoàn tất verify/build.
