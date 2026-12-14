# ThermoLink — ESP32, Angular, Spring Boot và SQL Server

Theo dõi nhiệt độ DS18B20 trực tiếp trong mạng LAN. Angular/Spring Boot và
SQL Server chạy local và lưu cả số đo, lịch sử và cấu hình hệ thống. ESP32 dùng HTTPS hoặc MQTT/TLS trong LAN.

[Tải firmware ESP32 1.6.3 và xem hướng dẫn nạp](firmware/esp32/1.6.3/README.md). Bản 1.6.3 đã được kiểm tra tệp, chưa xác nhận khởi động trên bo.

**Cập nhật backend trước khi nạp firmware.** Xem [kết quả triển khai 1.6.2](docs/TRIEN-KHAI-ESP-1.6.2-2026-12-13.md), [cấu hình backend 1.6.0](docs/FIRMWARE-1.6.0.md) và [báo cáo kiểm tra 1.5.10](docs/esp-audit-2026-12-13/README.md).

- [Triển khai SQL, MQTT/TLS và firmware gửi mỗi 5 giây](docs/SQL-MQTT-ROLLOUT.md)
- [Bản sửa phục hồi Wi-Fi và kết quả kiểm chứng 21/11/2026](docs/WIFI-FIX-2026-11-21.txt)
- [Hướng dẫn cài đặt và chạy hệ thống](docs/SETUP.md)
- [Dashboard giám sát dành cho TV 4K](docs/MONITOR-DASHBOARD.md)
- [Ba mức kết nối: hoạt động, dữ liệu chậm, mất liên lạc](docs/CONNECTION-STATUS.md)
- [Báo cáo cơ chế gửi lại và thời gian số đo](docs/RETRY-TIMESTAMP-REVIEW.md)
- [Chống trùng, bảo vệ thời gian số đo và firmware 1.3.3](docs/SAMPLE-INTEGRITY.md)
- [Giao diện quản trị mới và cách cập nhật](docs/UI-REDESIGN.md)
- [API và giao thức ESP32](docs/API.md)
- [Cảnh báo ngưỡng và đăng ký Telegram](docs/TELEGRAM.md)
- [Cảnh báo ESP mất liên lạc và log Serial](docs/CONNECTION-ALERTS.md)
- [Phân tích lỗi TCP/HTTP và firmware 1.3.1](docs/API-TROUBLESHOOTING.md)
- [Kiểm thử và chẩn đoán ESP/API, firmware 1.3.2](docs/INGEST-DIAGNOSTICS.md)
- [Đổi API và Wi-Fi bằng Bluetooth từ web](docs/BLUETOOTH.md)
- [Chọn Wi-Fi thông thường hoặc Enterprise PEAP/MSCHAPV2](docs/WIFI-ENTERPRISE.md)
- [Firmware, OLED, BLE và đấu dây](ESP32_OLED_Test/README.md)

```powershell
.\scripts\setup-local.ps1 -StartDatabase
.\scripts\build.ps1
.\scripts\start-local.ps1
```

Cần JDK 21, Node.js 24 và SQL Server. Docker Desktop/WSL2 dùng khi chạy broker hoặc SQL trong Docker.
Nếu dùng SQL Server đã cài sẵn bằng Windows Authentication, thay bước setup
bằng `.\scripts\setup-local.ps1 -WindowsAuthentication`, không cần Docker.
Tài khoản ban đầu `admin` dùng mật khẩu đặt trong bước setup, đổi mật khẩu
ở lần đăng nhập đầu. Mở `http://localhost:8080`; điện thoại dùng IP máy chủ.

Admin tạo tài khoản, gán quyền theo ESP và duyệt thiết bị đăng ký bằng mã
ghép dùng một lần. Từ firmware 1.4, ESP gửi trực tiếp mỗi 5 giây và giữ bộ đệm lịch sử theo phút để gửi bù khi mạng phục hồi. Xem hướng dẫn để nạp firmware và ghép qua USB.

## Bài test ESP32 qua USB / Serial

Mo `ESP32_Test/ESP32_Test.ino` bang Arduino IDE.

1. Trong Boards Manager, cai `esp32` cua Espressif Systems.
2. Chon dung board va cong COM trong Tools > Board / Port.
   ESP32-WROOM-32 thong thuong co the dung ESP32 Dev Module.
   ESP32-C3 / S3 phai chon board tuong ung voi chip.
3. Bam Upload. Neu bi dung o Connecting, giu BOOT cho den khi bat dau nap,
   sau do tha ra. Neu can, bam EN/RESET trong luc giu BOOT.
4. Mo Serial Monitor, chon 115200 baud; bam EN/RESET de xem log khoi dong.
5. Voi board C3/S3 dung USB truc tiep, neu khong co log, kiem tra tuy chon
   USB CDC On Boot = Enabled (neu board co tuy chon nay), roi nap lai.

Ket qua mong doi:

```text
========== ESP32 TEST ==========
Chip: ...
CPU: ... MHz | Cores: ...
Flash: ... bytes
Free heap: ... bytes
RAM test (4096 bytes): PASS
[OK] Uptime: 1 s | Free heap: ... bytes
[OK] Uptime: 2 s | Free heap: ... bytes
```

Gui `i` trong Serial Monitor de xem lai thong tin, `t` de test lai 4 KB RAM.
Ky tu khac duoc phan hoi bang `Echo:` de kiem tra truyen/nhan Serial.

Chuong trinh khong can dau them linh kien. Khong dieu khien LED vi moi
board co the dung chan LED khac nhau. Bai test chi kiem tra chuong trinh
chay, Serial va mot vung RAM nho; khong ket luan tat ca GPIO, Wi-Fi,
Bluetooth hay toan bo RAM/flash deu tot.

Nap chuong trinh se thay firmware hien co tren board.
