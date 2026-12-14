import {Component, inject, OnDestroy, signal, TemplateRef, ViewChild} from '@angular/core';
import {NgTemplateOutlet} from '@angular/common';
import {MatDialog, MatDialogModule, MatDialogRef} from '@angular/material/dialog';
import {FormsModule} from '@angular/forms';
import {ActivatedRoute, RouterLink} from '@angular/router';
import {MatButtonModule} from '@angular/material/button';
import {MatFormFieldModule} from '@angular/material/form-field';
import {MatInputModule} from '@angular/material/input';
import {MatSelectModule} from '@angular/material/select';
import {MonitorIcon} from './monitor-icon';
import {BleCloudStatus, bluetoothUnavailable, EspBluetooth} from './ble-client';
import {utf8, validateLanApi} from './ble-protocol';
import {DEFAULT_RADIUS_DOMAIN, enterpriseProfile, WifiType} from './wifi-profile';

type BleDialog = 'connect' | 'api' | 'transport';

@Component({standalone: true, providers: [EspBluetooth], imports: [FormsModule, RouterLink, MatButtonModule, MatFormFieldModule, MatInputModule, MatSelectModule, MatDialogModule, NgTemplateOutlet, MonitorIcon], templateUrl: './ble-setup.html', styleUrl: './ble-setup.css'})
export class BleSetup implements OnDestroy {
  private ble = inject(EspBluetooth); private route = inject(ActivatedRoute);
  private dialog = inject(MatDialog);
  @ViewChild('configuration') private configuration!: TemplateRef<unknown>;
  private dialogRef?: MatDialogRef<unknown>;
  dialogKind = signal<BleDialog | null>(null);
  unavailable = bluetoothUnavailable(); connected = signal(false); busy = signal(false); current = signal<BleCloudStatus | null>(null);
  error = signal(''); message = signal(''); deviceName = signal('ESP32');
  transport: 'http' | 'mqtt' = 'http';
  transportNetwork: 'wifi' | 'ethernet' = 'wifi';
  brokerHost = ''; brokerPort = 8883; brokerPassword = '';
  pop = ''; apiUrl = ''; pairingCode = ''; ssid = ''; password = '';
  wifiType: WifiType = 'personal'; enterpriseUsername = ''; enterprisePassword = ''; enterpriseIdentity = ''; enterpriseDomain = DEFAULT_RADIUS_DOMAIN;
  private destroyed = false;
  private apiSaved = false; private wifiSaved = false;
  constructor() {
    this.ble.onDisconnected = () => {
      if (this.destroyed) return;
      const complete = this.apiSaved && (this.current()?.mode === 'api' || this.wifiSaved);
      const enterprise = this.current()?.mode === 'wifi' && this.current()?.wifiType === 'peap';
      this.connected.set(false); this.current.set(null); this.closeDialog();
      if (complete) { this.error.set(''); this.message.set(enterprise ? 'Cấu hình Enterprise đã được lưu. Bluetooth đã ngắt; kết nối lại để bấm Hoàn tất hoặc khởi động lại ESP để thử đăng nhập mạng.' : 'Cấu hình đã được xác nhận lưu. Bluetooth đã kết thúc; kiểm tra OLED và dữ liệu trên dashboard.'); }
      else this.error.set(this.apiSaved ? 'API đã được lưu nhưng chưa xác nhận Wi-Fi. Kiểm tra OLED rồi kết nối lại nếu cần.' : 'Bluetooth đã ngắt. Nếu đang lưu, cấu hình có thể đã được ghi; hãy kết nối lại và đọc địa chỉ đang lưu.');
    };
  }
  openDialog(kind: BleDialog) {
    if (this.busy() || this.dialogRef) return;
    this.error.set(''); this.message.set('');
    const status = this.current();
    if (kind === 'api' && status) {
      this.apiUrl = status.apiUrl;
      this.wifiType = status.wifiType === 'peap' ? 'peap' : 'personal';
    }
    if (kind === 'transport') {
      this.transport = status?.transport ?? 'http';
      this.transportNetwork = status?.network ?? 'wifi';
    }
    this.dialogKind.set(kind);
    const ref = this.dialog.open(this.configuration, {
      width: kind === 'connect' ? '448px' : '640px',
      maxWidth: 'calc(100vw - 32px)', maxHeight: 'calc(100dvh - 32px)',
      panelClass: 'thermolink-ble-dialog',
      ariaLabelledBy: 'ble-dialog-title',
      autoFocus: kind === 'connect' ? 'input[name=pop]' : 'first-heading',
    });
    this.dialogRef = ref;
    ref.afterClosed().subscribe(() => {
      this.dialogRef = undefined;
      this.dialogKind.set(null);
      this.pop = ''; this.pairingCode = ''; this.password = '';
      this.enterprisePassword = ''; this.brokerPassword = '';
    });
  }
  closeDialog() { this.dialogRef?.close(); }
  private setBusy(busy: boolean) {
    this.busy.set(busy);
    if (this.dialogRef) this.dialogRef.disableClose = busy;
  }
  private checkDevice(status: BleCloudStatus) {
    const expected = this.route.snapshot.queryParamMap.get('deviceId');
    if (expected && status.deviceId !== expected) { this.ble.disconnect(); this.connected.set(false); throw new Error('ESP được chọn không khớp thiết bị trên web. Kiểm tra tên và mã PoP trên đúng OLED.'); }
  }
  private explain(e: unknown): string {
    if (e instanceof DOMException) {
      if (e.name === 'NotFoundError') return 'Chưa chọn được ESP. Kiểm tra Bluetooth, đưa thiết bị vào chế độ cấu hình và chọn lại.';
      if (e.name === 'SecurityError' || e.name === 'NotAllowedError') return 'Trình duyệt chưa cho phép Bluetooth. Mở bằng localhost/HTTPS và cho phép kết nối thiết bị.';
      return 'Kết nối Bluetooth thất bại. Kiểm tra mã PoP mới trên OLED rồi kết nối lại.';
    }
    return e instanceof Error ? e.message : 'Chưa cấu hình được ESP. Hãy thử kết nối lại.';
  }
  async connect() {
    if (this.busy()) return; this.setBusy(true); this.error.set(''); this.message.set('');
    this.apiSaved = false; this.wifiSaved = false;
    try {
      const status = await this.ble.connect(this.pop.trim().toUpperCase());
      if (this.destroyed) { this.ble.disconnect(); return; }
      this.checkDevice(status); this.current.set(status); this.apiUrl = status.apiUrl; this.deviceName.set(this.ble.name); this.connected.set(true);
      this.transport = status.transport ?? 'http';
      this.transportNetwork = status.network ?? 'wifi';
      this.wifiType = status.enterpriseSupported && status.wifiType === 'peap' ? 'peap' : 'personal';
      this.closeDialog();
    } catch (e) { if (!this.destroyed) this.error.set(this.explain(e)); }
    finally { this.pop = ''; if (!this.destroyed) this.setBusy(false); }
  }
  async read() {
    if (this.busy()) return; this.setBusy(true); this.error.set('');
    try { const status = await this.ble.status(); if (!this.destroyed) { this.checkDevice(status); this.current.set(status); this.apiUrl = status.apiUrl; } }
    catch (e) { if (!this.destroyed) this.error.set(this.explain(e)); }
    finally { if (!this.destroyed) this.setBusy(false); }
  }
  async save() {
    if (this.busy()) return; this.setBusy(true); this.error.set(''); this.message.set('');
    try {
      const url = validateLanApi(this.apiUrl);
      if (this.current()?.mode === 'wifi') {
        if (this.wifiType === 'peap') {
          if (!this.current()?.enterpriseSupported) throw new Error('Cần firmware 1.2.0 để dùng Enterprise.');
          enterpriseProfile(this.enterpriseInput());
        } else if (!this.ssid || utf8(this.ssid).length > 32 || utf8(this.password).length > 63) throw new Error('Tên Wi-Fi cần 1–32 byte và mật khẩu tối đa 63 byte.');
      }
      const status = await this.ble.saveApi(url, this.pairingCode);
      if (this.destroyed) return;
      this.apiSaved = true;
      this.current.set(status); this.apiUrl = status.apiUrl; this.pairingCode = '';
      this.message.set('ESP đã xác nhận địa chỉ API được lưu vào bộ nhớ.');
      if (status.mode === 'wifi') {
        if (this.wifiType === 'peap') {
          this.message.set('API đã lưu. Đang lưu cấu hình Enterprise…');
          const saved = await this.ble.configureEnterprise(this.enterpriseInput());
          this.wifiSaved = true;
          if (!this.destroyed) { this.current.set(saved); this.message.set('Đã lưu API và cấu hình Enterprise. Bấm Hoàn tất để ESP khởi động lại và đăng nhập mạng; đây chưa phải xác nhận đã kết nối Wi-Fi.'); }
        } else {
          this.message.set('API đã lưu. Đang kết nối Wi-Fi mới…');
          await this.ble.configureWifi(this.ssid, this.password);
          this.wifiSaved = true;
          if (!this.destroyed) { this.current.set({...status, wifiConnected: true, wifiType: 'personal'}); this.message.set('API đã lưu và ESP đã kết nối Wi-Fi mới. Bấm Hoàn tất hoặc chờ Bluetooth tự kết thúc.'); }
        }
      } else this.message.set('Đã lưu địa chỉ API. Bấm Hoàn tất để ESP tiếp tục gửi nhiệt độ.');
      this.closeDialog();
    } catch (e) { if (!this.destroyed) this.error.set(this.explain(e)); }
    finally { this.password = ''; this.enterprisePassword = ''; if (!this.destroyed) this.setBusy(false); }
  }
  async saveTransport() {
    if (this.busy()) return;
    this.setBusy(true); this.error.set(''); this.message.set('');
    try {
      if (this.transport === 'mqtt' && (!/^[a-zA-Z0-9.-]{1,111}$/.test(this.brokerHost.trim()) ||
          !Number.isInteger(this.brokerPort) || this.brokerPort < 1 || this.brokerPort > 65535 ||
          utf8(this.brokerPassword).length < 16 || utf8(this.brokerPassword).length >= 80))
        throw new Error('Nhập địa chỉ broker, cổng và mật khẩu MQTT dài 16–79 byte.');
      const status = await this.ble.saveTransport(this.transport, this.transport === 'http' ? 'wifi' : this.transportNetwork,
        this.brokerHost.trim(), this.brokerPort, this.brokerPassword);
      if (!this.destroyed) {
        this.current.set(status);
        this.message.set(status.transportPending
          ? 'Đã lưu cấu hình MQTT để thử. Bấm Hoàn tất và khởi động lại để ESP kiểm tra broker.'
          : 'ESP đã xác nhận cấu hình gửi số đo.');
        this.closeDialog();
      }
    } catch (e) { if (!this.destroyed) this.error.set(this.explain(e)); }
    finally { this.brokerPassword = ''; if (!this.destroyed) this.setBusy(false); }
  }
  async finish() {
    if (this.busy()) return; this.setBusy(true); this.error.set('');
    const testingMqtt = this.current()?.transportPending;
    try {
      await this.ble.finish();
      if (!this.destroyed) {
        this.connected.set(false); this.current.set(null);
        this.message.set(testingMqtt
          ? 'ESP sẽ thử MQTT sau khi khởi động lại. Xem phương thức gửi trên dashboard sau khoảng 30 giây.'
          : 'ESP đã nhận yêu cầu hoàn tất và sẽ khởi động lại. Kiểm tra dữ liệu trên dashboard sau vài giây.');
      }
    }
    catch (e) { if (!this.destroyed) this.error.set(this.explain(e)); }
    finally { if (!this.destroyed) this.setBusy(false); }
  }
  private enterpriseInput() { return {ssid: this.ssid, username: this.enterpriseUsername, password: this.enterprisePassword, identity: this.enterpriseIdentity, domain: this.enterpriseDomain}; }
  changeWifiType(type: WifiType) { this.wifiType = type; this.password = ''; this.enterprisePassword = ''; }
  disconnect() { this.closeDialog(); this.ble.disconnect(); this.connected.set(false); this.current.set(null); this.pop = ''; this.password = ''; this.brokerPassword = ''; this.pairingCode = ''; this.enterprisePassword = ''; this.enterpriseUsername = ''; this.enterpriseIdentity = ''; }
  ngOnDestroy() { this.destroyed = true; this.disconnect(); }
}
