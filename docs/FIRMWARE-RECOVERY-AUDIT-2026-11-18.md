# Rà soát phục hồi kết nối và độ bền ESP — 18/11/2026

## Kết luận từ bằng chứng

ESP 1.3.3 có tình huống vẫn báo kết nối Wi-Fi, cảm biến vẫn đo, nhưng TCP/API
timeout kéo dài. Firmware cũ thử lại HTTP với backoff tối đa 60 giây mà
không chủ động nối lại Wi-Fi trong tình huống này. Backend vẫn phát hiện
thiếu telemetry và gửi cảnh báo theo thời gian của nó; nhãn Wi-Fi trên OLED
không chứng minh server đang nhận dữ liệu.

Bản ghi 17/11 kết thúc lúc 23:12:05. Trước đó, đến 23:11:26 ESP đã gửi lại
thành công với **cùng Boot ID** `cd231c1fe5d2403406943eed7d797d66`, sau khi
bỏ mẫu cũ bị HTTP 400. Đây là phục hồi không có reboot trong bản ghi,
không phải chứng cứ đã sửa nguyên nhân mạng. Phiên ghi cũ không còn chạy
vào lúc tiếp tục công việc ngày 18/11; không có dữ liệu Serial liên tục
qua đêm để kết luận về khoảng thời gian này.

Trong các dòng live của bản ghi 17/11 có 5 điểm heap lúc ACK, từ 115.904
đến 115.488 byte, dao động 115.488–119.528 byte; chênh đầu/cuối -416 byte.
Đã loại các dòng lịch sử do `log show` in lại. Số điểm ít và tải mạng khác
nhau nên **không đủ kết luận có hoặc không có rò rỉ bộ nhớ**. Nhiệt độ vẫn
cập nhật trong đợt lỗi, không thấy dấu hiệu toàn bộ MCU treo trong đoạn đó.

## Bằng chứng mới trên COM4, trước khi nạp

User xác nhận COM4. Đọc được firmware 1.3.3, đúng device
`de04b987-8036-4a1f-87c1-dd9396e97e9f`, IP 192.168.1.194, API
192.168.1.133:8080, trạng thái APPROVED.

- Boot `25893219457d76552effa0f70961c424`: log reset=9 (BROWNOUT), ban đầu
  ACK bình thường; 20:33:10 timeout HTTP 20 giây, 20:33:17 timeout TCP 5 giây,
  RSSI khoảng -47 đến -49 dBm, nhiệt độ vẫn cập nhật.
- Boot tiếp theo `750709eca7daa037a0e0b04288bfad11` cũng ghi BROWNOUT;
  heap ACK 119.760/119.824 byte, stackMin 4.816 byte.
- **20:36:38.962 thu trực tiếp `E BOD: Brownout detector was triggered`**,
  sau các timeout HTTP/TCP. ESP khởi động lại thành boot
  `c7264631f35065013c86fcec22bac200`, reset=9 BROWNOUT; ACK trở lại lúc
  20:36:45. Đây là sự kiện trực tiếp, không phải log cũ in lại. Xảy ra
  trước thao tác upload của Codex (bắt đầu khoảng 20:37).

BROWNOUT là reset do bộ phát hiện sụt điện áp, không phải kết luận tràn
bộ nhớ. **User xác nhận có thao tác nguồn/USB cả khoảng 20:31, 20:33 và
20:36:38**; không dùng ba lần này làm bằng chứng ESP tự reset khi chạy lâu.
Không dùng dấu hiệu này để khẳng định nguyên nhân của mọi timeout mạng.
Không vô hiệu hóa brownout detector để che lỗi nguồn.

Request `578da8a4-00000029`: ESP timeout lúc 20:36:14.858, phase STATUS,
TCP 24 ms, chưa có byte phản hồi; backend kết thúc lúc 20:36:54.862 với
HTTP 408, `failure=BODY_IO`, `cause=SocketTimeoutException`,
`READ_BODY_OR_DISPATCH=60008` ms. Đây là bằng chứng request không được
đọc hoàn chỉnh trong thời hạn ở backend; không chứng minh SQL/Firebase
là nguyên nhân hay việc gom write chắc chắn sửa được đường truyền.

## Bản sửa firmware 1.3.4

1. Phục hồi Wi-Fi khi có ít nhất 3 lỗi transport kéo dài tối thiểu 60 giây,
   hoặc Wi-Fi disconnected 60 giây. Khoảng cách nối lại tăng 2 → 4 → 8 →
   tối đa 10 phút; phản hồi HTTP 200 đưa về 2 phút. HTTP 4xx/5xx không kích
   hoạt nối lại. Tạm ngưng phục hồi trong cấu hình BLE; giữ NVS và danh tính.
2. OLED thể hiện trạng thái API theo tuổi số đo đã ACK, không dựa riêng vào
   Wi-Fi. ACK mẫu cũ không được làm hiện trạng thái số đo mới.
3. Watchdog loop 30 giây, panic/reset; watchdog này cũng giữ giám sát idle
   theo cấu hình SDK nhưng dùng deadline 30 giây. Heartbeat worker riêng
   120 giây, loop yêu cầu restart nếu worker không tiến triển và không
   trong chế độ cấu hình. Backoff/lỗi HTTP thông thường không gây restart.
4. Lịch retry và uptime telemetry dùng monotonic 64 bit, tránh mốc tràn
   millis 32 bit khoảng 49,7 ngày. Counter lỗi bão hòa thay vì quay về 0.
5. Log HEALTH mỗi phút/`cloud status`: heap hiện tại, low-water mark,
   block trống lớn nhất và stack còn trống thấp nhất. Cảnh báo largest
   dưới 8 KiB hoặc stack dưới 1 KiB; không reboot do dao động heap đơn lẻ.
