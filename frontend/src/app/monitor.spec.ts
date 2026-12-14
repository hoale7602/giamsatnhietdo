import {Component, inject, Input, signal} from '@angular/core';
import {TestBed} from '@angular/core/testing';
import {ActivatedRoute, convertToParamMap, provideRouter, Router} from '@angular/router';
import {provideHttpClient} from '@angular/common/http';
import {HttpTestingController, provideHttpClientTesting} from '@angular/common/http/testing';
import {afterEach, describe, expect, it, vi} from 'vitest';
import {of, Subject} from 'rxjs';
import {MonitorDashboard} from './monitor-dashboard';
import {TemperatureChart} from './chart';
import {Api} from './api';
import {Auth} from './auth';
import {Live} from './live';
import {MonitorDisplay} from './monitor-display';
import {Device, Measurement, connectionState} from './models';
import {deviceState, formatAge, MonitorDevice, MonitoringSnapshot, sparkPaths} from './monitor-model';

const now = Date.now();
const device = (id: string, lastSeenAt: number | null = now): Device => ({id, name: `ESP ${id}`, location: 'Kho A', status: 'APPROVED', mac: '02:11:22:33:44:55',
  chip: 'ESP32', firmwareVersion: '1.3.1', ipAddress: '192.168.1.194', rssi: -44, uptimeSeconds: 100, lastSeenAt, approvedAt: now, createdAt: now, online: true, connectionTimeoutSeconds:60});
const reading = (deviceId: string, temperatureC: number | null, at = now): Measurement => ({deviceId, sampledAt: at, receivedAt: at, temperatureC, sensorOk: temperatureC !== null});
const monitored = (deviceId: string): MonitorDevice => ({deviceId, temperature: {deviceId, enabled: true, dataStatus: 'WARMING_UP', alarmState: 'NORMAL', averageC: 29,
  windowMinutes: 5, thresholdC: 30, recoveryThresholdC: 29.5, lastEvaluatedAt: now, sampleCount: 4, collectedSeconds: 8}, connection: {enabled: true, timeoutSeconds: 60, state: 'ONLINE', offlineSince: null}});
@Component({selector: 'app-chart', standalone: true, template: '<span>Chart</span>'})
class ChartStub { @Input() readings: Measurement[] = []; @Input() theme = 'light'; @Input() color = ''; @Input() threshold: number | null = null; @Input() compact = false; @Input() fill = false; }

afterEach(() => TestBed.resetTestingModule());
function setup(wall = false) {
  const devices = [device('a'), device('b', now - 65_000), device('c'), device('d')];
  const live = {devices: signal(devices), readings: signal<Record<string, Measurement>>({a: reading('a', 40), b: reading('b', 10, now - 65_000), c: reading('c', null), d: reading('d', 25)}),
    recentHistory: signal<Record<string, Measurement[]>>({}), connected: signal(true), now: signal(now), connectionOpened: new Subject<void>(), acceptMeasurement: vi.fn()};
  const snapshot: MonitoringSnapshot = {evaluatedAt: now, telegramEnabled: true, telegramReady: true, devices: devices.map(d => monitored(d.id))};
  const api = {devices: vi.fn().mockResolvedValue(devices), latest: vi.fn().mockResolvedValue(null), monitoring: vi.fn().mockResolvedValue(snapshot), history: vi.fn().mockResolvedValue([])};
  TestBed.configureTestingModule({imports: [MonitorDashboard], providers: [provideRouter([]), {provide: Api, useValue: api}, {provide: Live, useValue: live},
    {provide: Auth, useValue: {user: signal({role: 'ADMIN'})}},
    {provide: ActivatedRoute, useFactory: () => ({snapshot: inject(Router).routerState.snapshot.root, queryParamMap: of(convertToParamMap(wall ? {wall: '1'} : {}))})}]});
  TestBed.overrideComponent(MonitorDashboard, {remove: {imports: [TemperatureChart]}, add: {imports: [ChartStub]}});
  const router = TestBed.inject(Router); vi.spyOn(router, 'navigate').mockResolvedValue(true);
  return {live, api, snapshot, router};
}

