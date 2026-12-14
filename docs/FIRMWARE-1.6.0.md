# ThermoLink ESP32 1.6.0

**Cập nhật máy chủ trước khi nạp ESP.** Bản này thay đổi giao thức API. Máy chủ chỉ có HTTP 8080 sẽ không nhận được đăng ký, đồng bộ giờ LAN và dữ liệu dự phòng từ firmware mới. Không xóa NVS, danh tính thiết bị, CA hoặc phân vùng lịch sử.

## Gói đã biên dịch

Bản kiểm tra tại [thư mục release](../.build/fix-1.6.0/release/) gồm ứng dụng ESP32, máy chủ kèm giao diện và tệp SHA-256. Dùng bản JAR mới khi khởi động lại dịch vụ theo kế hoạch. Lệnh sau chạy từ gốc dự án, sau khi đã dừng phiên backend cũ.

```powershell
.\scripts\start-local.ps1 -Artifact .\.build\fix-1.6.0\release\thermolink-server-1.6.0.jar
```

Đây là gói thử cho cấu hình phần cứng của dự án. Tệp `thermolink-esp32-1.6.0.bin` chỉ chứa ứng dụng, dùng với bootloader và phân vùng đã khớp của bản 1.5.10. Không dùng tệp này như một ảnh flash toàn bộ. Nếu cấu hình phần cứng hoặc CA khác, cần biên dịch lại.

## Triển khai

1. Kiểm tra chứng chỉ và khóa máy chủ đã có tại `secrets/mqtt/server.crt` và `secrets/mqtt/server.key`. Trường SAN của chứng chỉ cần có IP LAN của API. Kiểm tra CA trong `ESP32_OLED_Test/MqttCa.local.h` khớp với `secrets/mqtt/ca.crt`. Dự án dùng chung CA cho broker và API. Không sao chép khóa riêng vào ESP hoặc web. Khi triển khai riêng, có thể cấu hình `app.ingest.certificate` và `app.ingest.private-key` để dùng chứng chỉ dịch vụ khác do cùng CA cấp.
2. Xây dựng lại web và backend. Khi chạy từ gốc dự án bằng `scripts/start-local.ps1`, nếu có cả hai tệp chứng chỉ và khóa, script bật cổng HTTPS 8443 bên cạnh giao diện cũ. Nếu chạy JAR trực tiếp, đặt `--app.ingest.https-port=8443`. Chỉ cho phép kết nối từ mạng thiết bị cần thiết. Chứng chỉ được nạp khi khởi động backend.
3. Trước khi nâng cấp thiết bị, kiểm tra bằng máy tin cậy trong cùng LAN. Thay IP ví dụ bằng IP đúng trong chứng chỉ. Không bỏ qua xác minh TLS.

```powershell
curl.exe --cacert ./secrets/mqtt/ca.crt https://192.168.1.20:8443/api/ingest/clock
```

Kết quả cần có `epochMillis` gần giờ hiện tại. Endpoint lấy giờ chỉ chấp nhận HTTPS và không yêu cầu khóa thiết bị. Các endpoint ingest trước đó vẫn phục vụ máy khách cũ trong giai đoạn chuyển đổi. Sau khi chuyển hết các ESP, giới hạn quyền truy cập HTTP cũ tại mạng triển khai. Nếu khóa từng được gửi qua HTTP, cần xem xét thay khóa theo quy trình ghép lại thiết bị.

4. Biên dịch theo [README firmware](../ESP32_OLED_Test/README.md) với core 3.3.12. Dùng đúng `partitions.csv`, giới hạn `app0` là 2.883.584 byte. Không dùng merged binary để cập nhật thiết bị chứa NVS và dữ liệu. Giữ bản ứng dụng cũ để có thể quay lại.
5. Thử với một bo trước. Địa chỉ đề xuất là `https://IP:8443`. Firmware hiểu địa chỉ cũ `http://IP`, `http://IP:80` hoặc `http://IP:8080` là HTTPS cổng 8443. Cổng tùy chỉnh còn lại giữ nguyên số cổng nhưng luôn dùng TLS. HTTPS không ghi cổng dùng 443. Tên `http` trong giao thức BLE, USB và nhãn `via=HTTP` trong log cũ được giữ tương thích, không cho phép firmware hạ cấp sang HTTP rõ. OLED hiện HTTPS hoặc TLS DP.

## Thay đổi và giới hạn

