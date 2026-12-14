# Rà soát firmware ESP32 ThermoLink 1.5.10

**13/12/2026 · UTC+7 · ESP32 Dev Module · Wi‑Fi, MQTT/TLS và HTTP/TCP**

**Kết luận — Chưa đạt tiêu chí giám sát liên tục của dự án.** Trong 5 cửa sổ có dữ liệu, SQL ghi nhận **10 khoảng cách giữa hai mẫu live vượt 30 giây**, dài nhất **72,435 giây**. Chín khoảng có mã lần khởi động khác nhau ở hai đầu. Một khoảng 41,125 giây xảy ra trong cùng lần chạy. Cần ưu tiên điều tra nguyên nhân reset, sửa chính sách phục hồi và bảo vệ đường HTTP trước khi triển khai rộng.

**Chưa xác định được nguyên nhân duy nhất.** Có bằng chứng về gián đoạn live và một đợt quá tải hàng đợi API. Thiếu Serial tháng 12 đồng thời với log AP, broker và TCP để xác định từng lần mất điện, reset do phần mềm, mất Wi‑Fi, lỗi bắt tay TCP hay chậm ACK. Không có căn cứ kết luận router, nguồn hoặc broker gây ra cả 10 khoảng trống.

### Năm việc cần xử lý trước

| Mã | Rủi ro chính | Căn cứ mạnh nhất |
|---|---|---|
| P1-01 | Máy chủ im lặng có thể kéo theo reboot ESP dù STA đã nhận lại IP | Chính sách C++ cho phép reboot 6 giây sau GOT_IP trong kịch bản thử |
| P1-02 | Khóa thiết bị đi qua HTTP ngay cả khi chọn MQTT/TLS | Mã tạo request và log khởi động có gửi HTTP |
| P1-03 | MQTT có thể không tự nối lại sau khi sửa chứng chỉ hoặc quyền trên broker | Điều kiện tạo lại client trong worker và cấu hình SDK |
| P1-04 | OLED không hoạt động có thể ngăn ESP khởi động toàn bộ chức năng đo và gửi | Hai lệnh thoát sớm trong setup |
| P1-05 | Giờ cũ nhưng từ năm 2024 trở đi khiến API từ chối số đo liên tục khi NTP không khả dụng | Đối chiếu điều kiện đồng bộ ESP với quy tắc thời gian backend |

Mục 1 trình bày bằng chứng, mục 2 và 3 phân tích 15 phát hiện, mục 4 hướng dẫn đọc log, mục 5 và 6 ghi kế hoạch nghiệm thu và cách kiểm tra lại.

## 1. Dữ liệu thực tế

Thiết bị đối chiếu có ID rút gọn `de04…7e9f`. Bảng `devices` ghi lần cuối dùng **1.5.10 / MQTT / WIFI**. Mốc live cuối tại thời điểm kiểm tra là **22:03:02.882 ngày 11/12**. Không có biên nhận mới hơn trong cơ sở dữ liệu được kiểm tra. Không biết hệ thống có được bật sau mốc đó hay không. Phiên bản và giao thức gần nhất không chứng minh tất cả bản tin trước đó dùng cùng phiên bản hay cùng đường truyền.

| Ngày tháng 12 | Từ live đầu đến live cuối | Live | Boot ID khác nhau | Khoảng >10 s | Khoảng >30 s | Lớn nhất (s) | Phút có lịch sử / phút trọn vẹn |
|---|---|---:|---:|---:|---:|---:|---:|
| 04 | 19:30:33 – 20:13:39 | 482 | 3 | 10 | 2 | 72,435 | Ngoài kỳ lưu hiện có |
| 05 | 19:36:41 – 21:52:47 | 1.558 | 5 | 22 | 3 | 35,400 | 135/135 |
| 07 | 19:44:38 – 20:26:08 | 466 | 3 | 5 | 2 | 47,872 | 41/41 |
| 08 | 19:57:21 – 22:12:11 | 1.555 | 3 | 14 | 3 | 57,627 | 134/134 |
| 11 | 20:21:05 – 22:03:02 | 1.205 | 1 | 3 | 0 | 24,415 | 101/101 |
| **Tổng** | **5 cửa sổ** | **5.266** | | **54** | **10** | **72,435** | **411/411 kiểm tra được** |

Đọc 5.664 biên nhận của một thiết bị, gồm 5.266 live, 398 đã hoàn tất nhưng không cập nhật live và 0 chưa hoàn tất. Không mặc định cả 398 đều là gửi bù. Dùng `LAG(received_at)` trên `completed=1 AND accepted_live=1` theo ngày, bao gồm khoảng qua reboot, bỏ khoảng qua ngày và thời gian trước/sau cửa sổ. Kết quả đo khoảng cách máy chủ tiếp nhận, không đo thời gian khứ hồi TCP hay tỷ lệ mất gói. Chênh lệch `received_at − sampled_at` có lúc âm đến −1.165 ms nên cũng không dùng làm độ trễ mạng.