describe('monitoring semantics', () => {
  it('does not call an instantaneous high temperature an averaged alarm or mark stale data healthy', () => {
    expect(deviceState(device('a'), reading('a', 40), monitored('a'), now, true, true)).toBe('normal');
    expect(deviceState(device('a', now - 10_000), reading('a', 40), monitored('a'), now, true, true)).toBe('aging');
    expect(deviceState(device('a'), reading('a', null), monitored('a'), now, true, true)).toBe('sensor');
    expect(deviceState(device('a'), reading('a', 25), monitored('a'), now, false, true)).toBe('unknown');
    expect(deviceState(device('a'), reading('a', 25), monitored('a'), now, true, false)).toBe('unknown');
    const alarm = monitored('a'); alarm.temperature.alarmState = 'ACTIVE';
    expect(deviceState(device('a'), reading('a', 25), alarm, now, true, true)).toBe('alarm');
  });
  it('does not connect tiny trend lines across missing telemetry or sensor errors', () => {
    expect(sparkPaths([reading('a', 25, 1000), reading('a', 26, 2000), reading('a', 27, 200_000), reading('a', 28, 202_000)])).toHaveLength(2);
    expect(sparkPaths([reading('a', 25, 1000), reading('a', null, 2000), reading('a', 26, 3000)])).toEqual([]);
    expect(formatAge(null, now)).toBe('Chưa có dữ liệu'); expect(formatAge(now - 62_000, now)).toBe('1 phút trước');
  });
  it('distinguishes the exact fresh and offline boundaries and each device timeout', () => {
    expect(connectionState(device('a', now - 9_999), now)).toBe('fresh');
    expect(connectionState(device('a', now - 10_000), now)).toBe('aging');
    expect(connectionState(device('a', now - 59_999), now)).toBe('delayed');
    expect(connectionState(device('a', now - 60_000), now)).toBe('offline');
    expect(connectionState({...device('a', now - 60_000), connectionTimeoutSeconds:90}, now)).toBe('delayed');
    expect(connectionState({...device('a', now - 90_000), connectionTimeoutSeconds:90}, now)).toBe('offline');
    expect(connectionState({...device('a', now - 15_000), connectionTimeoutSeconds:15}, now)).toBe('offline');
  });
  it('keeps missing data, server disconnection and approval separate from ESP offline', () => {
    expect(connectionState(device('a', null), now)).toBe('waiting');
    expect(connectionState(device('a', now - 90_000), now, false)).toBe('unknown');
    expect(connectionState({...device('a'), status:'REVOKED'}, now)).toBe('inactive');
    expect(connectionState({...device('a', now - 20_000), connectionTimeoutSeconds:NaN}, now)).toBe('aging');
  });
  it('does not hide an active temperature alarm or sensor error during delayed data', () => {
    const alarm=monitored('a'); alarm.temperature.alarmState='ACTIVE';
    const delayed=device('a', now - 20_000);
    expect(deviceState(delayed, reading('a',25), alarm,now,true,true)).toBe('alarm');
    expect(deviceState(delayed, reading('a',null),monitored('a'),now,true,true)).toBe('sensor');
    expect(deviceState(device('a',now-60_000),reading('a',25),alarm,now,true,true)).toBe('offline');
  });
});

