# Mã mẫu, gửi lại và thời gian đo — firmware 1.3.3

Bản này xử lý các thiếu sót trong [báo cáo rà soát](RETRY-TIMESTAMP-REVIEW.md):
giữ nguyên danh tính/thời gian của mẫu đang gửi lại, chống trùng, bảo vệ
latest và chọn lịch sử theo thời gian đo khi request đến sai thứ tự.

## ESP gửi gì và gửi lại thế nào?

- Mỗi lần khởi động tạo một `bootId` ngẫu nhiên 32 ký tự hex. Mỗi lần đọc
  xong DS18B20 tăng `sampleSequence` và chốt `sampledAt` bằng đồng hồ ESP.
  Khi kiểm tra cảm biến thất bại, tạo mẫu lỗi tại thời điểm kiểm tra đó.
- `sampleId` phía server là `bootId-sampleSequence`, trong phạm vi deviceId.
  `rid` tiếp tục là mã mỗi lần HTTP để đối chiếu log; một mẫu thử gửi nhiều
  lần có cùng sampleId nhưng các rid khác nhau.
- Worker giữ **một mẫu đang chờ ACK**, còn queue giữ **mẫu mới nhất tiếp theo**.
  Khi lỗi mạng/503 hoặc ACK không khớp, lần thử tiếp giữ nguyên bootId, số thứ
  tự, sampledAt và giá trị của mẫu đang chờ. Không gắn giờ mới cho mẫu cũ.
- Chỉ bỏ mẫu chờ khi có HTTP 200 với đúng deviceId, bootId, sampleSequence
  và sampledAt, hoặc bị từ chối vĩnh viễn bằng 400/409. Khi 400/409, log nói
  rõ bỏ mẫu, không sửa timestamp; sau đó lấy mẫu mới nhất.
- Khoảng đợi retry là 2, 4, 8, 16, 32, tối đa 60 giây, tính sau lúc lần gửi
  kết thúc. Timeout connect/response hiện tại giữ nguyên.
- Mẫu chưa đồng bộ giờ hợp lệ bị bỏ để chờ lần đọc cảm biến mới. Không tạo
  mẫu mới từ nhiệt độ cache chỉ vì vòng lặp chạy hoặc cần gửi lại.

Đây không phải hàng đợi lưu toàn bộ lịch sử offline. Các mẫu trung gian vẫn
có thể bị thay trong queue; hai mẫu đang giữ ở RAM mất khi reset/mất nguồn.
Việc này không sửa lỗi nguồn hoặc bảo đảm Wi-Fi không mất gói.

## Backend xử lý trùng và đến muộn

SQL Server có migration **V4**: hai cột thứ tự mẫu trên devices và bảng
`telemetry_receipts`. Bảng chỉ lưu mã mẫu, timestamp, hash dữ liệu và trạng
thái xử lý; nhiệt độ vẫn ở Firebase. Biên nhận giữ khoảng 24 giờ, dọn tối đa
2000 dòng mỗi phút để giới hạn chi phí dọn dữ liệu.

1. Xác thực thiết bị và kiểm tra ID/dữ liệu.
2. Nếu đã có biên nhận hoàn tất với cùng ID và hash: trả ACK gốc, kể cả mẫu
   đã quá 30 giây; không ghi Firebase lại, không làm mới lastSeen và không
   phát lại Accepted/cảnh báo. Cùng ID nhưng khác dữ liệu trả **409**.
3. Nếu mẫu chưa hoàn tất, vẫn áp dụng giới hạn tuổi 30 giây và tương lai
   tối đa 5 giây. Claim metadata được commit trong giao dịch SQL ngắn trước
   khi gọi Firebase, tránh hai request cùng ID nhưng khác dữ liệu đi qua.
4. Firebase chạy transaction riêng ở latest và history/phút, cùng một ngân
   sách chờ ACK 8 giây. Latest chỉ nhận timestamp lớn hơn. History chọn mẫu
   hợp lệ có sampledAt nhỏ nhất trong phút đó. Cùng timestamp giữ điểm cũ.
5. Sau ACK Firebase, khóa hàng device trong giao dịch SQL ngắn, kiểm tra lại
   quyền và biên nhận. Chỉ mẫu mới hơn cursor SQL và đang là latest được
   cập nhật metadata/lastSeen và phát Accepted. Mẫu đến muộn có thể góp vào
   lịch sử nhưng không đẩy lùi nhiệt độ hiện tại hoặc kích hoạt live alarm.

