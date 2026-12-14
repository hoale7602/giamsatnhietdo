# Phân tích log backend chạy qua đêm 16–17/11/2026

Nguồn: file PowerShell do người dùng gửi, 284 dòng, từ 20:48:32 ngày
16/11 đến 06:38:45 ngày 17/11/2026, múi giờ UTC+7. Không truy cập hoặc thay
đổi dữ liệu production. Không thay code, timeout hoặc khởi động lại dịch vụ.

## Kết luận

Backend mới đã khởi động và migration V4 đã áp dụng thành công. Trong các
request được ghi cảnh báo, độ trễ chủ yếu nằm ở giai đoạn trước khi vào
xác thực thiết bị, không phải các giao dịch SQL hoặc Firebase thông thường.
Có một sự cố kết nối backend–Firebase được xác nhận, và hai đợt không có
telemetry được chấp nhận trong phiên chạy mới. Chưa đủ dữ liệu để xác định
card Wi-Fi máy chủ, ESP, access point hoặc đường TCP cụ thể gây trễ.

## Phân biệt hai phiên chạy

| PID | Thời gian trong file | Bản/schema | Kết quả |
| --- | --- | --- | --- |
| 10376 | 20:48:32–21:24:51 ngày 16/11 | V3 | 5 cảnh báo ingest, đều HTTP 200; dừng graceful |
| 20332 | 23:16:56 ngày 16/11–06:38:45 ngày 17/11 | V4 | 134 cảnh báo ingest: 133 HTTP 200, 1 HTTP 503 |

Phiên 20332 sẵn sàng lúc 23:17:14; khoảng quan sát sau đó là 7 giờ 21 phút
31 giây. Không thấy lần khởi động lại hoặc dừng tiếp theo trong phần log
được cung cấp. Không cộng khoảng không chạy giữa hai phiên thành uptime.

V4 được áp dụng lúc 23:17:04.661: `Successfully applied 1 migration ... now
at version v4`. Backend đang dùng schema biên nhận mới; log không chứa
firmwareVersion nên không xác minh được bản firmware đã nạp từ file này.

## Phạm vi thống kê

Theo `IngestDiagnostics.java`, request lỗi hoặc tổng thời gian từ 2.000 ms
được ghi WARN; request thành công nhanh hơn được ghi DEBUG. File cung cấp
không có các dòng ingest DEBUG. Vì vậy:

- 134 là số request ingest được ghi cảnh báo trong phiên mới, không phải
  tổng số request ESP đã gửi trong hơn 7 giờ.
- Không tính tỷ lệ lỗi 1/134 thành tỷ lệ lỗi toàn hệ thống, không tính tốc
  độ gửi bằng các dòng WARN và không suy ra khoảng im log là mất kết nối.
- Các trung vị/P95 bên dưới chỉ mô tả nhóm request được ghi trong file.

## Độ trễ chính nằm ở đâu?

133 request HTTP 200 gồm 129 lượt đi qua đường xử lý mẫu và 4 lượt trả
`DUPLICATE_ACK`. Cả 133 đều mất ít nhất 2 giây; 104 lượt dưới 3 giây,
18 lượt từ 3 đến dưới 10 giây, 7 lượt từ 10 đến dưới 20 giây và 4 lượt
từ 20 giây trở lên.

Tổng thời gian của 134 dòng cảnh báo là 668.656 ms; riêng
`READ_BODY_OR_DISPATCH` cộng lại 642.987 ms, tức **96,16%**. Trong 131/133
lượt HTTP 200, bước này chiếm ít nhất 80% tổng thời gian.

Với 129 lượt HTTP 200 đi qua đường xử lý mẫu:

| Chỉ số | Trung vị | P95 | Lớn nhất |
| --- | ---: | ---: | ---: |
| Tổng request | 2.669 ms | 17.370 ms | 17.774 ms |
| Phần sau READ_BODY_OR_DISPATCH | 172 ms | 244 ms | 2.087 ms |
| Cộng các phase SQL | 98 ms | 154 ms | 942 ms |
| FIREBASE_WRITE | 66 ms | 131 ms | 1.966 ms |

