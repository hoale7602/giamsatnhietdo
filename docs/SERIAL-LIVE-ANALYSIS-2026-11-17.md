# Phân tích log Serial trực tiếp — 17/11/2026

## Kết luận bổ sung lúc 23:01: lỗi đã xác nhận và phần chưa xác định

Đã xác nhận một thiếu sót trong cơ chế phục hồi firmware: khi trạng thái
Wi-Fi vẫn là WL_CONNECTED nhưng liên tiếp không mở được TCP tới API,
`CloudTelemetry.h` chỉ tăng backoff và thử lại request; không có bước phục
hồi kết nối Wi-Fi có điều kiện cho tình huống này. `loop()` trong sketch
cũng chỉ ghi log khi Wi-Fi mất kết nối; nó không can thiệp khi trạng thái
Wi-Fi vẫn connected mà đường IP đã không hoạt động.

Log lúc **23:01:12** ghi attempt **20**, vẫn lỗi TCP và đang thử lại mẫu
sequence 907. Lần dữ liệu cuối là 22:44:12, tức khoảng **17 phút chưa có
dữ liệu mới**, trong khi nhiệt độ vẫn in đều. Đây là bằng chứng rằng cơ chế
thử lại hiện tại đã không tự phục hồi trong khoảng quan sát. Không thể từ
đó khẳng định việc tái kết nối Wi-Fi chắc chắn chữa được nguyên nhân mạng.

Hướng sửa cụ thể là thêm cơ chế phát hiện mất đường API kéo dài, phân biệt
lỗi mở TCP với HTTP 4xx/5xx, thử phục hồi Wi-Fi có giới hạn tần suất và giữ
nguyên cấu hình/danh tính thiết bị. OLED cần hiển thị tuổi lần gửi API thành
công thay vì chỉ nhãn WiFi. Cần kiểm thử không gây reconnect khi backend chỉ
trả lỗi HTTP, không can thiệp lúc provisioning và không lặp reset liên tục.

**Đã tìm ra lỗi hoạt động và thiếu sót phục hồi trong firmware; chưa xác
định tác nhân ban đầu làm đường LAN mất liên lạc.** Hai kết luận này không
đồng nghĩa. Chưa thực hiện sửa/nạp firmware trong phạm vi theo dõi này.

Thời điểm tổng hợp: khoảng 22:54, UTC+7. Bộ ghi bắt đầu nhận COM5 lúc
**22:39:57**, baud 115200, không reset hoặc thay cấu hình ESP. Người dùng đã
đóng Serial Monitor Arduino để nhường cổng. Bộ ghi và bộ đối chiếu vẫn chạy.

**Cập nhật 22:56:** chưa thấy phục hồi sau gần 12 phút từ lần nhận dữ liệu
cuối. ESP đã ghi 15 lần upload thất bại liên tiếp, vẫn in nhiệt độ đều và
không có BOOT mới. Hai bộ ghi/đối chiếu vẫn đang hoạt động.

## Kết luận từ đợt lỗi đã bắt được

**Đã ghi được đợt ESP ngừng liên lạc khi vẫn đo nhiệt độ và còn báo Wi-Fi.**
Lỗi chuyển từ chờ phản hồi HTTP quá 20 giây sang **không hoàn thành mở TCP
trong 5 giây**, lặp lại nhiều phút. Đồng thời máy chủ không phân giải được
hàng xóm mạng tại IP ESP (`Unreachable`), nhưng backend vẫn phục vụ HTTP
và gửi được cảnh báo Telegram. Các bản chụp JVM trong đợt này không thấy
worker HTTP chờ đọc request hoặc Firebase.

Bằng chứng khoanh vùng đợt gián đoạn kéo dài ở **khả năng liên lạc LAN giữa
ESP và máy chủ**, trước xử lý ingest/SQL/Firebase. Chưa xác định chính xác
thành phần ESP, access point, chế độ tiết kiệm điện hay đường Wi-Fi máy chủ
gây lỗi; chưa có bắt gói hoặc log access point để kết luận sâu hơn.

## Mốc đợt mất liên lạc đang quan sát

