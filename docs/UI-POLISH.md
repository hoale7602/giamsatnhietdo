# Tinh chỉnh giao diện ThermoLink — 17/11/2026

Phạm vi đã được duyệt: giữ nhận diện ThermoLink, xử lý toàn bộ các điểm trong
đánh giá giao diện. Giữ tính năng, dữ liệu, thứ tự các phần và quy tắc cảnh báo.
Thay đổi nằm trong frontend; chưa cập nhật hoặc khởi động lại JAR đang sử dụng.

## Hướng thiết kế

- Sản phẩm: theo dõi nhiệt độ, kết nối ESP32 và cảnh báo cho người vận hành.
- Tính cách: chính xác, điềm tĩnh, dễ quét mắt.
- Thế giới: bảng giám sát phòng điều khiển; giữ nền tối và xanh ngọc.
- Điểm nhấn: số đo hiện tại và biểu đồ nhiệt độ; màu đỏ/vàng có ý nghĩa sự cố.
- Dấu hiệu riêng: chấm trạng thái đi cùng thông tin nhận dữ liệu.

## Thay đổi theo từng lớp

1. **Khoảng cách:** chuẩn hóa padding, margin và gap về bước 4px trong các
   stylesheet chung. Dashboard có quy tắc khoảng cách rõ cho desktop, mobile
   và 4K, thay cho các lần ghi đè nối tiếp theo mật độ thiết bị.
2. **Màu sắc:** giữ bảng màu hiện có; dùng biến chung cho bề mặt nổi, cảnh báo,
   lỗi và bán kính. Giảm màu trang trí ở icon thống kê và tiêu đề. Đường nhiệt
   độ dùng xanh ngọc ở cả tổng quan và chi tiết; biểu đồ nhỏ chưa chọn dùng màu
   trung tính. Trạng thái báo động/mất liên lạc dùng đỏ, chậm/lỗi cảm biến dùng vàng.
3. **Icon:** tiếp tục dùng `MonitorIcon`, chuẩn nét 1.5 và kích thước 18px.
   Thay ký tự mũi tên/dấu cộng bằng SVG cùng bộ trong các trang chức năng.
4. **Nội dung:** bỏ dấu chấm trang trí sau tiêu đề, giảm nhãn chữ hoa,
   bỏ lời chào trên trang đăng nhập và thông tin SQL Server trong thanh bên.
   Chuẩn hóa tên liên kết về trang tổng quan.
5. **Chữ và số:** chữ phụ dashboard 12px ở desktop/mobile, 20px ở 4K;
   nâng các nhãn dưới 12px trong CSS chung. Thống nhất nhiệt độ một số lẻ,
   đơn vị °C, ngày dd/MM/yyyy và giờ HH:mm:ss; không làm tròn dữ liệu lưu trữ.
6. **Bố cục:** sidebar 244px dùng chung cho dashboard và các trang làm việc;
   chỉ chế độ TV ẩn khung. Menu tài khoản có đổi mật khẩu và đăng xuất trên
   cả desktop/mobile, dùng `details/summary`, hỗ trợ bàn phím và Escape.
7. **Chi tiết:** thêm nhãn có dấu chọn “Đang xem” trên thẻ đang chọn,
   độc lập với màu báo động. Giữ trạng thái focus riêng. Nút/input bo 8px,
   thẻ bo 12px; nút thao tác chính trên mobile cao ít nhất 44px.
8. **Dữ liệu trực quan:** giữ biểu đồ nhỏ và khoảng trống dữ liệu thật;
   bỏ thanh trang trí ở thẻ thống kê. Biểu đồ chính cao 240–360px theo màn hình,
   không bị ép xuống khoảng 105px khi nhiều thiết bị. Không thêm ảnh trang trí.
9. **Chuyển động:** giữ phản hồi hover/focus ngắn, chuyển màu và viền có chủ đích;
   không thêm hiệu ứng lặp. Tiếp tục hỗ trợ prefers-reduced-motion.