P95 tính theo phần tử chỉ số floor(n × 0,95), trên mảng tăng dần. Tổng phase
có thể lệch tổng request vài ms do làm tròn từng phase và chi phí đo.
`SQL_COMMIT_AND_EVENTS` bao gồm cả phát sự kiện, không chỉ thực thi SQL.

SQL 942 ms là request đầu lúc 23:18:01 đã được phân tích trước. Bỏ request
đầu, tổng các phase SQL lớn nhất ở nhóm này chỉ 179 ms. Dòng đầu có thể
chịu chi phí khởi tạo; log không đủ để xác định riêng từng chi phí đó.

`READ_BODY_OR_DISPATCH` được đo từ khi vào filter đến đầu
`TelemetryService.accept()`. Nó bao gồm chuỗi filter còn lại, điều phối
Spring, đọc/parse JSON và validation; không phải phép đo thuần Wi-Fi hoặc
thuần đọc socket. Nó cũng không đo mọi thời gian trước khi request vào
filter, như toàn bộ quá trình kết nối TCP. Bằng chứng hiện có khoanh vùng
được **trước logic ingest**, chưa tách được mạng khỏi xử lý trong giai đoạn này.

## Bốn request kéo dài khoảng 37 giây

| Thời gian kết thúc ngày 17/11 | rid | Tổng | READ_BODY_OR_DISPATCH |
| --- | --- | ---: | ---: |
| 01:24:51.898 | 4682e485-00000aaa | 37.286 ms | 37.251 ms |
| 01:32:50.483 | 4682e485-00000b51 | 37.271 ms | 37.253 ms |
| 01:40:49.111 | 4682e485-00000bf8 | 37.516 ms | 37.486 ms |
| 03:02:08.733 | 4682e485-000012d2 | 37.250 ms | 37.221 ms |

Cả bốn kết thúc HTTP 200 tại `DUPLICATE_ACK`, không có FIREBASE_WRITE hoặc
SQL_CLAIM trong lượt đó. Đối chiếu code: biên nhận cùng mã/hash đã hoàn tất
nên backend trả ACK gốc, không ghi lại Firebase, không cập nhật lastSeen
hoặc phát Accepted lần hai. Cơ chế chống trùng thực sự được sử dụng.

37 giây phía server không chứng minh ESP đã chờ hoặc nhận được phản hồi
đó; firmware hiện có deadline phản hồi 20 giây. Request có thể còn được
server xử lý trong khi phía ESP đã hết hạn và thử lại. Cần log ESP cùng rid
và dấu thời gian socket để xác minh diễn biến. Log backend không ghi sampleId
nên không ghép được chắc chắn từng mẫu giữa các request khác rid.

## Sự cố backend–Firebase lúc 02:21:44

Chuỗi sự kiện ngày 17/11:

1. 02:21:44.684: `com.google.firebase.database.connection.WebsocketConnection`
   báo `java.net.SocketException: Connection reset`.
2. 02:21:44.740 và .743: transaction latest và history bị hủy do
   `network disconnect`.
3. 02:21:44.761: request `4682e485-00000f8d` trả HTTP **503**, tổng 345 ms,
   `failure=FIREBASE_ACK_FAILED`, phase Firebase 116 ms.
4. 02:25:08.587: đã có request khác HTTP 200 với Firebase 70 ms.

Đây là WebSocket **Admin SDK backend → Firebase**, không phải WebSocket
trình duyệt → backend. Hai cảnh báo transaction thuộc cùng một sự cố, không
phải hai lần độc lập mất mạng. Lần này là lỗi disconnect, không phải chờ hết
ngân sách ACK 8 giây.

Hệ thống đã ghi Firebase thành công trở lại chậm nhất lúc 02:25:08. Không
thể kết luận downtime kéo dài đến lúc đó vì các lượt thành công nhanh không
xuất hiện trong file. Không có cảnh báo offline mới quanh sự cố này. Cũng
không xác minh được chính mẫu gặp 503 đã retry thành công hay chưa.

## Các đợt cảnh báo mất liên lạc

