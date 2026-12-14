import {Injectable} from '@angular/core';
import {Bytes, CtrStream, bytesField, concat, establishSecurity1, numberField, parseProto, protoBytes, protoNumber, utf8, validateLanApi} from './ble-protocol';
import {base64Chunk, EnterpriseInput, enterpriseProfile, WifiType} from './wifi-profile';

export const PROVISION_SERVICE = '021a9004-0382-4aea-bff4-6b3f1c5adfb4';
interface Descriptor { readValue(): Promise<DataView>; }
export interface BleCharacteristic { getDescriptor(id: number): Promise<Descriptor>; writeValueWithResponse(data: Bytes): Promise<void>; readValue(): Promise<DataView>; }
interface BleService { getCharacteristics(): Promise<BleCharacteristic[]>; }
interface BleServer { connected: boolean; connect(): Promise<BleServer>; disconnect(): void; getPrimaryService(uuid: string): Promise<BleService>; }
interface BleDevice { name?: string; gatt?: BleServer; addEventListener(type: string, listener: () => void): void; removeEventListener(type: string, listener: () => void): void; }
interface Bluetooth { requestDevice(options: unknown): Promise<BleDevice>; }
export interface BleCloudStatus { version: number; mode: 'api' | 'wifi'; ready: boolean; requestId: number; status: string; apiUrl: string; deviceId: string; wifiConnected: boolean; transportSupported?: boolean; transportPending?: boolean; transportError?: string; transport?: 'http' | 'mqtt'; network?: 'wifi' | 'ethernet'; ethernetSupported?: boolean; finishing?: boolean; error?: string;
  enterpriseSupported?: boolean; wifiType?: WifiType; networkRequestId?: number; networkStatus?: string; networkError?: number; }
