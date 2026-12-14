# Rà soát hai tin mất liên lạc/phục hồi đến cùng lúc — 17/11/2026

**Cập nhật theo dõi trực tiếp từ 22:39:** đã bắt được đợt TCP timeout kéo dài
trong khi ESP vẫn đo nhiệt độ và hiện Wi-Fi, đồng thời ARP từ máy chủ tới ESP
báo Unreachable. Xem [phân tích Serial trực tiếp](SERIAL-LIVE-ANALYSIS-2026-11-17.md).

Đã đối chiếu thêm ảnh Telegram người dùng cung cấp: mã đợt
`e3535eba-d493-4333-bf32-f16300539989`, ngày 16/11/2026. Hai dòng “Thời gian”
trong ảnh là **23:28:26** và **23:28:38**; nhãn giờ của Telegram cùng hiển thị
**11:28 PM** theo phút. Mọi thời gian bên dưới là UTC+7.

## Kết luận

**Đợt trong ảnh được backend phát hiện và gửi đúng theo timeout 60 giây.**

| Mốc của đúng mã đợt trong ảnh | Thời gian ngày 16/11/2026 |
| --- | --- |
| Lần nhận dữ liệu cuối trước sự cố | 23:27:26.094 |
| Backend phát hiện mất liên lạc | 23:28:26.104 |
| Telegram API xác nhận tin mất liên lạc | 23:28:27.134 |
| Backend ghi nhận dữ liệu trở lại | 23:28:38.229 |
| Telegram API xác nhận tin kết nối lại | 23:28:38.919 |

Phát hiện sau **60,010 giây** từ lần liên lạc cuối. Hai sự kiện cách nhau
**12,125 giây**; hai lần Telegram API xác nhận cách **11,785 giây**, đều thành
công ngay lượt đầu. Dữ liệu không cho thấy backend chờ ESP phục hồi mới tạo
hoặc gửi cả hai tin. Hai nhãn Telegram cùng phút không chứng minh hai tin
được gửi cùng thời điểm.

Nếu người dùng chỉ thấy cả hai thông báo sau khi cắm nguồn, hiện chưa đo được
thời điểm điện thoại nhận/hiển thị từng tin. Một khả năng khác là ESP đã được
cắm nguồn trước mốc timeout nhưng chưa hoàn tất khởi động, kết nối và gửi số
đo: backend chỉ biết phục hồi khi dữ liệu được chấp nhận. Chưa có mốc rút/cắm
nguồn hoặc log ESP để phân biệt các khả năng này.

**Kiểm thử trước đó tái hiện được một rủi ro riêng khi cố tình trì hoãn tác vụ
kiểm tra kết nối.** Nếu tác vụ này chỉ chạy trở lại sát lúc ESP gửi dữ liệu,
backend có thể tạo cảnh báo mất liên lạc rồi tạo phục hồi trong cùng một giây.
Điều này chưa được quan sát trong đợt ở ảnh; thời gian phát hiện đợt đó phù
hợp timeout, nên không dùng kết quả mô phỏng để kết luận nguyên nhân thực tế.

Bản chụp SQL lúc **20:50:57 ngày 17/11** chứa 12 đợt mất liên lạc, trong đó
11 đợt đã phục hồi. Không có cặp mất/phục hồi nào trong 11 đợt này trùng dòng
“Thời gian”; cặp gần nhau nhất cách 6,159 giây. Mã đợt trong ảnh đã khớp một
trong 11 đợt này và được đối chiếu ở bảng trên.

## Rủi ro trì hoãn tác vụ đã tái hiện trong kiểm thử

1. `ConnectionAlertEngine.sweep()` kiểm tra mỗi 2 giây, độc lập với request
   từ ESP. Timeout đang lưu cho thiết bị là 60 giây và cảnh báo đã bật.
2. Thread dump của backend PID 5568 cho thấy một luồng lịch `scheduling-1`.
   Các tác vụ định kỳ hiện dùng chung lịch này; chưa có lịch riêng cho kiểm
   tra kết nối. Trong đó có dọn Firebase, dọn biên nhận SQL và heartbeat
   WebSocket. Truy vấn SQL hoặc tác vụ chạy lâu có thể trì hoãn lượt kiểm tra.
   Ảnh chụp thread tại 20:47:49 cho thấy luồng đang chờ tác vụ, không bị treo
   ở thời điểm chụp; không có bằng chứng chỉ ra một tác vụ cụ thể đã gây lỗi.
3. Khi phát hiện mất liên lạc, code ghi `started_at` và dòng “Thời gian” bằng
   **thời điểm kiểm tra thực sự chạy**, không phải mốc lần nhận cuối + timeout.
