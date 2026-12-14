import {TestBed} from '@angular/core/testing';
import {provideHttpClient} from '@angular/common/http';
import {provideHttpClientTesting, HttpTestingController} from '@angular/common/http/testing';
import {signal} from '@angular/core';
import {afterEach, describe, expect, it, vi} from 'vitest';
import {Api} from './api';
import {Auth} from './auth';
import {AdminAlerts} from './admin-alerts';
import {AlertSummary} from './alert-summary';
import {AlertRule, AlertStatus, ConnectionAlertRule, dataStatusText, eventText} from './alerts-models';

const rule = (deviceId: string, thresholdC = 30): AlertRule => ({deviceId, enabled: true, thresholdC, windowMinutes: 5, recoveryThresholdC: thresholdC - .5, reminderMinutes: 15, revision: 1, recipientIds: ['chat']});
const status = (deviceId: string): AlertStatus => ({deviceId, enabled: true, dataStatus: 'READY', alarmState: 'NORMAL', averageC: 25,
  windowMinutes: 5, thresholdC: 30, recoveryThresholdC: 29.5, lastEvaluatedAt: 1000, sampleCount: 151, collectedSeconds: 300});
const connection = (deviceId: string): ConnectionAlertRule => ({deviceId, enabled: false, timeoutSeconds: 60, recipientIds: [], revision: 0, state: 'DISABLED', lastSeenAt: null, offlineSince: null});

afterEach(() => TestBed.resetTestingModule());

describe('alert administration', () => {
  it('ignores a rule response for an ESP that is no longer selected', async () => {
    let finish!: (value: AlertRule) => void;
    const api = {alertRule: vi.fn((id: string) => id === 'old' ? new Promise<AlertRule>(resolve => { finish = resolve; }) : Promise.resolve(rule(id, 35))), alertStatus: vi.fn((id: string) => Promise.resolve(status(id))), connectionAlert: vi.fn((id: string) => Promise.resolve(connection(id)))};
    TestBed.configureTestingModule({providers: [{provide: Api, useValue: api}]});
    const page = TestBed.runInInjectionContext(() => new AdminAlerts());
    const oldRequest = page.choose('old'); await page.choose('current'); finish(rule('old', 20)); await oldRequest;
    expect(page.selectedId()).toBe('current'); expect(page.threshold).toBe(35); expect(page.currentStatus()?.deviceId).toBe('current');
    page.ngOnDestroy();
  });

  it('renders the actual settings form and prevents enabling without an active recipient', async () => {
    const api = {devices: vi.fn().mockResolvedValue([{id: 'esp', name: 'Phòng', status: 'APPROVED'}]),
      alertRule: vi.fn().mockResolvedValue({...rule('esp'), enabled: false, recipientIds: []}), alertStatus: vi.fn().mockResolvedValue(status('esp')),
      connectionAlert: vi.fn().mockResolvedValue(connection('esp')),
      telegramStatus: vi.fn().mockResolvedValue({enabled: true, configured: true, ready: true, username: 'test_bot'}),
      telegramRecipients: vi.fn().mockResolvedValue([]), alertHistory: vi.fn().mockResolvedValue({items: [], total: 0, page: 0, size: 25})};
    TestBed.configureTestingModule({imports: [AdminAlerts], providers: [{provide: Api, useValue: api}]});
    const fixture = TestBed.createComponent(AdminAlerts); fixture.detectChanges();
    await vi.waitFor(() => expect(fixture.componentInstance.loadingRule()).toBe(false));
    await vi.waitFor(() => expect(fixture.componentInstance.ruleLoaded()).toBe(true));
    fixture.detectChanges(); await fixture.whenStable(); fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Ngưỡng báo động');
    (fixture.nativeElement.querySelector('input[type="checkbox"]') as HTMLInputElement).click();
    await fixture.whenStable(); fixture.detectChanges();
    expect(fixture.componentInstance.enabled).toBe(true);
    const button = [...fixture.nativeElement.querySelectorAll('button')].find((b: any) => b.textContent.includes('Lưu cấu hình')) as HTMLButtonElement;
    expect(button.disabled).toBe(true);
    expect(fixture.nativeElement.textContent).toContain('Cảnh báo ESP mất liên lạc');
    (fixture.nativeElement.querySelectorAll('mat-checkbox input')[1] as HTMLInputElement).click();
    await fixture.whenStable(); fixture.detectChanges();
    expect(fixture.componentInstance.connectionEnabled).toBe(true);
    const connectionButton = [...fixture.nativeElement.querySelectorAll('button')].find((b: any) => b.textContent.includes('Lưu cảnh báo mất liên lạc')) as HTMLButtonElement;
    expect(connectionButton.disabled).toBe(true);
    fixture.destroy();
  });

  it('saves disconnect settings independently and keeps unsaved inputs during refresh', async () => {
    const api = {saveConnectionAlert: vi.fn().mockResolvedValue({...connection('esp'), enabled: true}),
      telegramStatus: vi.fn().mockResolvedValue({ready: true}), telegramRecipients: vi.fn().mockResolvedValue([]), devices: vi.fn().mockResolvedValue([]),
      alertHistory: vi.fn().mockResolvedValue({items: [], total: 0}), alertStatus: vi.fn().mockResolvedValue(status('esp')),
      connectionAlert: vi.fn().mockResolvedValue(connection('esp'))};
    TestBed.configureTestingModule({providers: [{provide: Api, useValue: api}]});
    const page = TestBed.runInInjectionContext(() => new AdminAlerts());
    page.selectedId.set('esp'); page.enabled = false; page.connectionEnabled = true; page.timeoutSeconds = 90; page.connectionRecipientIds = ['chat'];
    await page.saveConnectionRule();
    expect(api.saveConnectionAlert).toHaveBeenCalledWith('esp', {enabled: true, timeoutSeconds: 90, recipientIds: ['chat']});
    expect(page.enabled).toBe(false); expect(page.timeoutSeconds).toBe(90); expect(page.connectionRecipientIds).toEqual(['chat']); page.ngOnDestroy();
  });

  it('ignores a slow disconnect configuration after changing the selected ESP', async () => {
    let finish!: (value: ConnectionAlertRule) => void;
    const api = {alertRule: vi.fn((id: string) => Promise.resolve(rule(id))), alertStatus: vi.fn((id: string) => Promise.resolve(status(id))),
      connectionAlert: vi.fn((id: string) => id === 'old' ? new Promise<ConnectionAlertRule>(resolve => {finish = resolve;}) : Promise.resolve({...connection(id), timeoutSeconds: 120}))};
    TestBed.configureTestingModule({providers: [{provide: Api, useValue: api}]});
    const page = TestBed.runInInjectionContext(() => new AdminAlerts());
    const old = page.choose('old'); await page.choose('new'); finish({...connection('old'), timeoutSeconds: 30}); await old;
    expect(page.connectionStatus()?.deviceId).toBe('new'); expect(page.timeoutSeconds).toBe(120); page.ngOnDestroy();
  });
});