Lưu ý đính chính đánh giá ban đầu: `styles.css` chỉ nhập các stylesheet;
không có bản sao toàn bộ CSS trong file này. Phần đã gom lại là các quy tắc
ghi đè nối tiếp của `monitor-dashboard.css`.

## Kiểm tra

- Angular production build đạt sau các thay đổi cuối.
- Bộ kiểm thử Angular/Vitest hiện có: **60/60 đạt, 6 file kiểm thử**.
- Bản dựng được mở trong trình duyệt bằng fixture localhost với dữ liệu mẫu,
  không dùng tài khoản hoặc API production.
- Dashboard desktop: sidebar 244px, chữ phụ và thời gian nhận mẫu 12px;
  chọn thiết bị báo động vẫn hiện “Đang xem” cùng “Báo động nhiệt độ”.
- Điện thoại 390px: menu tài khoản hiển thị cả đổi mật khẩu và đăng xuất;
  Escape đóng menu; liên kết đổi mật khẩu mở đúng trang và đóng menu.
- Dashboard, thiết bị, tài khoản, cảnh báo, Bluetooth, chi tiết và đăng nhập
  được kiểm tra hình học trên mobile; các trang chức năng và đổi mật khẩu
  được kiểm tra thêm ở desktop 1440px. Không tràn ngang toàn trang.
- TV mô phỏng 3840×2160: 11 ESP đã duyệt từ 12 thiết bị fixture, 4 cột,
  documentHeight = 2160px, footerBottom = 2128px, chữ phụ 20px;
  đủ thẻ và phần phân tích trong viewport.
- Không có lỗi JavaScript trong log trình duyệt ở lượt kiểm tra.
- Kết quả đo chi tiết: `.build/unslop-browser-checks.json`.

Kiểm tra dùng viewport mô phỏng, chưa thử trên TV hoặc BLE phần cứng thật.
JAR backend hiện có chưa được thay. Có thể xem mã frontend bằng quy trình
dev của dự án; cần đóng gói lại ứng dụng khi muốn dùng giao diện này trong JAR.

## Ảnh xem trước

Dữ liệu mẫu, menu tài khoản trên điện thoại:

![Menu tài khoản ThermoLink trên điện thoại](screenshots/ui-polish-mobile.jpg)

Quy trình tham chiếu: [unslop](https://heydamir.design/unslop) của
Damir Sokolovsky ([@heydamir](https://x.com/heydamir)), CC BY 4.0.

## Build lại FE và BE — 17/11/2026, 21:17 UTC+7

- Angular production build và 60/60 kiểm thử frontend đạt.
- Maven verify và 79/79 kiểm thử backend đạt, không có trường hợp bị bỏ qua.
- JAR: `.build/unslop-rebuild-backend/temperature-monitor-1.0.0.jar`.
- Đã đối chiếu từng byte đủ 20 file frontend trong JAR với bản Angular build;
  không có asset cũ thừa. Có menu tài khoản và nhãn “Đang xem”.
- Có migration V4, MonitoringController và TelemetryReceipts; không chứa
  .env, khóa Firebase hoặc các lớp dữ liệu giả của môi trường kiểm thử.
- SHA-256 và kết quả đóng gói: `.build/unslop-rebuild-release.json`.
- Log backend: `.build/unslop-rebuild-backend.log`.
- Chưa thay JAR tại backend/target hoặc khởi động lại dịch vụ hiện tại.

Để áp dụng, dừng backend đang chạy bằng Ctrl+C, sau đó chạy từ thư mục dự án:

```powershell
Copy-Item '.\.build\unslop-rebuild-backend\temperature-monitor-1.0.0.jar' '.\backend\target\temperature-monitor-1.0.0.jar'
powershell -NoProfile -ExecutionPolicy RemoteSigned -File '.\scripts\start-local.ps1'
```

Sau khi máy chủ khởi động, nhấn Ctrl+F5 trong trình duyệt để tải giao diện mới.