Firebase transaction đọc lại trạng thái thực khi bị xung đột; không dựa vào
cache phút trong RAM. Nhờ vậy nhiều request hoặc backend khởi động lại vẫn
giữ quy tắc latest tăng và history lấy điểm đầu theo thời gian đo.
Tham khảo [transaction của Firebase Admin](https://firebase.google.com/docs/database/admin/save-data).

Kể cả không thay giá trị, transaction vẫn phải nhận ACK server. Không coi
abort dựa vào cache local là xác nhận đã lưu. Nếu SDK còn chờ mạng, request
cùng mẫu dùng chung kết quả đang chờ; một mẫu khác trả 503 thay vì xếp thêm
vô hạn ghi SDK cho cùng ESP. Sau khi ACK/lỗi hoàn tất, lượt mới được xử lý.

Firebase và SQL không tạo thành một giao dịch phân tán. Nếu Firebase ghi
xong nhưng SQL lỗi, request vẫn lỗi và biên nhận còn pending. Retry còn hạn
sẽ hoàn tất an toàn. Nếu chưa hoàn tất mà đã quá hạn 30 giây, trả 400 và
không biến mẫu đó thành mẫu thời gian thực mới. Dữ liệu có thể đã ở Firebase.
Sau khi biên nhận hết thời gian lưu, mẫu cũ không còn được ACK qua cơ chế
chống trùng nhưng vẫn bị chặn bởi giới hạn tuổi, không được ghi mới lại.

## Các mốc thời gian trên web

| Mốc | Ý nghĩa |
| --- | --- |
| sampledAt | Thời điểm đọc xong cảm biến; giữ nguyên qua mọi lần gửi cùng mẫu. Biểu đồ dùng mốc này. |
| receivedAt | Thời điểm claim đầu tiên trên backend; ACK lại giữ cùng mốc để không làm mẫu cũ có vẻ vừa được nhận lần đầu. |
| lastSeenAt | Cập nhật một lần khi mẫu mới hoàn tất, không lùi khi request khác kết thúc muộn và không tăng do phát lại mẫu trùng. |

Web chọn latest theo sampledAt, không theo thứ tự nhận HTTP/WebSocket. Mẫu
cũ tới sau không ghi đè nhiệt độ mới hoặc làm mới thời gian kết nối ở client.
Dashboard và chi tiết tách giờ đo với giờ nhận; nhiệt độ đã đo quá 10 giây
được làm mờ và không tính vào trung bình hiện tại dù vừa mới nhận. Ba mức
kết nối theo lastSeen vẫn giữ như [CONNECTION-STATUS.md](CONNECTION-STATUS.md).

## Cập nhật theo đúng thứ tự

**Cập nhật backend trước**, rồi nạp firmware 1.3.3. Backend mới vẫn nhận
firmware cũ bằng mã legacy từ sampledAt; firmware mới kiểm tra ACK có ID nên
không dùng backend cũ để xác nhận mẫu.

Dừng backend bằng Ctrl+C, chờ dừng rồi chạy:

```powershell
Set-Location 'G:\IOT\CamBienNhietDo'
Copy-Item '.\.build\sample-integrity-backend\temperature-monitor-1.0.0.jar' '.\backend\target\temperature-monitor-1.0.0.jar'
powershell -NoProfile -ExecutionPolicy RemoteSigned -File '.\scripts\start-local.ps1'
```

Flyway tự chạy V4 trên cơ sở dữ liệu hiện có khi khởi động. Sau khi backend
khởi động thành công, nạp `ESP32_OLED_Test/ESP32_OLED_Test.ino` như trước:
ESP32 Dev Module, Flash 4 MB, **No OTA (2MB APP/2MB SPIFFS)**,
**Erase All Flash Before Sketch Upload = Disabled**. Giữ cấu hình Wi-Fi,
API và danh tính thiết bị. Đóng Serial Monitor và các công cụ đang giữ COM
trước khi Upload; nạp xong mở Serial Monitor 115200 để xác nhận Firmware 1.3.3.
Nhấn Ctrl+F5 trên web.

Log retry mới có dạng `retry same sample seq=... sampledAt=...`. Khi lỗi
quá hạn có dòng `discard without changing timestamp`. Log SAMPLE có boot,
seq và sampledAt; log DIAG có rid của từng lần HTTP. Không in khóa thiết bị.

## Phạm vi kiểm tra

Các tests mô phỏng ACK mất/chậm, hai giao dịch Firebase chưa ACK, cache local
rỗng, hoàn tất SDK sau HTTP timeout, request đồng thời, cùng ID khác payload,
đảo thứ tự phút, tạo lại store, SQL ghi lỗi, mẫu hết hạn và boot mới đặt lại
sequence. Test dùng H2 và Firebase/Telegram giả lập; firmware có build kiểm
tra, chưa tự nạp hoặc xác nhận GATT/radio trên board thật.

- Backend: **76 tests PASS**; Angular: **60 tests PASS**, production build PASS.
- Firmware 1.3.3: compile PASS, sketch 2.006.749/2.097.152 byte (95%),
  static RAM 77.880 byte, phân vùng No OTA.
- Chrome headless: 5 trường hợp gồm Full HD, TV 4K, điện thoại, chi tiết ESP
  và quản trị thiết bị; không có lỗi JavaScript hoặc tràn ngang toàn trang.
  Số đo cũ được làm mờ, tách giờ đo/nhận và loại khỏi trung bình hiện tại.
- JAR chứa đúng 20 asset từ production build và đủ 4 migration SQL.

Artifact và SHA-256 tại `.build/sample-integrity-release.json`. Chưa thay
JAR đang chạy, chưa restart dịch vụ, chưa chạy V4 trên SQL Server thật hoặc
nạp ESP. ACK xác nhận đã xử lý theo chính sách latest/lịch sử theo phút;
không có nghĩa mọi mẫu thô đều được giữ vĩnh viễn.

Ảnh dùng dữ liệu giả lập: [dashboard TV 4K](screenshots/sample-integrity-4k.png),
[giờ đo và giờ nhận](screenshots/sample-integrity-detail.png).
