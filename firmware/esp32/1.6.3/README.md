# ThermoLink 1.6.3 cho ESP32

Dành cho ESP32 với flash 4 MB, DIO, 80 MHz và [bảng phân vùng của dự án](../../../ESP32_OLED_Test/partitions.csv). Đã kiểm tra checksum và SHA-256 của ứng dụng và bootloader bằng esptool 5.3.1. Chưa xác nhận 1.6.3 khởi động trên bo.

**Cập nhật backend trước khi nạp.** Firmware tích hợp chứng chỉ CA công khai của hệ thống đã dùng để biên dịch. Nếu máy chủ dùng CA khác, hãy [biên dịch lại firmware](../../../ESP32_OLED_Test/README.md) với CA phù hợp.

## Nâng cấp bo đang sử dụng

Nếu bo đã có bootloader tương thích và cùng bảng phân vùng, chỉ tải [ứng dụng 1.6.3](ESP32_OLED_Test.ino.bin) và ghi tại `0x10000`. Cách này giữ nguyên vùng cấu hình NVS và vùng lưu lịch sử. Không xóa toàn bộ flash.

Ví dụ với esptool 5.3.1 trên Windows, chạy trong thư mục chứa tệp và thay `COM5` bằng cổng của bo.

```powershell
esptool.exe --chip esp32 --port COM5 write-flash 0x10000 ESP32_OLED_Test.ino.bin
```

## Nạp bo mới

**[Bản gộp 4 MB](ESP32_OLED_Test.ino.merged.bin) ghi đè toàn bộ flash, bao gồm cấu hình, danh tính thiết bị và lịch sử.** Chỉ dùng cho bo mới hoặc khi chủ động cài lại từ đầu. Ghi bản gộp tại `0x0`.

```powershell
esptool.exe --chip esp32 --port COM5 write-flash 0x0 ESP32_OLED_Test.ino.merged.bin
```

Nếu công cụ yêu cầu từng tệp riêng, dùng bốn tệp dưới đây thay cho bản gộp. Các địa chỉ lấy từ [flash_args](flash_args).

| Địa chỉ | Tệp |
| --- | --- |
| `0x1000` | [ESP32_OLED_Test.ino.bootloader.bin](ESP32_OLED_Test.ino.bootloader.bin) |
| `0x8000` | [ESP32_OLED_Test.ino.partitions.bin](ESP32_OLED_Test.ino.partitions.bin) |
| `0xe000` | [boot_app0.bin](boot_app0.bin) |
| `0x10000` | [ESP32_OLED_Test.ino.bin](ESP32_OLED_Test.ino.bin) |

Đối chiếu tệp đã tải với [SHA256SUMS.txt](SHA256SUMS.txt) trước khi nạp. Sau khi nạp, mở Serial và kiểm tra dòng `Firmware 1.6.3` khi bo khởi động.