Lịch sử được đếm theo phút đo đầy đủ tại thời điểm truy vấn. Điểm cũ nhất còn trong `telemetry_history` thuộc 19:36 ngày 05/12. Dữ liệu ngày 04/12 không đủ để kết luận mất lịch sử. Backend tỉa lịch sử sau 7 ngày và biên nhận sau 8 ngày, xem [TelemetryService.java](../../backend/src/main/java/vn/iot/thermo/TelemetryService.java#L187) và [TelemetryReceipts.java](../../backend/src/main/java/vn/iot/thermo/TelemetryReceipts.java#L23). Có đủ một điểm mỗi phút vẫn có thể kèm gián đoạn dashboard, cảnh báo hoặc mất mẫu 5 giây.

### Toàn bộ 10 khoảng vượt ngưỡng

| Ngày | Hai mốc tiếp nhận liên tiếp | Giây | Đổi boot ID | Số thứ tự mẫu sau khoảng trống |
|---|---|---:|---|---:|
| 04/12 | 19:33:21.241 → 19:34:33.676 | 72,435 | Có | 21 |
| 04/12 | 20:07:42.109 → 20:08:12.742 | 30,633 | Có | 2 |
| 05/12 | 20:01:18.872 → 20:01:54.272 | 35,400 | Có | 2 |
| 05/12 | 21:36:21.279 → 21:36:56.118 | 34,839 | Có | 2 |
| 05/12 | 21:52:06.166 → 21:52:40.641 | 34,475 | Có | 2 |
| 07/12 | 19:52:30.419 → 19:53:18.291 | 47,872 | Có | 11 |
| 07/12 | 19:59:49.143 → 20:00:26.490 | 37,347 | Có | 4 |
| 08/12 | 20:19:58.317 → 20:20:52.035 | 53,718 | Có | 11 |
| 08/12 | 20:56:55.241 → 20:57:36.366 | 41,125 | **Không** | 1.106 |
| 08/12 | 20:57:50.063 → 20:58:47.690 | 57,627 | Có | 11 |

Không có biên nhận khác nằm giữa hai đầu của từng khoảng. Boot ID được sinh trong [CloudTelemetry.h, dòng 1199–1203](../../ESP32_OLED_Test/CloudTelemetry.h#L1199). Thay đổi ID cho thấy khởi tạo phiên mới. Cần `resetReason` và log ngay trước reset mới phân biệt được nguồn, watchdog, thao tác thủ công hay chính sách tự reboot. Hai khoảng gần nhau tối 08/12 là trường hợp nên ưu tiên đối chiếu nếu còn log ngoài dự án.

### Bằng chứng MQTT và TCP

- Năm file trong `logs/temperature-monitor.log*` có **453** dòng `MQTT ACK rid=…` được ghi, đều `code=200 queued=true`. Backend chỉ ghi định kỳ phần lớn ACK nhanh. Đây là số dòng log, không phải tổng số lần gửi hay bằng chứng ESP đã nhận ACK. Không thấy `MQTT backend session lost` trong các file này. Kết nối ESP với broker là một phiên riêng.
- **07/12, 19:44:33.044–19:44:35.644** có 470 cảnh báo `MQTT ingest unavailable` cho cùng thiết bị trong 2,600 giây, gồm 469 lần hàng đợi đầy và 1 lần quá hạn chờ. Có 414 ID khác nhau. Cả 470 ID có dạng 16 ký tự hex đúng dạng probe, khác định dạng mẫu đo `bootId-sequence`. Log từ chối không ghi loại bản tin. Không suy ra mất 470 số đo. Đợt này trùng lúc backend đăng ký nhận tin, **không trùng 10 khoảng trống**. Nguồn là `logs/temperature-monitor.log.2026-12-07.0.gz`, dòng 36–521 sau giải nén.
- Lần thử USB ngày 28/11 trên 1.5.10 ghi ACK đầu sau GOT_IP qua **HTTP** trong 1,140 và 2,844 giây. Từ lúc ra lệnh là 5,625 và 7,000 giây. Log có TCP abort, errno 113 ngay sau lệnh chủ động ngắt STA và một lượt hủy client mất 5.045 ms. Đây là lỗi trong phép thử chủ động, không chứng minh TCP tự rớt. Xem [cycles.jsonl](../../.build/wifi-reboot-1.5.10/wifi-smoke/cycles.jsonl) và [serial.log, dòng 66–84](../../.build/wifi-reboot-1.5.10/wifi-smoke/serial.log#L66).
- [fault-result.json](../../.build/wifi-reboot-1.5.10/fault-result.json) ghi danh sách firewall rỗng, không ghi nhận reset theo chính sách và không có ACK sau mốc nhả lỗi trong cửa sổ. Không tính lượt này là bằng chứng phục hồi khi chặn mạng. Các sự cố dài trên 1.5.7 trong báo cáo cũ được tách khỏi thống kê trên.

## 2. Các lỗi cần ưu tiên

**P1** có thể làm dừng truyền, gây reset, mất dữ liệu hoặc lộ thông tin xác thực. **P2** làm chậm phục hồi, giảm độ tin cậy hoặc gây chẩn đoán sai. Mức ưu tiên dựa trên hậu quả và điều kiện kích hoạt. Các kết quả mô phỏng dưới đây dùng [policy.cpp](policy.cpp) với đúng [TelemetryHealth.h](../../ESP32_OLED_Test/TelemetryHealth.h) của dự án. Chúng xác nhận quyết định của chính sách khi có đầu vào tương ứng, không thay thế thử trên bo.

### P1-01 · Có thể khởi động lại ESP khi máy chủ ngừng phản hồi dù Wi‑Fi còn tốt

**Mã và mô phỏng.** [CloudTelemetry.h 787–895](../../ESP32_OLED_Test/CloudTelemetry.h#L787), [TelemetryHealth.h 103–125](../../ESP32_OLED_Test/TelemetryHealth.h#L103) và [276–289](../../ESP32_OLED_Test/TelemetryHealth.h#L276).

Sau một ACK mới trong lần chạy, nếu cả MQTT và HTTP cùng im lặng 12 giây và có hai lỗi HTTP, ESP có thể ép STA kết nối lại. Broker và API thường dùng cùng một máy. Chỉ cần máy này ngừng trả lời cũng có thể thỏa điều kiện. Khi có IP trở lại, bộ đếm HTTP được xóa nhưng thời điểm có phản hồi cuối vẫn cũ. Nhánh reboot dùng `transportSilent()`, bỏ qua khoảng chờ sau GOT_IP trong `linkSilent()`.

| Thời điểm giả lập | Trạng thái đầu vào và quyết định |
|---|---|
| 1 s | Có IP, live ACK mới, còn quyền reboot trong NVS |
| 13 s | Im lặng 12 giây, đã có hai lỗi HTTP. Chính sách cho phép reconnect |
| 17 s | Nhận lại IP, bắt đầu đếm lỗi HTTP lại |
| 23 s | Hai lỗi HTTP mới. `linkSilent=false` nhưng `restartBoard=true` |
| 23,001 s | Thêm PUBACK. Chính sách chặn reboot ở lần kiểm tra kế tiếp nếu ESP chưa reset |

NVS giới hạn reboot và chỉ cấp lại sau chuỗi ACK mới ổn định tối thiểu 30 giây. Không phải vòng reset vô hạn trong cùng một sự cố. Tuy nhiên mỗi lần reset mất hàng đợi RAM, có thể phải đợi giờ và TLS lại. **Chưa thể gán 9 lần đổi boot ID cho cơ chế này.**

**Đề xuất** — Tách trạng thái máy chủ khỏi lỗi giao diện mạng, bắt buộc chờ đủ sau GOT_IP và có dấu hiệu lỗi liên kết độc lập trước khi reboot. Khi chỉ máy chủ im lặng, giữ STA, tăng khoảng thử có độ lệch ngẫu nhiên và giữ lưu cục bộ. Ghi nguyên nhân quyết định vào vùng bền trước reset. Kiểm tra riêng trường hợp máy chủ dừng nhưng AP và DHCP tốt.

### P1-02 · HTTP gửi khóa thiết bị không mã hóa, kể cả khi chọn MQTT/TLS

**Mã và log khởi động.** [CloudTelemetry.h 132–172](../../ESP32_OLED_Test/CloudTelemetry.h#L132), [287–342](../../ESP32_OLED_Test/CloudTelemetry.h#L287), [925–939](../../ESP32_OLED_Test/CloudTelemetry.h#L925), [1015–1027](../../ESP32_OLED_Test/CloudTelemetry.h#L1015), [ApiController.java 78–87](../../backend/src/main/java/vn/iot/thermo/ApiController.java#L78).

Firmware chỉ chấp nhận `http://`. Đăng ký mang mã ghép và `deviceSecret`. Khi đã đăng ký, kể cả yêu cầu lấy giờ, request mang `Authorization: Bearer`. Kiểm tra cùng mạng con chỉ giới hạn địa chỉ. Dữ liệu và bí mật có nguy cơ bị đọc hoặc sửa trên đường truyền. Không có bằng chứng khóa đã bị lộ. ACK khớp ID giúp chống nhầm mẫu nhưng không xác thực máy chủ HTTP.

`observeClient(false)` có thể bắt đầu tính 4 giây khi Wi‑Fi chưa có IP. Mô phỏng cho thấy HTTP đã đủ điều kiện ngay khi nhận IP sau 4,5 giây, trước lần kết nối MQTT đầu. [boot-validation.jsonl 98–120](../../.build/wifi-reboot-1.5.10/boot-validation.jsonl#L98) ghi fallback ở giây 5, TCP_NODELAY ở giây 6, hai ACK HTTP ở giây 8 và 13, ACK MQTT ở giây 19. Thấy HTTP lúc boot chưa đủ kết luận broker đã hỏng.

**Đề xuất** — Triển khai HTTPS có kiểm tra danh tính máy chủ cho đăng ký, lấy giờ, trạng thái, live và gửi bù. Tách khởi tạo thời gian khỏi việc phải gửi khóa qua HTTP. Chỉ bắt đầu tính hạn dự phòng khi có IP và đã cho MQTT một lượt kết nối. Cho phép cấu hình bắt buộc kênh mã hóa, tiếp tục lưu đệm khi không có đường an toàn. Dự trù heap cho hai phiên TLS. Đánh giá đổi khóa sau chuyển đổi. Tham chiếu [OWASP về HTTPS](https://cheatsheetseries.owasp.org/cheatsheets/REST_Security_Cheat_Sheet.html#https) và [RFC 6750, mục 5](https://datatracker.ietf.org/doc/html/rfc6750#section-5).

### P1-03 · Lỗi xác thực hoặc chứng chỉ MQTT có thể giữ thiết bị mất liên lạc dù đã sửa cấu hình máy chủ

**Mã.** [TelemetryMqtt.h 152–175 và 200–213](../../ESP32_OLED_Test/TelemetryMqtt.h#L152), [TelemetryMqttAsync.h 124–149](../../ESP32_OLED_Test/TelemetryMqttAsync.h#L124), [CloudTelemetry.h 429–434](../../ESP32_OLED_Test/CloudTelemetry.h#L429), [804–813](../../ESP32_OLED_Test/CloudTelemetry.h#L804), [941–975](../../ESP32_OLED_Test/CloudTelemetry.h#L941).

SDK tắt tự kết nối lại. Lỗi `mqtt_auth`, `mqtt_certificate` hoặc `mqtt_subscription` chặn cả tạo lại client và HTTP dự phòng. `running()` phản ánh yêu cầu chạy, có thể vẫn đúng khi kết nối đã chết. Vì thế `!mqtt.running()` cũng không khởi tạo lại. Nếu IP, Wi‑Fi và cấu hình không đổi, broker khôi phục chứng chỉ hoặc quyền cũ vẫn có thể không được ESP phát hiện. Cần phân biệt lỗi này với API trả 401/403 qua một phiên MQTT vẫn hoạt động.

**Đề xuất** — Vẫn từ chối chứng chỉ hoặc tài khoản sai. Thử TLS lại có giới hạn và báo mã lỗi, thời điểm thử tiếp theo. Phân tách trạng thái mong muốn, trạng thái task và trạng thái socket. Khi máy chủ đã sửa, yêu cầu SUBACK, probe và ACK live mà không cần reset thiết bị. Xem [Espressif về disable_auto_reconnect](https://docs.espressif.com/projects/esp-idf/en/v5.5.1/esp32/api-reference/protocols/mqtt.html).

### P1-04 · Mất OLED hoặc thiếu RAM khi khởi tạo có thể làm mất toàn bộ telemetry

**Mã.** [ESP32_OLED_Test.ino 487–538](../../ESP32_OLED_Test/ESP32_OLED_Test.ino#L487), [CloudTelemetry.h 1199–1227](../../ESP32_OLED_Test/CloudTelemetry.h#L1199), [TelemetryHealth.h 361–363](../../ESP32_OLED_Test/TelemetryHealth.h#L361).

Nếu OLED không trả lời tại 0x3C/0x3D hoặc cấp phát framebuffer thất bại, `setup()` thoát trước cảm biến, Wi‑Fi, telemetry và watchdog. `ready=false` làm vòng lặp chỉ ngủ. Trường hợp khác, khi không tạo được queue hoặc task, firmware đặt `health.running=false`, khiến kiểm tra treo không kích hoạt và không có lịch thử tạo lại. Lệnh chẩn đoán cloud cũng bị bỏ qua khi queue không tồn tại.

**Đề xuất** — Tách cờ sẵn sàng OLED khỏi đo và gửi, chỉ bỏ qua phần hiển thị. Giữ Serial và watchdog hoạt động. Thử lại tài nguyên theo lịch có giới hạn, tránh tạo hai worker. Kiểm tra khởi động thiếu OLED và lỗi cấp phát mô phỏng trên bo thử.

### P1-05 · Đồng hồ có giá trị nhưng sai có thể khiến mọi mẫu mới bị từ chối

**Mã liên tầng.** [NetworkConfiguration.h 87–96](../../ESP32_OLED_Test/NetworkConfiguration.h#L87), [CloudTelemetry.h 925–939](../../ESP32_OLED_Test/CloudTelemetry.h#L925), [1093–1097](../../ESP32_OLED_Test/CloudTelemetry.h#L1093), [1180–1183](../../ESP32_OLED_Test/CloudTelemetry.h#L1180), [TelemetryService.java 175–180](../../backend/src/main/java/vn/iot/thermo/TelemetryService.java#L175).

Wi‑Fi Enterprise có thể đặt giờ từ lần lưu NVS trước. Nếu giá trị đã sau 01/01/2024, ESP bỏ qua lấy giờ từ API dù đã tắt nguồn hàng giờ. Nếu NTP không dùng được, SQL từ chối live chậm hơn 30 giây hoặc sớm hơn 5 giây. ESP bỏ mẫu 400 rồi tiếp tục dùng cùng đồng hồ. Khi giờ chưa đạt mốc 2024, mẫu không được đưa vào cả live lẫn lịch sử. Phản hồi chứa giờ API hiện chỉ kiểm tra cận dưới.

**Đề xuất** — Phân biệt giờ tạm, giờ đã đồng bộ và độ lệch ước lượng. Kiểm tra sau boot, định kỳ và khi backend báo riêng `CLOCK_AHEAD` hoặc `SAMPLE_TOO_OLD`. Bổ sung lý do có cấu trúc vào ACK MQTT. Đối chiếu với nguồn thời gian tin cậy, kiểm tra hai cận và giữ nguyên timestamp mẫu đã tạo. Thử LAN không có Internet, giờ NVS cũ và bước nhảy thời gian.

## 3. Lỗi phục hồi, toàn vẹn dữ liệu và chẩn đoán

### P2-01 · Thiếu căn cứ phục hồi khi chưa vào trạng thái APPROVED

[CloudTelemetry.h 544–548](../../ESP32_OLED_Test/CloudTelemetry.h#L544), [925–929](../../ESP32_OLED_Test/CloudTelemetry.h#L925), [1043–1073](../../ESP32_OLED_Test/CloudTelemetry.h#L1043), [1124–1130](../../ESP32_OLED_Test/CloudTelemetry.h#L1124).

Khi MQTT chưa sẵn sàng và HTTP dự phòng thất bại ở `/status` hoặc `/time`, `trackHttp` bỏ qua mã âm. Chỉ nhánh gửi live tăng `httpWireFailures`. Khi chưa được duyệt trong bộ nhớ, ESP chưa đi vào nhánh live. Nếu STA giữ IP nhưng đường mạng kẹt, `linkSilent` có thể luôn sai dù nhiều lần kết nối TCP thất bại. Mô phỏng 5 phút không có bằng chứng lỗi HTTP đã đếm cho cùng kết quả. ESP vẫn thử lại dịch vụ. Khi API ngoài subnet, firmware chủ động chặn HTTP dự phòng.

**Đề xuất** — Dùng chung bộ phân loại kết quả cho status, time, live và backfill. Tách lỗi chưa được phép gửi, lỗi socket, HTTP có phản hồi và lỗi dữ liệu. Không dùng riêng số lần lỗi HTTP để quyết định reset.

### P2-02 · HTTP trực tiếp có thể liên tục ép nối lại Wi‑Fi vì lỗi cũ

[CloudTelemetry.h 574–586](../../ESP32_OLED_Test/CloudTelemetry.h#L574), [880–895](../../ESP32_OLED_Test/CloudTelemetry.h#L880), [TelemetryHealth.h 71–89](../../ESP32_OLED_Test/TelemetryHealth.h#L71), [188–224](../../ESP32_OLED_Test/TelemetryHealth.h#L188).

Đường HTTP thuần đọc trực tiếp `failures >= 3` và thời gian từ lỗi đầu ≥60 giây. Worker không gọi `Recovery::poll()` để xóa lỗi và áp dụng khoảng chờ 2–10 phút. Mô phỏng cho phép hai lần reconnect ở giây 61 và 91 mà không thêm lỗi mới giữa hai quyết định. Thực tế thời điểm còn phụ thuộc tác vụ đang chờ TCP. `-2` dùng chung cho lỗi ghi, body thiếu và một số lỗi cục bộ. Phản hồi có status hợp lệ nhưng thiếu body vẫn có thể bị tính vào lỗi mạng ở chế độ này.

**Đề xuất** — Dùng một chính sách duy nhất, chốt lại mốc sau can thiệp, chỉ tính bằng chứng mới và dùng `rawHttpStatus` cho mọi đường HTTP. Cập nhật hoặc loại bỏ các kiểm thử đang kiểm tra hàm không được worker gọi.

### P2-03 · ACK 503 có thể được trả lại từ bộ nhớ đến lúc mẫu bị thay

[TelemetryMqtt.h 321–331, 382–405](../../ESP32_OLED_Test/TelemetryMqtt.h#L321), [TelemetryHealth.h 152–159](../../ESP32_OLED_Test/TelemetryHealth.h#L152), [296–301](../../ESP32_OLED_Test/TelemetryHealth.h#L296), [CloudTelemetry.h 1074–1085](../../ESP32_OLED_Test/CloudTelemetry.h#L1074) và [1130–1195](../../ESP32_OLED_Test/CloudTelemetry.h#L1130).

Với PUBACK và ACK ứng dụng 503 cho live, `mqttResult` coi đường MQTT có phản hồi và xóa cờ gián đoạn. Khi ô theo dõi chưa bị tái sử dụng, thử lại trước 10 giây đọc chính 503 cũ. Tại mốc 10 giây tính từ lúc đo, nếu có mẫu mới, mẫu cũ nhường chỗ. Có thể không publish lại lần nào cho ID đó dù Serial báo retry. Mô phỏng xác nhận điều kiện trước và tại mốc này. HTTP cũng không tự bật chỉ vì MQTT liên tiếp trả 503. Không nên mặc định HTTP có thể khắc phục lỗi SQL dùng chung.

**Đề xuất** — Tách phản hồi lỗi tạm thời khỏi trường hợp chưa biết kết quả. Sau 503 xác định, cho phép gửi lại cùng ID và dữ liệu sau khoảng chờ phù hợp. Đếm riêng publish mới, lượt đọc ACK lưu và số mẫu bị thay. Thử 503 rồi 200, kiểm tra số lần publish thật và duy nhất một biên nhận hoàn tất.

### P2-04 · Hàng đợi bản tin kiểm tra có thể cạnh tranh với dữ liệu mới

[MqttTelemetry.java 36–40, 66, 95–98](../../backend/src/main/java/vn/iot/thermo/MqttTelemetry.java#L36), [154–205](../../backend/src/main/java/vn/iot/thermo/MqttTelemetry.java#L154), [mosquitto.conf 9–14](../../mqtt/mosquitto.conf#L9), [CloudTelemetry.h 560–572](../../ESP32_OLED_Test/CloudTelemetry.h#L560).

Backend dùng phiên bền, broker cho phép xếp hàng. Bốn worker nhận tin theo hàm băm ID thiết bị. Mọi probe, live và lịch sử của cùng thiết bị dùng chung một worker, hàng chờ 8 và hạn chờ 1 giây. Khi quá tải, `unavailable()` yêu cầu trả 503 trước khi xử lý dữ liệu. Đợt 07/12 phù hợp với khả năng tồn đọng khi backend kết nối lại. Cần log broker để xác nhận nguồn và thời gian tồn đọng.

**Đề xuất** — Giảm tần suất probe khi backend im lặng dài, giới hạn và ưu tiên riêng theo loại tin. Tách probe sang luồng có tuổi thọ ngắn, giữ cơ chế bền cho số đo. Ghi loại bản tin, độ sâu hàng, tuổi, số ID duy nhất và kết quả xếp ACK kể cả nhánh từ chối.

### P2-05 · Thời hạn TCP không đồng nhất và log khó xác định giai đoạn thất bại

[CloudTelemetry.h 27–34](../../ESP32_OLED_Test/CloudTelemetry.h#L27), [287–395](../../ESP32_OLED_Test/CloudTelemetry.h#L287), [475–500](../../ESP32_OLED_Test/CloudTelemetry.h#L475), [TelemetryMqtt.h 200–213](../../ESP32_OLED_Test/TelemetryMqtt.h#L200).

| Đường gửi | Connect | Ghi | Phản hồi và tổng thời gian |
|---|---:|---|---|
| HTTP trực tiếp, live/status/time | 5.000 ms | `NetworkClient.write` | 20.000 ms từ sau connect, không có hạn tổng ở lớp ứng dụng |
| HTTP trực tiếp, gửi bù | 700 ms | `NetworkClient.write` | 900 ms từ sau connect, không có hạn tổng ở lớp ứng dụng |
| HTTP dự phòng, live/status/time | 1.800 ms | 350 ms | Ngân sách toàn yêu cầu 4.000 ms |
| HTTP dự phòng, gửi bù | 700 ms | 350 ms | Ngân sách toàn yêu cầu 900 ms |
| MQTT/TLS | SDK đặt 5.000 ms cho thao tác mạng | QoS 1 qua enqueue | Chờ live mỗi lượt 4.000 ms, hạn theo dõi 10.000 ms, keepalive 15 s |

Trong core cục bộ 3.3.12, `libraries/Network/src/NetworkClient.cpp` dòng 31–32, 247–281, 386–447, write có vòng chờ riêng và đặt lại số lượt khi ghi được một phần. Deadline của firmware không ngắt lời gọi đó. Một lần HTTP chậm có thể lỡ nhiều kỳ 5 giây. Khi connect thất bại, core đọc `SO_ERROR` vào biến cục bộ rồi đóng socket. Firmware chụp `errno` sau đó, còn ở pha ghi/đọc trường này có thể vẫn bằng 0. Không thể lấy riêng `errno` trong DIAG để kết luận firewall, mất SYN hay từ chối kết nối. Hạn connect ngắn của fallback cũng có thể hết trước khi đường mạng phục hồi.

**Đề xuất** — Dùng một hạn tổng có thể kiểm soát cho từng loại yêu cầu, ghi không chặn, luôn tính thời gian còn lại. Ghi pha, mã socket ngay khi phát sinh, số byte đã gửi/nhận, raw status, thời điểm có byte đầu và ID. Chọn lại timeout theo phép đo trên LAN, không tăng đồng loạt.

### P2-06 · Hàng đợi live và flash không bảo đảm lưu mọi mẫu

[CloudTelemetry.h 770–775](../../ESP32_OLED_Test/CloudTelemetry.h#L770), [897–907](../../ESP32_OLED_Test/CloudTelemetry.h#L897), [991–1012](../../ESP32_OLED_Test/CloudTelemetry.h#L991), [1203–1227](../../ESP32_OLED_Test/CloudTelemetry.h#L1203), [TelemetryFlash.h 54–95](../../ESP32_OLED_Test/TelemetryFlash.h#L54).

Thiết kế đọc khoảng 2 giây, gửi khoảng 5 giây, giữ một mẫu mới nhất trong queue và tối đa một điểm hợp lệ/phút trên flash. Khi mất liên kết, worker bỏ pending. Khi khởi động lại, RAM mất. Flash có 1.440 vị trí theo phút, có thể ghi đè điểm chưa ACK sau một vòng. Đây là giới hạn thiết kế. Có hai rủi ro bổ sung.

- Khi gửi bù nhận 400/409, worker gọi cùng hàm xóa điểm như khi nhận ACK đúng. Một lỗi thời gian tạm thời hoặc xung đột cần điều tra có thể làm mất bản duy nhất tại máy. Hãy cách ly điểm và ghi rõ lý do trước khi loại bỏ.
- Gửi bù chỉ chạy khi đường live đang tốt và còn hơn 2.150 ms trước lần live kế tiếp. Nếu điểm cũ nhất liên tục gặp timeout/503, con trỏ có thể dừng ở đó, các điểm sau chờ đến khi thành công hoặc quá cửa sổ lưu. Thêm bộ đếm tồn, tuổi điểm cũ nhất, giới hạn thử mỗi điểm và lịch thử lại công bằng. Kiểm tra đầy flash, lỗi ghi và mất điện trên bo thử.

Nếu nghiệp vụ yêu cầu truy vết **mọi** mẫu 5 giây thì cần thay đổi quy cách lưu và dung lượng.

### P2-07 · Tác vụ MQTT có thể bị treo mà watchdog không phát hiện

[TelemetryMqttAsync.h 62–115, 138–149](../../ESP32_OLED_Test/TelemetryMqttAsync.h#L62), [CloudTelemetry.h 670–680](../../ESP32_OLED_Test/CloudTelemetry.h#L670), [941–965](../../ESP32_OLED_Test/CloudTelemetry.h#L941), [1214–1221](../../ESP32_OLED_Test/CloudTelemetry.h#L1214).

`WorkerSession::stalled()` có sẵn nhưng không được gọi. Trong lúc owner kẹt ở SDK, worker chính vẫn có thể cập nhật heartbeat và dùng HTTP. Yêu cầu stop/start đổi trạng thái mong muốn nhưng không tự giải phóng task đang kẹt. Đây là rủi ro khi SDK không trả về. Phép thử chậm 8.469 ms đã qua, chưa có bằng chứng kẹt vĩnh viễn.

**Đề xuất** — Theo dõi tuổi tiến trình owner, epoch mong muốn/thực tế và thời gian chờ hủy. Báo lỗi riêng, giữ đường gửi còn tốt, không hủy task đang giữ khóa SDK. Thử mô phỏng treo hơn 120 giây và kiểm tra phục hồi có giới hạn.

### P2-08 · Thay đổi broker và cấu hình BLE có thể mất sau reboot

[CloudTelemetry.h 259–269](../../ESP32_OLED_Test/CloudTelemetry.h#L259), [549–559](../../ESP32_OLED_Test/CloudTelemetry.h#L549), [604–666](../../ESP32_OLED_Test/CloudTelemetry.h#L604), [755–765](../../ESP32_OLED_Test/CloudTelemetry.h#L755).

Broker phát hiện trên LAN chỉ được nhận sau phản hồi hợp lệ, nhưng thay đổi host và API nằm trong RAM. Boot lại có thể quay về IP cũ. Riêng cấu hình BLE chờ thử bị xóa khỏi NVS trước khi thử Wi‑Fi tối đa 8 giây, MQTT 13 giây và probe 5,5 giây. AP khởi động chậm hoặc mất điện giữa bước có thể làm mất ứng viên. Cấu hình cũ vẫn được giữ nếu chưa chấp nhận mới.

**Đề xuất** — Phân biệt địa chỉ tạm và cấu hình đã xác nhận. Chỉ lưu thay đổi sau xác minh TLS, danh tính và ACK live theo chính sách quản trị. Với BLE lưu trạng thái thử có số lần tối đa, lý do rollback và chỉ xóa khi hoàn tất hoặc từ chối dứt điểm.

### P2-09 · Nhánh Ethernet thiếu đường phục hồi sau lỗi riêng của broker

[TelemetryNetwork.h 2–9](../../ESP32_OLED_Test/TelemetryNetwork.h#L2), [CloudTelemetry.h 787, 941–975](../../ESP32_OLED_Test/CloudTelemetry.h#L941). Bản đang xét không có `EthernetPins.local.h`, nên phát hiện này chỉ áp dụng khi bật Ethernet. Khi Ethernet vẫn có IP và broker ngắt phiên lúc không có publish tồn, `autoMqtt=false` loại nhánh tạo lại client theo lỗi kết nối, trong khi SDK tắt auto reconnect. `running()` có thể vẫn đúng. Tách phục hồi MQTT chung khỏi chính sách Wi‑Fi và thử restart broker khi Ethernet không mất link.

### P2-10 · Cấu hình build chưa bật kiểm tra thời hạn chứng chỉ

Trong [sdkconfig của bản nạp](../../.build/wifi-reboot-1.5.10/firmware/sdkconfig#L2330) và bản biên dịch kiểm tra, `CONFIG_MBEDTLS_HAVE_TIME_DATE` tắt. Header `mbedtls/port/include/mbedtls/esp_config.h` dòng 82–85 của core cũng bỏ macro tương ứng. Firmware vẫn truyền CA vào TLS. Cần tách xác minh chuỗi tin cậy khỏi kiểm tra thời hạn. Tham khảo [Espressif về kiểm tra thời hạn X.509](https://docs.espressif.com/projects/esp-idf/en/v5.4.5/esp32/api-reference/protocols/esp_crt_bundle.html).

CA công khai trong mã, bản build 28/11 và `secrets/mqtt/ca.crt` có cùng dấu vân tay SHA‑256. Chứng chỉ server trên đĩa có hiệu lực 08/12/2026–08/12/2027 UTC. Chưa xác minh chứng chỉ broker thực sự trình ra hoặc tên/IP dùng khi xảy ra lỗi. Không quy lỗi TLS tháng 12 cho sai giờ hoặc lệch CA chỉ dựa vào ngày sửa file.

**Đề xuất** — Dùng cấu hình SDK có kiểm tra thời hạn sau khi giải quyết nguồn giờ tin cậy, kiểm thử chứng chỉ hết hạn, chưa đến hạn và sai tên. Không bỏ kiểm tra CA để khắc phục lỗi nối lại.

## 4. Phân biệt mất kết nối và mất dữ liệu

| Dấu hiệu | Điều có thể kết luận | Việc cần đối chiếu |
|---|---|---|
| STA DISCONNECTED, LOST_IP | ESP mất liên kết hoặc địa chỉ | Reason, khoảng đến GOT_IP, lệnh ngắt chủ động, AP và DHCP |
| HTTP `phase=CONNECT`, mã −1 | Chưa thiết lập được TCP cho yêu cầu đó | Thời gian connect, lỗi socket, địa chỉ và listener thực tế |
| WRITE, STATUS, HEADERS hoặc BODY thất bại | Đã mở TCP, chưa nhận được phản hồi hoàn chỉnh | ID tại backend, raw status, kết quả ghi SQL trước khi gửi lại |
| MQTT thiếu PUBACK | ESP chưa ghi nhận xác nhận của broker cho lượt đó | Mã gói, epoch, thời điểm enqueue, TLS, disconnect và log broker |
| Có PUBACK, thiếu ACK ứng dụng | Broker đã xác nhận, chưa biết kết quả giao dịch ở ESP | Tìm ID ở API, SQL, ACK topic và log nhận phía ESP |
| `queued=true` trên backend | ACK đã được đưa vào luồng gửi | Kiểm tra callback, topic và `DELIVERY code=200` cùng ID trên ESP |
| `DELIVERY code=-6` | Kết quả đang chờ hoặc owner bận | Không đếm mỗi lần poll thành một lần mất gói |
| `DELIVERY code=200` | ESP đã đối chiếu ID thiết bị, boot, sequence và thời điểm mẫu | Kiểm tra `accepted_live` nếu dashboard không đổi |

Điểm làm tốt cần giữ là tách tác vụ mạng khỏi cảm biến, kiểm tra ACK, giữ định danh khi thử lại và dùng chung cơ chế chống trùng HTTP/MQTT. Xem [CloudTelemetry.h 420–427](../../ESP32_OLED_Test/CloudTelemetry.h#L420), [TelemetryMqtt.h 94–132](../../ESP32_OLED_Test/TelemetryMqtt.h#L94) và [TelemetryService.java 69–100](../../backend/src/main/java/vn/iot/thermo/TelemetryService.java#L69). Một mẫu hợp lệ có thể đã lưu nhưng không cập nhật live nếu cũ hơn mẫu hiện hành hoặc đã tồn tại.

**Ngưỡng hiển thị khác nhau.** [TelemetryHealth.h 364–374](../../ESP32_OLED_Test/TelemetryHealth.h#L364) dùng 10/60 giây trên ESP, [mã OLED 408–422](../../ESP32_OLED_Test/ESP32_OLED_Test.ino#L408) có thể ưu tiên nhãn đang nối lại. [DeviceConnection.java 4–29](../../backend/src/main/java/vn/iot/thermo/DeviceConnection.java#L4) dùng 12/30 giây cho dữ liệu chu kỳ 5 giây và ngưỡng mất liên lạc riêng, mặc định 120 giây, có thể cấu hình. Không khoảng nào trong 10 khoảng trên vượt 120 giây. Chưa thể kết luận hệ thống đã bỏ sót cảnh báo. Nên ghi rõ trên màn hình tuổi mẫu, tuổi ACK, trạng thái kết nối và thời điểm cập nhật cuối.

**Tài liệu vận hành cần cập nhật.** [README firmware](../../ESP32_OLED_Test/README.md#L191) còn mô tả nhiều phiên bản, fallback 25 giây, reboot 20 phút và publish trực tiếp. Bản 1.5.10 dùng `enqueue` cho cả live tại [TelemetryMqtt.h 365–380](../../ESP32_OLED_Test/TelemetryMqtt.h#L365). Hãy lấy ngưỡng đang biên dịch làm chuẩn.

## 5. Kế hoạch sửa và kiểm chứng

1. **Ưu tiên khôi phục có bằng chứng.** Lưu tóm tắt trước reset theo vòng giới hạn ghi, gồm nguyên nhân, boot ID, uptime, tuổi ACK/PUBACK, pha TCP, hai lỗi HTTP gần nhất, số lần can thiệp, trạng thái IP và bộ nhớ. [DeviceLog.h 6–19](../../ESP32_OLED_Test/DeviceLog.h#L6) hiện chỉ giữ 40 dòng RAM. Song song, sửa P1-01, P1-03 và P1-04.
2. **Bảo vệ đường truyền và giờ.** Sửa P1-02, P1-05, P2-10 cùng nhau để máy có thể lấy giờ tin cậy lúc khởi động mà không gửi khóa qua HTTP. Sau đó sửa hành vi trả 503, cách đếm lỗi, timeout và ưu tiên bản tin.
3. **Kiểm thử có kiểm soát trên thiết bị thử.** Ghi Serial liên tục, sự kiện AP/DHCP, log broker, thời gian xử lý API và biên nhận SQL theo cùng đồng hồ. Không ghi mật khẩu, mã ghép hay header xác thực. Đo riêng thời gian đến IP, SUBACK, ACK live, giao thức đầu tiên phục hồi và thời gian trở lại MQTT.

| Kịch bản trên môi trường thử | Điều kiện đạt đề xuất |
|---|---|
| Máy chủ dừng, AP vẫn tốt | Không reboot do riêng máy chủ. Sau khi dịch vụ sẵn sàng, live trở lại trong 30 giây |
| Mất AP, DHCP chậm, đổi IP broker | Tự có lại IP, cấu hình và MAC không đổi, ACK đúng thiết bị, không reset liên tục |
| Broker dừng, API tốt, rồi broker trở lại | Đường dự phòng đã xác thực tiếp tục gửi, sau đó trở lại MQTT có ACK live mới |
| TLS, quyền hoặc SUBACK lỗi rồi được sửa | Từ chối kết nối sai, không gửi khóa qua đường hở, tự thử lại sau khi khắc phục |
| PUBACK sớm, ACK ứng dụng chậm hoặc thất lạc, trả 503 | Không ghi trùng, không nhầm ACK cũ, số publish thật và số lần thử được phân biệt |
| OLED vắng, giờ NVS cũ, không có Internet | Vẫn đo và chẩn đoán được, không gắn giờ giả, tự gửi khi giờ hợp lệ |
| Mất mạng dài, khởi động lại, flash đầy hoặc backend tồn probe | Đếm điểm giữ, điểm ghi đè và điểm gửi bù. Không để probe hoặc một điểm lỗi chặn vô thời hạn |

**Nghiệm thu chạy liên tục.** Dùng [verify_live_pilot.ps1](../../tools/verify_live_pilot.ps1) cho cửa sổ bình thường tối thiểu 72 giờ, riêng với các lượt cố ý gây gián đoạn. Không thiếu Serial quá 30 giây, không reset, không khoảng live quá 30 giây, mọi ACK thành công có receipt hoàn tất, đủ lịch sử từng phút trọn vẹn. Nên thêm thống kê từng giao thức để HTTP thành công không che việc MQTT chưa phục hồi. Dữ liệu hiện có không đáp ứng một cửa sổ liên tục 72 giờ.

## 6. Phạm vi và khả năng tái kiểm tra

- Rà soát [sketch ESP32_OLED_Test](../../ESP32_OLED_Test/ESP32_OLED_Test.ino), Wi‑Fi cá nhân và PEAP, BLE, lấy mẫu, lưu đệm LittleFS, FreeRTOS, watchdog, HTTP, MQTT, Mosquitto, backend và SQL. `ESP32_Test` là sketch kiểm tra Serial/RAM riêng. Không sửa mã chạy, không nạp chương trình, không chủ động ngắt Wi‑Fi, không khởi động lại dịch vụ và không ghi vào SQL đang dùng.
- Thư mục không có lịch sử Git. Mã .ino và nội dung header hiện có khớp với phần mã tương ứng trong thư mục build đã lưu sau chuẩn hóa xuống dòng. [deployment.json](../../.build/wifi-reboot-1.5.10/deployment.json) ghi nạp ngày 28/11 và SHA‑256 ứng dụng `3616B90DC948D62B56778AFA7E951398813EACD6E4BD30C22D89E5288DEDA29D`. Không đọc lại flash thiết bị để chứng thực nhị phân đang chạy.
- Biên dịch thành công với Arduino CLI, `esp32:esp32:esp32:PartitionScheme=huge_app`, core 3.3.12, ESP-IDF 5.5.5. Sketch 2.144.225 byte, biến toàn cục 78.432 byte. CLI báo 68% theo mức 3.145.728 byte của menu, nhưng cả hai bảng phân vùng nhị phân đều có `app0` 2.883.584 byte đúng với [partitions.csv](../../ESP32_OLED_Test/partitions.csv). File ứng dụng 2.144.368 byte chiếm khoảng **74,4%**, vẫn vừa. Nên đặt `upload.maximum_size=2883584` khi kiểm tra kích thước. SHA‑256 bản biên dịch lại `4ae44bc43ad345e97c9f40e10d043d943b21a82c3ebd48b8f026a6d7460228e2` khác bản nạp. Không coi hai file là đồng nhất từng byte.
- [test_firmware_host.ps1](../../tools/test_firmware_host.ps1) qua hai chương trình Wi‑Fi và MQTT bất đồng bộ, cùng 3 tệp kiểm tra chính sách khi biên dịch. SDK bên trong được giả lập, có thử tình huống hủy client trễ 8.469 ms. [Kết quả host](../../.build/audit-20261213/host/verification.json).
- [policy.cpp](policy.cpp) chạy bằng MSVC C++17, quan sát đủ 9 điều kiện của phiên bản này. Đây là tệp mô tả hành vi hiện tại, có cả hành vi cần sửa. Khi sửa firmware phải thay kỳ vọng tương ứng. Nó dùng chính sách thật với thời gian giả định, chưa chạy toàn bộ worker và radio.
- Backend kiểm tra ngoại tuyến với Java 21, Maven, H2 và mock. **47/47 đạt**, gồm API 5, trạng thái thiết bị 15, lỗi ingest 20, MQTT 6, tích hợp lưu và gửi bù 1. [Log kiểm thử](../../.build/audit-20261213/backend-test.log). Không dùng kết quả H2 để kết luận hiệu năng SQL Server.
- [Truy vấn SQL chỉ đọc](receipts.sql) tái tạo cách tính theo thiết bị khi dữ liệu còn trong thời hạn lưu. Không đưa ID đầy đủ hoặc khóa vào tệp. Các liên kết `.build` và log máy phụ thuộc bản lưu cục bộ. Các bảng kết quả trong báo cáo giữ nguyên số liệu tại thời điểm kiểm tra.
