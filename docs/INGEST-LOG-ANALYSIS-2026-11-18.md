# Phân tích log backend ngày 18/11/2026

Nguồn: file PowerShell người dùng cung cấp, 333 dòng, từ 06:44:54.850 đến
20:02:57.565 ngày 18/11/2026 (UTC+7). Đối chiếu mã nguồn backend, firmware,
script chạy và danh sách thư viện trong JAR hiện có. Không khởi động lại
backend, nạp firmware, gửi số đo thử hoặc thay cấu hình/dữ liệu đang chạy.

## Kết quả chính

Backend khởi động thành công, kết nối SQL thành công và schema V4 đã được
validate. Trong phần log được cung cấp không có ERROR, lỗi SQL/Firebase
được phân loại, shutdown hoặc lần khởi động backend thứ hai. Điều này chỉ
mô tả phạm vi file, không chứng minh mọi request đều thành công.

Vấn đề nổi bật là chậm ở giai đoạn trước xác thực, ba request không đọc đủ
body đến khi timeout khoảng 60 giây và 19 request bị từ chối vì mẫu quá cũ.
Chưa đủ chứng cứ xác định ESP, AP/router, đường Wi-Fi máy chủ hay JVM là
tác nhân ban đầu. Không có cơ sở từ file này để quy lỗi chính cho Firebase.

## Phạm vi và thống kê

Ứng dụng PID 15556 bắt đầu lúc 06:44:54.850, sẵn sàng lúc 06:45:15.555;
Spring báo thời gian khởi động 21,761 giây. Khoảng quan sát sau khi sẵn sàng
đến dòng cuối là 13 giờ 17 phút 42 giây.

| Request ingest được ghi WARN | Số lượng | Ý nghĩa |
| --- | ---: | --- |
| HTTP 200, failure=none | 251 | Thành công phía server nhưng tổng thời gian từ 2 giây |
| HTTP 400, SAMPLE_TOO_OLD | 19 | Mẫu quá cửa sổ thời gian chấp nhận tại lúc kiểm tra |
| HTTP 408, BODY_IO / SocketTimeoutException | 3 | Hết thời gian chờ đọc request body |
| Tổng | 273 | Không phải tổng lưu lượng ingest |

`IngestDiagnostics.java:72` chỉ ghi WARN khi có lỗi hoặc totalMs >= 2000;
thành công nhanh được ghi DEBUG. Vì vậy không lấy 22/273 làm tỷ lệ lỗi
toàn hệ thống; cũng không lấy các thống kê dưới đây làm latency trung bình
của toàn bộ request. Số request lỗi không tương đương số mẫu đo bị mất.

Trong 251 request HTTP 200 được ghi cảnh báo:

| Giai đoạn | Số dòng có giai đoạn | Trung vị | Lớn nhất |
| --- | ---: | ---: | ---: |
| Tổng trong filter | 251 | 2.641 ms | 37.515 ms |
| READ_BODY_OR_DISPATCH | 251 | 2.488 ms | 37.492 ms |
| SQL_AUTH | 251 | 2 ms | 21 ms |
| SQL_RECEIPT_LOOKUP | 251 | 16 ms | 58 ms |
| SQL_CLAIM | 240 | 17,5 ms | 82 ms |
| FIREBASE_WRITE | 240 | 71 ms | 1.889 ms |
| SQL_COMMIT_AND_EVENTS | 240 | 39 ms | 92 ms |

Tổng READ_BODY_OR_DISPATCH chiếm 96,45% tổng thời gian của nhóm 251 dòng.
Tên giai đoạn này bao gồm filter/security/dispatch, đọc JSON và binding/
validation trước khi gọi service; không chỉ thời gian truyền body. Filter
cũng không đo toàn bộ thời gian TCP, chờ trước filter hoặc phản hồi tới ESP.

## Các lỗi và dấu hiệu cần xử lý

### 1. Ba timeout đọc body là lỗi vận chuyển đã xác nhận

| Lúc ghi kết thúc | Request ID | totalMs |
| --- | --- | ---: |
| 09:16:52.263 | e9aee33c-00000345 | 60.055 |
| 14:12:30.950 | 954017ad-00000c8d | 60.016 |
| 19:42:57.932 | 64bafae2-000007ba | 60.003 |

Cả ba dừng ở READ_BODY_OR_DISPATCH, chưa tới SQL_AUTH/Firebase. Backend
nhận request nhưng không đọc đủ body trước timeout. Có thể do đường truyền,
client đóng/treo hoặc gửi thiếu; chưa có packet capture và log Serial cùng
rid để chọn nguyên nhân cụ thể. Không thể xác nhận ESP nhận được mã 408.

### 2. SAMPLE_TOO_OLD không tự chứng minh NTP sai

