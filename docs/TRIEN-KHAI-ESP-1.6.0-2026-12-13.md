# Biên bản triển khai ThermoLink 1.6.0 ngày 13/12/2026

Múi giờ Việt Nam, UTC+7. Phạm vi gồm máy chủ Windows của dự án và một ESP32 trên COM5.

## Thành phần đã triển khai

- Máy chủ dùng JAR 1.6.0 đã kiểm tra SHA-256, chép vào đường dẫn mặc định `backend/target/temperature-monitor-1.0.0.jar`. Số 1.0.0 trong tên JAR là phiên bản Maven. Docker chạy Mosquitto, backend kết nối SQL Server với cấu trúc dữ liệu hiện tại. Không cần chạy migration mới.
- [Giao diện trên máy chủ](http://localhost:8080/) trả 200. Máy chủ dùng cổng 8444 vì 8443 do BkavCA sử dụng. Cấu hình cổng nằm trong `.env`. [API thời gian](https://192.168.1.6:8444/api/ingest/clock) trả 200 với chứng chỉ do CA của dự án cấp. ESP xác nhận đồng bộ giờ qua TLS. Nếu cấu hình lại bo phải dùng URL đầy đủ `https://192.168.1.6:8444` với IP hiện tại. Địa chỉ dạng cũ sẽ được đổi sang 8443 theo mặc định firmware.
- ESP32 đã khớp định danh và bản 1.5.10 trước khi ghi. Công cụ nạp không kết nối ổn định ở 460800, sau đó xác minh thành công bảng phân vùng và ứng dụng cũ ở 115200. Chỉ ghi vùng ứng dụng bắt đầu ở `0x10000`, 2.150.752 byte, kiểm tra hash sau ghi thành công. Không xóa toàn bộ flash, NVS hoặc LittleFS. Đã lưu địa chỉ API mới, giữ danh tính, tài khoản MQTT và Wi-Fi.
- Chạy nền bằng `scripts/start-local.ps1`. Phiên máy chủ trước dừng trong khoảng tạm ngưng triển khai. Đã mở lại Docker và ThermoLink. Chưa cấu hình tự khởi động cùng Windows. Nếu máy khởi động lại, cần Docker hoạt động rồi chạy `.\scripts\start-local.ps1` từ gốc dự án khi chưa có backend đang chạy.

## Quan sát trực tiếp

- 18:03:14, Serial xác nhận firmware 1.6.0. Bo có IP 192.168.1.8, cảm biến báo OK. Hệ thống đã đóng cảnh báo mất kết nối lúc 18:03:30 sau khi dữ liệu trở lại. Thời gian ghi ứng dụng 128 giây gây gián đoạn có kế hoạch.
- ESP ban đầu còn lưu broker 192.168.1.10. HTTPS dự phòng đã nhận ACK 200 trước khi ESP tự tìm thấy và kiểm tra broker 192.168.1.6:8883. Log và SQL vẫn gọi đường HTTPS là `HTTP`. Không thay mật khẩu hoặc ép chuyển giao thức qua USB.
- Lúc chuyển đường có lần bắt tay TLS thất bại rồi thử lại thành công với cùng mã mẫu 26. Sau đó xuất hiện timeout TCP/TLS và hai mẫu live 52, 57 bị quá hạn. SQL ghi nhận một khoảng gián đoạn 41,44 giây, vượt mục tiêu 30 giây. Không có đủ dữ liệu để quy lỗi cho AP, bộ nhớ hay máy chủ. Mức heap thấp nhất quan sát ban đầu là 14.440 byte.
- Sau khi tự trở lại MQTT, mẫu 110 chờ quá 4 giây chưa có PUBACK. ESP gửi lại đúng mã qua HTTPS và nhận ACK 200. Đây là sự kiện khi vận hành thực tế, không chủ động tắt AP hoặc broker.
- ESP tự phục hồi MQTT lúc 18:07:33 với mẫu 127. Đến 18:08:01, mẫu 140 cũng phải chuyển sang HTTPS và đã nhận ACK. Mỗi mẫu 110 và 140 có đúng một biên nhận hoàn tất trong truy vấn SQL.
- Lúc 18:08:49, cảm biến báo OK, RSSI −73 dBm. Mẫu 173 bị timeout TCP/TLS rồi thành công qua HTTPS lúc 18:09:10. Các đoạn log Serial có gián đoạn giữa các lần mở COM5. SQL được dùng để tính khoảng cách giữa các biên nhận live trong suốt thời gian sau nạp.

## Đối chiếu kết quả

| Chỉ số | Đo riêng từ 18:06:04 đến 18:08:14 | Từ lúc bo khởi động sau nạp đến 18:10:38 |
|---|---:|---:|
| Biên nhận live hoàn tất | 22 | 49 |
| Khoảng cách live lớn nhất | 15,980 giây | 67,803 giây |
| Khoảng cách trên 30 giây | 0 | 3 |
| Số phút trọn vẹn có lịch sử | 1/1 | 6/6 |
| Khởi động lại sau khi đã chạy | 0 theo Serial | Một mã khởi động duy nhất trong SQL |

Trong 130 giây, có 15 ACK MQTT và 7 ACK HTTPS. Cả 22 mã đều khớp SQL. Công cụ kiểm tra đã chạy với `-MinimumHours 0` để kiểm tra ngắn. Trong khoảng dài hơn, ba cặp biên nhận cách nhau 41,440 giây, 31,311 giây và 67,803 giây. Có 5 biên nhận ngoài luồng live đã hoàn tất và 0 biên nhận đang chờ. Ở mốc thống kê cuối, đường gửi gần nhất là HTTPS dự phòng.

**Chưa đạt tiêu chí vận hành liên tục.** Độ phủ theo phút không bảo đảm có đủ mọi mẫu 5 giây. Hai mã 52 và 57 không có biên nhận ở thời điểm đối chiếu. Log có cảnh báo ghi đè điểm chưa xác nhận tại ít nhất 5 vị trí 663, 664, 667, 668, 669 trong vòng lưu 1.440 phút. Không thể xác định từ cảnh báo những điểm cũ này có bản sao trên máy chủ hay chưa. Không quy chúng thành 5 mẫu mới bị mất.

## Kiểm tra khởi động lại

Từ 18:09:10 đến 18:10:17 có khoảng trống dài nhất. Ba trong bốn lần ping từ máy chủ đến bo với thời gian chờ 750 ms không có phản hồi. ESP báo RSSI khoảng −70 dBm và lỗi TCP/TLS khi vẫn có IP. Mẫu 207 thành công khi thử lại. Mẫu 212 quá hạn. Kết quả này cho thấy liên lạc LAN không ổn định vào lúc kiểm tra, chưa đủ xác định nguyên nhân.

Đã [xác minh lại 2.150.752 byte](../.build/fix-1.6.0/deploy/verify-installed.log) trên bo trùng bản phát hành. Thực hiện một lần reset chủ động qua RTS, tách khỏi số liệu ở bảng trên. ESP khởi động lại lúc 18:11:00, giữ nguyên danh tính, địa chỉ API và broker mới. ACK live MQTT đầu tiên xuất hiện ở giây thứ 9 theo đồng hồ của bo. Không nhập lại cấu hình. [Log khởi động lại](../.build/fix-1.6.0/deploy/restart.jsonl).

[Đối chiếu 68 giây sau reset](../.build/fix-1.6.0/deploy/restart-sql.json) ghi nhận 12/12 ACK MQTT có biên nhận SQL, không reset thêm, khoảng chờ lớn nhất 9,197 giây tính cả thời gian khởi động. Vẫn có cảnh báo bộ đệm ở vị trí 671 và 672. Đến 18:12:15, SQL ghi nhận firmware 1.6.0, MQTT qua Wi-Fi và mẫu gần nhất cách thời điểm kiểm tra khoảng 1,3 giây. Một số dấu thời gian mẫu đi trước giờ nhận trên SQL khoảng 2 giây, cần theo dõi sai lệch đồng hồ khi đánh giá độ trễ.

## Theo dõi và khôi phục

Chưa nghiệm thu 72 giờ. Khi kiểm tra tiếp, ưu tiên đo đồng thời độ trễ Wi-Fi, thời gian TCP/TLS, PUBACK và ACK ứng dụng. Hai lần chuyển đường gần ranh giới phút cần đối chiếu với thời gian ghi LittleFS và gửi bù. Chưa kết luận nguyên nhân từ sự trùng thời điểm. Chưa thử gây ngắt AP hoặc broker trên hệ thống đang chạy. Không thay đổi tường lửa. Windows từ chối đọc toàn bộ quy tắc đang áp dụng, nhưng chính bo đã kết nối được cả hai cổng.

- [Thông tin phiên bản và SHA-256](../.build/fix-1.6.0/deploy/deployment.json), [xác minh trước ghi](../.build/fix-1.6.0/deploy/verify-previous.log), [kết quả ghi](../.build/fix-1.6.0/deploy/write.log).
- [Kết quả 130 giây](../.build/fix-1.6.0/deploy/pilot-sql.json), [đối chiếu SQL toàn đợt](../.build/fix-1.6.0/deploy/sql-before-restart.txt), [log chuyển đường](../.build/fix-1.6.0/deploy/pilot.jsonl), [log sau đó](../.build/fix-1.6.0/deploy/final.jsonl).
- Các bản sao trước triển khai là `rollback-1.5.10.bin` và `rollback-server.jar` trong [thư mục triển khai](../.build/fix-1.6.0/deploy/). Chưa thực hiện hoàn tác. Nếu hạ phiên bản, cần xử lý tương thích API trước khi khởi động firmware 1.5.10 vì bo hiện lưu URL HTTPS. Giữ nguyên danh tính và phân vùng dữ liệu.

