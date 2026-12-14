# Giao diện các trang chức năng

Bản ngày 15/11/2026 dùng cùng tông xanh đen và xanh ngọc với dashboard.
Thanh điều hướng, biểu mẫu, bảng, trạng thái và thông báo được đồng bộ.
Dashboard TV 4K và bản sửa nhãn nhiệt độ đều có trong gói cập nhật này.

JAR mới nhất bên dưới cũng có bản chẩn đoán và sửa đường ghi số đo. Nếu cần
điều tra lỗi ESP/API, xem [INGEST-DIAGNOSTICS.md](INGEST-DIAGNOSTICS.md).

## Những phần đã sắp xếp lại

| Màn hình | Bố trí và thao tác |
| --- | --- |
| Thiết bị ESP32 | Thống kê ở đầu; ghép nối là thao tác chính; tìm kiếm và lọc trạng thái; thiết bị chờ duyệt được ưu tiên. Biểu mẫu sửa/duyệt và xác nhận thu hồi xuất hiện phía trên danh sách. |
| Tài khoản & quyền | Thống kê, tìm kiếm và lọc; tạo tài khoản, cấp quyền và đặt lại mật khẩu dùng từng biểu mẫu riêng tại đầu trang. Mật khẩu tạm được xóa khi đóng hoặc đổi biểu mẫu. |
| Cảnh báo & Telegram | Ba tab: quy tắc cảnh báo, Telegram & người nhận, lịch sử gửi tin. Cảnh báo nhiệt độ và mất liên lạc có khu vực lưu độc lập; đổi tab giữ dữ liệu đang nhập. |
| Bluetooth | Ba bước chuẩn bị, xác thực và lưu; hướng dẫn BOOT/PoP bên cạnh biểu mẫu. Giữ hai lựa chọn Wi-Fi thông thường và Enterprise PEAP/MSCHAPV2. |
| Chi tiết ESP | Nhiệt độ, kết nối và lần cập nhật ở đầu; biểu đồ, trạng thái cảnh báo và thông tin phần cứng ở dưới. |
| Đăng nhập | Bố cục giới thiệu và biểu mẫu đăng nhập rõ ràng, cùng màu hệ thống. |
| Đổi mật khẩu | Hướng dẫn yêu cầu mật khẩu cạnh biểu mẫu, báo khi nhập lại chưa khớp. |

Các trang tự xếp lại trên điện thoại. Bảng nhiều cột cuộn ngang trong vùng
bảng để giữ tên trường và nút thao tác dễ đọc. Tab cảnh báo hỗ trợ phím
trái/phải, Home và End; trạng thái có chữ đi kèm màu.

## Áp dụng bản cập nhật đã đóng gói

1. Nhấn **Ctrl+C** trong cửa sổ đang chạy backend và chờ ứng dụng dừng.
2. Chạy hai lệnh sau trong PowerShell:

```powershell
Copy-Item 'G:\IOT\CamBienNhietDo\.build\sample-integrity-backend\temperature-monitor-1.0.0.jar' 'G:\IOT\CamBienNhietDo\backend\target\temperature-monitor-1.0.0.jar'
powershell -NoProfile -ExecutionPolicy RemoteSigned -File 'G:\IOT\CamBienNhietDo\scripts\start-local.ps1'
```

3. Mở `http://localhost:8080`, nhấn **Ctrl+F5** để tải giao diện mới.

Nếu đang chạy Angular dev server, mã nguồn mới đã ở thư mục `frontend`.
Quyền tài khoản và các API hiện có được giữ; tài khoản VIEWER không có các
trang quản trị. Không cần reset cơ sở dữ liệu, ghép lại hoặc nạp firmware ESP.
Bản JAR đang chạy chưa được thay tự động.

## Ảnh xem trước

Các ảnh sau dùng **dữ liệu mẫu trong môi trường kiểm tra**, không phải số
đo hoặc tài khoản production.

![Quản lý thiết bị](screenshots/app-devices.png)

![Tài khoản và phân quyền](screenshots/app-users.png)

![Quy tắc cảnh báo](screenshots/app-alerts.png)

![Telegram và người nhận](screenshots/app-telegram.png)

![Lịch sử gửi tin](screenshots/app-history.png)

![Cấu hình Bluetooth](screenshots/app-bluetooth.png)

![Chi tiết ESP](screenshots/app-detail.png)

![Đăng nhập](screenshots/app-login.png)

![Đổi mật khẩu](screenshots/app-password.png)

## Kiểm tra

Angular production build và 50 tests PASS. Đã kiểm tra 21 trường hợp bằng
Chromium headless với dữ liệu mẫu, gồm desktop, điện thoại và TV 4K; không
có lỗi JavaScript hoặc tràn ngang toàn trang. JAR khớp từng byte cả 20 asset
với bản Angular build. Java backend không đổi trong lần này; chưa chạy lại
34 tests backend đã đạt trước đó, chưa kiểm tra BLE hoặc TV thật.
Chi tiết tại [VALIDATION.md](VALIDATION.md).
