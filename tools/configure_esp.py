"""Configure only API enrollment; Wi-Fi remains configured through BLE."""
import argparse
import getpass
import ipaddress
import json
import re
import sys
import time
from urllib.parse import urlparse


def validate_url(value):
    parsed = urlparse(value.rstrip('/'))
    try:
        address = ipaddress.IPv4Address(parsed.hostname or '')
        private = any(address in network for network in (
            ipaddress.ip_network('10.0.0.0/8'), ipaddress.ip_network('172.16.0.0/12'), ipaddress.ip_network('192.168.0.0/16')))
        valid_port = parsed.port is None or 1 <= parsed.port <= 65535
    except ValueError:
        private = valid_port = False
    if parsed.scheme not in ('http', 'https') or not private or not valid_port or parsed.path or parsed.query or parsed.fragment or parsed.username is not None or parsed.password is not None:
        raise ValueError('Dùng địa chỉ API local, ví dụ https://192.168.1.10:8443')
    return value.rstrip('/')


def main():
    parser = argparse.ArgumentParser(description='Cấu hình địa chỉ Spring Boot và ghép ESP qua USB.')
    parser.add_argument('--port', help='Cổng ESP, ví dụ COM5')
    parser.add_argument('--api', help='Địa chỉ Spring Boot trong mạng LAN')
    parser.add_argument('--reset-identity', action='store_true', help='Đăng ký thành ESP mới, dùng sau khi bị thu hồi hoặc đổi sang hệ thống khác')
    parser.add_argument('--transport', choices=('http', 'mqtt'), help='Đổi giao thức gửi, giữ lại địa chỉ API và danh tính')
    parser.add_argument('--network', choices=('wifi', 'ethernet'), default='wifi')
    parser.add_argument('--broker-host')
    parser.add_argument('--broker-port', type=int, default=8883)
    args = parser.parse_args()
    try:
        import serial
        from serial.tools import list_ports
    except ImportError:
        sys.exit('Cài thư viện trước: python -m pip install -r tools/requirements.txt')
    if not args.port:
        print('Các cổng USB:', ', '.join(p.device for p in list_ports.comports()) or 'không tìm thấy')
    port = args.port or input('Cổng ESP (COM...): ').strip()
    if args.transport:
        if args.api or args.reset_identity:
            parser.error('Đổi giao thức và ghép/đổi API là hai thao tác riêng.')
        payload = {'transport': args.transport, 'network': args.network}
        if args.transport == 'mqtt':
            host = args.broker_host or input('Tên DNS hoặc IP của broker MQTT: ').strip()
            if not re.fullmatch(r'[a-zA-Z0-9.-]{1,111}', host) or not 1 <= args.broker_port <= 65535:
                parser.error('Địa chỉ hoặc cổng broker không hợp lệ.')
            password = getpass.getpass('Mật khẩu MQTT của ESP: ')
            if not 16 <= len(password.encode()) < 80:
                parser.error('Mật khẩu MQTT cần dài 16–79 byte.')
            payload.update(host=host, port=args.broker_port, password=password)
        elif args.network != 'wifi':
            parser.error('Chế độ HTTP hiện dùng Wi-Fi.')
    else:
        api = validate_url(args.api or input('Địa chỉ API local: ').strip())
        code = getpass.getpass('Mã ghép từ trang quản lý ESP (để trống nếu chỉ đổi IP API): ').strip().upper()
        if code and not re.fullmatch(r'[0-9A-F]{16}', code):
            sys.exit('Mã ghép cần đúng 16 ký tự được hiển thị trên web.')
        if args.reset_identity and not code:
            sys.exit('Đăng ký danh tính mới cần mã ghép mới.')
        payload = {'apiUrl': api, 'pairingCode': code, 'resetIdentity': args.reset_identity}
    # Set DTR/RTS before opening to avoid deliberately resetting into the bootloader.
    connection = serial.Serial(port=None, baudrate=115200, timeout=.25)
    connection.dtr = False
    connection.rts = False
    connection.port = port
    try:
        connection.open()
        time.sleep(3)
        connection.reset_input_buffer()
        prefix = 'cloud transport ' if args.transport else 'cloud configure '
        response = 'CLOUD_TRANSPORT' if args.transport else 'CLOUD_CONFIG'
        connection.write((prefix + json.dumps(payload, separators=(',', ':'), ensure_ascii=False) + '\n').encode())
        deadline = time.monotonic() + (65 if args.transport else 30)
        while time.monotonic() < deadline:
            line = connection.readline().decode(errors='replace').strip()
            if line == response + '_SAVED':
                print('Đã xác nhận đường gửi mới.' if args.transport else 'Đã lưu cấu hình API.')
                return
            if line.startswith(response + '_ERROR'):
                sys.exit(line)
        sys.exit('Chưa nhận xác nhận. Kiểm tra firmware mới đã được nạp và đóng Serial Monitor rồi thử lại.')
    finally:
        connection.close()


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError) as error:
        sys.exit(str(error))
