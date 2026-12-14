import {Component, computed, inject, OnDestroy, OnInit, signal} from '@angular/core';
import {DatePipe} from '@angular/common';
import {FormsModule} from '@angular/forms';
import {RouterLink} from '@angular/router';
import {MatButtonModule} from '@angular/material/button';
import {MatFormFieldModule} from '@angular/material/form-field';
import {MatInputModule} from '@angular/material/input';
import {MatSelectModule} from '@angular/material/select';
import {MonitorIcon} from './monitor-icon';
import {Api} from './api';
import {Live} from './live';
import {Device, MqttCredential, PairingCode, errorText, connectionState, connectionLabels} from './models';

@Component({standalone: true, imports: [DatePipe, FormsModule, RouterLink, MatButtonModule, MatFormFieldModule, MatInputModule, MatSelectModule, MonitorIcon], templateUrl: './admin-devices.html'})
export class AdminDevices implements OnInit, OnDestroy {
  private api = inject(Api); live = inject(Live); connectionLabels = connectionLabels;
  connection(device: Device) { return connectionState(device, this.live.now(), this.live.connected()); }
  pairing = signal<PairingCode | null>(null); editing = signal<Device | null>(null); confirming = signal<Device | null>(null);
  error = signal(''); message = signal(''); busy = signal(false); name = ''; location = ''; private destroyed = false;
  mqttDevice = signal<Device | null>(null);
  mqttCredential = signal<MqttCredential | null>(null);
  copyStatus = signal('');
  search = signal(''); filter = signal('ALL');
  counts = computed(() => ({total: this.live.devices().length, pending: this.live.devices().filter(d => d.status === 'PENDING').length,
    approved: this.live.devices().filter(d => d.status === 'APPROVED').length, online: this.live.devices().filter(d => this.connection(d) === 'fresh').length}));
  visibleDevices = computed(() => {
    const query = this.search().trim().toLocaleLowerCase('vi');
    return this.live.devices().filter(d => (this.filter() === 'ALL' || d.status === this.filter()) && (!query || [d.name, d.mac, d.location, d.ipAddress ?? ''].join(' ').toLocaleLowerCase('vi').includes(query)))
      .sort((a,b) => ['PENDING','APPROVED','REVOKED'].indexOf(a.status) - ['PENDING','APPROVED','REVOKED'].indexOf(b.status) || a.name.localeCompare(b.name, 'vi'));
  });
  ngOnInit() { void this.load(); }
  ngOnDestroy() { this.destroyed = true; this.closeMqtt(); }
  statusLabel(status: string) { return ({PENDING: 'Chờ duyệt', APPROVED: 'Đã duyệt', REVOKED: 'Đã thu hồi'} as Record<string, string>)[status]; }
  async load() { try { const devices = await this.api.devices(); if (!this.destroyed) { this.live.syncClock?.(devices[0]?.serverNow); this.live.devices.set(devices); } } catch (e) { this.error.set(errorText(e)); } }
  private async action(fn: () => Promise<unknown>, success: string) {
    if (this.busy()) return;
    this.busy.set(true); this.error.set(''); this.message.set('');
    try { await fn(); this.message.set(success); await this.load(); } catch (e) { this.error.set(errorText(e)); } finally { this.busy.set(false); }
  }
  pair() { return this.action(async () => this.pairing.set(await this.api.pairing()), 'Mã ghép đã sẵn sàng.'); }
  edit(device: Device) { this.closeMqtt(); this.confirming.set(null); this.editing.set(device); this.name = device.name; this.location = device.location; this.focusEditor(); }
  confirmRevoke(device: Device) { this.closeMqtt(); this.editing.set(null); this.confirming.set(device); this.focusEditor(); }
  openMqtt(device: Device) {
    this.editing.set(null); this.confirming.set(null); this.closeMqtt();
    this.error.set(''); this.message.set('');
    this.mqttDevice.set(device);
    this.focusEditor();
  }
  closeMqtt() {
    this.mqttDevice.set(null);
    this.mqttCredential.set(null);
    this.copyStatus.set('');
  }
  async issueMqtt() {
    const device = this.mqttDevice();
    if (!device || this.busy() || this.mqttCredential()) return;
    this.busy.set(true); this.error.set(''); this.message.set('');
    try {
      const issued = await this.api.issueMqttCredential(device.id);
      if (!this.destroyed && this.mqttDevice()?.id === device.id) this.mqttCredential.set(issued);
    } catch (e) { if (!this.destroyed) this.error.set(errorText(e)); }
    finally { this.busy.set(false); }
  }
  async copyMqtt(input: HTMLInputElement) {
    const issued = this.mqttCredential();
    if (!issued) return;
    try {
      if (navigator.clipboard) await navigator.clipboard.writeText(issued.password);
      else {
        input.focus();
        input.select();
        if (!document.execCommand('copy')) throw new Error('Clipboard unavailable');
      }
      if (this.mqttCredential() === issued) this.copyStatus.set('Đã sao chép mật khẩu.');
    } catch {
      if (this.mqttCredential() === issued) {
        input.focus();
        input.select();
        this.copyStatus.set('Nhấn Ctrl+C để sao chép mật khẩu đã chọn.');
      }
    }
  }
  private focusEditor() { requestAnimationFrame(() => { if (!this.destroyed) document.getElementById('device-editor')?.scrollIntoView?.({behavior: 'smooth', block: 'center'}); }); }
  save() { return this.action(async () => { const device = this.editing()!; await this.api.device(device.id, this.name, this.location, device.status === 'PENDING'); this.editing.set(null); }, 'Đã lưu thông tin thiết bị.'); }
  revoke() { return this.action(async () => { await this.api.revoke(this.confirming()!.id); this.confirming.set(null); }, 'Đã thu hồi quyền gửi dữ liệu của ESP.'); }
}
