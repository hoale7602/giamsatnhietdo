import {TestBed} from '@angular/core/testing';
import {ActivatedRoute, convertToParamMap} from '@angular/router';
import {createCipheriv, createHash, createPublicKey, diffieHellman, generateKeyPairSync, webcrypto} from 'node:crypto';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import {BleCharacteristic, EspBluetooth, PROVISION_SERVICE} from './ble-client';
import {Bytes, CtrStream, bytesField, concat, establishSecurity1, numberField, parseProto, protoBytes, protoNumber, utf8, validateLanApi} from './ble-protocol';
import {BleSetup} from './ble-setup';
import {EnterpriseProfile, enterpriseProfile, DEFAULT_RADIUS_DOMAIN} from './wifi-profile';
import {provideRouter} from '@angular/router';

const bytes = (data: Uint8Array): Bytes => new Uint8Array(data);
const view = (data: Bytes) => new DataView(data.buffer, data.byteOffset, data.byteLength);
// Independent server implementation uses Node's OpenSSL stream cipher, not the browser CtrStream.
class EspReference {
  private pair = generateKeyPairSync('x25519');
  private cipher?: ReturnType<typeof createCipheriv>;
  private clientPublic!: Bytes;
  private peer = bytes(this.pair.publicKey.export({format: 'der', type: 'spki'}).subarray(-32));
  apiUrl = 'http://192.168.1.10:8080'; requestId = 0; saved = false; calls = 0;
  mode: 'api' | 'wifi' = 'api'; failStorage = false; transportError = ''; stageMqtt = false;
  wifiSsid = ''; wifiPassword = ''; wifiFailed = false;
  enterpriseSupported = false; wifiType = 'personal'; networkRequestId = 0; networkStatus = 'idle'; failNetworkStorage = false;
  networkProfile?: EnterpriseProfile; networkFrames: {op: string; length: number}[] = []; operations: string[] = [];
  private upload = Buffer.alloc(0); private uploadLength = 0; private networkPolls = 0;
  constructor(private pop = 'AB12CD34') {}
  session = async (input: Bytes): Promise<Bytes> => {
    const message = parseProto(bytesField(parseProto(input), 11));
    if (message.has(20)) {
      this.clientPublic = bytesField(parseProto(bytesField(message, 20)), 1);
      const publicKey = createPublicKey({key: Buffer.concat([Buffer.from('302a300506032b656e032100', 'hex'), this.clientPublic]), format: 'der', type: 'spki'});
      const shared = diffieHellman({privateKey: this.pair.privateKey, publicKey});
      const digest = createHash('sha256').update(this.pop).digest();
      for (let i = 0; i < 32; i++) shared[i] ^= digest[i];
      const iv = new Uint8Array(16).fill(7); this.cipher = createCipheriv('aes-256-ctr', shared, iv);
      return concat(protoNumber(2, 1), protoBytes(11, concat(protoNumber(1, 1), protoBytes(21, concat(protoBytes(2, this.peer), protoBytes(3, iv))))));
    }
    const verify = this.cipher!.update(bytesField(parseProto(bytesField(message, 22)), 2));
    if (!verify.equals(Buffer.from(this.peer))) throw new Error('Wrong PoP');
    const proof = bytes(this.cipher!.update(this.clientPublic));
    return concat(protoNumber(2, 1), protoBytes(11, concat(protoNumber(1, 3), protoBytes(23, protoBytes(3, proof)))));
  };
  cloud(input: Bytes): Bytes {
    const plain = this.cipher!.update(input);
    const command = JSON.parse(plain.toString('utf8')); this.calls++; this.operations.push(command.op);
    this.networkFrames.push({op: command.op, length: plain.length});
    if (command.op === 'transport') { this.requestId = command.requestId; }
    if (command.op === 'set') { this.apiUrl = command.apiUrl; this.requestId = command.requestId; this.saved = true; }
    if (command.op === 'network-begin') { this.upload = Buffer.alloc(0); this.uploadLength = command.length; this.networkRequestId = command.requestId; }
    if (command.op === 'network-chunk') {
      if (command.offset !== this.upload.length) throw new Error('Unexpected upload offset');
      this.upload = Buffer.concat([this.upload, Buffer.from(command.data, 'base64')]);
    }
    if (command.op === 'network-commit') {
      if (this.upload.length !== this.uploadLength) throw new Error('Incomplete profile');
      this.networkProfile = JSON.parse(this.upload.toString('utf8')); this.networkStatus = this.failNetworkStorage ? 'error' : 'saving'; this.networkPolls = 1;
    }
    if (command.op === 'status' && this.networkStatus === 'saving' && this.networkPolls-- === 0) { this.networkStatus = 'saved'; this.wifiType = 'peap'; }
    if (command.op === 'network-personal') { this.networkProfile = undefined; this.networkRequestId = command.requestId; this.networkStatus = 'saved'; this.wifiType = 'personal'; }
    const status = {version: 1, mode: this.mode, ready: true, requestId: this.requestId, status: this.failStorage || (command.op === 'transport' && this.transportError) ? 'error' : (command.op === 'transport' && this.stageMqtt) ? 'staged' : this.saved ? 'saved' : 'idle',
      transportPending: command.op === 'transport' && this.stageMqtt, transport: 'http', transportError: this.transportError,
      apiUrl: this.apiUrl, deviceId: 'existing-device', wifiConnected: true, finishing: command.op === 'finish',
      ...(this.enterpriseSupported ? {enterpriseSupported: true, wifiType: this.wifiType, networkRequestId: this.networkRequestId, networkStatus: this.networkStatus, networkError: this.failNetworkStorage ? 1 : 0} : {})};
    return bytes(this.cipher!.update(utf8(JSON.stringify(status))));
  }
  wifi(input: Bytes): Bytes {
    const command = parseProto(bytes(this.cipher!.update(input)));
    const type = numberField(command, 1);
    this.operations.push(`wifi:${type}`);
    let response: Bytes;
    if (type === 2) {
      const config = parseProto(bytesField(command, 12));
      this.wifiSsid = new TextDecoder().decode(bytesField(config, 1)); this.wifiPassword = new TextDecoder().decode(bytesField(config, 2));
      response = concat(protoNumber(1, 3), protoBytes(13, new Uint8Array()));
    } else if (type === 4) response = concat(protoNumber(1, 5), protoBytes(15, new Uint8Array()));
    else response = concat(protoNumber(1, 1), protoBytes(11, protoNumber(2, this.wifiFailed ? 3 : 0)));
    return bytes(this.cipher!.update(response));
  }
}