describe('TV dashboard', () => {
  it('identifies the last transport of each ESP, including a later switch', async () => {
    const {live, api} = setup();
    const devices: Device[] = [
      {...device('a'), telemetryTransport: 'HTTP'},
      {...device('b', now - 65_000), telemetryTransport: 'MQTT', telemetryNetwork: 'ETHERNET'},
      device('c', null),
    ];
    api.devices.mockResolvedValue(devices);
    const fixture = TestBed.createComponent(MonitorDashboard);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const methods = () => Array.from(fixture.nativeElement.querySelectorAll('.device-method'), node => (node as HTMLElement).textContent.trim());
    expect(methods()).toEqual(['Wi-Fi · HTTP', 'Ethernet · MQTT', 'Chưa rõ phương thức']);
    expect(fixture.nativeElement.querySelector('.device-sample-age, .device-compact-age')).toBeNull();
    live.devices.set([{...devices[0], telemetryTransport: 'MQTT', telemetryNetwork: 'WIFI'}, ...devices.slice(1)]);
    fixture.detectChanges();
    expect(methods()[0]).toBe('Wi-Fi · MQTT');
    fixture.destroy();
  });

  it('excludes a delayed measurement from current averages even if it was received just now', async () => {
    const {live,api}=setup();const a=device('a');live.devices.set([a]);api.devices.mockResolvedValue([a]);
    live.readings.set({a:{...reading('a',40,now-20_000),receivedAt:now}});
    const fixture=TestBed.createComponent(MonitorDashboard);fixture.detectChanges();await fixture.whenStable();fixture.detectChanges();
    expect(fixture.componentInstance.average()).toBeNull();expect(fixture.componentInstance.isReadingFresh(a)).toBe(false);fixture.destroy();
  });
  it('shows a 35-second delay in amber without counting it as offline or using its old reading in averages', async () => {
    const {live,api}=setup();
    const a={...device('a',now-35_000),connectionTimeoutSeconds:60};
    live.devices.set([a]); live.readings.set({a:reading('a',40,now-20_000)}); api.devices.mockResolvedValue([a]);
    const fixture=TestBed.createComponent(MonitorDashboard); fixture.detectChanges();await fixture.whenStable();fixture.detectChanges();
    const page=fixture.componentInstance;
    await vi.waitFor(() => expect(page.monitorFresh()).toBe(true)); fixture.detectChanges();
    expect(page.delayedCount()).toBe(1);expect(page.offlineCount()).toBe(0);expect(page.average()).toBeNull();
    expect(fixture.nativeElement.querySelector('.device-state').getAttribute('data-state')).toBe('delayed');
    expect(fixture.nativeElement.querySelector('.device-state').textContent).toContain('Dữ liệu chậm');
    expect(fixture.nativeElement.querySelector('.device-temperature.old-value')).not.toBeNull();
    live.devices.set([{...a,lastSeenAt:now}]);live.readings.set({a:reading('a',29)});fixture.detectChanges();
    expect(page.delayedCount()).toBe(0);expect(page.average()).toBe(29);expect(page.cards()[0].state).toBe('normal');fixture.destroy();
  });
  it('counts offline only at the configured threshold and uses unknown on WebSocket loss', async () => {
    const {live,api}=setup();
    const a={...device('a',now-65_000),connectionTimeoutSeconds:90};
    live.devices.set([a]);api.devices.mockResolvedValue([a]);
    const fixture=TestBed.createComponent(MonitorDashboard);fixture.detectChanges();await fixture.whenStable();fixture.detectChanges();
    const page=fixture.componentInstance;expect(page.offlineCount()).toBe(0);expect(page.delayedCount()).toBe(1);
    live.now.set(now+25_000);fixture.detectChanges();expect(page.offlineCount()).toBe(1);expect(page.cards()[0].state).toBe('offline');
    live.connected.set(false);fixture.detectChanges();expect(page.offlineCount()).toBe(0);expect(page.cards()[0].state).toBe('unknown');fixture.destroy();
  });
  it('shows all devices and excludes stale readings and sensor failures from the average', async () => {
    const {live} = setup();
    const fixture = TestBed.createComponent(MonitorDashboard); fixture.detectChanges(); await fixture.whenStable(); fixture.detectChanges();
    await vi.waitFor(() => expect(fixture.componentInstance.snapshot()).not.toBeNull()); fixture.detectChanges();
    expect(fixture.nativeElement.querySelectorAll('.monitor-device')).toHaveLength(4);
    expect(fixture.componentInstance.average()).toBe(32.5); expect(fixture.componentInstance.alarmCount()).toBe(0);
    expect(fixture.nativeElement.textContent).toContain('Đang thu thập dữ liệu');
    const snapshot = fixture.componentInstance.snapshot()!;
    fixture.componentInstance.snapshot.set({...snapshot, devices: snapshot.devices.map(d => d.deviceId === 'b' ? {...d, temperature: {...d.temperature, alarmState: 'ACTIVE'}} : d)});
    fixture.detectChanges();
    const offlineCard = [...fixture.nativeElement.querySelectorAll('.monitor-device')].find((e: any) => e.textContent.includes('ESP b')) as HTMLElement;
    expect(offlineCard.textContent).toContain('Không nhận dữ liệu'); expect(offlineCard.textContent).toContain('Đợt báo động đang mở');
    live.connected.set(false); fixture.detectChanges();
    expect(fixture.componentInstance.average()).toBeNull(); expect(fixture.componentInstance.health()).toBe('Máy chủ mất kết nối');
    expect(offlineCard.querySelector('.device-temperature.old-value')).not.toBeNull(); fixture.destroy();
  });
  it('uses a bookmarkable wall mode and resets the shell state when leaving', async () => {
    setup(true); const fixture = TestBed.createComponent(MonitorDashboard); fixture.detectChanges(); await fixture.whenStable();
    const display = TestBed.inject(MonitorDisplay); expect(display.wall()).toBe(true);
    expect(document.documentElement.classList.contains('monitor-fit-screen')).toBe(true);
    expect(fixture.nativeElement.querySelector('.monitor-board').classList.contains('fit-screen')).toBe(true);
    fixture.destroy(); expect(display.wall()).toBe(false);
    expect(document.documentElement.classList.contains('monitor-fit-screen')).toBe(false);
  });
  it('keeps all six devices available when the presentation viewport changes', async () => {
    const {live, api} = setup(true);
    const devices = Array.from({length: 6}, (_, i) => device(String(i)));
    live.devices.set(devices); api.devices.mockResolvedValue(devices);
    const fixture = TestBed.createComponent(MonitorDashboard); fixture.detectChanges(); await fixture.whenStable();
    fixture.componentInstance.viewport.set({width: 1920, height: 1080}); fixture.detectChanges();
    expect(fixture.nativeElement.querySelectorAll('.monitor-device')).toHaveLength(6);
    expect(fixture.componentInstance.fitColumns()).toBe(3); expect(fixture.componentInstance.fitRows()).toBe(2);
    fixture.componentInstance.viewport.set({width: 390, height: 844}); fixture.detectChanges();
    expect(fixture.nativeElement.querySelectorAll('.monitor-device')).toHaveLength(6);
    expect(fixture.componentInstance.fitColumns()).toBe(2); expect(fixture.componentInstance.fitRows()).toBe(3);
    fixture.destroy();
  });
  it('locks the presentation frame only for full-screen display and restores it on exit', async () => {
    setup(); const fixture = TestBed.createComponent(MonitorDashboard); fixture.detectChanges(); await fixture.whenStable();
    const original = Object.getOwnPropertyDescriptor(document, 'fullscreenElement');
    try {
      Object.defineProperty(document, 'fullscreenElement', {configurable: true, value: fixture.nativeElement.querySelector('.monitor-board')});
      document.dispatchEvent(new Event('fullscreenchange')); fixture.detectChanges();
      expect(document.documentElement.classList.contains('monitor-fit-screen')).toBe(true);
      Object.defineProperty(document, 'fullscreenElement', {configurable: true, value: null});
      document.dispatchEvent(new Event('fullscreenchange')); fixture.detectChanges();
      expect(document.documentElement.classList.contains('monitor-fit-screen')).toBe(false);
    } finally {
      if (original) Object.defineProperty(document, 'fullscreenElement', original);
      else delete (document as any).fullscreenElement;
      fixture.destroy();
    }
  });
  it('responds to browser full-screen mode without changing wall-mode navigation', async () => {
    setup(); const fixture = TestBed.createComponent(MonitorDashboard); fixture.detectChanges(); await fixture.whenStable();
    const original = Object.getOwnPropertyDescriptor(window, 'matchMedia');
    try {
      Object.defineProperty(window, 'matchMedia', {configurable: true, value: () => ({matches: true})});
      window.dispatchEvent(new Event('resize')); fixture.detectChanges();
      expect(fixture.componentInstance.fitted()).toBe(true);
      expect(TestBed.inject(MonitorDisplay).wall()).toBe(false);
      expect(document.documentElement.classList.contains('monitor-fit-screen')).toBe(true);
    } finally {
      if (original) Object.defineProperty(window, 'matchMedia', original);
      else delete (window as any).matchMedia;
      fixture.destroy();
    }
  });
  it('ignores a slow history response after another device is selected', async () => {
    const {api} = setup(); const fixture = TestBed.createComponent(MonitorDashboard); fixture.detectChanges(); await fixture.whenStable();
    await vi.waitFor(() => expect(fixture.componentInstance.snapshot()).not.toBeNull());
    let finish!: (v: Measurement[]) => void;
    api.history.mockImplementation((id: string) => id === 'a' ? new Promise<Measurement[]>(resolve => {finish = resolve;}) : Promise.resolve([reading(id, 25)]));
    fixture.componentInstance.choose('a'); fixture.componentInstance.choose('d'); await fixture.whenStable();
    finish([reading('a', 40)]); await fixture.whenStable();
    expect(fixture.componentInstance.selectedId()).toBe('d'); expect(fixture.componentInstance.history()[0].deviceId).toBe('d'); fixture.destroy();
  });
});

describe('monitoring API', () => {
  it('loads a single authenticated read-only snapshot without admin recipient data', async () => {
    TestBed.configureTestingModule({providers: [provideHttpClient(), provideHttpClientTesting()]});
    const api = TestBed.inject(Api), http = TestBed.inject(HttpTestingController), pending = api.monitoring();
    const req = http.expectOne('/api/monitoring'); expect(req.request.method).toBe('GET'); expect(req.request.body).toBeNull();
    req.flush({evaluatedAt: now, telegramEnabled: false, telegramReady: false, devices: []}); expect((await pending).devices).toEqual([]); http.verify();
  });
});
