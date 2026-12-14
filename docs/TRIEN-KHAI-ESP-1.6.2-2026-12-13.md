# ThermoLink ESP32 1.6.2 • Kết quả ngày 13/12/2026

Một bo ESP32 trên COM5, cùng Wi-Fi, cấu hình MQTT và backend SQL của dự án. Giờ Việt Nam (UTC+7). [Báo cáo bản trung gian 1.6.1](TRIEN-KHAI-ESP-1.6.1-2026-12-13.md) có số liệu nền trước sửa, phân tích mã nguồn và kiểm tra gửi bù lịch sử trên bo.

## Những thay đổi đã triển khai

- **Wi-Fi.** Dùng băng thông 20 MHz cho STA và áp dụng lại sau khi khởi động driver. Giữ tự chọn AP. Ghi RSSI, kênh và chế độ ngủ để chẩn đoán. Không thay đổi mật khẩu, router, tường lửa hoặc cấu hình nguồn của máy tính.
- **TCP/TLS.** MQTT gửi ngay bản tin live và probe từ tác vụ riêng. Khi chuyển sang HTTPS, chờ tác vụ đóng MQTT để tránh cấp phát đồng thời hai phiên TLS trên bo ít RAM. Thời hạn kết nối HTTPS dự phòng tăng từ 3,2 lên 4,6 giây và toàn yêu cầu từ 4 lên 5,8 giây. Sau khi xác minh broker, cần ACK của mẫu live trước khi công nhận đã trở về MQTT. Giữ xác minh CA, địa chỉ và ngày hiệu lực.
- **Flash.** Khi trùng ô sau 24 giờ, firmware chuyển điểm chưa có ACK sang ô trống, kiểm tra tệp tạm và phục hồi nếu bị ngắt giữa hai thao tác đổi tên. Duyệt lại cả điểm cũ hơn một ngày. Trong thử nghiệm 1.6.1, SQL xác nhận lưu thêm hai điểm lịch sử cũ 2.794 và 7.105 phút. Điểm bị từ chối do quá hạn được cách ly. [Đối chiếu SQL](../.build/fix-1.6.1/deploy/retained.txt).
- **Lỗi phát hiện thêm trong lúc thử.** Mẫu 65 của phiên 1.6.1 bị quá hạn, không có biên nhận khi đối chiếu. Một điểm khác của cùng phút có thể đã chiếm ô. Bản 1.6.2 lưu đúng mẫu khi đường truyền trả lỗi, khi mất liên kết giữa lúc gửi hoặc khi có phản hồi từ 500 trở lên. Trước khi nhường lượt cho mẫu mới, firmware thử lưu lại nếu chưa thành công. Kiểm tra mã phiên, số thứ tự, thời điểm đo và thiết bị trước khi xóa theo ACK. Hai điểm khác nhau cùng phút có thể được gửi bù riêng. SQL vẫn chỉ hiển thị một điểm đại diện cho mỗi phút.

Mã nguồn chính gồm [CloudTelemetry.h](../ESP32_OLED_Test/CloudTelemetry.h), [TelemetryFlash.h](../ESP32_OLED_Test/TelemetryFlash.h), [TelemetryWifi.h](../ESP32_OLED_Test/TelemetryWifi.h), [TelemetryMqtt.h](../ESP32_OLED_Test/TelemetryMqtt.h) và [TelemetryHealth.h](../ESP32_OLED_Test/TelemetryHealth.h).

## Kiểm thử và nạp bo

