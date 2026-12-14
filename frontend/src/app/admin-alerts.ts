import {Component, computed, inject, OnDestroy, OnInit, signal} from '@angular/core';
import {DatePipe, DecimalPipe} from '@angular/common';
import {FormsModule} from '@angular/forms';
import {MatButtonModule} from '@angular/material/button';
import {MatCheckboxModule} from '@angular/material/checkbox';
import {MatFormFieldModule} from '@angular/material/form-field';
import {MatInputModule} from '@angular/material/input';
import {MatSelectModule} from '@angular/material/select';
import {Api} from './api';
import {MonitorIcon} from './monitor-icon';
import {Device, errorText} from './models';
import {AlertHistory, AlertStatus, ConnectionAlertRule, TelegramRecipient, TelegramRegistration, TelegramStatus, connectionStateText, dataStatusText, eventText, notificationText} from './alerts-models';

@Component({standalone: true, imports: [DatePipe, DecimalPipe, FormsModule, MatButtonModule, MatCheckboxModule, MatFormFieldModule, MatInputModule, MatSelectModule, MonitorIcon], templateUrl: './admin-alerts.html'})
export class AdminAlerts implements OnInit, OnDestroy {
  private api = inject(Api);
  devices = signal<Device[]>([]); bot = signal<TelegramStatus | null>(null); recipients = signal<TelegramRecipient[]>([]);
  selectedId = signal(''); selectedDevice = computed(() => this.devices().find(d => d.id === this.selectedId()));
  selectableRecipients = computed(() => this.recipients());
  activeTab = signal<'rules' | 'recipients' | 'history'>('rules');
  activeRecipientCount = computed(() => this.recipients().filter(r => r.status === 'ACTIVE').length);
  tabKey(event: KeyboardEvent, current: 'rules' | 'recipients' | 'history') {
    const tabs = ['rules', 'recipients', 'history'] as const;
    const index = tabs.indexOf(current);
    const next = event.key === 'ArrowRight' ? (index + 1) % 3 : event.key === 'ArrowLeft' ? (index + 2) % 3 : event.key === 'Home' ? 0 : event.key === 'End' ? 2 : -1;
    if (next < 0) return;
    event.preventDefault(); this.activeTab.set(tabs[next]); document.getElementById('alert-tab-' + tabs[next])?.focus();
  }
  currentStatus = signal<AlertStatus | null>(null); registration = signal<TelegramRegistration | null>(null); editing = signal<TelegramRecipient | null>(null);
  history = signal<AlertHistory>({items: [], page: 0, size: 25, total: 0}); historyLoading = signal(false);
  error = signal(''); message = signal(''); busy = signal(false); loadingRule = signal(false); ruleLoaded = signal(false);
  enabled = false; threshold = 30; minutes = 5; recipientIds: string[] = [];
  connectionEnabled = false; timeoutSeconds = 120; connectionRecipientIds: string[] = [];
  connectionStatus = signal<ConnectionAlertRule | null>(null);
  recipientName = ''; recipientEnabled = false; historyDevice = ''; historyPage = 0;
  dataStatusText = dataStatusText; notificationText = notificationText; eventText = eventText; connectionStateText = connectionStateText;
  private timer?: ReturnType<typeof setInterval>; private destroyed = false; private historyRequest = 0; private ruleRequest = 0; private refreshing = false;
  ngOnInit() { void this.load(); this.timer = setInterval(() => void this.refresh(), 10_000); }
  ngOnDestroy() { this.destroyed = true; clearInterval(this.timer); }
  private async load() {
    try {
      const devices = await this.api.devices(); if (this.destroyed) return; this.devices.set(devices);
      if (devices.length) await this.choose(devices.find(d => d.status === 'APPROVED')?.id ?? devices[0].id);
      await this.refresh();
    } catch (e) { if (!this.destroyed) this.error.set(errorText(e)); }
  }
  async refresh() {
    if (this.refreshing || this.destroyed) return;
    this.refreshing = true;
    try {
      const [bot, recipients, devices] = await Promise.all([this.api.telegramStatus(), this.api.telegramRecipients(), this.api.devices()]);
      if (this.destroyed) return; this.bot.set(bot); this.recipients.set(recipients); this.devices.set(devices);
      await Promise.all([this.loadHistory(), this.loadStatus()]);
    } catch (e) { if (!this.destroyed) this.error.set(errorText(e)); }
    finally { this.refreshing = false; }
  }
  async choose(id: string) {
    const request = ++this.ruleRequest;
    this.selectedId.set(id); this.currentStatus.set(null); this.connectionStatus.set(null); this.loadingRule.set(true); this.ruleLoaded.set(false); this.error.set('');
    try {
      const [rule, connection] = await Promise.all([this.api.alertRule(id), this.api.connectionAlert(id)]);
      if (this.destroyed || request !== this.ruleRequest) return;
      this.enabled = rule.enabled; this.threshold = rule.thresholdC; this.minutes = rule.windowMinutes; this.recipientIds = [...rule.recipientIds]; this.ruleLoaded.set(true);
      this.connectionEnabled = connection.enabled; this.timeoutSeconds = connection.timeoutSeconds; this.connectionRecipientIds = [...connection.recipientIds]; this.connectionStatus.set(connection);
      await this.loadStatus();
    } catch (e) { if (!this.destroyed && request === this.ruleRequest) this.error.set(errorText(e)); }
    finally { if (!this.destroyed && request === this.ruleRequest) this.loadingRule.set(false); }
  }
  private async loadStatus() {
    const id = this.selectedId(); if (!id) return;
    const [value, connection] = await Promise.all([this.api.alertStatus(id), this.api.connectionAlert(id)]);
    if (!this.destroyed && id === this.selectedId()) { this.currentStatus.set(value); this.connectionStatus.set(connection); }
  }
  toggleRecipient(id: string, checked: boolean) { this.recipientIds = checked ? [...new Set([...this.recipientIds, id])] : this.recipientIds.filter(value => value !== id); }
  toggleConnectionRecipient(id: string, checked: boolean) { this.connectionRecipientIds = checked ? [...new Set([...this.connectionRecipientIds, id])] : this.connectionRecipientIds.filter(value => value !== id); }
  private async action(fn: () => Promise<unknown>, success: string) {
    if (this.busy()) return; this.busy.set(true); this.error.set(''); this.message.set('');
    try { await fn(); if (!this.destroyed) { this.message.set(success); await this.refresh(); } }
    catch (e) { if (!this.destroyed) this.error.set(errorText(e)); }
    finally { if (!this.destroyed) this.busy.set(false); }
  }
  saveRule() {
    const id = this.selectedId();
    return this.action(async () => { await this.api.saveAlertRule(id, {enabled: this.enabled, thresholdC: this.threshold, windowMinutes: this.minutes, recipientIds: this.recipientIds}); if (!this.destroyed && id === this.selectedId()) await this.loadStatus(); }, 'Đã lưu cấu hình cảnh báo.');
  }
  saveConnectionRule() {
    const id = this.selectedId();
    return this.action(async () => { const value = await this.api.saveConnectionAlert(id, {enabled: this.connectionEnabled, timeoutSeconds: this.timeoutSeconds, recipientIds: this.connectionRecipientIds}); if (!this.destroyed && id === this.selectedId()) this.connectionStatus.set(value); }, 'Đã lưu cảnh báo mất liên lạc.');
  }
  register() { return this.action(async () => { const value = await this.api.telegramRegistration(); if (!this.destroyed) this.registration.set(value); }, 'Đã tạo liên kết đăng ký dùng một lần.'); }
  approve(r: TelegramRecipient) { return this.action(() => this.api.approveTelegram(r.id), `Đã xác nhận ${r.name}.`); }
  test(r: TelegramRecipient) { return this.action(() => this.api.testTelegram(r.id), 'Đã xếp hàng gửi tin thử. Xem kết quả trong lịch sử gửi.'); }
  disable(r: TelegramRecipient) { return this.action(() => this.api.updateTelegram(r.id, r.name, false), 'Đã tắt người nhận.'); }
  editRecipient(r: TelegramRecipient) { this.editing.set(r); this.recipientName = r.name; this.recipientEnabled = r.status === 'ACTIVE'; }
  saveRecipient() { return this.action(async () => { const id = this.editing()!.id; await this.api.updateTelegram(id, this.recipientName, this.recipientEnabled); if (!this.destroyed) this.editing.set(null); }, 'Đã lưu người nhận.'); }
  async copyLink(url: string) { try { await navigator.clipboard.writeText(url); this.message.set('Đã sao chép liên kết đăng ký.'); } catch { this.error.set('Không thể sao chép tự động. Nhấn chuột phải vào liên kết để sao chép.'); } }
  filterHistory(id: string) { this.historyDevice = id; this.historyPage = 0; void this.loadHistory().catch(e => this.error.set(errorText(e))); }
  page(delta: number) { this.historyPage += delta; void this.loadHistory().catch(e => this.error.set(errorText(e))); }
  private async loadHistory() {
    const request = ++this.historyRequest; this.historyLoading.set(true);
    try { const value = await this.api.alertHistory(this.historyPage, this.historyDevice); if (!this.destroyed && request === this.historyRequest) this.history.set(value); }
    finally { if (!this.destroyed && request === this.historyRequest) this.historyLoading.set(false); }
  }
}