beforeEach(() => { vi.stubGlobal('crypto', webcrypto); vi.stubGlobal('isSecureContext', true); });
afterEach(() => { TestBed.resetTestingModule(); vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('Espressif Security 1', () => {
  it('interoperates with an independent X25519/AES-CTR server across partial request/response blocks', async () => {
    const server = new EspReference(); const stream = await establishSecurity1(server.session, 'AB12CD34');
    for (const message of [{op: 'status'}, {op: 'set', requestId: 21, apiUrl: 'http://192.168.2.5:8080', pairingCode: ''}, {op: 'status'}]) {
      const reply = await stream.crypt(server.cloud(await stream.crypt(utf8(JSON.stringify(message)))));
      expect(JSON.parse(new TextDecoder().decode(reply)).deviceId).toBe('existing-device');
    }
    expect(server.apiUrl).toBe('http://192.168.2.5:8080');
  });
  it('refuses the wrong PoP and a malformed protobuf response', async () => {
    await expect(establishSecurity1(new EspReference().session, '00000000')).rejects.toThrow();
    expect(() => parseProto(new Uint8Array([0x5a, 0x20, 0x01]))).toThrow();
    expect(() => parseProto(new Uint8Array([0x10, 1, 0x10, 1]))).toThrow();
  });
  it('matches OpenSSL CTR when chunks split blocks and carry into the next counter byte', async () => {
    const key = new Uint8Array(32).fill(9), iv = new Uint8Array(16).fill(255);
    const stream = new CtrStream(await crypto.subtle.importKey('raw', key, 'AES-CTR', false, ['encrypt']), iv);
    const reference = createCipheriv('aes-256-ctr', key, iv);
    for (const length of [3, 2, 31, 17, 66]) {
      const input = new Uint8Array(length).fill(23);
      expect([...await stream.crypt(input)]).toEqual([...reference.update(input)]);
    }
  });
  it('accepts LAN URLs and rejects public, credential-bearing, path and invalid port inputs', () => {
    expect(validateLanApi('https://192.168.2.20:8443/')).toBe('https://192.168.2.20:8443');
    expect(validateLanApi('http://192.168.2.20:8080/')).toBe('http://192.168.2.20:8080');
    for (const input of ['http://localhost:8080', 'http://8.8.8.8:8080', 'http://192.168.0.1:0', 'http://192.168.0.1:99999', 'http://user@192.168.0.1', 'http://192.168.0.1/api', 'http://192.168.999.1'])
      expect(() => validateLanApi(input)).toThrow();
  });
});

describe('Enterprise Wi-Fi over encrypted Bluetooth', () => {
  const input = () => ({ssid: 'Doanh nghiệp', username: 'user@example.test', password: 'test-only-password', identity: '', domain: DEFAULT_RADIUS_DOMAIN});
  it('validates PEAP/domain and keeps password whitespace while rejecting invalid or oversized fields', () => {
    const profile = enterpriseProfile({...input(), password: ' password with spaces '}, 1794650000);
    expect(profile).toMatchObject({type: 'peap', phase2: 'MSCHAPV2', caMode: 'system', password: ' password with spaces ', domain: DEFAULT_RADIUS_DOMAIN});
    for (const domain of ['', 'https://radius.example.test', '*.example.test', '-host.example', 'host..example', 'host_.example']) expect(() => enterpriseProfile({...input(), domain})).toThrow();
    for (const update of [{username: ''}, {password: ''}, {username: 'u'.repeat(128)}, {identity: 'i'.repeat(128)}, {password: 'a\0b'}, {ssid: 'é'.repeat(17)}])
      expect(() => enterpriseProfile({...input(), ...update})).toThrow();
    expect(() => enterpriseProfile(input(), 0)).toThrow('Đồng hồ');
  });
  it('uploads a long UTF-8 profile in bounded chunks and waits for storage confirmation', async () => {
    const reference = new EspReference(); reference.enterpriseSupported = true; reference.mode = 'wifi'; fakeBluetooth(reference);
    const client = new EspBluetooth(); await client.connect('AB12CD34');
    const values = {...input(), username: 'u'.repeat(127), password: 'é'.repeat(63), identity: 'i'.repeat(127), domain: 'a'.repeat(60) + '.example.test'};
    const saved = await client.configureEnterprise(values);
    expect(saved.networkStatus).toBe('saved'); expect(saved.wifiType).toBe('peap');
    expect(reference.networkProfile).toMatchObject({...values, type: 'peap', caMode: 'system', phase2: 'MSCHAPV2'});
    expect(reference.networkFrames.filter(frame => frame.op === 'network-chunk').length).toBeGreaterThan(2);
    expect(reference.networkFrames.every(frame => frame.length <= 512)).toBe(true);
    expect(JSON.stringify(saved)).not.toContain(values.username); expect(JSON.stringify(saved)).not.toContain(values.password);
    expect(saved.deviceId).toBe('existing-device'); client.disconnect();
  });
  it('keeps the legacy personal path working and rejects Enterprise on old firmware before changing it', async () => {
    const reference = new EspReference(); reference.mode = 'wifi'; fakeBluetooth(reference); const client = new EspBluetooth();
    await client.connect('AB12CD34'); const calls = reference.calls;
    await expect(client.configureEnterprise(input())).rejects.toThrow('1.2.0'); expect(reference.calls).toBe(calls);
    await client.configureWifi('Legacy Wifi', 'legacy-password'); expect(reference.wifiSsid).toBe('Legacy Wifi');
    expect(reference.operations).not.toContain('network-personal'); client.disconnect();
  });
  it('clears an Enterprise profile before applying personal Wi-Fi credentials', async () => {
    const reference = new EspReference(); reference.enterpriseSupported = true; reference.mode = 'wifi'; reference.wifiType = 'peap'; fakeBluetooth(reference);
    const client = new EspBluetooth(); await client.connect('AB12CD34'); await client.configureWifi('Personal Wifi', 'normal-password');
    expect(reference.operations.indexOf('network-personal')).toBeLessThan(reference.operations.indexOf('wifi:2'));
    expect(reference.wifiType).toBe('personal'); expect(reference.wifiSsid).toBe('Personal Wifi'); client.disconnect();
  });
  it('rejects a failed NVS commit and blocks Enterprise changes in API-only mode', async () => {
    const reference = new EspReference(); reference.enterpriseSupported = true; reference.mode = 'wifi'; reference.failNetworkStorage = true; fakeBluetooth(reference);
    const client = new EspBluetooth(); await client.connect('AB12CD34');
    await expect(client.configureEnterprise(input())).rejects.toThrow('không ghi được cấu hình mạng'); client.disconnect();
    reference.mode = 'api'; await client.connect('AB12CD34'); const calls = reference.calls;
    await expect(client.configureEnterprise(input())).rejects.toThrow('10 giây'); expect(reference.calls).toBe(calls); client.disconnect();
  });
});

describe('Wi-Fi type selection page', () => {
  const state = {version: 1, mode: 'wifi', ready: true, requestId: 1, status: 'saved', apiUrl: 'http://10.0.0.2:8080', deviceId: 'existing-device', wifiConnected: false, enterpriseSupported: true, wifiType: 'peap'};
  function page(fake: object) {
    TestBed.configureTestingModule({providers: [{provide: EspBluetooth, useValue: fake}, {provide: ActivatedRoute, useValue: {snapshot: {queryParamMap: convertToParamMap({})}}}]});
    return TestBed.runInInjectionContext(() => new BleSetup());
  }
  it('does not claim an Enterprise connection succeeded merely because the profile was saved', async () => {
    const fake = {onDisconnected: undefined, saveApi: vi.fn().mockResolvedValue(state), configureEnterprise: vi.fn().mockResolvedValue({...state, networkStatus: 'saved'}), configureWifi: vi.fn(), disconnect: vi.fn()};
    const component = page(fake); component.current.set(state as any); component.connected.set(true); component.wifiType = 'peap';
    component.apiUrl = state.apiUrl; component.ssid = 'Company'; component.enterpriseUsername = 'test-user'; component.enterprisePassword = 'private-test-password';
    await component.save(); expect(fake.configureEnterprise).toHaveBeenCalledOnce(); expect(fake.configureWifi).not.toHaveBeenCalled();
    expect(component.current()?.wifiConnected).toBe(false); expect(component.message()).toContain('chưa phải xác nhận'); expect(component.enterprisePassword).toBe(''); component.ngOnDestroy();
  });
  it('validates account fields before changing the API and keeps personal settings separate', async () => {
    const fake = {onDisconnected: undefined, saveApi: vi.fn(), disconnect: vi.fn()}; const component = page(fake);
    component.current.set(state as any); component.wifiType = 'peap'; component.apiUrl = state.apiUrl; component.ssid = 'Company';
    await component.save(); expect(fake.saveApi).not.toHaveBeenCalled(); expect(component.error()).toContain('Tài khoản');
    component.password = 'personal-secret'; component.enterprisePassword = 'enterprise-secret'; component.changeWifiType('personal');
    expect(component.password).toBe(''); expect(component.enterprisePassword).toBe(''); component.ngOnDestroy();
  });
  it('renders the type selector and only shows account/domain fields for Enterprise', async () => {
    const fake = {onDisconnected: undefined, disconnect: vi.fn()};
    TestBed.configureTestingModule({imports: [BleSetup], providers: [provideRouter([])]});
    TestBed.overrideComponent(BleSetup, {set: {providers: [{provide: EspBluetooth, useValue: fake}]}});
    const fixture = TestBed.createComponent(BleSetup); fixture.componentInstance.current.set({...state, wifiType: 'personal'} as any); fixture.componentInstance.connected.set(true);
    fixture.detectChanges(); await fixture.whenStable(); fixture.detectChanges();
    expect(document.querySelector('[role=dialog]')).toBeNull();
    fixture.componentInstance.openDialog('api'); fixture.detectChanges(); await fixture.whenStable();
    const dialog = document.querySelector('[role=dialog]')!;
    expect(dialog.querySelector('input[name="enterpriseUsername"]')).toBeNull();
    (dialog.querySelector('mat-select') as HTMLElement).click(); await fixture.whenStable();
    const option = [...document.querySelectorAll('mat-option')].find(item => item.textContent?.includes('Enterprise')) as HTMLElement;
    option.click(); await fixture.whenStable(); fixture.detectChanges();
    expect(dialog.querySelector('input[name="enterpriseUsername"]')).not.toBeNull();
    expect((dialog.querySelector('input[name="enterpriseDomain"]') as HTMLInputElement).value).toBe(DEFAULT_RADIUS_DOMAIN); fixture.destroy();
  });
});

function fakeBluetooth(reference: EspReference, includeCloud = true) {
  let failCloudRead = false;
  const endpoint = (name: string): BleCharacteristic => {
    let response = new Uint8Array();
    return {getDescriptor: vi.fn(async () => ({readValue: async () => view(utf8(name))})),
      writeValueWithResponse: vi.fn(async input => { response = name === 'prov-session' ? await reference.session(input) : name === 'prov-config' ? reference.wifi(input) : reference.cloud(input); }),
      readValue: vi.fn(async () => { if (name === 'cloud-config' && failCloudRead) { failCloudRead = false; throw new DOMException('Connection lost', 'NetworkError'); } return view(response); })};
  };
  const gatt = {connected: true, connect: vi.fn(), disconnect: vi.fn(), getPrimaryService: vi.fn(async () => ({getCharacteristics: async () => [endpoint('prov-session'), ...(includeCloud ? [endpoint('cloud-config')] : []), ...(reference.mode === 'wifi' ? [endpoint('prov-config')] : [])]}))};
  gatt.connect.mockResolvedValue(gatt);
  const device = {name: 'PROV_NHIETDO_123456', gatt, addEventListener: vi.fn(), removeEventListener: vi.fn()};
  const requestDevice = vi.fn(async () => device); vi.stubGlobal('navigator', {bluetooth: {requestDevice}});
  return {gatt, device, requestDevice, loseNextCloudResponse: () => { failCloudRead = true; }};
}
describe('Web Bluetooth transport', () => {
  it('discovers named endpoints, saves the API without resetting identity and finishes explicitly', async () => {
    const reference = new EspReference(), fake = fakeBluetooth(reference), client = new EspBluetooth();
    expect((await client.connect('AB12CD34')).deviceId).toBe('existing-device');
    expect(fake.requestDevice).toHaveBeenCalledWith({filters: [{namePrefix: 'PROV_NHIETDO_'}], optionalServices: [PROVISION_SERVICE]});
    const saved = await client.saveApi('http://10.0.0.25:8080', '');
    expect(saved.apiUrl).toBe('http://10.0.0.25:8080'); expect(saved.deviceId).toBe('existing-device');
    await client.finish(); expect(fake.gatt.disconnect).toHaveBeenCalled();
  });
  it('rejects old firmware and disconnects instead of writing an unknown characteristic', async () => {
    const reference = new EspReference(), fake = fakeBluetooth(reference, false), client = new EspBluetooth();
    await expect(client.connect('AB12CD34')).rejects.toThrow('Firmware');
    expect(fake.gatt.disconnect).toHaveBeenCalled(); expect(reference.calls).toBe(0);
  });
  it('does not report success when the ESP reports a storage error', async () => {
    const reference = new EspReference(); fakeBluetooth(reference); const client = new EspBluetooth();
    await client.connect('AB12CD34'); reference.failStorage = true;
    await expect(client.saveApi('http://10.0.0.25:8080', '')).rejects.toThrow('không ghi được'); client.disconnect();
  });
  it('explains the failure stage when ESP rejects an MQTT transport change', async () => {
    const reference = new EspReference();
    fakeBluetooth(reference);
    const client = new EspBluetooth();
    await client.connect('AB12CD34');
    reference.transportError = 'mqtt_auth';
    await expect(client.saveTransport('mqtt', 'wifi', '192.168.1.133', 8883, 'test-password-only')).rejects.toThrow('Broker từ chối đăng nhập');
    reference.transportError = 'mqtt_certificate';
    await expect(client.saveTransport('mqtt', 'wifi', '192.168.1.133', 8883, 'test-password-only')).rejects.toThrow('chứng chỉ broker');
    client.disconnect();
  });
  it('accepts a staged MQTT change while the current transport is HTTP', async () => {
    const reference = new EspReference();
    reference.stageMqtt = true;
    fakeBluetooth(reference);
    const client = new EspBluetooth();
    await client.connect('AB12CD34');
    await expect(client.saveTransport('mqtt', 'wifi', '192.168.1.133', 8883, 'test-password-only'))
      .resolves.toMatchObject({status: 'staged', transportPending: true, transport: 'http'});
    client.disconnect();
  });
  it('blocks insecure origins before asking for any Bluetooth device', async () => {
    const fake = fakeBluetooth(new EspReference()); vi.stubGlobal('isSecureContext', false);
    await expect(new EspBluetooth().connect('AB12CD34')).rejects.toThrow('localhost'); expect(fake.requestDevice).not.toHaveBeenCalled();
  });
  it('sends Wi-Fi SSID/password over the same authenticated encrypted session and checks success', async () => {
    const reference = new EspReference(); reference.mode = 'wifi'; fakeBluetooth(reference); const client = new EspBluetooth();
    await client.connect('AB12CD34'); await client.saveApi('http://192.168.5.9:8080', '');
    await client.configureWifi('Mạng mới', 'matkhau-test-123');
    expect(reference.wifiSsid).toBe('Mạng mới'); expect(reference.wifiPassword).toBe('matkhau-test-123'); client.disconnect();
  });
  it('reports Wi-Fi authentication failure instead of treating API save as Wi-Fi success', async () => {
    const reference = new EspReference(); reference.mode = 'wifi'; reference.wifiFailed = true; fakeBluetooth(reference); const client = new EspBluetooth();
    await client.connect('AB12CD34'); await expect(client.configureWifi('Wifi', 'wrong-password')).rejects.toThrow('Wi-Fi thất bại'); client.disconnect();
  });
  it('closes a pending GATT connection when the page cancels before connect resolves', async () => {
    const fake = fakeBluetooth(new EspReference()), client = new EspBluetooth();
    let complete!: (value: typeof fake.gatt) => void;
    fake.gatt.connect.mockImplementationOnce(() => new Promise(resolve => { complete = resolve; }));
    const connecting = client.connect('AB12CD34'); await Promise.resolve(); client.disconnect(); complete(fake.gatt);
    await expect(connecting).rejects.toThrow('hủy'); expect(fake.gatt.disconnect).toHaveBeenCalled();
  });
  it('reports an uncertain save after a lost ACK and reads the persisted address on reconnect', async () => {
    const reference = new EspReference(), fake = fakeBluetooth(reference), client = new EspBluetooth();
    const disconnected = vi.fn(); client.onDisconnected = disconnected;
    await client.connect('AB12CD34'); fake.loseNextCloudResponse();
    await expect(client.saveApi('http://10.0.0.30:8080', '')).rejects.toThrow('có thể đã được lưu');
    expect(disconnected).toHaveBeenCalledOnce(); expect(fake.gatt.disconnect).toHaveBeenCalled();
    expect((await client.connect('AB12CD34')).apiUrl).toBe('http://10.0.0.30:8080'); client.disconnect();
  });
});

describe('BLE configuration page', () => {
  it('refuses a different existing ESP selected by mistake', async () => {
    const ble = {onDisconnected: undefined, connect: vi.fn().mockResolvedValue({version: 1, mode: 'api', ready: true, deviceId: 'wrong-device', apiUrl: 'http://10.0.0.2'}), disconnect: vi.fn()};
    TestBed.configureTestingModule({providers: [{provide: EspBluetooth, useValue: ble}, {provide: ActivatedRoute, useValue: {snapshot: {queryParamMap: convertToParamMap({deviceId: 'expected-device'})}}}]});
    const page = TestBed.runInInjectionContext(() => new BleSetup()); page.pop = 'AB12CD34'; await page.connect();
    expect(page.connected()).toBe(false); expect(page.error()).toContain('không khớp'); expect(page.pop).toBe(''); page.ngOnDestroy();
  });
});
