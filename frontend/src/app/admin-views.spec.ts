import {TestBed} from '@angular/core/testing';
import {provideRouter} from '@angular/router';
import {signal} from '@angular/core';
import {afterEach, describe, expect, it, vi} from 'vitest';
import {Api} from './api';
import {Live} from './live';
import {Auth} from './auth';
import {AdminDevices} from './admin-devices';
import {AdminUsers} from './admin-users';
import {AdminAlerts} from './admin-alerts';
import {Login, Password} from './login';
import {Device, User} from './models';

const now = Date.now();
const device = (id: string, name: string, status: Device['status'] = 'APPROVED'): Device => ({id,name,status,location:'Kho A',mac:'02:11:22:33:44:55',chip:'ESP32',
  firmwareVersion:'1.3.1',ipAddress:'192.168.1.40',rssi:-45,uptimeSeconds:500,lastSeenAt:now,approvedAt:now,createdAt:now,online:true});
const user = (id: string, enabled = true): User => ({id,username:id,role:'VIEWER',enabled,mustChangePassword:false,deviceIds:['a']});
afterEach(() => {TestBed.resetTestingModule(); vi.restoreAllMocks();});

describe('device management workflow', () => {
  it('combines search with approval filtering and puts pending devices first', () => {
    const live = {devices:signal([device('a','Kho lạnh'),device('b','Chờ kết nối','PENDING'),device('c','ESP cũ','REVOKED')]),now:signal(now),connected:signal(true)};
    TestBed.configureTestingModule({providers:[{provide:Api,useValue:{}},{provide:Live,useValue:live}]});
    const page=TestBed.runInInjectionContext(()=>new AdminDevices());
    expect(page.visibleDevices()[0].id).toBe('b'); expect(page.counts()).toMatchObject({total:3,pending:1,online:1});
    page.filter.set('APPROVED'); page.search.set('192.168.1.40'); expect(page.visibleDevices().map(d=>d.id)).toEqual(['a']);
    page.search.set('không tồn tại'); expect(page.visibleDevices()).toEqual([]); page.ngOnDestroy();
  });
  it('requires confirmation to issue an MQTT password and clears it when closing', async () => {
    const d = device('a', 'Kho lạnh');
    const issueMqttCredential = vi.fn().mockResolvedValue({deviceId: 'a', host: 'mqtt.local', port: 8883, password: 'temporary-credential'});
    TestBed.configureTestingModule({providers: [{provide: Api, useValue: {issueMqttCredential}}, {provide: Live, useValue: {}}]});
    const page = TestBed.runInInjectionContext(() => new AdminDevices());
    page.openMqtt(d);
    expect(issueMqttCredential).not.toHaveBeenCalled();
    await page.issueMqtt();
    expect(issueMqttCredential).toHaveBeenCalledWith('a');
    expect(page.mqttCredential()?.password).toBe('temporary-credential');
    page.closeMqtt();
    expect(page.mqttCredential()).toBeNull();
  });
  it('shows a contextual editor before the table and switches safely to revocation', async () => {
    const d=device('a','Kho lạnh'); const live={devices:signal([d]),now:signal(now),connected:signal(true)};
    TestBed.configureTestingModule({imports:[AdminDevices],providers:[provideRouter([]),{provide:Api,useValue:{devices:vi.fn().mockResolvedValue([d])}},{provide:Live,useValue:live}]});
    const fixture=TestBed.createComponent(AdminDevices);fixture.detectChanges();await fixture.whenStable();
    fixture.componentInstance.edit(d);fixture.changeDetectorRef.markForCheck();fixture.detectChanges();
    const editor=fixture.nativeElement.querySelector('#device-editor'),table=fixture.nativeElement.querySelector('.table-panel');
    expect(editor).not.toBeNull(); expect(editor.compareDocumentPosition(table)&Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    fixture.componentInstance.confirmRevoke(d); expect(fixture.componentInstance.editing()).toBeNull(); expect(fixture.componentInstance.confirming()?.id).toBe('a');fixture.destroy();
  });
});

describe('account management workflow', () => {
  it('filters users and clears temporary passwords when switching editors', () => {
    TestBed.configureTestingModule({providers:[{provide:Api,useValue:{}}]});
    const page=TestBed.runInInjectionContext(()=>new AdminUsers());page.users.set([user('operator'),user('disabled',false)]);
    page.filter.set('DISABLED');expect(page.visibleUsers().map(u=>u.id)).toEqual(['disabled']);
    page.openCreate();page.password='temporary-secret';page.edit(user('operator'));expect(page.password).toBe('');expect(page.creating()).toBe(false);
    page.openReset(user('operator'));page.resetPassword='temporary-secret';page.openCreate();expect(page.resetPassword).toBe('');expect(page.resetting()).toBeNull();
  });
  it('keeps the create action disabled for a username that violates its pattern', async () => {
    const api={users:vi.fn().mockResolvedValue([]),devices:vi.fn().mockResolvedValue([])};
    TestBed.configureTestingModule({imports:[AdminUsers],providers:[{provide:Api,useValue:api}]});
    const fixture=TestBed.createComponent(AdminUsers);fixture.detectChanges();await fixture.whenStable();
    fixture.componentInstance.openCreate();fixture.componentInstance.username='invalid name';fixture.componentInstance.password='TemporaryPass!123';
    fixture.changeDetectorRef.markForCheck();fixture.detectChanges();await fixture.whenStable();fixture.detectChanges();
    const submit=fixture.nativeElement.querySelector('#user-editor button[type="submit"], #user-editor .form-actions button');expect(submit.disabled).toBe(true);fixture.destroy();
  });
});

describe('alert sections', () => {
  it('preserves unsaved rule values while tabs change, including keyboard navigation', () => {
    TestBed.configureTestingModule({providers:[{provide:Api,useValue:{}}]});
    const page=TestBed.runInInjectionContext(()=>new AdminAlerts());page.threshold=35.5;page.timeoutSeconds=120;page.recipientIds=['chat'];
    page.activeTab.set('recipients');page.tabKey(new KeyboardEvent('keydown',{key:'ArrowRight'}),'recipients');
    expect(page.activeTab()).toBe('history');page.tabKey(new KeyboardEvent('keydown',{key:'Home'}),'history');
    expect(page.activeTab()).toBe('rules');expect(page.threshold).toBe(35.5);expect(page.timeoutSeconds).toBe(120);expect(page.recipientIds).toEqual(['chat']);page.ngOnDestroy();
  });
});

describe('account forms', () => {
  it('does not submit incomplete login or mismatched password forms', async () => {
    const login=vi.fn(),password=vi.fn();
    TestBed.configureTestingModule({providers:[provideRouter([]),{provide:Auth,useValue:{login,user:signal(null)}},{provide:Api,useValue:{password}}]});
    const signIn=TestBed.runInInjectionContext(()=>new Login());signIn.username=' ';signIn.password='test';await signIn.submit();expect(login).not.toHaveBeenCalled();
    const form=TestBed.runInInjectionContext(()=>new Password());form.current='old';form.next='TemporaryPass!123';form.confirm='different';await form.submit();expect(password).not.toHaveBeenCalled();
  });
});