4. Nếu dữ liệu trở lại ngay sau đó, backend đóng đợt và ghi phục hồi bằng
   thời điểm hiện tại. Định dạng nội dung chỉ hiển thị đến giây, nên hai mốc
   gần nhau có thể trông giống hệt nhau.
5. Nếu tin mất liên lạc đã gửi hoặc đang gửi và Telegram xác nhận thành
   công, backend tiếp tục gửi tin phục hồi. Nếu tin mất liên lạc còn chưa
   gửi, việc phục hồi sẽ hủy tin đó. Vì vậy việc nhận hai tin phụ thuộc cả
   thứ tự phát hiện, commit dữ liệu và trạng thái gửi tin.

Tác vụ kiểm tra và nhận dữ liệu cũng dùng chung khóa `synchronized` của
engine khi truy cập SQL. Việc chỉ tăng số luồng lịch chưa giải quyết hết
khả năng chờ khóa hoặc chờ SQL. Nếu cả backend/máy chủ bị ngừng chạy hay ngủ,
một lịch riêng trong cùng tiến trình cũng không thể phát hiện trong lúc đó.

## Đối chiếu dữ liệu thực tế

Đã đọc log, SQL và thread dump; không sửa dữ liệu hoặc gửi tin thử qua bot thật.

| Bằng chứng | Kết quả |
| --- | --- |
| Backend đang chạy | PID 5568, JAR trùng SHA-256 với bản sample-integrity đã đóng gói |
| Firmware được ghi nhận lần cuối | 1.3.3 |
| Cấu hình kết nối | Bật, timeout 60 giây |
| Tin mất liên lạc | 12/12 trạng thái SENT, mỗi tin 1 lượt gửi |
| Tin phục hồi | 11/11 trạng thái SENT, mỗi tin 1 lượt gửi |
| Trễ từ tạo sự kiện đến Telegram API xác nhận | Mất: 0,662–2,251 giây; phục hồi: 0,546–1,486 giây |
| Các đợt thông thường sau khi theo dõi đã ổn định | 9 đợt được phát hiện sau 60,010–62,001 giây từ lần liên lạc cuối |

Các cặp minh họa lấy từ nội dung tin thực sự lưu trong SQL:

| Ngày | Mất liên lạc | Kết nối lại | Khoảng cách |
| --- | --- | --- | --- |
| 14/11 | 23:18:54 | 23:19:00 | 6,159 giây |
| 16/11 | 23:23:14 | 23:24:34 | 80,150 giây |
| 16/11 | 23:28:26 | 23:28:38 | 12,125 giây |

Đợt đầu ngày 14/11 có lần liên lạc cuối lúc 23:16:28, nhưng cấu hình theo
dõi bắt đầu lúc 23:17:54, nên cảnh báo 23:18:54 phù hợp với thời gian chờ
60 giây sau bật theo dõi. Không dùng khoảng 146 giây từ lần liên lạc cuối
để kết luận scheduler chậm.

Phiên hiện tại khởi động sẵn sàng lúc 20:42:21 ngày 17/11; cảnh báo được tạo
lúc 20:43:18.796 và Telegram API xác nhận lúc 20:43:19.828, khi chưa có dữ liệu
mới từ ESP. Thời gian chờ khởi động tính từ lúc tạo engine, trước mốc ứng
dụng báo sẵn sàng. Đợt này vẫn mở tại thời điểm lấy bản chụp.

Telegram API xác nhận thành công không đo thời điểm điện thoại nhận thông báo
hoặc người dùng nhìn thấy tin. Các số liệu trên chưa chứng minh việc phân phối
đến điện thoại luôn đúng lúc, nhưng không cho thấy hàng đợi backend giữ các
tin đã kiểm tra đến lúc ESP phục hồi.

## Kiểm thử bổ sung

Đã bổ sung ba kiểm thử trong `AlertIntegrationTest.java`:

- Để **Spring scheduler thực sự chạy**, không gọi `sweep()` thủ công và
  không gửi thêm ingest: vẫn phát hiện ESP im lặng sau timeout.
- Mất rồi phục hồi cách nhau 5 giây: dòng “Liên lạc cuối trước sự cố” giữ
  nguyên, còn dòng “Thời gian” khác nhau.
- Chặn scheduler bằng một tác vụ kiểm thử, cho đồng hồ mô phỏng tiến 180
  giây, rồi giải phóng scheduler và cập nhật liên lạc ngay sau phát hiện:
  **tạo được hai tin có cùng dòng “Thời gian”**, dù lần liên lạc trước đã
  cách 180 giây. Đây là tái hiện có chủ đích, không phải quan sát trên ESP thật.

Kết quả: **38 kiểm thử đạt**, 0 lỗi, 0 bỏ qua, gồm 25 kiểm thử tích hợp cảnh
báo, 10 kiểm thử trạng thái kết nối và 3 kiểm thử Telegram HTTP. Dùng H2,
Telegram giả lập và kho nhiệt độ thử nghiệm; không ngắt nguồn/nạp ESP thật.

