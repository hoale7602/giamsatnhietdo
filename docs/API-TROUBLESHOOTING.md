# Phân tích lỗi gửi dữ liệu ESP, firmware 1.3.1

Bản mới **1.3.2** thêm mã request, giai đoạn HTTP, errno, thông tin reset và
stack; backend có log thời gian, kiểm thử gây lỗi và sửa luồng ghi Firebase/SQL.
Xem [INGEST-DIAGNOSTICS.md](INGEST-DIAGNOSTICS.md) để cập nhật và điều tra tiếp.

## Kết quả kiểm tra log gửi ngày 14/11/2026

File gồm log firmware cũ, log 1.3.0 và các đoạn được in lại bằng `log show`.
Đoạn có timestamp từ lúc boot đến giây 577 có 6 lần lỗi TCP riêng biệt
(giây 96, 119, 137, 406, 559, 575), sau đó phục hồi trong 2–4 giây.
RSSI ở các dòng xác nhận khoảng -42 đến -45 dBm, heap khoảng 120 KB.
Không thấy sự kiện ngắt Wi-Fi trong đoạn có timestamp, ngoài lúc khởi động.
Đây là mạng personal trong log, không phải PEAP/RADIUS.

Địa chỉ API ESP đang lưu là `http://192.168.1.133:8080`, khớp IPv4 máy chủ
tại lúc kiểm tra. API localhost và qua IP LAN trên cùng máy đều trả 200 trong
8/8 yêu cầu mỗi địa chỉ. Ping từ máy chủ đến ESP `192.168.1.194` nhận 10/10
gói, RTT 42–113 ms. Đây là mẫu kiểm tra ngắn ở thời điểm khác với lỗi, không
loại trừ mất gói hoặc chậm mạng từng lúc; truy cập IP LAN trên chính máy chủ
cũng không kiểm tra đầy đủ đường TCP từ ESP qua điểm phát.

`HTTP -1` do ESP chưa mở được TCP, không phải mã HTTP của Spring Boot.
`HTTP -3` ở firmware cũ gộp nhiều lỗi: timeout đọc status/header, server đóng
kết nối sớm, định dạng HTTP không phù hợp hoặc vượt giới hạn. Không thể chỉ
dựa vào mã cũ để kết luận server trả dữ liệu sai.

## Những điểm đã sửa trong firmware 1.3.1

1. **TCP connect: 2500 → 5000 ms.** SDK core 3.3.12 trên máy đặt
   `CONFIG_LWIP_TCP_RTO_TIME=3000`. Timeout cũ ngắn hơn mốc retransmission ban
   đầu; nếu gói mở kết nối bị mất, ứng dụng có thể bỏ cuộc trước lần thử lại
   của TCP. Đây là yếu tố có thể làm lỗi tạm thời xuất hiện nhiều hơn, chưa
   phải bằng chứng rằng mọi lần lỗi trong log đều do mất SYN.
2. **HTTP response: 10 → 20 giây.** Backend chờ Firebase xác nhận `latest`
   rồi có thể ghi `history`, mỗi bước tối đa 8 giây. Deadline cũ có thể hết
   trước khi backend xử lý xong khi Firebase chậm.
3. Bổ sung lý do lỗi cụ thể, thời gian yêu cầu `ms`, RSSI và số lần lỗi liên tiếp.
   Không ghi nội dung request, mật khẩu hoặc token.
4. Bỏ dòng `waiting for sensor sample` ở khoảng chờ bình thường giữa hai mẫu.
   File người dùng có 247 dòng này, làm bộ đệm 40 dòng nhanh mất sự kiện lỗi.
   Cũng tránh lặp cảnh báo đợi NTP vì khoảng chờ mẫu đã đặt lại trạng thái log.

Timeout được thực hiện trong worker gửi dữ liệu, vòng đo/OLED vẫn chạy.
Giao thức HTTP/1.0, việc xác nhận Firebase, chu kỳ gửi bình thường, Wi-Fi đã lưu
và danh tính ESP được giữ. Backend không thay đổi trong lần sửa này.

Tham khảo cơ chế RTO: [Espressif ESP-IDF 5.5.1, cấu hình lwIP](https://github.com/espressif/esp-idf/blob/v5.5.1/components/lwip/Kconfig).
Giá trị 3000 ms đã được đối chiếu với `sdkconfig.h` của chính SDK đang build.

## Áp dụng và theo dõi

1. Đóng Serial Monitor và công cụ đang dùng COM3. Mở sketch
   `G:\IOT\CamBienNhietDo\ESP32_OLED_Test\ESP32_OLED_Test.ino`, nạp lại bằng
   ESP32 Dev Module, Flash 4MB, **No OTA (2MB APP/2MB SPIFFS)**,
   **Erase All Flash Before Sketch Upload = Disabled**.
2. Mở Serial Monitor 115200, Newline. Sau boot, `log show` phải có Firmware 1.3.1.
   Có thể nhập `log clear` để xóa log trước khi bắt đầu theo dõi, rồi `log show`
   sau 10–15 phút. Không cần đổi cấu hình Wi-Fi/API hoặc ghép lại ESP.
3. Đọc lỗi mới: `TCP connect failed ... ms=5000` gợi ý hết thời gian chờ mở
   TCP; lỗi gần như ngay lập tức cần kiểm tra server/cổng hoặc lỗi socket.
   Đây chỉ là dấu hiệu, không thay thế mã lỗi socket hoặc bắt gói mạng.
   `HTTP response deadline exceeded` cho biết chờ server quá lâu; đối chiếu
   log backend/Firebase cùng thời điểm. `peer closed ...` là kết nối đóng
   trước khi đọc đủ dòng HTTP.
4. Nếu vẫn lỗi dù RSSI tốt, thử cho máy chủ dùng dây LAN nếu có để đối chiếu
   đường truyền; kiểm tra router, firewall và log backend. Không cần mở public
   SQL Server hoặc tắt toàn bộ firewall.

Build kiểm tra tại `.build/network-diagnostics-firmware`; chưa tự nạp board.
Sau cập nhật, worker HTTP có thể bận tối đa khoảng 25 giây cho connect + response,
nên lệnh Serial gửi cho worker cũng có thể phải chờ. Log RAM vẫn mất khi reset.
Kết quả giảm lỗi chỉ xác nhận được sau khi chạy firmware mới trên board thực tế.
