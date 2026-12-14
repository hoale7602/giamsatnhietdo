# Báo cáo gửi lại và thời gian số đo — 16/11/2026

Đây là kết quả rà soát **trước bản sửa firmware 1.3.3**. Các sửa đã triển khai
và hướng dẫn cập nhật được mô tả tại [SAMPLE-INTEGRITY.md](SAMPLE-INTEGRITY.md).

Phạm vi: mã nguồn firmware 1.3.2 và backend/giao diện hiện tại. Đọc luồng
thực thi và chạy 6 tình huống cô lập bằng các lớp production đã biên dịch.
Firebase SDK, SQL/auth và event bus bên ngoài được giả lập; không gửi mẫu
vào production, không nạp board, không thay thuật toán gửi/lưu trong đợt này.

## Kết luận

1. ESP có thử gửi tiếp sau lỗi, nhưng **không giữ từng mẫu lỗi để gửi lại
   nguyên mẫu**. Mỗi lần thử tiếp lấy mẫu mới nhất từ bộ đệm một phần tử.
   Không bảo đảm có đủ toàn bộ lịch sử khi mất mạng hoặc API bị chậm.
2. `sampledAt` của mẫu trong request không bị đổi thành giờ gửi/nhận lại.
   Backend giữ trường này và thêm `receivedAt` riêng. Biểu đồ dùng sampledAt.
3. Timestamp hiện được tạo khi đóng gói mẫu đưa vào hàng đợi, không chốt
   ngay lúc đọc xong DS18B20. Độ chính xác còn phụ thuộc chu kỳ đọc và đồng hồ
   ESP/server; đây không phải timestamp phần cứng của cảm biến.
4. **Chống request đến muộn chưa đầy đủ:** mẫu cũ còn trong cửa sổ hợp lệ
   30 giây có thể ghi đè latest; cùng mẫu được chấp nhận nhiều lần; đảo thứ
   tự qua ranh giới phút có thể thay điểm history. Đã tái hiện bằng giả lập,
   chưa có bằng chứng rằng mọi hiện tượng này đã xảy ra trên dữ liệu thật.

## ESP xử lý thế nào khi gửi lỗi?

Trong `ESP32_OLED_Test/CloudTelemetry.h`:

- `begin()` tạo `xQueueCreate(1, sizeof(Sample))`.
- `update()` tạo mẫu khoảng mỗi 2 giây và dùng `xQueueOverwrite`: mẫu chờ
  mới thay thế mẫu chờ cũ. Vòng đo/OLED vẫn hoạt động khi worker HTTP đang chờ.
- Worker lấy mẫu ra bằng `xQueueReceive`, serialize và gửi. Trong lúc request
  chạy, body/sampledAt đó không bị sửa bởi các mẫu mới đang được đo.
- Nếu thất bại, không đưa mẫu đó trở lại queue. Sau khoảng đợi 2, 4, 8, 16,
  32 rồi tối đa 60 giây, worker lấy mẫu đang mới nhất. Khoảng đợi này tính
  sau khi request lỗi kết thúc; thời gian connect/read timeout tính riêng.
- Các mẫu trong khoảng chờ bị ghi đè; không có hàng đợi lịch sử offline.
  Thành công thì backoff trở về 2 giây.

Ví dụ minh họa khi TCP connect mất 5 giây rồi thất bại:

| Thời điểm | Hoạt động |
| --- | --- |
| 10:00:00 | Mẫu A được đưa vào lần gửi đầu. |
| 10:00:05 | Lần gửi A báo lỗi; đợi thêm 2 giây. |
| 10:00:06 | Mẫu mới nhất B thay các mẫu chờ trước đó. |
| Khoảng 10:00:07 | Lần thử tiếp lấy B, mang sampledAt 10:00:06. A không được giữ để gửi bù. |

Chữ `retry latest reading` có nghĩa thử gửi số đo mới nhất. Nó không cam kết
gửi lại đúng dữ liệu của lần lỗi. Nếu lỗi là mất phản hồi HTTP, lần gửi A có
thể đã được backend lưu; chỉ từ HTTP timeout ở ESP không biết chắc A đã mất.

## Các mốc thời gian

| Trường | Nguồn và cách dùng |
| --- | --- |
| `sampledAt` | ESP gọi gettimeofday khi tạo Sample đưa vào queue. Giữ nguyên trong request; lưu Firebase và đặt điểm biểu đồ theo trường này. |
| `receivedAt` | Backend lấy System.currentTimeMillis sau xác thực, khi kiểm tra request và trước lúc chờ Firebase/ghi SQL. Đây không phải thời điểm TCP mở hay thời điểm lưu xong. |
| `lastSeenAt` | Cập nhật cùng giá trị receivedAt, nhưng chỉ sau khi lưu Firebase và giao dịch SQL thành công. Dùng theo dõi độ mới của lần nhận dữ liệu. |
| `rid` | Mã lần request HTTP để đối chiếu log. Hiện không phải mã cố định của một mẫu đo và không dùng chống trùng. |

