# Dashboard nhiệt độ trong một khung hình

Bản ngày 17/11/2026, tối ưu cho 1–6 ESP như phạm vi đã xác nhận.

## Hướng giao diện

- Sản phẩm: theo dõi nhiệt độ và kết nối ESP32 cho người vận hành.
- Tính cách: rõ ràng, chính xác, điềm tĩnh.
- Bối cảnh: bảng giám sát phòng điều khiển, giữ nhận diện tối/xanh ngọc.
- Điểm nhấn: số nhiệt độ lớn và một biểu đồ chính.
- Dấu hiệu riêng: trạng thái kết nối có icon, màu và nhãn chữ.

## Những thay đổi đã thực hiện

| Lớp | Thay đổi |
| --- | --- |
| Khoảng cách | Chế độ trình chiếu chia ngân sách chiều cao cho tiêu đề, trạng thái, thống kê, thiết bị, biểu đồ và chân trang |
| Màu | Giữ bảng màu hiện có; nhãn kết nối xanh/vàng/đỏ, số đo cũ màu phụ và có chữ “Số đo cũ” |
| Icon | Giữ bộ SVG hiện có; icon Wi-Fi đi cùng nhãn kết nối |
| Nội dung | Tách kết nối khỏi báo động nhiệt độ: ESP có thể đang kết nối nhưng vẫn có đợt báo động |
| Chữ | Số nhiệt độ dùng tabular-nums, tăng theo diện tích thẻ; giảm chữ phụ ở khung thấp |
| Bố cục | TV, Fullscreen API và chế độ toàn màn hình trình duyệt dùng khung 100dvh; 1–6 thiết bị đều có mặt cùng lúc |
| Chi tiết | Trạng thái chọn giữ dấu kiểm; lỗi cảm biến, dữ liệu chậm, mất liên lạc và số đo cũ vẫn phân biệt được |
| Biểu đồ | Thêm chế độ fill để canvas co theo phần diện tích thực còn lại, không dùng chiều cao cố định gây tràn |
| Chuyển động | Giữ chuyển màu ngắn; không thêm hiệu ứng lặp hoặc tự cuộn |

Ở chế độ TV, thông tin vị trí, RSSI, ngưỡng và thời điểm chi tiết được rút gọn
để ưu tiên số đo và biểu đồ; các thông tin đầy đủ vẫn ở chế độ thường và trang
chi tiết ESP. Điện thoại ở chế độ thường cuộn dọc để xem đầy đủ.

Không chỉ khóa overflow: đã đo chiều cao nội dung, độ tràn của từng thẻ,
panel biểu đồ và danh sách trạng thái, đồng thời kiểm tra số đo không chồng
lên dòng kết nối. Khi rời dashboard, khóa cuộn được gỡ bỏ.

## Giữ nguyên logic

Không sửa firmware hoặc backend/API. Đã đối chiếu nguyên byte các file
`api.ts`, `live.ts`, `models.ts`, `monitor-model.ts`, `history.ts`,
`ble-client.ts`, `ble-protocol.ts` với bản trước thay đổi.

Các hàm tính trung bình, đánh giá độ mới của mẫu, xác định trạng thái kết nối,
ngưỡng cảnh báo, ghép lịch sử và khoảng trống khi mất dữ liệu được giữ nguyên.
`monitor-dashboard.ts` chỉ bổ sung trạng thái trình chiếu/kích thước viewport;
`chart.ts` chỉ bổ sung lựa chọn kích thước fill, mặc định tắt ở trang khác.

## Kết quả kiểm tra

- Angular production build đạt.
- 63 kiểm thử frontend đạt, gồm sự kiện fullscreenchange, chế độ fullscreen
  trình duyệt, co khung vẫn giữ đủ 6 thẻ và dọn khóa cuộn khi rời trang.
- Maven đóng gói JAR đạt, đủ 20 file frontend khớp từng byte với bản build.
  Backend không đổi; không chạy lại 79 kiểm thử backend đã đạt ở lần build trước.
- Trình duyệt dùng fixture localhost với dữ liệu giả; không dùng tài khoản thật.

| Khung trình chiếu | Thiết bị | Cao trang | Cao biểu đồ | Số đo |
| --- | --- | --- | --- | --- |
| 1366×768 | 1 hoặc 3 | 768px | khoảng 170px | 64px |
| 1366×768 | 6 | 768px | khoảng 170px | khoảng 35px |
| 1920×1080 | 6 | 1080px | khoảng 228px | khoảng 56px |
| 3840×2160 | 6 | 2160px | khoảng 595px | khoảng 130px |
| 390×844 | 6 | 844px | khoảng 190px | co theo thẻ |
| 844×390 | 6 | 390px | khoảng 111px | co theo thẻ |

Các trường hợp trong bảng không tràn dọc/ngang, không tràn nội dung ở thẻ,
biểu đồ hoặc danh sách trạng thái, không chồng số nhiệt độ lên dòng kết nối.
Laptop 1366×768 còn được thử khi mất máy chủ hoặc API lịch sử lỗi: vẫn giữ
một khung, biểu đồ khoảng 149px và thông báo lỗi hiện rõ.

Điện thoại chế độ thường: biểu đồ 240px, cuộn dọc bình thường, không tràn ngang.
Chuyển sang trang quản lý thiết bị: html được gỡ khóa cuộn.

Trình duyệt nhúng của môi trường xem trước từ chối yêu cầu Fullscreen API.
Do đó thao tác vào fullscreen thật/F11 trên trình duyệt và TV phần cứng cần
được thử tại máy sử dụng; phần sự kiện chuyển chế độ và bố cục đã được kiểm tra
bằng unit tests và khung TV mô phỏng nói trên.

Chi tiết đo: `.build/tv-frame-checks.json`.

## Ảnh xem trước

Dữ liệu mẫu, laptop 1366×768, sáu thiết bị và biểu đồ trong một khung:

![Dashboard sáu ESP trong một khung hình](screenshots/dashboard-tv-frame.jpg)

## Gói cập nhật

- JAR: `.build/tv-frame-backend/temperature-monitor-1.0.0.jar`
- SHA-256 và đối chiếu asset: `.build/tv-frame-release.json`
- Log đóng gói: `.build/tv-frame-backend.log`
- Chưa thay JAR hoặc khởi động lại dịch vụ đang chạy.

Dừng backend bằng Ctrl+C, rồi chạy từ thư mục dự án:

```powershell
Copy-Item '.\.build\tv-frame-backend\temperature-monitor-1.0.0.jar' '.\backend\target\temperature-monitor-1.0.0.jar'
powershell -NoProfile -ExecutionPolicy RemoteSigned -File '.\scripts\start-local.ps1'
```

Sau khi khởi động xong, tải lại trang bằng Ctrl+F5 và bật Chế độ TV.

Tham chiếu quy trình [unslop](https://heydamir.design/unslop) của
Damir Sokolovsky ([@heydamir](https://x.com/heydamir)), CC BY 4.0.