`TelemetryService.validateTime()` từ chối mẫu cũ hơn 30 giây hoặc ở tương
lai quá 5 giây; 19 dòng này đều thuộc nhánh quá cũ, không có CLOCK_AHEAD.
Phần lớn các lượt từ chối xử lý nhanh vì mẫu có thể đã cũ trước khi vào
filter: đang retry, chờ TCP/đường truyền hoặc đồng hồ lệch. File không ghi
sampledAt/sampleId/tuổi mẫu nên chưa phân biệt được các khả năng này.

Ví dụ 11:00:08.684, rid ba226912-00000596: total 7.556 ms, giai đoạn trước
xác thực 7.508 ms, sau đó từ chối mẫu quá cũ. Không suy ra mẫu chỉ cũ 7,5
giây; thời gian giữ mẫu và thời gian ngoài filter chưa nằm trong phép đo.

Firmware nguồn hiện tại giữ một pending sample đến khi ACK, retry giữ
nguyên timestamp/sequence; HTTP 400/409 thì bỏ pending và lấy mẫu mới.
Backoff có thể tới 60 giây, vượt cửa sổ nhận mẫu mới 30 giây. Backend vẫn
ACK mẫu đã hoàn thành dù đã cũ thông qua receipt trước khi validateTime.
Do đó không nên đơn giản bỏ mọi pending quá 30 giây: có thể mẫu đã lưu và
chỉ mất ACK. Muốn vừa phục hồi dữ liệu mới nhanh vừa giữ retry an toàn cần
phân biệt tra cứu/ACK mẫu cũ với gửi mẫu live mới.

### 3. 11 DUPLICATE_ACK là dấu hiệu bảo vệ chống trùng hoạt động

Trong 251 lượt HTTP 200 có 11 dòng kết thúc ở DUPLICATE_ACK, không thực hiện
FIREBASE_WRITE trong lượt đó. Backend tìm được receipt đã hoàn thành và
trả lại ACK cho mẫu có cùng định danh/nội dung. Không coi đây là 11 mẫu bị
ghi trùng hoặc 11 mẫu mới được lưu.

Tám dòng DUPLICATE_ACK mất khoảng 37,25–37,52 giây, gần như toàn bộ ở giai
đoạn trước xác thực. Ví dụ 18:59:32.734, rid 64bafae2-000003ce: tổng 37.515
ms, READ_BODY_OR_DISPATCH 37.488 ms. Chưa có log ESP cùng rid để xác định
lượt đó đã timeout ở ESP hay chưa. HTTP 200 trên server không đảm bảo ESP
nhận được ACK.

### 4. Có một đợt mất dữ liệu được chấp nhận trong phiên

09:16:48.925: mở episode 579ac56a-e7a4-41b0-942c-3f6a680a36ba vì ít nhất
60 giây không có telemetry được chấp nhận. 09:17:47.888: đóng episode khi
dữ liệu được nhận lại. Episode mở trong 58,963 giây; đây không phải toàn
bộ thời gian thiếu dữ liệu, vì điều kiện 60 giây đã có trước lúc mở.

Timeout body lúc 09:16:52 và các từ chối mẫu cũ lúc 09:17:17/45/51 gần đợt
này về thời gian, nhưng không chứng minh cùng một nguyên nhân. Dòng
reconnected lúc 06:45:20 đóng một episode đã có từ trước; file không chứa
mốc mở nên không tính được thời gian của đợt trước đó. Không có xác nhận
gửi Telegram trong file này; mở/đóng episode không thay thế xác nhận gửi.

### 5. Request ID có bảy tiền tố khác nhau

Theo thứ tự: 43405a6b, e9aee33c, ba226912, 954017ad, 7d5e16d8, 64bafae2,
e75d5857. Trong firmware nguồn, tiền tố được sinh một lần trong request()
và giữ trong suốt phiên firmware; WiFi.reconnect() không đổi nó. Đây là
dấu hiệu cần đối chiếu BOOT/reset/flash hoặc nguồn gửi khác; chưa đủ để
kết luận ESP crash sáu lần. X-Request-Id và claimedDevice là header do
client cung cấp, chưa phải bằng chứng danh tính hoặc reset reason.

Backend trong file vẫn cùng PID 15556. File không có firmwareVersion nên
không xác minh được bản trên board, dù mã nguồn hiện ghi 1.3.4.

## Những dòng không nên hiểu nhầm

- `committed=true` lấy từ response.isCommitted(): trạng thái phản hồi HTTP,
  không phải SQL commit/Firebase ACK. Đổi tên thành responseCommitted và
  bổ sung kết quả lưu riêng sẽ tránh đọc sai các dòng 400/408.
- `No JTA platform available` là INFO; ứng dụng dùng giao dịch cục bộ qua
  TransactionTemplate, không có dấu hiệu yêu cầu distributed transaction.
- Hibernate ghi driver/pool `undefined/unknown` không đồng nghĩa mất kết
  nối; Hikari đã mở connection, Flyway validate và JPA khởi tạo thành công.
