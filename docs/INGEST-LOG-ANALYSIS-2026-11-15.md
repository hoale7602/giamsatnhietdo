# Đối chiếu log ESP và backend ngày 15/11/2026

Hai file người dùng gửi gồm lịch sử trước khi cập nhật và phiên firmware
1.3.2 có tiền tố request `5339d188`. Phần kết luận dưới đây chỉ áp dụng cho
phiên mới. Người dùng xác nhận máy chủ Spring Boot kết nối router bằng Wi-Fi.

## Bằng chứng khớp mã request

| rid, tiền tố 5339d188- | ESP | Backend cùng rid | Ý nghĩa |
| --- | --- | --- | --- |
| 000000d2 | STATUS timeout 20.012 ms; TCP 11 ms; chưa đọc byte phản hồi | Không có start/end trong file đã gửi | Không có bằng chứng request tới filter ứng dụng. Chưa biết gói ở đâu hoặc có bị chặn trước filter. |
| 000000d3 | STATUS timeout 20.067 ms; TCP 65 ms | 23:44:55.224 bắt đầu; trả 400 sau 27 ms, tại VALIDATE | Backend xử lý request sau d4, dù ESP gửi d3 trước d4. Có khả năng số đo quá hạn khi đến, nhưng log VALIDATE chưa chỉ rõ điều kiện bị từ chối. |
| 000000d4 | Thành công, firstByte 9.224 ms | 23:44:43.281 bắt đầu; trả 200 sau 293 ms | Tổng thời gian ESP chờ không nằm hết trong khoảng xử lý của filter. |
| 000000ea | STATUS timeout 20.008 ms; TCP 7 ms | 23:45:57.080 bắt đầu; trả 200 sau 87 ms; Firebase 30 ms | Lần timeout này không được giải thích bằng Firebase/SQL xử lý mất 20 giây. |
| 00000116 | STATUS timeout 20.012 ms; TCP 11 ms | 23:48:06.880 bắt đầu; trả 200 sau 88 ms; Firebase 37 ms | Tương tự: chậm trước khi vào filter và/hoặc trên đường phản hồi. |

Các giá trị thời gian trong bảng dùng đơn vị mili giây; dấu chấm phân tách
hàng nghìn. `firstByte` tính từ lúc bắt đầu request ESP, không phải thời gian
backend xử lý. Server committed/200 cũng không chứng minh ESP đã nhận phản hồi.

Trong file backend có 355 request thuộc tiền tố phiên mới: 354 phản hồi 200
và một 400 (gồm cả request kiểm tra trạng thái). Tất cả start ghi nhận đều có
end. Dải số thứ tự 1 đến 0x164 chỉ thiếu 0xd2 trong file backend đã gửi.

| Phần đo trên backend, phiên mới | Trung vị | Lớn nhất |
| --- | ---: | ---: |
| Tổng request | 151 ms | 7.718 ms |
| READ_BODY_OR_DISPATCH | 93 ms | 7.243 ms |
| SQL_AUTH | 2 ms | 572 ms |
| FIREBASE_WRITE | 32 ms | 485 ms |
| SQL_COMMIT_AND_EVENTS | 13 ms | 609 ms |

SQL_COMMIT_AND_EVENTS còn gồm callback cảnh báo/WebSocket. READ_BODY_OR_DISPATCH
còn gồm filters/binding, không chỉ truyền body. Không suy ra một bước riêng
là thủ phạm chỉ từ nhãn này. Một số request ghi nhận đến trễ hoặc đọc/binding
chậm; cần đo gói mạng để phân biệt thời gian truyền, kernel và hàng đợi Tomcat.

Không có Brownout hoặc Panic trong phần phiên 1.3.2 được gửi. StackMin task
telemetry ổn định gần 4.880; đây không phải kiểm tra toàn bộ bộ nhớ của board.

## Kết luận có thể đưa ra

Các request đối chiếu được không có bằng chứng Firebase hoặc SQL giữ request
20 giây. Có bằng chứng trễ ngoài khoảng xử lý đã đo và request đến không theo
thứ tự gửi. Vẫn chưa phân biệt được Wi-Fi ESP, router/AP, Wi-Fi máy chủ,
Windows networking/filter hoặc thời gian chờ trước filter trên server.
Không coi việc tăng timeout là sửa nguyên nhân gốc, không tắt firewall hàng
loạt, không thay chế độ tiết kiệm điện Wi-Fi khi chưa có phép đo đối chiếu.

## Phép thử tiếp theo

1. Giữ firmware 1.3.2 và backend hiện tại để so sánh cùng một bản code.
2. Kết nối máy chủ bằng dây LAN nếu có. Xác định **IPv4 của cổng LAN** bằng
   `ipconfig`. Để phép thử dùng LAN, ESP phải gửi tới IP đó; tiếp tục dùng IP
   của Wi-Fi có thể vẫn đi qua Wi-Fi.
3. Nếu IP API thay đổi, cập nhật bằng chức năng Bluetooth: giữ BOOT 5 giây,
   cấu hình chỉ API, giữ nguyên danh tính/mã ghép và Wi-Fi của ESP. Xem
   [BLUETOOTH.md](BLUETOOTH.md). Không cần nạp lại firmware.
4. Khi ESP gửi lại bình thường, theo dõi 15–20 phút; ghi thời điểm bắt đầu
   phép thử vì chuyển mạng có thể gây mất liên lạc dự kiến và gửi cảnh báo.
5. So sánh số timeout STATUS/TCP và log backend cùng rid. Nếu lỗi hết/giảm
   rõ, tiếp tục kiểm tra chặng Wi-Fi của máy chủ; một lần chạy sạch chưa đủ
   khẳng định nguyên nhân. Nếu lỗi còn, cần trace gói TCP có lọc ESP/cổng API
   để phân biệt retransmission, reset và chờ trước ứng dụng.

Windows có [Packet Monitor (Pktmon)](https://learn.microsoft.com/en-us/windows-server/networking/technologies/pktmon/pktmon)
để lọc và theo dõi gói/drop. Chưa bật capture, cài driver, sửa cấu hình mạng
hoặc thay code timeout trong lần phân tích hai file này.
