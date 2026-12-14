import {inject, Injectable} from '@angular/core';
import {HttpClient, HttpParams} from '@angular/common/http';
import {firstValueFrom} from 'rxjs';
import {Device, Measurement, PairingCode, MqttCredential, User} from './models';
import {MonitoringSnapshot} from './monitor-model';
import {AlertHistory, AlertRule, AlertRuleUpdate, AlertStatus, ConnectionAlertRule, ConnectionAlertUpdate, TelegramRecipient, TelegramRegistration, TelegramStatus} from './alerts-models';

@Injectable({providedIn: 'root'})
export class Api {
  private http = inject(HttpClient);
  csrf() { return firstValueFrom(this.http.get('/api/csrf')); }
  me() { return firstValueFrom(this.http.get<User>('/api/auth/me')); }
  async login(username: string, password: string) {
    await this.csrf();
    await firstValueFrom(this.http.post('/api/auth/login', new HttpParams().set('username', username).set('password', password)));
    await this.csrf();
    return this.me();
  }
  logout() { return firstValueFrom(this.http.post<void>('/api/auth/logout', {})); }
  password(currentPassword: string, newPassword: string) { return firstValueFrom(this.http.post<void>('/api/auth/password', {currentPassword, newPassword})); }
  devices() { return firstValueFrom(this.http.get<Device[]>('/api/devices')); }
  monitoring() { return firstValueFrom(this.http.get<MonitoringSnapshot>('/api/monitoring')); }
  latest(id: string) { return firstValueFrom(this.http.get<Measurement | null>(`/api/devices/${id}/latest`)); }
  history(id: string, range: string) { return firstValueFrom(this.http.get<Measurement[]>(`/api/devices/${id}/history`, {params: {range}})); }
  users() { return firstValueFrom(this.http.get<User[]>('/api/admin/users')); }
  createUser(username: string, password: string) { return firstValueFrom(this.http.post<User>('/api/admin/users', {username, password})); }
  enabled(id: string, enabled: boolean) { return firstValueFrom(this.http.patch<void>(`/api/admin/users/${id}/enabled`, {enabled})); }
  resetPassword(id: string, password: string) { return firstValueFrom(this.http.post<void>(`/api/admin/users/${id}/password`, {password})); }
  grants(id: string, deviceIds: string[]) { return firstValueFrom(this.http.put<void>(`/api/admin/users/${id}/devices`, {deviceIds})); }
  pairing() { return firstValueFrom(this.http.post<PairingCode>('/api/admin/pairing-codes', {})); }
  device(id: string, name: string, location: string, approve: boolean) {
    return firstValueFrom(approve ? this.http.post<Device>(`/api/admin/devices/${id}/approve`, {name, location}) : this.http.patch<Device>(`/api/admin/devices/${id}`, {name, location}));
  }
  issueMqttCredential(id: string) {
    return firstValueFrom(this.http.post<MqttCredential>(`/api/admin/devices/${id}/mqtt-credentials`, {}));
  }
  revoke(id: string) { return firstValueFrom(this.http.post<void>(`/api/admin/devices/${id}/revoke`, {})); }
  alertStatus(id: string) { return firstValueFrom(this.http.get<AlertStatus>(`/api/devices/${id}/alert-status`)); }
  alertRule(id: string) { return firstValueFrom(this.http.get<AlertRule>(`/api/admin/devices/${id}/alert-rule`)); }
  saveAlertRule(id: string, rule: AlertRuleUpdate) { return firstValueFrom(this.http.put<AlertRule>(`/api/admin/devices/${id}/alert-rule`, rule)); }
  connectionAlert(id: string) { return firstValueFrom(this.http.get<ConnectionAlertRule>(`/api/admin/devices/${id}/connection-alert`)); }
  saveConnectionAlert(id: string, rule: ConnectionAlertUpdate) { return firstValueFrom(this.http.put<ConnectionAlertRule>(`/api/admin/devices/${id}/connection-alert`, rule)); }
  telegramStatus() { return firstValueFrom(this.http.get<TelegramStatus>('/api/admin/telegram/status')); }
  telegramRecipients() { return firstValueFrom(this.http.get<TelegramRecipient[]>('/api/admin/telegram/recipients')); }
  telegramRegistration() { return firstValueFrom(this.http.post<TelegramRegistration>('/api/admin/telegram/registrations', {})); }
  approveTelegram(id: string) { return firstValueFrom(this.http.post<TelegramRecipient>(`/api/admin/telegram/recipients/${id}/approve`, {})); }
  updateTelegram(id: string, name: string, enabled: boolean) { return firstValueFrom(this.http.patch<TelegramRecipient>(`/api/admin/telegram/recipients/${id}`, {name, enabled})); }
  testTelegram(id: string) { return firstValueFrom(this.http.post<{eventId: string}>(`/api/admin/telegram/recipients/${id}/test`, {})); }
  alertHistory(page = 0, deviceId = '') { return firstValueFrom(this.http.get<AlertHistory>('/api/admin/alerts', {params: {page, ...(deviceId ? {deviceId} : {})}})); }
}