- Flyway có cảnh báo thật về phiên bản: SQL Server 17.0 vượt mức phiên bản
  được kiểm chứng của thư viện đóng gói. JAR hiện chứa flyway-core và
  flyway-sqlserver cùng 11.7.2. Cả bốn migration validate thành công, schema
  đang ở V4; cảnh báo này không phải lỗi khởi động hoặc bằng chứng gây trễ.

Redgate hiện liệt kê SQL Server 2025 trong bảng hỗ trợ. Khi nâng dependency,
chọn bộ Flyway tương thích Spring Boot, giữ core/sqlserver cùng phiên bản
và xác nhận trên SQL Server 17 bản sao trước khi chạy thật. Không cần đổi
database hoặc sửa migration đã áp dụng chỉ để làm mất cảnh báo.

Nguồn: [Flyway supported databases](https://documentation.red-gate.com/flyway/getting-started-with-flyway/system-requirements/supported-databases-and-versions).

## Cải thiện quy trình theo ưu tiên

1. **Thu chứng cứ đồng thời khi tái hiện.** Dùng file rolling hiện có
   logs/temperature-monitor.log và ghi Serial ESP liên tục kèm giờ máy chủ.
   Ghép bằng rid, lưu BOOT/reset reason, bootId/sequence, firmwareVersion,
   tuổi mẫu và connect/write/first-byte time. Không log token hoặc body.
   Bật DEBUG riêng IngestDiagnostics trong một khoảng có giới hạn để có
   tổng lượt và phân bố latency; dùng metric dài hạn thay log mọi request.
2. **Tách phép đo trước service.** Đo thời điểm và số byte bắt đầu/kết thúc
   đọc body bằng wrapper không lưu nội dung; tách filter/security/binding.
   Khi chậm đang xảy ra, lấy JVM stack và packet capture có phạm vi hẹp,
   tránh thu hoặc chia sẻ Authorization. Thử cùng khoảng thời gian qua LAN
   có dây/máy khác nếu sẵn có; localhost nhanh không xác nhận đường ESP–AP.
3. **Thống nhất ngân sách timeout/retry.** Nguồn firmware có connect 5 giây,
   chờ phản hồi 20 giây; server đang ghi nhận body timeout khoảng 60 giây.
   Tách timeout nhận body khỏi xử lý Firebase/SQL và thời gian trả ACK;
   kiểm thử body chậm/thiếu và ACK mất trước khi chọn giá trị. Tomcat có
   connectionTimeout, disableUploadTimeout và connectionUploadTimeout với
   ý nghĩa khác nhau; không chỉ tăng timeout đồng loạt.
4. **Phân loại lỗi bằng mã máy đọc được.** API nên trả SAMPLE_TOO_OLD,
   CLOCK_AHEAD, INVALID_JSON... riêng; log sampleAgeMs, sampleId và kết quả
   new/duplicate/rejected. Firmware hiện gợi ý kiểm tra NTP cho HTTP 400
   chung, dễ dẫn điều tra sai khi nguyên nhân là retry/đường truyền chậm.
5. **Làm bản chạy truy vết được.** start-local.ps1 hiện chỉ kiểm tra JAR tồn
   tại rồi chạy; thông báo URL được in trước khi server sẵn sàng. Tách rõ
   build/verify và chạy, ghi build ID/hash/thời gian build, kiểm tra cổng,
   chờ readiness có kiểm tra phụ thuộc trước khi báo sẵn sàng, trả exit
   code Java cho bên gọi. Script build.ps1 đã chạy frontend tests và Maven
   verify; giữ bước này cho mỗi bản thay đổi thay vì dùng nhầm JAR cũ.
6. **Nâng Flyway có kiểm chứng sau khi khoanh vùng đường ingest.** Chạy lại
   verify và validate/migrate trên bản sao SQL Server 17; tests H2 hiện có
   không đủ xác nhận tương thích SQL Server thật.

Nguồn về timeout: [Tomcat HTTP Connector](https://tomcat.apache.org/tomcat-10.1-doc/config/http.html).

Chưa có căn cứ tăng cửa sổ nhận mẫu 30 giây hoặc ngưỡng cảnh báo mất liên
lạc 60 giây. Nếu cần bảo toàn lịch sử khi offline lâu, thiết kế luồng gửi
bù riêng, giữ sampledAt gốc và không coi dữ liệu gửi bù là mẫu live mới.

## Kiểm chứng trong lần phân tích này

Đã parse toàn bộ file và kiểm tra 273 dòng ingest, phân nhóm HTTP/failure,
thống kê riêng các giai đoạn có mặt và 11 duplicate ACK. Đọc mã nguồn liên
quan và kiểm tra thư viện trong JAR hiện có bằng ZIP. Chỉ thêm báo cáo này;
không sửa implementation, không chạy build/tests hoặc gọi production.
Các đề xuất phía trên chưa được triển khai hay xác nhận hiệu quả thực tế.
