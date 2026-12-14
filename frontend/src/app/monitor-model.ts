import {AlertStatus} from './alerts-models';
import {Device, Measurement, connectionState} from './models';

export interface MonitorDevice { deviceId: string; temperature: AlertStatus; connection: {enabled: boolean; timeoutSeconds: number; state: string; offlineSince: number | null}; }
export interface MonitoringSnapshot { evaluatedAt: number; telegramEnabled: boolean; telegramReady: boolean; devices: MonitorDevice[]; }
export type DeviceState = 'alarm' | 'aging' | 'delayed' | 'recovering' | 'offline' | 'sensor' | 'waiting' | 'normal' | 'unknown';
export function telemetryMethod(device: Device): string {
  const protocol = device.telemetryTransport;
  if (!protocol) return 'Chưa rõ phương thức';
  if (device.telemetryNetwork === 'ETHERNET') return 'Ethernet · ' + protocol;
  if (device.telemetryNetwork === 'WIFI' || protocol === 'HTTP') return 'Wi-Fi · ' + protocol;
  return protocol;
}

export function deviceState(device: Device, reading: Measurement | undefined, monitor: MonitorDevice | undefined, now: number, connected: boolean, monitoringFresh: boolean): DeviceState {
  const connection = connectionState(device, now, connected, monitor?.connection.timeoutSeconds);
  if (connection === 'unknown') return 'unknown';
  if (connection === 'waiting' || connection === 'inactive') return 'waiting';
  if (connection === 'offline') return 'offline';
  if (!reading) return 'waiting';
  if (!reading.sensorOk || reading.temperatureC === null || !Number.isFinite(reading.temperatureC)) return 'sensor';
  if (!monitoringFresh || !monitor) return 'unknown';
  if (monitor.temperature.enabled && monitor.temperature.alarmState === 'ACTIVE') return 'alarm';
  return connection === 'delayed' || connection === 'aging' || connection === 'recovering' ? connection : 'normal';
}
export const stateLabels: Record<DeviceState, string> = {alarm: 'Báo động nhiệt độ', aging: 'Đang chờ cập nhật', delayed: 'Dữ liệu chậm', recovering: 'Đang phục hồi', offline: 'Không nhận dữ liệu', sensor: 'Lỗi cảm biến', waiting: 'Chờ dữ liệu', normal: 'Dữ liệu mới', unknown: 'Chưa xác minh'};
export function formatAge(at: number | null | undefined, now: number): string {
  if (at == null) return 'Chưa có dữ liệu';
  const seconds = Math.max(0, Math.floor((now - at) / 1000));
  if (seconds < 3) return 'Vừa cập nhật';
  if (seconds < 60) return `${seconds} giây trước`;
  if (seconds < 3600) return `${Math.floor(seconds / 60)} phút trước`;
  if (seconds < 86400) return `${Math.floor(seconds / 3600)} giờ trước`;
  return `${Math.floor(seconds / 86400)} ngày trước`;
}
// Tiny charts preserve real missing intervals and never join sensor failures.
export function sparkPaths(readings: Measurement[]): string[] {
  const sorted = [...readings].sort((a, b) => a.sampledAt - b.sampledAt);
  const valid = sorted.filter(r => r.sensorOk && r.temperatureC !== null && Number.isFinite(r.temperatureC));
  if (valid.length < 2) return [];
  const min = Math.min(...valid.map(r => r.temperatureC!)) - .25, max = Math.max(...valid.map(r => r.temperatureC!)) + .25;
  const start = sorted[0].sampledAt, duration = Math.max(1, sorted[sorted.length - 1].sampledAt - start);
  const paths: string[] = []; let path = '', previous = 0, points = 0;
  const finish = () => { if (points >= 2) paths.push(path); path = ''; points = 0; };
  for (const r of sorted) {
    if (!r.sensorOk || r.temperatureC === null || !Number.isFinite(r.temperatureC)) { finish(); previous = 0; continue; }
    if (previous && r.sampledAt - previous > 90_000) finish();
    const x = ((r.sampledAt - start) / duration * 240).toFixed(1), y = (44 - (r.temperatureC - min) / (max - min) * 36).toFixed(1);
    path += `${points++ ? 'L' : 'M'}${x},${y}`; previous = r.sampledAt;
  }
  finish(); return paths;
}