| Phiên | Phát hiện không có mẫu được chấp nhận ≥60 giây | Ghi nhận phục hồi | Khoảng từ phát hiện đến đóng đợt |
| --- | --- | --- | ---: |
| V3 | 16/11 20:49:54.956 | 20:51:16.765 | 81,809 giây |
| V4 | 16/11 23:23:14.078 | 23:24:34.222 | 80,144 giây |
| V4 | 16/11 23:28:26.160 | 23:28:38.245 | 12,085 giây |

Các khoảng trên không phải toàn bộ thời gian mất dữ liệu; lúc mở cảnh báo
đã vượt ngưỡng 60 giây. `ConnectionAlertEngine` dựa trên SQL lastSeen của
mẫu đã được chấp nhận, không truy vấn trạng thái radio ESP. Gửi trùng không
làm mới lastSeen theo cơ chế mới. Các nguyên nhân như ESP đang nạp/reset,
Wi-Fi chập chờn, API không tới được hoặc mẫu bị từ chối đều có thể gây cùng
biểu hiện. File này không xác nhận nguyên nhân của hai đợt V4.

Sau 23:28:38 không thấy thêm đợt offline trong phần log được cung cấp;
điều này không loại trừ các đoạn dữ liệu chậm ngắn hơn ngưỡng 60 giây.

## Cảnh báo Flyway và những điều chưa thấy

SQL Server báo phiên bản 17.0, Flyway trong bản đang chạy nói chỉ kiểm thử
hỗ trợ đến 16.0. Đây là cảnh báo tương thích; cùng log xác nhận validate và
migration V4 thành công. Không có bằng chứng nó gây độ trễ request. Nên
đánh giá bản Flyway phù hợp trong một lần nâng phụ thuộc có kiểm thử riêng.

Không thấy ingest 400/409, SAMPLE_TOO_OLD, CLOCK_AHEAD, lỗi pool SQL, deadlock,
OutOfMemory hoặc lỗi body bị cắt trong file. Đây chỉ là những sự kiện không
xuất hiện trong dữ liệu cung cấp, không phải chứng minh chúng không bao giờ
xảy ra. Không đủ thông tin để khẳng định không mất mẫu hoặc nhiệt độ chính
xác ở mọi thời điểm.

## Bước điều tra nên thực hiện tiếp

1. Bổ sung mốc đo đầu/cuối đọc body thực tế, số byte đã đọc so Content-Length,
   parse/validation và dispatch, vẫn không log body, token hoặc mật khẩu.
   Thêm sampleId sau khi parse để ghép các rid của cùng mẫu. Giữ log thống kê
   tổng request/thành công/lỗi theo khoảng để tính tỷ lệ và độ trễ toàn bộ.
2. Thu đồng thời log ESP DIAG cùng rid, reset reason, RSSI và retry sampleId.
   Khi request 17–37 giây xuất hiện, đối chiếu với dấu thời gian TCP ở máy chủ
   để phân biệt chờ byte, truyền lại gói hoặc chậm xử lý trong JVM.
3. Thực hiện phép thử có đối chứng trên cùng mạng Wi-Fi: localhost và một
   client LAN gửi JSON kích thước tương tự, song song quan sát ESP. Không
   thay nhiều cấu hình một lúc, không dùng khóa ESP thật trong log chia sẻ.
4. Firmware hiện ghi headers và body bằng hai lệnh `network.print` riêng.
   Có thể thử gom request nhỏ thành một lần ghi như một biến thử nghiệm sau
   khi có phép đo WRITE/TCP. Chưa có bằng chứng trong file để xác nhận đây
   là nguyên nhân hoặc tự động thay chế độ Wi-Fi/TCP.

Không nên chỉ tăng timeout hoặc nâng ngưỡng WARN để coi lỗi đã hết: các thay
đổi đó không xử lý nguồn gốc độ trễ và còn có thể làm mẫu chậm hơn. Ưu tiên
đo chính xác giai đoạn đang chiếm 96% thời gian trước khi tối ưu SQL/Firebase.

Số liệu máy đọc được lưu tại `.build/backend-hours-log-analysis.json`.