Log: `.build/connection-audit-tests.log`.
Bằng chứng SQL: `.build/connection-audit-snapshot.json`.
Thread dump: `.build/connection-audit-thread-dump.txt`.

## Bổ sung: sự cố đang chạy lúc 22:10 ngày 17/11

Mã đợt `1aeb6029-3fcb-4ac0-97c3-782dfd1bc0cb`, backend PID 10440.
Người dùng xác nhận ESP vẫn có nguồn; khi hỏi trạng thái OLED, nhiệt độ vẫn
cập nhật và màn hình hiện WiFi.

| Mốc đã xác minh bằng SQL | Thời gian |
| --- | --- |
| Liên lạc cuối trước đợt | 22:08:59.993 |
| Phát hiện mất liên lạc | 22:10:00.489 |
| Telegram API xác nhận tin mất liên lạc | 22:10:01.113 |
| Kiểm tra trực tiếp: đợt vẫn mở, chưa có phục hồi | 22:12:01 |
| Backend đóng đợt sau khi nhận dữ liệu trở lại | 22:13:59.114 |
| Telegram API xác nhận tin phục hồi | 22:14:00.046 |

Backend phát hiện sau **60,496 giây**, gửi cảnh báo sau **624 ms**, thành công
lượt đầu trong khi đợt vẫn chưa phục hồi. Kết quả này xác nhận cảnh báo đã
được gửi độc lập với việc ESP gửi lại. Đợt kéo dài **238,625 giây tính từ lúc
phát hiện**; khoảng giữa hai lần liên lạc là **299,121 giây**.

**ESP đã khởi động lại trước khi phục hồi.** Biên nhận cuối trước gián đoạn có
Boot ID `3224bb592af0f747a519c22a8b821214`, sequence 261; biên nhận đầu sau
gián đoạn có Boot ID `cd231c1fe5d2403406943eed7d797d66`, sequence 5. Lúc
22:17:43, uptime mới là 235 giây, tương ứng khởi động khoảng **22:13:48**.
Người dùng sau đó xác nhận **có thao tác tại thời điểm này**; log ESP báo
`reset=1 (POWER_ON)`. Kết quả phù hợp với việc khởi động sau thao tác đó,
không dùng lần reset này làm bằng chứng ESP tự khởi động lại do lỗi. Việc này
xảy ra trước lần công cụ thử đọc COM5, nên không quy reset đó cho lần thử mở
cổng của đợt kiểm tra này.

Ảnh chụp thread lúc 22:12 cho thấy scheduler đang chờ tác vụ và các worker
HTTP đang chờ công việc; không thấy chúng kẹt trong ingest, Firebase hoặc
khóa engine tại thời điểm chụp. Máy chủ vẫn có Wi-Fi Up tại 192.168.1.133,
cổng 8080 đang Listen. Ping ba lượt đến IP ESP ghi nhận gần nhất,
192.168.1.194, không nhận phản hồi từ ESP: hai timeout, một báo không tới
được đích từ máy chủ. Không diễn giải thông báo ICMP từ máy chủ là một phản
hồi thành công của ESP. Đây chỉ là kiểm tra tại một thời điểm, chưa xác định
được lỗi AP, đường Wi-Fi, IP hay ngăn xếp mạng ESP. Đến 22:14:31, bảng hàng
xóm mạng đã có ESP ở trạng thái Reachable và SQL đã ghi nhận phục hồi.

Hai dòng ingest người dùng gửi được đối chiếu code:

- **22:04:17 — HTTP 400 / SAMPLE_TOO_OLD:** mẫu bị từ chối vì timestamp cũ
  hơn thời gian backend tại bước kiểm tra quá 30 giây. Request này không cập
  nhật liên lạc cuối. `committed=true` trong log là **HTTP response đã được
  commit**, lấy từ `response.isCommitted()`, không khẳng định SQL đã lưu mẫu.
  Backend vừa khởi động sẵn sàng lúc 22:04:05; mẫu tồn trong lúc backend dừng
  là một khả năng, đồng hồ lệch là khả năng khác. Firmware hiện tại bỏ mẫu bị
  HTTP 400 và chuyển sang mẫu tiếp theo, không sửa timestamp để gửi lại.
- **22:08:52 — HTTP 200, 7.619 ms:** request thành công. Trong đó 7.483 ms
  nằm ở `READ_BODY_OR_DISPATCH` (khoảng 98,2%), Firebase chỉ 72 ms. Phase đầu
  gồm filter/dispatch/đọc và parse body/validation, không phải phép đo riêng
  Wi-Fi. Chưa có bằng chứng quy độ trễ này cho Firebase hoặc SQL. SQL vẫn có
  mẫu được chấp nhận lúc 22:08:59.993 sau dòng WARN đó; các request thành công
  nhanh chỉ ghi DEBUG, nên không lấy dòng WARN 22:08:52 làm lần liên lạc cuối.