- [Kiểm thử host](../.build/fix-1.6.2/host.log) đạt cho phiên Wi-Fi, tác vụ MQTT, flash và ba nhóm chính sách. [Ca hồi quy](../tools/firmware_host_tests/flash_buffer.cpp) tạo hai mẫu 60 và 65 cùng phút, mô phỏng reset và kiểm tra cả hai còn nguyên bất kể thứ tự duyệt. ACK sai thời gian không được xóa tệp. Cũng mô phỏng lỗi ở hai thao tác đổi tên, trùng ô sau 48 giờ, hết ô dự phòng, khác thiết bị và tệp hỏng. Không cố tình làm đầy flash hay cắt nguồn trên bo đang vận hành.
- [Biên dịch](../.build/fix-1.6.2/final-build.log) bằng Arduino ESP32 3.3.12 theo cấu hình dự án. Ảnh ứng dụng 2.155.328 byte, còn 728.256 byte trong phân vùng 2.883.584 byte. [Bản phát hành](../.build/fix-1.6.2/release/thermolink-esp32-1.6.2.bin) và [SHA-256](../.build/fix-1.6.2/release/SHA256SUMS.txt).
- [Kiểm tra trước nạp](../.build/fix-1.6.2/deploy/verify-previous.log) đối chiếu ứng dụng 1.6.1 và bảng phân vùng tại 0x8000. [Ghi và xác minh](../.build/fix-1.6.2/deploy/write.log) qua COM5 ở 115200, chỉ ghi ứng dụng tại 0x10000. Không xóa toàn bộ flash, NVS, danh tính hoặc lịch sử. Các lần nạp tạo gián đoạn có kế hoạch, không tính vào khoảng đo sau nạp. [Ảnh 1.6.1 để khôi phục](../.build/fix-1.6.2/deploy/rollback-1.6.1.bin) không có bản vá lưu riêng mẫu lỗi. Cả hai tệp .bin chỉ dùng cho ứng dụng, không ghi tại địa chỉ 0.
- API được kiểm tra qua CA của dự án ở `https://192.168.1.6:8444`. Broker là `192.168.1.6:8883`, sử dụng TLS. Không tắt dịch vụ máy chủ hay broker khi thử ngắt. Chuỗi `via=HTTP` trên Serial là nhãn cũ cho HTTPS. [Giao diện](http://localhost:8080/) giữ nguyên.

## Kiểm tra phục hồi trên bo

[Thông tin lần nạp và mã băm](../.build/fix-1.6.2/deploy/deployment.json) • [Serial](../.build/fix-1.6.2/deploy/upgrade.jsonl) • [Đối chiếu SQL](../.build/fix-1.6.2/deploy/upgrade-sql.json)

| Giờ | Sự kiện trên COM5 |
|---|---|
| 20:52:40–20:52:50 | Khởi động 1.6.2, xác nhận đúng thiết bị, broker, API và ACK MQTT đầu tiên. |
| 20:53:05 | Sau 4 ACK MQTT, lệnh USB `cloud mqtt-test fallback` đóng phiên MQTT của bo và chặn kết nối lại trong 8 giây đầu. |
| 20:53:09–20:53:19 | Mẫu 14, 16 và 19 được xác nhận qua HTTPS. |
| 20:53:25 | Mẫu 22 có ACK qua MQTT, khoảng 20 giây sau khi chủ động ngắt phiên. |
| 20:53:35–20:53:41 | Lệnh `cloud wifi-test disconnect` ngắt STA một lần. Kết nối TLS cũ báo lỗi đọc khi ngắt. Bo lấy lại IP lúc 20:53:39 và nhận ACK MQTT sau 5,87 giây kể từ khi ngắt. |
| 20:53:56 | Có 4 ACK MQTT mới sau khi Wi-Fi phục hồi. Không ghi nhận reset ngoài kế hoạch. |

Trong lần thử này, SQL khớp 14/14 ACK live (11 MQTT, 3 HTTPS). Khoảng cách lớn nhất giữa hai biên nhận live là 9,303 giây. Phép thử chỉ ngắt phiên của bo, chưa mô phỏng broker treo hoàn toàn.

## Đo khi không chủ động ngắt kết nối

Cùng quy trình 145 giây. Máy chủ gửi 60 cặp ping song song tới ESP và gateway, hạn 950 ms. Độ trễ ACK chỉ tính các giao dịch MQTT thành công, không bao gồm lần thử thất bại. Hai đợt diễn ra khác thời điểm và điều kiện sóng.

| Chỉ số | 1.6.0 lúc 20:18:52 | 1.6.2 lúc 20:53:57 |
|---|---:|---:|
| Biên nhận live ở SQL | 24 | 21 |
| ACK khớp SQL / ACK quan sát | 22/22 | 20/20 |
| Khoảng cách live lớn nhất (giây) | 14,768 | 29,149 |
| Thời gian chờ ACK MQTT trung vị (ms) | 801 | 153 |
| Phân vị 95 (ms) | 2.292 | 1.685 |
| ACK MQTT / HTTPS | 18 / 4 | 15 / 5 |
| Log lỗi kết nối hoặc hết hạn phản hồi HTTPS | 6 | 4 |
| Ping ESP quá hạn | 7/60 | 11/60 |
| Ping gateway quá hạn | 3/60 | 5/60 |
| RSSI trung vị (dBm) | −69,5 | −65 |

[Serial](../.build/fix-1.6.2/deploy/pilot.jsonl) • [Thống kê](../.build/fix-1.6.2/deploy/pilot-metrics.json) • [So khớp SQL](../.build/fix-1.6.2/deploy/pilot-sql.json) • [Ping theo thời điểm](../.build/fix-1.6.2/ping-after.csv)

MQTT phản hồi nhanh hơn ở các lượt thành công. Tuy vậy, số biên nhận live giảm và khoảng gián đoạn dài nhất tăng. Cả hai lần chờ MQTT quá hạn đều ở bước chờ broker xác nhận. Có 4 lỗi mở kết nối TCP/TLS sau khoảng 4,6 giây. Bo tự trở lại MQTT lúc 20:54:35 và 20:56:03. Không đủ bằng chứng để tách số lỗi TCP khỏi lỗi bắt tay TLS theo thông báo chung này.

Trong 11 lượt ping ESP quá hạn, 5 lượt gateway cũng quá hạn và 6 lượt gateway trả lời đúng hạn. Máy chủ và ESP cùng dùng Wi-Fi. ICMP quá hạn có thể do gói trễ hoặc mất ở một trong hai chiều. Kết quả không chứng minh tỷ lệ mất khung Wi-Fi trên ESP hay xác định lỗi riêng của router. Cần đo đối chứng từ máy chủ nối dây cùng LAN để loại bớt ảnh hưởng của Wi-Fi phía máy chủ.

## Kiểm tra ghi đè trên bo thật

Trong lần đo, ô 834 đang chứa mẫu 38. Khi 44 rồi 49 lần lượt gặp lỗi, bo chuyển 38 và 44 sang ô 1440 và 1441. Mẫu 49 nằm ở ô chính. Cả 44 và 49 hết hạn gửi live, nhưng đều có `exactCheckpoint=1`. Ở phút sau, bo chuyển mẫu 68 sang ô 1442 để giữ mẫu lỗi 79 ở ô 835. Đây là tình huống phát sinh tự nhiên. Không dùng lệnh USB để tạo lỗi trong khoảng này.