| Vấn đề trong [báo cáo](esp-audit-2026-12-13/README.md) | Cách xử lý |
|---|---|
| P1-01, P2-01/02 | Không ép ngắt STA chỉ vì máy chủ im lặng. Chính sách reboot Wi‑Fi đòi hỏi STA thực sự dừng, không có IP, đã can thiệp driver, có ACK trước đó, đã qua ít nhất 120 giây từ ACK mới và còn quyền trong NVS. Watchdog của tác vụ độc lập. Ghi tóm tắt lần reset theo chính sách. Phân loại bằng chứng HTTP dùng cả status thô. |
| P1-02, P2-05/10 | Dùng ESP-TLS kiểm tra CA và tên máy. Cả API mang thông tin xác thực và MQTT kiểm tra thêm ngày hiệu lực bằng callback mbedTLS. Khi lấy giờ ban đầu, chỉ gửi yêu cầu thời gian không có thông tin xác thực, xác minh CA, tên và kiểm tra thời hạn theo giờ nhận được. Cần máy chủ và nguồn giờ đáng tin cậy. |
| P1-03, P2-07/09 | Thử lại lỗi quyền, chứng chỉ và đăng ký topic sau 30 giây. Báo khi MQTT owner không tiến triển trong 120 giây. Tách phục hồi phiên khỏi lựa chọn giao diện Ethernet. Không cưỡng bức giải phóng task đang giữ khóa. |
| P1-04/05 | Không phụ thuộc OLED để đo/gửi. Thử tạo lại worker sau lỗi cấp phát. Chỉ dùng mẫu từ sau đồng bộ SNTP hoặc giờ LAN. Kiểm tra lại đồng hồ khi API trả 400 với lý do CLOCK_AHEAD hoặc SAMPLE_TOO_OLD, tối đa một lần mỗi 30 giây. |
| P2-03/04 | Lỗi ứng dụng 5xx đã có PUBACK được phép gửi lại sau 2 giây, giữ nguyên định danh. Probe có thời gian chờ tăng dần và hàng đợi backend riêng. |
| P2-06 | Giữ 1.440 vị trí theo phút. Quay vòng khi điểm bị lỗi tạm thời. 400/409 được chuyển sang tối đa tám tệp `/thermo/reject0` đến `reject7` để rà soát, không tự gửi lại các tệp đã cách ly. Nếu vị trí cách ly đã có tệp, giữ điểm trong vòng thử lại. Bản ghi trong vòng vẫn có thể bị thay sau 24 giờ. |
| P2-08 | Chỉ lưu địa chỉ broker tự phát hiện sau ACK live MQTT mới. Giữ cấu hình BLE đang thử trong NVS cho đến khi chấp nhận hoặc thất bại ba lần trong cùng lần chạy. Thử lại cách nhau 60 giây và giữ cấu hình đang dùng khi thất bại. |

Đường chính gửi live khoảng 5 giây. Chờ ACK MQTT mỗi lượt 4 giây, hạn theo dõi bản tin 10 giây. Thời hạn tổng HTTPS trực tiếp 8 giây, dự phòng 4 giây và lịch sử 1,9 giây. Log DIAG báo thời gian TCP cộng TLS, mã lỗi, cờ xác minh, HTTP status và số byte. Khi heap thấp, firmware luân phiên giữa HTTPS và thử lại MQTT để tránh giữ đồng thời hai bộ đệm TLS lớn. Cần đo độ trễ khi chuyển đường trên bo thật.

## Nghiệm thu

- Dùng Serial 115200 và lệnh `cloud status`. Đối chiếu phiên bản, IP, giao thức, heap tối thiểu, khối trống lớn nhất, stack và ID của ACK với SQL. Không ghi bí mật vào log.
- Kiểm tra thiếu OLED, khởi động LAN không có Internet, mất AP, DHCP chậm, đổi IP, broker ngừng rồi hoạt động lại, chứng chỉ/quyền sai rồi được sửa, khôi phục sau 503 và kiểm tra điểm cách ly. Dùng bo thử và máy chủ thử riêng.
- Tách thử gây gián đoạn khỏi chạy ổn định 72 giờ. Dùng `tools/verify_live_pilot.ps1` để kiểm tra khoảng live, reset, ACK và độ phủ lịch sử. Xác nhận thêm ESP trở lại MQTT sau khi dự phòng.
- Cấu hình trên máy và NVS của bo không tự thay đổi khi biên dịch. Không kết luận đã sửa được mọi lần mất kết nối trước khi có kết quả trên thiết bị.

## Bằng chứng kiểm thử trong workspace

- [Backend và đóng gói](../.build/fix-1.6.0/package.log) có 49 kiểm thử đạt. Bao gồm H2, xác thực TLS qua Tomcat loopback với chứng chỉ tạm, API thời gian, thuật toán chống trùng, mã lỗi đồng hồ và tách probe khỏi đường gửi live.
- [Cấu hình Bluetooth](../.build/fix-1.6.0/ble-recheck.log) có 23 kiểm thử đạt. [Bản build giao diện](../.build/fix-1.6.0/frontend-build.log) đã được đóng vào JAR. Hai kiểm thử cấu hình địa chỉ bằng Python đạt.
- [Host C++](../.build/fix-1.6.0/host/verification.json) kiểm tra Wi‑Fi, owner MQTT, lưu đệm flash và ba nhóm kiểm tra chính sách tại lúc biên dịch. Phần cứng và một số lớp SDK được mô phỏng.
- Không ghi hoặc xóa dữ liệu SQL vận hành, không thay đổi thiết bị và không chạy thử ngắt AP trên hệ thống đang dùng.