6. Kiểm tra cấp phát/kích thước JSON và HTTP; gom header/body vào một lần
   ghi, tắt Nagle. Giải phóng protocomm nếu khởi tạo BLE thất bại. Queue,
   lịch sử log, buffer Serial và bộ đệm cấu hình đều có giới hạn cố định.

Không thay backend, ngưỡng cảnh báo hay nội dung Telegram trong đợt này.
Không coi watchdog là bằng chứng đã loại bỏ mọi nguyên nhân treo.

## Kiểm thử và triển khai

- `tools/test_telemetry_health.cpp`: 6 nhóm static_assert đã PASS với
  toolchain Xtensa C++17, -Wall -Wextra -Werror. Bao gồm ngưỡng/cooldown,
  HTTP 4xx/5xx, cấu hình BLE, mất mạng mô phỏng 7 ngày, qua mốc 49,7 ngày,
  uptime 1 năm, bão hòa counter, trạng thái OLED và deadline heartbeat.
- `tools/test_summarize_esp_health.py`: 3 test PASS, kiểm tra loại log in
  lại, tách baseline khi reboot và không nhầm interleave tác vụ với reboot.
- Mô phỏng thời gian không phải soak test phần cứng 7 ngày/1 năm.
- Kết quả build/nạp/chạy thật được bổ sung dưới đây sau khi hoàn tất.

Build Arduino ESP32 core 3.3.12 đã PASS, FQBN
`esp32:esp32:esp32:PartitionScheme=no_ota,UploadSpeed=115200`:

- App: 2.012.629 / 2.097.152 byte (95%), tăng 5.880 byte so với build 1.3.3.
- RAM tĩnh: 77.952 / 327.680 byte (23%), tăng 72 byte.
- Dung lượng RAM tĩnh không thay thế việc đo heap/stack động lúc chạy.
- SHA-256 app binary:
  `7d2a4ff7e7568f3b856e97794c3797d7e832855b1e5827b4d247528d9239e694`.
- Giữ bố cục No OTA 2 MiB app; không yêu cầu erase-all/NVS.

Nạp COM4 thành công, esptool xác nhận **Hash of data verified**, rồi reset
để chạy firmware. Log sau nạp ghi 1.3.4, cùng device ID, APPROVED, cùng IP;
watchdog `setup result=0`. Boot ID mới
`55954b6e18e59273916f9bdd3dab4212`, reset POWER_ON sau upload.
SQL xác nhận firmware_version=1.3.4, mẫu sequence 26, uptime 52 giây.
Lúc uptime 61 giây: heap 119.580, largest 110.580, stackFree 4.768 byte;
low-water heap 96.216 byte. Đây là các mốc ban đầu, chưa phải kết luận
soak test dài hạn.

Đến khoảng 20:44 (gần 5 phút sau boot), vẫn cùng Boot ID; analyzer không
ghi nhận request API lỗi, Serial không ghi nhận reset mới. Năm điểm HEALTH
live: heap 119.580–119.648 byte, block lớn nhất giữ 110.580 byte;
stackFree ổn định 4.768 byte sau giai đoạn đầu. Low-water heap về 93.580
byte rồi giữ nguyên ở các mốc tiếp theo, khác với heap hiện tại vẫn cao.
Không thấy dấu hiệu heap tụt dần trong khoảng ngắn này.

**Giới hạn:** chưa chạy soak nhiều giờ/ngày; chưa chủ động gây treo worker
hoặc cắt đường truyền trên bản mới để xác minh watchdog/reconnect trên
radio thật. Chính sách đã qua kiểm thử C++, khởi tạo watchdog và đường
gửi thực tế đã xác minh, nhưng không coi đó là chứng minh mọi sự cố đã hết.
BLE Enterprise và nhánh khởi tạo BLE thất bại cũng chưa tái hiện trực tiếp.

Bộ ghi Serial COM4 và bộ đối chiếu backend đang chạy khi chốt báo cáo,
lưu vào `.build/serial-recovery-1.3.4-2026-11-18`. Để dừng/nhả COM4, tạo
file `STOP` trong thư mục đó. Chúng không tự khởi động lại sau khi máy
tắt/restart; trạng thái trong `status.json` chỉ đáng tin khi `updatedAt`
còn cập nhật. `health-summary.json` là snapshot lúc chạy công cụ tổng hợp,
không tự cập nhật theo bộ ghi. Không cam kết gửi thông báo chủ động vào
chat khi không có lượt xử lý đang hoạt động.

## Bản ghi để đối chiếu

- `.build/serial-watch-2026-11-17/health-summary.json`: thống kê heap cũ.
- `.build/serial-com4-before-recovery-2026-11-18/serial.log`: boot đầu và
  timeout mới trên firmware 1.3.3.
- `.build/serial-com4-preflash-2026-11-18/serial.log`: boot kế tiếp và
  trạng thái trước nạp.
- `.build/recovery-firmware-build.log`: kết quả biên dịch firmware.
- `.build/recovery-firmware-upload.log`: kết quả nạp và xác minh hash.
- `.build/serial-recovery-1.3.4-2026-11-18/serial.log`, `analysis.json`,
  `health-summary.json`: bản ghi và đối chiếu sau nạp.

Sau nạp cần đối chiếu Serial và SQL để xác nhận version, cùng device ID,
ACK đúng mẫu, heap/largest/stack và lý do reset. Chạy dài trong cùng tải
để xem baseline heap/largest có giảm liên tục hay không; kiểm tra cả
khoảng lỗi mạng và phục hồi. Không chỉ dựa vào heap tối thiểu từ boot vì
giá trị đó chỉ có thể giữ nguyên hoặc giảm.