describe('alert summary', () => {
  it('does not display a previous ESP status after switching selection', async () => {
    let finish!: (value: AlertStatus) => void;
    const api = {alertStatus: vi.fn((id: string) => id === 'old' ? new Promise<AlertStatus>(resolve => { finish = resolve; }) : Promise.resolve(status(id)))};
    TestBed.configureTestingModule({providers: [{provide: Api, useValue: api}, {provide: Auth, useValue: {user: signal(null)}}]});
    const summary = TestBed.runInInjectionContext(() => new AlertSummary());
    summary.deviceId = 'old'; summary.ngOnChanges(); summary.deviceId = 'new'; summary.ngOnChanges();
    await Promise.resolve(); finish(status('old')); await Promise.resolve();
    expect(summary.status()?.deviceId).toBe('new'); summary.ngOnDestroy();
  });
  it('distinguishes an active alarm awaiting fresh data from a recovered alarm', () => {
    const value = {...status('esp'), alarmState: 'ACTIVE' as const, dataStatus: 'WARMING_UP' as const, collectedSeconds: 30};
    expect(dataStatusText(value)).toContain('30/300');
    expect(dataStatusText({...value, dataStatus: 'READY'})).toBe('Đang báo động');
  });
});

describe('alert API', () => {
  it('sends disconnect rules through the admin API and labels connection history separately', async () => {
    TestBed.configureTestingModule({providers: [provideHttpClient(), provideHttpClientTesting()]});
    const api = TestBed.inject(Api), http = TestBed.inject(HttpTestingController);
    const value = {enabled: true, timeoutSeconds: 60, recipientIds: ['chat']};
    const pending = api.saveConnectionAlert('esp', value); const req = http.expectOne('/api/admin/devices/esp/connection-alert');
    expect(req.request.method).toBe('PUT'); expect(req.request.body).toEqual(value); req.flush({...connection('esp'), ...value}); await pending;
    http.verify();
    const base = {id: 'event', episodeId: null, deviceId: 'esp', deviceName: 'Phòng', occurredAt: 1000, averageC: null, message: '', endReason: null, deliveries: []};
    expect(eventText({...base, kind: 'ALERT', category: 'CONNECTION'})).toBe('ESP mất liên lạc');
    expect(eventText({...base, kind: 'RECOVERY', category: 'CONNECTION'})).toBe('ESP kết nối lại');
    expect(eventText({...base, kind: 'ALERT', category: 'TEMPERATURE'})).toBe('Báo động');
  });
  it('uses existing authenticated API routes and sends only the rule configuration', async () => {
    TestBed.configureTestingModule({providers: [provideHttpClient(), provideHttpClientTesting()]});
    const api = TestBed.inject(Api), http = TestBed.inject(HttpTestingController);
    const payload = {enabled: true, thresholdC: 30, windowMinutes: 5, recipientIds: ['chat']};
    const pending = api.saveAlertRule('esp', payload);
    const request = http.expectOne('/api/admin/devices/esp/alert-rule');
    expect(request.request.method).toBe('PUT'); expect(request.request.body).toEqual(payload);
    request.flush(rule('esp')); expect((await pending).recoveryThresholdC).toBe(29.5);
    const statusRequest = api.alertStatus('esp'); http.expectOne('/api/devices/esp/alert-status').flush(status('esp'));
    await statusRequest; http.verify();
  });
});