Đã tìm thấy COM5 (CH340) và Serial Monitor của Arduino IDE đang mở. Công cụ
Serial riêng bị từ chối mở cổng; đọc giao diện qua accessibility thấy số đo
vẫn thay đổi, nhưng chụp cửa sổ bị timeout nên không gửi được lệnh chẩn đoán
qua giao diện. Cần kết quả `log show` và `cloud status` từ Serial Monitor
hiện có để xác định lý do reset/lỗi phía ESP. Chưa thay firmware, reset board,
đổi mạng hoặc khởi động lại backend trong đợt kiểm tra này.

### Đối chiếu log ESP người dùng cung cấp sau thao tác khởi động

Log bắt đầu từ phiên Boot ID `cd231c1fe5d2403406943eed7d797d66`, khớp biên
nhận phục hồi trong SQL:

| Thời gian từ khởi động | Sự kiện |
| --- | --- |
| +1 giây | Firmware 1.3.3, reset POWER_ON |
| +4 giây | Có Wi-Fi, IP 192.168.1.194, RSSI -48 dBm |
| +5 giây | API trạng thái HTTP 200; vẫn chờ giờ NTP |
| +9 giây | Đồng bộ giờ xong |
| +11 giây | Số đo sequence 5 được xác nhận; khớp mẫu phục hồi trong SQL |
| +72 / +132 / +194 giây | Tiếp tục có xác nhận upload, RSSI -48 đến -50 dBm |

Đoạn log sau khởi động không có lỗi upload; heap ở các mốc được ghi khoảng
119,6–119,9 KB. Đây là bằng chứng của phiên sau phục hồi, chưa loại trừ lỗi
firmware hoặc mạng ở phiên trước. Lời nhắc chờ Wi-Fi/NTP lúc vừa boot phù
hợp tiến trình khởi động; mẫu chỉ gửi khi có timestamp hợp lệ.

Log RAM bắt đầu lại sau POWER_ON, nên **không còn sự kiện phía ESP trong
khoảng gián đoạn 22:09–22:13**. Chưa có kết quả `cloud status` trong phần
người dùng dán. Không thể xác định từ log này rằng lần gián đoạn do TCP,
Wi-Fi/AP, đồng hồ NTP hay worker gửi dữ liệu. OLED vẫn hiện WiFi chỉ phản ánh
`WiFi.status() == WL_CONNECTED`, không kiểm tra được API đang nhận số đo.

Kết luận cho đợt 22:10: cơ chế phát hiện và gửi cảnh báo backend hoạt động;
đường gửi dữ liệu ESP bị gián đoạn gần 5 phút, rồi phục hồi sau thao tác
khởi động của người dùng. **Nguyên nhân ngừng gửi trước thao tác đó chưa
được xác định.** Lần tái diễn cần lấy `log show` và `cloud status` trước khi
reset/rút nguồn, ưu tiên giữ Serial Monitor ghi liên tục để không mất lịch sử
40 dòng trong RAM. Không cần sửa timeout cảnh báo để xử lý bằng chứng này.

## Hướng xử lý đề xuất

- Tách lịch kiểm tra kết nối khỏi công việc Firebase, dọn dữ liệu và gửi
  heartbeat; đặt giới hạn chờ SQL phù hợp và rà soát phạm vi giữ khóa engine.
- Theo dõi thời điểm bắt đầu/kết thúc mỗi lượt kiểm tra và cảnh báo khi lịch
  bị trễ. Log hiện tại chỉ ghi lúc mở/đóng đợt nên không giải thích được
  khoảng im lặng của tác vụ.
- Ghi rõ ba mốc trong nội dung/lịch sử: lần liên lạc cuối, mốc vượt timeout
  và lúc backend phát hiện. Khi kiểm tra chạy trễ, báo rõ độ trễ; khoảng
  thời gian sự cố không nên chỉ dựa trên lúc phát hiện muộn.
- Mã đợt trong ảnh đã được đối chiếu: không thấy phát hiện hoặc gửi trễ ở
  backend. Để kiểm tra việc người dùng thấy hai thông báo cùng lúc, cần ghi
  mốc rút/cắm nguồn và thời điểm điện thoại nhận/hiển thị tin. Nếu lần thử
  tái diễn và backend thực sự không phát hiện sau timeout, lấy thread dump
  trong lúc ESP đang tắt và đã quá timeout.

Đợt rà soát này chỉ bổ sung kiểm thử và tài liệu. **Chưa sửa logic production,
chưa thay JAR, chưa khởi động lại backend, chưa đổi timeout hoặc cấu hình ESP.**
