export interface User { id: string; username: string; role: 'ADMIN' | 'VIEWER'; enabled: boolean; mustChangePassword: boolean; deviceIds: string[]; }
export interface Device {
  id: string; name: string; location: string; status: 'PENDING' | 'APPROVED' | 'REVOKED'; mac: string; chip: string;
  firmwareVersion: string; ipAddress: string | null; rssi: number | null; uptimeSeconds: number | null;
  lastSeenAt: number | null; approvedAt: number | null; createdAt: number; online: boolean;
  lastSampledAt?: number | null;
  reportIntervalSeconds?: number | null;
  telemetryTransport?: 'HTTP' | 'MQTT' | null;
  telemetryNetwork?: 'WIFI' | 'ETHERNET' | null;
  connectionTimeoutSeconds?: number;
  connectionState?: 'FRESH' | 'AGING' | 'DELAYED' | 'RECOVERING' | 'OFFLINE' | 'WAITING' | 'INACTIVE';
  dataState?: string; receptionState?: string; serverNow?: number;
  connectionPolicy?: {freshMs: number; delayedMs: number; recoveryMinMs: number; recoveryWindowMs: number};
  receptionInterruptedAt?: number | null; recoveryStartedAt?: number | null;
  dataAgeMs?: number | null; receptionAgeMs?: number | null; stateChangedAt?: number | null;
}
export interface Measurement { deviceId: string; sensorOk: boolean; temperatureC: number | null; sampledAt: number; receivedAt: number; sampleId?: string | null; bootId?: string | null; sampleSequence?: number | null; }
export function measurementFresh(m: Measurement | undefined,now: number, interval?: number | null): boolean { const fresh = freshnessMs(interval); return !!m && now - m.sampledAt < fresh && now - m.receivedAt < fresh; }
export interface MqttCredential { deviceId: string; host: string; port: number; password: string; }
export interface PairingCode { code: string; expiresAt: number; }
export const FRESH_DATA_MS = 10_000;
export function freshnessMs(interval?: number | null): number { return interval === 5 ? 12_000 : FRESH_DATA_MS; }
export type ConnectionState = 'fresh' | 'aging' | 'delayed' | 'recovering' | 'offline' | 'waiting' | 'unknown' | 'inactive';
export const connectionLabels: Record<ConnectionState, string> = {fresh:'Dữ liệu mới', aging:'Đang chờ cập nhật', delayed:'Dữ liệu chậm', recovering:'Đang phục hồi', offline:'Không nhận dữ liệu', waiting:'Chờ dữ liệu', unknown:'Chưa xác minh', inactive:'Chưa theo dõi'};
export function connectionTimeout(device: Device, fallback = 120): number {
  const seconds = device.connectionTimeoutSeconds ?? fallback;
  return Number.isFinite(seconds) && seconds >= 15 && seconds <= 3600 ? seconds : 120;
}
export function dataState(device: Device, now: number): 'fresh' | 'aging' | 'delayed' | 'waiting' | 'inactive' {
  if (device.status !== 'APPROVED') return 'inactive';
  if (device.lastSeenAt === null) return 'waiting';
  const age = Math.max(0, now - device.lastSeenAt, device.lastSampledAt == null ? 0 : now - device.lastSampledAt);
  return age < (device.connectionPolicy?.freshMs ?? freshnessMs(device.reportIntervalSeconds)) ? 'fresh'
    : age < (device.connectionPolicy?.delayedMs ?? 30_000) ? 'aging' : 'delayed';
}
export function connectionState(device: Device, now: number, connected = true, fallbackTimeout = 120): ConnectionState {
  if (device.status !== 'APPROVED') return 'inactive';
  if (!connected) return 'unknown';
  if (device.receptionInterruptedAt != null) return device.recoveryStartedAt != null && now >= device.recoveryStartedAt
    && now - device.recoveryStartedAt <= (device.connectionPolicy?.recoveryWindowMs ?? 15_000) ? 'recovering' : 'offline';
  if (device.lastSeenAt === null) return 'waiting';
  if (now - device.lastSeenAt >= connectionTimeout(device, fallbackTimeout) * 1000) return 'offline';
  return dataState(device, now);
}
export function online(device: Device, now: number): boolean { return dataState(device, now) === 'fresh'; }
export function readingText(reading: Measurement | undefined | null): string { return reading?.sensorOk && reading.temperatureC !== null ? reading.temperatureC.toFixed(1) : '—'; }
export function errorText(error: unknown): string {
  const e = error as {status?: number; error?: {message?: string}};
  return e?.error?.message ?? (e?.status === 0 ? 'Không kết nối được API. Kiểm tra Spring Boot và mạng.' : 'Thao tác chưa thành công. Vui lòng thử lại.');
}