const sleep = (ms: number) => new Promise<void>(resolve => setTimeout(resolve, ms));
export function bluetoothUnavailable(): string | null {
  if (!globalThis.isSecureContext) return 'Mở web tại http://localhost:8080 trên máy chủ hoặc dùng HTTPS. Địa chỉ HTTP qua IP mạng LAN không dùng được Bluetooth.';
  if (!(navigator as Navigator & {bluetooth?: Bluetooth}).bluetooth) return 'Trình duyệt này chưa hỗ trợ Web Bluetooth. Dùng Chrome/Edge trên máy tính có Bluetooth hoặc Chrome Android qua HTTPS.';
  if (!crypto.subtle) return 'Trình duyệt không có Web Crypto. Hãy cập nhật Chrome/Edge.';
  return null;
}
@Injectable()
export class EspBluetooth {
  private device?: BleDevice; private stream?: CtrStream;
  private endpoints = new Map<string, BleCharacteristic>();
  private generation = 0; private active = false;
  private enterpriseSupported = false;
  private mode?: 'api' | 'wifi';
  onDisconnected?: () => void;
  private disconnected = () => { this.stream = undefined; this.endpoints.clear(); this.onDisconnected?.(); };
  get name() { return this.device?.name ?? 'ESP32'; }
  async connect(pop: string): Promise<BleCloudStatus> {
    const unavailable = bluetoothUnavailable(); if (unavailable) throw new Error(unavailable);
    if (!/^[0-9A-F]{8}$/.test(pop)) throw new Error('Nhập mã PoP 8 ký tự trên OLED trước khi kết nối.');
    this.disconnect(); const generation = this.generation;
    const bluetooth = (navigator as Navigator & {bluetooth: Bluetooth}).bluetooth;
    // requestDevice is deliberately before any await: it must retain the click's user activation.
    const chosen = await bluetooth.requestDevice({filters: [{namePrefix: 'PROV_NHIETDO_'}], optionalServices: [PROVISION_SERVICE]});
    if (generation !== this.generation) throw new Error('Đã hủy kết nối.');
    this.device = chosen; chosen.addEventListener('gattserverdisconnected', this.disconnected);
    try {
      const server = await chosen.gatt?.connect(); if (!server) throw new Error('Không kết nối được Bluetooth của ESP.');
      if (generation !== this.generation) { server.disconnect(); throw new Error('Đã hủy kết nối.'); }
      const service = await server.getPrimaryService(PROVISION_SERVICE);
      for (const characteristic of await service.getCharacteristics()) {
        try { const descriptor = await characteristic.getDescriptor(0x2901); const name = new TextDecoder().decode(await descriptor.readValue()).replace(/\0+$/, ''); this.endpoints.set(name, characteristic); }
        catch { /* Unrelated/unnamed characteristics cannot be selected as application endpoints. */ }
      }
      if (!this.endpoints.has('prov-session') || !this.endpoints.has('cloud-config')) throw new Error('Firmware ESP chưa hỗ trợ cấu hình API qua Bluetooth. Nạp firmware mới một lần.');
      this.stream = await establishSecurity1(data => this.raw('prov-session', data), pop);
      const status = await this.status();
      this.enterpriseSupported = status.enterpriseSupported === true; this.mode = status.mode;
      if (generation !== this.generation) throw new Error('Đã hủy kết nối.');
      return status;
    } catch (e) { if (generation === this.generation) this.disconnect(); else chosen.gatt?.disconnect(); throw e; }
  }
  disconnect() {
    this.enterpriseSupported = false; this.mode = undefined;
    this.generation++; const device = this.device; this.device = undefined; this.stream = undefined; this.endpoints.clear();
    if (device) { device.removeEventListener('gattserverdisconnected', this.disconnected); device.gatt?.disconnect(); }
  }
  private async raw(endpoint: string, data: Bytes): Promise<Bytes> {
    const characteristic = this.endpoints.get(endpoint);
    if (!characteristic || !this.device?.gatt?.connected) throw new Error('Bluetooth đã ngắt. Kết nối lại để đọc cấu hình ESP.');
    await characteristic.writeValueWithResponse(data);
    const reply = await characteristic.readValue(); return new Uint8Array(reply.buffer, reply.byteOffset, reply.byteLength).slice();
  }
  private async encrypted(endpoint: string, data: Bytes): Promise<Bytes> {
    if (this.active || !this.stream) throw new Error('Kết nối đang bận hoặc chưa được xác thực.');
    this.active = true; const stream = this.stream;
    try { return await stream.crypt(await this.raw(endpoint, await stream.crypt(data))); }
    catch {
      this.disconnect(); this.onDisconnected?.();
      throw new Error('Bluetooth bị ngắt hoặc không nhận được phản hồi. Cấu hình có thể đã được lưu; kết nối lại và đọc cấu hình trước khi thử lại.');
    }
    finally { this.active = false; }
  }
  private async cloud(body: object): Promise<BleCloudStatus> {
    const bytes = await this.encrypted('cloud-config', utf8(JSON.stringify(body)));
    let status: BleCloudStatus;
    try { status = JSON.parse(new TextDecoder('utf-8', {fatal: true}).decode(bytes)); }
    catch { this.disconnect(); this.onDisconnected?.(); throw new Error('Phản hồi cấu hình ESP không hợp lệ.'); }
    if (!status || status.version !== 1 || !['api','wifi'].includes(status.mode) || typeof status.ready !== 'boolean' || typeof status.apiUrl !== 'string' || typeof status.deviceId !== 'string') throw new Error('Phiên bản cấu hình ESP không tương thích.');
    if (status.error) {
      const errors: Record<string, string> = {
        invalid_or_busy: 'ESP chưa sẵn sàng, đang lưu cấu hình khác hoặc địa chỉ API/mã ghép không hợp lệ.',
        network_wrong_mode: 'Giữ BOOT 10 giây rồi kết nối lại để chọn loại mạng Wi-Fi.',
        network_invalid_or_busy: 'ESP đang lưu cấu hình mạng khác hoặc thông tin chưa hợp lệ.',
        network_invalid_profile: 'ESP từ chối cấu hình Enterprise. Kiểm tra tài khoản, tên miền và ngày giờ máy tính.',
        network_invalid_chunk: 'Dữ liệu cấu hình Bluetooth bị thiếu hoặc không đúng thứ tự.',
        network_transfer_missing: 'Phiên gửi cấu hình đã hết hạn. Kết nối lại và gửi lại cấu hình.'
      };
      throw new Error(errors[status.error] ?? 'ESP chưa thể hoàn tất cấu hình. Kiểm tra kết nối Wi-Fi và thử lại.');
    }
    return status;
  }
  async saveTransport(transport: 'http' | 'mqtt', network: 'wifi' | 'ethernet', host: string, port: number, password: string): Promise<BleCloudStatus> {
    const requestId = crypto.getRandomValues(new Uint32Array(1))[0] || 1;
    let status = await this.cloud({op: 'transport', requestId, transport, network, host, port, password});
    const deadline = Date.now() + 43_000;
    while (Date.now() < deadline) {
      if (status.requestId === requestId) {
        if (transport === 'mqtt' && status.status === 'staged' && status.transportPending) return status;
        if (status.status === 'saved' && status.transport === transport && (status.network ?? 'wifi') === network) return status;
        if (status.status === 'error') {
          const errors: Record<string, string> = {
            wifi_unavailable: 'ESP chưa kết nối được Wi-Fi. Chờ Wi-Fi kết nối rồi thử lại.',
            ethernet_unavailable: 'ESP chưa có kết nối Ethernet. Kiểm tra dây và địa chỉ IP.',
            mqtt_device_missing: 'ESP chưa được ghép với hệ thống. Ghép thiết bị trước khi bật MQTT.',
            mqtt_ca_missing: 'Firmware ESP thiếu CA của broker. Dùng bản biên dịch có file MqttCa.local.h.',
            mqtt_certificate: 'ESP không xác minh được chứng chỉ broker. Kiểm tra địa chỉ broker và CA trong firmware.',
            mqtt_memory: 'ESP thiếu RAM để mở TLS. Kết thúc phiên Bluetooth rồi thử lại.',
            mqtt_tls: 'ESP mở được đường tới broker nhưng bắt tay TLS thất bại. Xem dòng MQTT trong Serial Monitor.',
            mqtt_network: 'ESP gặp lỗi kết nối tới broker. Kiểm tra địa chỉ, cổng và đường mạng.',
            mqtt_timeout: 'ESP hết thời gian chờ kết nối broker MQTT.',
            mqtt_auth: 'Broker từ chối đăng nhập. Kiểm tra mật khẩu MQTT mới nhất của đúng ESP.',
            mqtt_refused: 'Broker từ chối kết nối MQTT. Xem log Mosquitto.',
            mqtt_subscription: 'ESP đăng nhập được nhưng broker từ chối đăng ký nhận xác nhận.',
            mqtt_start: 'ESP chưa khởi tạo được MQTT. Xem log Serial để kiểm tra bộ nhớ.',
            mqtt_device_denied: 'Ứng dụng từ chối xác nhận ESP. Kiểm tra trạng thái phê duyệt.',
            mqtt_probe: 'ESP đã nối broker nhưng chưa nhận xác nhận từ ứng dụng. Kiểm tra Spring Boot.',
            mqtt_save: 'ESP không ghi được cấu hình mới vào bộ nhớ.'
          };
          throw new Error((status.transportError && errors[status.transportError]) || 'Không xác nhận được chế độ mới. ESP giữ cấu hình trước đó.');
        }
      }
      await new Promise(resolve => setTimeout(resolve, 350));
      status = await this.status();
    }
    throw new Error('Hết thời gian chờ. Đọc lại trạng thái ESP để xác nhận chế độ đang dùng.');
  }
  status() { return this.cloud({op: 'status'}); }
  async saveApi(apiUrl: string, pairingCode: string): Promise<BleCloudStatus> {
    const url = validateLanApi(apiUrl), code = pairingCode.trim().toUpperCase();
    if (code && !/^[0-9A-F]{16}$/.test(code)) throw new Error('Mã ghép cần 16 ký tự; để trống để giữ danh tính đã ghép.');
    const requestId = crypto.getRandomValues(new Uint32Array(1))[0] || 1;
    let reply = await this.cloud({op: 'set', requestId, apiUrl: url, pairingCode: code});
    const deadline = Date.now() + 20_000;
    while (Date.now() < deadline) {
      if (reply.requestId === requestId && reply.status === 'saved' && reply.apiUrl === url) return reply;
      if (reply.requestId === requestId && reply.status === 'error') throw new Error('ESP không ghi được cấu hình vào bộ nhớ. Địa chỉ cũ vẫn được giữ.');
      await sleep(300); reply = await this.status();
    }
    throw new Error('Chưa xác nhận cấu hình đã lưu. Kết nối lại và đọc địa chỉ đang lưu trước khi thử lại.');
  }
  async configureWifi(ssid: string, password: string): Promise<void> {
    if (!ssid || utf8(ssid).length > 32 || utf8(password).length > 63) throw new Error('Tên Wi-Fi tối đa 32 byte, mật khẩu tối đa 63 byte.');
    if (this.enterpriseSupported) {
      const id = crypto.getRandomValues(new Uint32Array(1))[0] || 1;
      await this.waitForNetwork(id, await this.cloud({op: 'network-personal', requestId: id}));
    }
    const set = concat(protoNumber(1, 2), protoBytes(12, concat(protoBytes(1, utf8(ssid)), protoBytes(2, utf8(password)))));
    const setResponse = parseProto(await this.encrypted('prov-config', set));
    if (numberField(setResponse, 1) !== 3 || numberField(parseProto(bytesField(setResponse, 13)), 1) !== 0) throw new Error('ESP từ chối cấu hình Wi-Fi.');
    const applyResponse = parseProto(await this.encrypted('prov-config', concat(protoNumber(1, 4), protoBytes(14, new Uint8Array()))));
    if (numberField(applyResponse, 1) !== 5 || numberField(parseProto(bytesField(applyResponse, 15)), 1) !== 0) throw new Error('Không áp dụng được Wi-Fi mới.');
    const deadline = Date.now() + 45_000;
    while (Date.now() < deadline) {
      await sleep(1000);
      const response = parseProto(await this.encrypted('prov-config', protoBytes(10, new Uint8Array())));
      if (numberField(response, 1) !== 1) throw new Error('Phản hồi trạng thái Wi-Fi không hợp lệ.');
      const state = parseProto(bytesField(response, 11));
      if (numberField(state, 1) !== 0) throw new Error('Không đọc được trạng thái Wi-Fi.');
      const station = numberField(state, 2);
      if (station === 0) return; // WifiStationState.Connected
      if (station === 3) throw new Error('Kết nối Wi-Fi thất bại. Kiểm tra mật khẩu và mạng 2,4 GHz.');
    }
    throw new Error('ESP chưa kết nối được Wi-Fi trong 45 giây. Kiểm tra OLED trước khi thử lại.');
  }
  private async waitForNetwork(id: number, initial: BleCloudStatus): Promise<BleCloudStatus> {
    const deadline = Date.now() + 20_000; let status = initial;
    while (Date.now() < deadline) {
      if (status.networkRequestId === id && status.networkStatus === 'saved') return status;
      if (status.networkRequestId === id && status.networkStatus === 'error') throw new Error('ESP không ghi được cấu hình mạng. Hãy kết nối lại và kiểm tra trước khi thử lại.');
      await sleep(250); status = await this.status();
    }
    throw new Error('Chưa xác nhận cấu hình mạng đã lưu. Kết nối lại và kiểm tra loại Wi-Fi đang lưu trước khi thử lại.');
  }
  async configureEnterprise(input: EnterpriseInput): Promise<BleCloudStatus> {
    if (!this.enterpriseSupported) throw new Error('Cần nạp firmware 1.2.0 để dùng Wi-Fi Enterprise. Wi-Fi thông thường vẫn dùng được.');
    if (this.mode !== 'wifi') throw new Error('Giữ BOOT 10 giây để thay đổi loại mạng Wi-Fi.');
    const profile = enterpriseProfile(input), payload = utf8(JSON.stringify(profile));
    const requestId = crypto.getRandomValues(new Uint32Array(1))[0] || 1;
    try {
      await this.cloud({op: 'network-begin', requestId, length: payload.length});
      for (let offset = 0; offset < payload.length; offset += 180) {
        await this.cloud({op: 'network-chunk', requestId, offset, data: base64Chunk(payload.slice(offset, offset + 180))});
      }
      return await this.waitForNetwork(requestId, await this.cloud({op: 'network-commit', requestId}));
    } finally { payload.fill(0); profile.password = ''; }
  }
  async finish() { await this.cloud({op: 'finish'}); this.disconnect(); }
}