Các timestamp là epoch milliseconds; giao diện đổi sang UTC+7 để đọc.
Backend từ chối mẫu cũ hơn 30 giây hoặc có thời gian ở tương lai quá 5 giây so với
giờ server, trả 400. Mẫu đến chậm nhưng vẫn trong cửa sổ đó có thể được nhận.
Do vậy, nếu sau này cần gửi bù nhiều phút thì phải thiết kế luồng lịch sử
riêng; API nhận số đo trực tiếp hiện tại không hỗ trợ việc đó.

**Điểm cần lưu ý trên giao diện:** dòng tuổi cập nhật và trạng thái kết nối
dùng receivedAt/lastSeenAt. Một mẫu đo cách đây 20 giây nhưng vừa được backend
nhận có thể hiện Vừa cập nhật. Điều này đúng theo giờ nhận, nhưng không có
nghĩa cảm biến vừa đo ở thời điểm đó. Biểu đồ vẫn đặt mẫu ở sampledAt cũ.

## Kết quả 6 tình huống kiểm chứng

Harness: `.build/retry-time-review/RetryTimeProbe.java`.
Kết quả máy đọc được: `.build/retry-time-review/results.json`.

| Tình huống | Kết quả quan sát |
| --- | --- |
| Mẫu đến muộn khoảng 15 giây | Backend nhận, lưu nguyên sampledAt; receivedAt muộn hơn khoảng 15 giây. |
| Nhận mẫu mới rồi nhận mẫu cũ hơn 6 giây, cả hai còn hạn | Mẫu cũ ghi đè latest. Thiếu điều kiện chỉ cập nhật latest bằng mẫu mới hơn. |
| Mẫu cũ hơn 31 giây | Trả 400; không phát thêm Accepted. |
| Mẫu có giờ vượt xa tương lai | Trả 400. Giới hạn trong code là +5 giây. |
| Gửi cùng sampledAt hai lần | Service phát hai Accepted; AlertWindow đang hoạt động chỉ giữ một mẫu vì có kiểm tra sampledAt không tăng. Toàn pipeline chưa có idempotency. |
| Thứ tự phút 1 → phút 2 → phút 1 → phút 2 | Điểm history phút 2 có thể bị thay bằng mẫu khác trong phút đó. |

History chọn khóa từ `sampledAt / 60000`, không chọn phút theo giờ nhận.
Nhưng cache hiện chỉ nhớ **phút ghi gần nhất**, không phải toàn bộ phút đã
ghi. Khi bị đảo phút, nó coi phút đã ghi trước đó là phút cần ghi lại. Đây
là thay đổi điểm/nhiệt độ trong cùng phút, không phải đổi timestamp thành
giờ nhận. Cache cũng nằm trong RAM, không phải cơ chế giữ điểm đầu xuyên
mọi lần backend restart.

Đối với mẫu cũ ghi đè latest, frontend hiện chọn số đo theo receivedAt. Mẫu
cũ đến sau thường có receivedAt mới hơn nên vẫn có thể được hiển thị như
số đo hiện tại. Cơ chế chống trùng/muộn trong AlertWindow không bảo vệ được
latest hoặc toàn bộ history. Sau khi cửa sổ được reset/restart cũng không
nên coi bộ lọc trong RAM là chống trùng bền vững.

## Đề xuất sửa theo ưu tiên

1. **Bảo vệ latest:** chỉ cập nhật bằng mẫu có thời điểm/phiên/thứ tự mới
   hơn; bảo vệ cả lúc request chạy đồng thời. Giao diện chọn nhiệt độ mới
   nhất theo thứ tự số đo, giữ giờ nhận riêng để theo dõi kết nối.
2. **Mã mẫu ổn định:** thêm bootId + sampleSequence, phân biệt với rid của
   mỗi lần HTTP. Nếu thử lại cùng mẫu thì giữ mã và sampledAt; backend xử lý
   trùng một cách an toàn.
3. **Timestamp khi đọc cảm biến:** chốt giờ cùng kết quả đọc DS18B20 rồi
   truyền nguyên cặp giá trị/thời gian sang worker; không gắn giờ mới cho
   nhiệt độ cache khi tạo gói gửi.
4. **Giữ lịch sử theo quy tắc rõ ràng:** không thay điểm đã chọn chỉ vì
   request đảo thứ tự qua phút hoặc backend restart.
5. **Nếu cần đủ lịch sử:** thêm hàng đợi giới hạn và luồng gửi bù riêng.
   Mẫu gửi bù giữ timestamp gốc, không làm mới trạng thái online hoặc kích
   hoạt cảnh báo thời gian thực như mẫu vừa đo. Cần xác định rõ độ dài bộ
   đệm và mức chấp nhận mất dữ liệu khi mất nguồn.

Kết quả rà soát này không xác nhận các bảo vệ đề xuất đã được triển khai.
Không thay JAR production, firmware, timeout nhận mẫu hoặc dữ liệu Firebase.
