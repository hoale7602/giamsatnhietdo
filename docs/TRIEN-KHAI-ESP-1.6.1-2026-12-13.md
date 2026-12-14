# ThermoLink ESP32 1.6.1 • Kiểm tra và triển khai ngày 13/12/2026

> Bản trung gian 1.6.1 dùng để chẩn đoán. Xem [bản vá 1.6.2](TRIEN-KHAI-ESP-1.6.2-2026-12-13.md) để biết thay đổi tiếp theo.

Giờ Việt Nam (UTC+7). Một bo ESP32 COM5, mạng Wi-Fi của dự án. Máy chủ chạy backend của đợt 1.6.0. Giao diện [localhost:8080](http://localhost:8080/), API HTTPS trên 192.168.1.6 cổng 8444 và MQTT/TLS cổng 8883.

## Cơ sở chẩn đoán

SQL từ 18:11 đến lần đọc lúc khoảng 20:18 có **1.391 mẫu live** của một lần khởi động. 54 khoảng liên tiếp trên 10 giây, hai khoảng trên 30 giây và khoảng lớn nhất 63,642 giây. Khoảng đo này khác cửa sổ 145 giây so sánh trực tiếp bên dưới. [Số liệu SQL nền](../.build/fix-1.6.1/baseline-sql.txt)

- **Wi-Fi.** Bo báo đã tắt chế độ ngủ modem. Trong 60 lần đo từ máy chủ, ESP không trả lời 7 lần trước hạn 950 ms. Ba trong bảy lần đó gateway cũng không trả lời. Cả máy chủ và ESP đều dùng Wi-Fi. Ping trễ không xác định được chính xác tỷ lệ mất khung vô tuyến, cũng không đủ quy nguyên nhân cho riêng bo.
- **MQTT.** Đường gửi cũ đặt cả mẫu live vào hàng đợi SDK. Khi hết 4 giây, ứng dụng có thể phải chuyển sang HTTPS dù chưa biết broker đã nhận mẫu hay chưa. Trên cùng một mã mẫu, lần thử lại luôn giữ nguyên danh tính để máy chủ chống trùng. Có biên nhận SQL mà bo chưa thấy ACK là tình huống có thể xảy ra.
- **TCP/TLS.** Thời gian 3,2 giây trước đây bao gồm cả kết nối TCP và bắt tay TLS. Nhiều lỗi nền xuất hiện sát giới hạn này. Lúc tìm broker mới, logic cũ có thể mở HTTPS khi tác vụ MQTT còn đang tạo hoặc hủy kết nối. Heap tối thiểu toàn phiên trước là 2.040 byte. Đây không phải số đo riêng tại thời điểm timeout.
- **Lưu lịch sử.** Cách tính chỉ số theo phút chia dư 1.440 khiến điểm cũ gặp lại cùng tên tệp vào ngày sau. Bản cũ chỉ xét thời gian trong một ngày khi gửi bù và có thể thay tệp chưa ACK. Máy chủ SQL nhận lịch sử đến 7 ngày, xem [TelemetryService.java](../backend/src/main/java/vn/iot/thermo/TelemetryService.java).

## Bản vá

1. [TelemetryWifi.h](../ESP32_OLED_Test/TelemetryWifi.h) dùng HT20 trên STA khi khởi tạo và sau khi khởi động lại driver. Ghi kênh, băng thông và RSSI, giữ tự chọn AP. Không thay công suất phát, mật khẩu, cấu hình router hoặc thiết lập nguồn của Windows.
2. [TelemetryMqtt.h](../ESP32_OLED_Test/TelemetryMqtt.h) gửi trực tiếp bản tin live và probe từ tác vụ MQTT chuyên trách, vẫn QoS 1. Gửi bù dùng hàng đợi. Khi SDK báo kết quả gửi chưa chắc chắn, giữ định danh và theo dõi ACK.
3. [CloudTelemetry.h](../ESP32_OLED_Test/CloudTelemetry.h) điều phối phiên TLS. Khi chuyển sang dự phòng, yêu cầu dừng MQTT và chờ tác vụ đóng phiên trước khi cấp phát cho HTTPS trong hoạt động bình thường. Thử kết nối lại MQTT sau 15 giây. Cần probe thành công trên cùng phiên đăng ký và ACK ứng dụng cho mẫu live mới trước khi công nhận phục hồi. Giới hạn kết nối HTTPS dự phòng 4,6 giây, toàn yêu cầu 5,8 giây, thử lại sớm khi lỗi. Không tắt xác minh chứng chỉ.
4. [TelemetryFlash.h](../ESP32_OLED_Test/TelemetryFlash.h) giữ định dạng cũ. Ghi và đọc kiểm tra tệp tạm, chuyển tệp cũ sang ô trống rồi mới đổi tên tệp mới. Khôi phục tệp tạm hợp lệ sau reset. Duyệt theo ô vật lý, kể cả điểm cũ hơn 24 giờ. Khi ACK khớp thiết bị, phiên khởi động, số thứ tự và thời điểm đo mới xóa. Gửi bù chỉ chạy khi còn dư thời gian trước lượt live, giảm tần suất nếu thất bại.

**Giới hạn lưu trữ.** Giữ một điểm đại diện mỗi phút. 1.440 tên chính và 1.440 tên dự phòng là giới hạn logic, dung lượng thực phụ thuộc LittleFS. Khi hết chỗ hoặc gặp tệp hỏng, bảo toàn dữ liệu cũ, cảnh báo và thử lại. Không thể bảo đảm ghi được điểm mới khi flash đầy. Tối đa 8 tệp cách ly khi API trả 400/409. Không thể khôi phục bằng bản vá các điểm đã bị ghi đè trước khi triển khai.

## Xác minh trước khi nạp

- [Bộ kiểm thử host](../.build/fix-1.6.1/host.log) gồm Wi-Fi, MQTT bất đồng bộ, flash và ba nhóm kiểm tra chính sách. Hai lượt chạy khi biên dịch song song trượt điều kiện số vòng lặp trong 500 ms ở mô phỏng MQTT. Lượt chạy riêng đạt, không hạ yêu cầu thời gian. Kiểm thử mô phỏng không thay cho đo trên thiết bị.
- [Kiểm thử flash](../tools/firmware_host_tests/flash_buffer.cpp) mô phỏng trùng ô sau 48 giờ, lỗi ở cả hai thao tác đổi tên, ACK sai, thiết bị khác, hết ô trống, tệp hỏng và thử lại. Không chủ động làm đầy đĩa hoặc ngắt nguồn bo đang vận hành.
- [Kết quả biên dịch](../.build/fix-1.6.1/final-build.log) với Arduino ESP32 3.3.12 và bảng phân vùng riêng. Dùng giới hạn thực 2.883.584 byte cho app0. Ảnh ứng dụng 2.152.912 byte, dư 730.672 byte. [Tệp ứng dụng 1.6.1](../.build/fix-1.6.1/release/thermolink-esp32-1.6.1.bin) chỉ dùng tại 0x10000. [SHA-256](../.build/fix-1.6.1/release/SHA256SUMS.txt).
- [Đối chiếu phiên bản cũ và phân vùng](../.build/fix-1.6.1/deploy/verify-previous.log) thành công. [Quá trình nạp](../.build/fix-1.6.1/deploy/write.log) mất 128,2 giây, công cụ xác nhận hash. Chỉ ghi ứng dụng, không xóa NVS hoặc định dạng lại LittleFS. Cảnh báo gián đoạn trong thời gian nạp đóng lúc 20:37:25. Không thay JAR, tường lửa hoặc dừng broker. [Bản quay lại 1.6.0](../.build/fix-1.6.1/deploy/rollback-1.6.0.bin) cũng là ảnh ứng dụng. Nếu hạ phiên bản, bản cũ không duyệt được ô dự phòng mới và vẫn có nguy cơ ghi đè ô chính.

## Thử phục hồi trên COM5

[Log Serial khi khởi động](../.build/fix-1.6.1/deploy/upgrade.jsonl) và [đối chiếu SQL](../.build/fix-1.6.1/deploy/upgrade-sql.json) ghi nhận 14/14 ACK live có biên nhận, gồm 11 MQTT và 3 HTTPS. Không có lần reset ngoài lần khởi động sau nạp.

| Giờ | Quan sát |
|---|---|
| 20:37:13–20:37:20 | Khởi động 1.6.1, kết nối lại IP 192.168.1.8, HT20 kênh 5, đồng bộ giờ TLS, ACK MQTT đầu tiên. |
| 20:37:37 | Lệnh USB `cloud mqtt-test fallback` đóng riêng phiên MQTT của bo, chặn thử lại ban đầu 8 giây. Không dùng lệnh này để mô phỏng mọi dạng lỗi mất gói hoặc broker ngừng đáp ứng. |
| 20:37:41–20:37:51 | Ba mẫu nhận ACK qua HTTPS, log tương thích ghi `via=HTTP`. |
| 20:37:57 | Trở lại MQTT sau khi probe và mẫu live đều được xác nhận. |
| 20:38:07–20:38:13 | Lệnh `cloud wifi-test disconnect` ngắt STA một lần. SDK báo lỗi đọc trên kết nối cũ khi ngắt. Nhận lại IP lúc 20:38:11, ACK MQTT lúc 20:38:13. Có 4 ACK MQTT trước khi kết thúc phép thử. |

**Gửi bù thực tế.** Trong phép thử có 3 ACK lịch sử. Hai biên nhận ngoài luồng live được ghi mới cho điểm đã cũ 2.794 và 7.105 phút, đều quá 24 giờ. Điểm mang số 3024 đã có biên nhận trước đó. Không cộng lần xác nhận lại thành dữ liệu mới. Mẫu cũ số 105 bị server từ chối với `SAMPLE_TOO_OLD` và đã được chuyển sang `/thermo/reject1`. [Đối chiếu các số thứ tự](../.build/fix-1.6.1/deploy/backfill-check.txt) và [kết quả SQL sau thử](../.build/fix-1.6.1/deploy/sql-early.txt). Số thứ tự có thể lặp giữa các lần khởi động, định danh đầy đủ gồm cả mã phiên.

## So sánh các lần đo 145 giây

Không chủ động ngắt kết nối trong các khoảng này. Mỗi lượt đo ping gồm 60 cặp kiểm tra song song từ máy chủ đến ESP và gateway, chờ tối đa 950 ms. Thời điểm và điều kiện sóng khác nhau giữa các lượt. Số ACK đếm theo mã mẫu riêng biệt trên Serial. Độ trễ MQTT là thời gian của lượt gửi thành công trên bo, không phải tuổi mẫu và không tính lượt gửi thất bại.

| Chỉ số | 1.6.0 lúc 20:18:52 | 1.6.1 lúc 20:38:31 | 1.6.1 lúc 20:41:15 |
|---|---:|---:|---:|
| Biên nhận live ở SQL | 24 | 24 | 27 |
| ACK khớp SQL / ACK quan sát | 22/22 | 24/24 | 27/27 |
| Khoảng trống live lớn nhất (giây) | 14,768 | 23,496 | 14,463 |
| MQTT trung vị (ms) | 801 | 173 | 173 |
| MQTT phân vị 95 (ms) | 2.292 | 1.561 | 216 |
| ACK MQTT / HTTPS | 18 / 4 | 23 / 1 | 25 / 2 |
| Lỗi kết nối hoặc hết hạn phản hồi HTTPS ghi trên Serial | 6 | 3 | 1 |
| Ping ESP quá hạn | 7/60 | 13/60 | 6/60 |
| Ping gateway quá hạn | 3/60 | 2/60 | 5/60 |
| RSSI trung vị (dBm) | −69,5 | −62 | −62 |

**Điểm bất thường lúc 20:39.** Mẫu 60 chờ quá hạn MQTT, rồi nhận ACK qua HTTPS. Mẫu 65 gặp hai lần timeout TCP/TLS và bị thay bằng mẫu mới sau 10,943 giây. Mẫu 70 thử HTTPS không thành công rồi được xác nhận qua MQTT lúc 20:39:42. Log ping cho thấy 10 lượt đến ESP quá hạn từ 20:39:14 đến 20:39:40 trong khi gateway trả lời. Đây là dấu hiệu bất ổn trên đường tới bo, chưa xác định được chính xác nguyên nhân. Không có bằng chứng rằng cứ tăng thời hạn chờ là khắc phục được sự cố này.

- Trước nạp có [kết quả SQL](../.build/fix-1.6.1/deploy/baseline-sql.json), [thống kê Serial](../.build/fix-1.6.1/deploy/baseline-metrics.json) và [ping](../.build/fix-1.6.1/ping-before.csv).
- Lượt 1 có [kết quả SQL](../.build/fix-1.6.1/deploy/pilot-sql.json), [thống kê Serial](../.build/fix-1.6.1/deploy/pilot-metrics.json) và [ping](../.build/fix-1.6.1/ping-after.csv).
- Lượt 2 có [kết quả SQL](../.build/fix-1.6.1/deploy/repeat-sql.json), [thống kê Serial](../.build/fix-1.6.1/deploy/repeat-metrics.json) và [ping](../.build/fix-1.6.1/ping-repeat.csv).

## Kết luận về 1.6.1

Từ sau nạp tới 20:43:50 có 72 biên nhận live, cùng một mã phiên, 5/5 phút trọn vẹn có lịch sử, không trùng mã hoặc có biên nhận treo. Ghi nhận hai lần trở lại MQTT sau lỗi tự phát và một lần sau ngắt có kiểm soát. Ở lượt 2, bo không quan sát được ACK live cho mẫu 183, SQL lưu dưới dạng ngoài luồng live. [Tổng hợp SQL](../.build/fix-1.6.1/deploy/sql-all.txt) và [kiểm tra từng mẫu](../.build/fix-1.6.1/deploy/retained.txt).

Không có biên nhận của mẫu 65 lúc đối chiếu. Bản 1.6.1 mới chỉ tránh ghi đè dữ liệu đã lưu. Việc một điểm khác cùng phút đã được ghi có thể làm mất cơ hội lưu riêng mẫu lỗi. Bản 1.6.2 bổ sung lưu đúng mẫu theo mã phiên, số thứ tự và thời gian khi truyền thất bại. Điểm 65 trước đây không thể được tạo lại từ kết quả đo khác. Không ghi nhận log ghi đè sau khi nạp 1.6.1. Chưa thể kết luận HT20 loại bỏ mất gói. Lượt đầu có 13 lần ping quá hạn, lượt 2 có 6 và trong đó có 5 lần gateway cũng không trả lời.