| Sự kiện | Thời gian |
| --- | --- |
| Dữ liệu cuối được backend ghi nhận | 22:44:12.090 |
| ESP hết hạn chờ HTTP, request `f513c73c-00000254` | 22:44:34.269 |
| ESP không mở được TCP, request `…0255`, attempt 2 | 22:44:41.361 |
| Backend phát hiện mất liên lạc | 22:45:14.075 |
| Telegram API xác nhận gửi tin mất liên lạc, lượt 1 | 22:45:15.527 |
| Kiểm tra SQL: đợt vẫn mở | 22:51:01 |
| Các lần tiếp theo | TCP tiếp tục timeout, nhiệt độ vẫn cập nhật |

Mã đợt: `a1822144-41c4-46ad-aa8b-c9ba888fb195`.
Lần phát hiện này cách lần liên lạc cuối **61,985 giây**; gửi tin sau
**1,452 giây**. Không có bằng chứng backend đợi ESP trở lại mới gửi cảnh báo.

ESP giữ Boot ID `cd231c1fe5d2403406943eed7d797d66`, không có dòng BOOT mới
trong đoạn thu trực tiếp. Tại +2260 giây, `cloud status` báo lần upload cuối
đã cách 435 giây, 11 yêu cầu lỗi liên tiếp; trạng thái quản trị vẫn APPROVED.
Không có sự kiện WIFI disconnected/IP lost trong phần Serial đã thu của
đợt gián đoạn này. RSSI các lần TCP thất bại khoảng -52 đến -56 dBm. Những
thông tin này không chứng minh đường IP hoặc API vẫn hoạt động.

## Đối chiếu mạng và backend trong lúc ESP đang lỗi

- IP máy chủ vẫn **192.168.1.133**, IP ESP ghi nhận gần nhất **192.168.1.194**.
- Ping ba lượt tới ESP: hai timeout và một ICMP không tới được đích do
  chính máy chủ trả về. Không có phản hồi thành công từ ESP.
- Bảng hàng xóm mạng: ESP ở trạng thái **Unreachable**, MAC toàn số 0 tại
  thời điểm kiểm tra; sau đó vẫn Unreachable lúc 22:53.
- Cổng TCP 8080 vẫn Listen ở PID 10440. Các worker HTTP chờ công việc trong
  những bản chụp khi lỗi TCP xảy ra; không thấy chúng kẹt trong ingest.
- GET trang gốc backend lúc 22:53: localhost **HTTP 200 / 31 ms**, qua IP
  LAN của chính máy chủ **HTTP 200 / 15 ms**. Kiểm tra LAN trên máy chủ không
  thay thế kiểm tra đường từ ESP qua AP.

## Chuỗi timeout HTTP và mẫu quá cũ đã ghép đúng request

Trước khi mất TCP kéo dài, đã bắt được chuỗi sau:

| Request | Phía ESP | Phía backend |
| --- | --- | --- |
| `…0233` | 22:41:07.861: timeout; tổng 22.824 ms, TCP 2.822 ms, chưa nhận byte phản hồi | 22:41:25.330: HTTP 400; tổng 37.343 ms, READ_BODY_OR_DISPATCH 37.323 ms, SAMPLE_TOO_OLD |
| `…0234` | 22:41:28.107: nhận HTTP 400 sau tổng 18.213 ms | 22:41:28.045: HTTP 400, chỉ 255 ms trong filter/ingest, SAMPLE_TOO_OLD |
| `…0235` | 22:41:39.939: số đo mới được xác nhận HTTP 200 | SQL có mẫu sequence 826 được chấp nhận |

Đây là bằng chứng thực tế rằng trễ truyền/xử lý trước ingest có thể làm mẫu
vượt giới hạn 30 giây, chứ dòng SAMPLE_TOO_OLD không tự chứng minh NTP sai.
`READ_BODY_OR_DISPATCH` vẫn gồm filter, dispatch, đọc/parse body và validation;
chưa có stack của chính `…0233` trong lúc nó đang chạy để tách từng phần.

Với `…0234`, thời gian ESP chờ lớn hơn nhiều thời gian đo trong backend.
Không quy toàn bộ 18 giây đó cho SQL hoặc Firebase. Tương tự, `…0238` hết
hạn trên ESP trước khi backend ghi HTTP 200; filter backend của lượt đó chỉ
đo 7,620 giây. Khoảng ngoài filter cũng cần được đo bằng bắt gói.

