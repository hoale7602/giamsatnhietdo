export interface AlertRule {
  deviceId: string; enabled: boolean; thresholdC: number; windowMinutes: number;
  recoveryThresholdC: number; reminderMinutes: number; revision: number; recipientIds: string[];
}
export interface AlertRuleUpdate { enabled: boolean; thresholdC: number; windowMinutes: number; recipientIds: string[]; }
export interface ConnectionAlertUpdate { enabled: boolean; timeoutSeconds: number; recipientIds: string[]; }
export interface ConnectionAlertRule extends ConnectionAlertUpdate {
  deviceId: string; revision: number; state: 'DISABLED' | 'WAITING' | 'ONLINE' | 'RECOVERING' | 'OFFLINE'; lastSeenAt: number | null; offlineSince: number | null;
}
export interface AlertStatus {
  deviceId: string; enabled: boolean; dataStatus: 'DISABLED' | 'NO_DATA' | 'WARMING_UP' | 'READY';
  alarmState: 'NORMAL' | 'ACTIVE'; averageC: number | null; windowMinutes: number;
  thresholdC: number; recoveryThresholdC: number; lastEvaluatedAt: number | null; sampleCount: number; collectedSeconds: number;
}
export interface TelegramRecipient {
  id: string; botId: number; chatId: number; chatType: string; title: string; name: string;
  status: 'PENDING' | 'ACTIVE' | 'DISABLED'; createdAt: number; lastError: string | null;
}
export interface TelegramRegistration { code: string; expiresAt: number; privateUrl: string; groupUrl: string; }
export interface TelegramStatus { enabled: boolean; configured: boolean; ready: boolean; username: string | null; lastPollAt: number | null; lastError: string | null; }
export interface AlertDelivery { id: string; recipientId: string; recipientName: string; status: string; attempts: number; sentAt: number | null; lastError: string | null; }
export interface AlertEvent { id: string; episodeId: string | null; deviceId: string | null; deviceName: string | null; kind: string; category?: string; occurredAt: number; averageC: number | null; message: string; endReason: string | null; deliveries: AlertDelivery[]; }
export interface AlertHistory { items: AlertEvent[]; page: number; size: number; total: number; }
export function dataStatusText(status: AlertStatus): string {
  if (!status.enabled) return 'Chưa bật cảnh báo';
  if (status.dataStatus === 'NO_DATA') return 'Chờ dữ liệu cảm biến';
  if (status.dataStatus === 'WARMING_UP') return `Đang thu thập ${Math.min(status.collectedSeconds, status.windowMinutes * 60)}/${status.windowMinutes * 60} giây`;
  return status.alarmState === 'ACTIVE' ? 'Đang báo động' : 'Trong ngưỡng theo dõi';
}
export function notificationText(value: string): string {
  return ({ALERT: 'Báo động', REMINDER: 'Nhắc lại', RECOVERY: 'Phục hồi', TEST: 'Gửi thử', PENDING: 'Chờ gửi', SENDING: 'Đang gửi',
    SENT: 'Đã gửi', FAILED: 'Thất bại', CANCELLED: 'Đã hủy', ACTIVE: 'Hoạt động', DISABLED: 'Đã tắt', RECOVERED: 'Đã phục hồi',
    CONFIGURATION_CHANGED: 'Đã đổi cấu hình', DEVICE_REVOKED: 'Đã thu hồi ESP', RECONNECTED: 'Đã kết nối lại'} as Record<string, string>)[value] ?? value;
}
export function eventText(event: AlertEvent): string {
  return event.category === 'CONNECTION' ? (event.kind === 'ALERT' ? 'ESP mất liên lạc' : 'ESP kết nối lại') : notificationText(event.kind);
}
export function connectionStateText(state: ConnectionAlertRule['state']): string {
  return {DISABLED: 'Chưa bật cảnh báo mất liên lạc', WAITING: 'Đang chờ dữ liệu / thời gian xác nhận', ONLINE: 'Đang nhận dữ liệu', RECOVERING: 'Đang xác nhận phục hồi', OFFLINE: 'Không nhận dữ liệu'}[state];
}