Firmware giữ nguyên mẫu khi thử lại. Sau HTTP 400, nó bỏ mẫu cũ và lấy mẫu
mới. Khi lỗi TCP kéo dài, backoff tăng đến **60 giây**, cộng thời gian connect
5 giây thành khoảng **65 giây mỗi lần thử**. Vì thế khi đường mạng phục hồi,
việc gửi lại có thể phải chờ đến lượt tiếp theo. Đây là thời gian thử lại của
ESP, khác với thời gian phát hiện cảnh báo backend.

## Diễn giải errno đúng theo bộ công cụ đang dùng

Đã kiểm tra trực tiếp header của toolchain Xtensa tại máy:
`esp-x32/2601/xtensa-esp-elf/include/sys/errno.h` định nghĩa
**EINPROGRESS = 119**, EHOSTUNREACH = 118, ETIMEDOUT = 116.

`NetworkClient.cpp` của Arduino ESP32 3.3.12 gọi connect không chặn rồi chờ
`select()`. Nhánh select timeout đóng socket và trả thất bại mà không gán lại
errno thành ETIMEDOUT. Do đó `errno=119` trong log có thể còn từ bước connect
ban đầu. Không diễn giải nó thành “host unreachable” hay lỗi HTTP 119.
Trong đợt này, elapsed 5.003–5.004 ms và thông báo connect budget 5000 ms là
bằng chứng timeout; ARP Unreachable là bằng chứng độc lập từ máy chủ.

## Bản ghi và phạm vi theo dõi

- `.build/serial-watch-2026-11-17/serial.log`: toàn bộ dòng Serial kèm giờ máy chủ.
- `.build/serial-watch-2026-11-17/serial.jsonl`: bản ghi có cấu trúc.
- `.build/serial-watch-2026-11-17/status.json`: trạng thái bộ ghi/cổng COM5.
- `.build/serial-watch-2026-11-17/analysis.json`: request lỗi đã khử trùng và
  kết quả ghép backend; phân biệt log RAM lịch sử với sự kiện thu trực tiếp.
- `thread-<request-id>-1.txt` / `-2.txt`: JVM snapshot tự lấy ngay sau lỗi và
  khoảng 7 giây sau; tối đa 80 bản trong phiên phân tích để giới hạn chi phí.

Lúc 22:53:30: **20 request lỗi khác nhau**, gồm **17 thu trực tiếp** và 3 từ
log RAM lịch sử; trong 17 request trực tiếp có 5 timeout phản hồi HTTP,
1 HTTP 400 và 11 timeout TCP. Không dùng số dòng WARN thô làm số lỗi vì
`log show` in lại lịch sử. Đây cũng không phải tỷ lệ lỗi trên tổng lượt gửi.

Công cụ PktMon có executable nhưng không giao tiếp được với driver, báo
“The system cannot find the file specified”; thêm bộ lọc cũng thất bại.
Chưa bắt được gói mạng và không cài/thay driver để phục vụ lần rà soát này.

## Hướng xử lý tiếp theo

1. Giữ bản ghi hiện tại để xem ESP có tự phục hồi mà không reset hay không;
   đối chiếu AP/router và kiểm tra đường Wi-Fi khi còn đang lỗi.
2. Đánh giá cơ chế phục hồi Wi-Fi khi TCP liên tiếp timeout dù trạng thái
   kết nối Wi-Fi vẫn còn. Firmware hiện thử lại HTTP nhưng không có nhánh
   tái kết nối Wi-Fi riêng cho trường hợp đó. Đây là hướng cải thiện độ bền,
   chưa phải kết luận rằng nó giải quyết nguyên nhân ở AP/mạng.
3. Hiển thị trạng thái gửi API riêng với nhãn WiFi trên OLED; cải thiện log
   connect timeout và errno để không gây diễn giải nhầm.
4. Chưa có căn cứ tăng timeout cảnh báo hoặc đổ lỗi cho Firebase từ đợt này.

Đợt theo dõi chỉ thêm công cụ ghi/đối chiếu và tài liệu; chưa thay firmware,
JAR, timeout cảnh báo, Wi-Fi hoặc chủ động reset ESP.

Để dừng cả hai công cụ và nhả COM5, tạo file `STOP` trong thư mục ghi log
hoặc yêu cầu dừng theo dõi. Cần dừng bộ ghi trước khi mở lại Arduino Serial
Monitor hay nạp firmware. Ghi log nền tiếp tục chạy; báo cáo này là kết quả
phân tích tại mốc thời gian nêu trên, không phải cam kết thông báo tự động
trong chat khi không có lượt xử lý đang hoạt động.
