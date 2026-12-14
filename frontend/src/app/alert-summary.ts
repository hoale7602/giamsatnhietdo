import {Component, inject, Input, OnChanges, OnDestroy, signal} from '@angular/core';
import {DecimalPipe} from '@angular/common';
import {RouterLink} from '@angular/router';
import {Api} from './api';
import {Auth} from './auth';
import {AlertStatus, dataStatusText} from './alerts-models';

@Component({selector: 'app-alert-summary', standalone: true, imports: [DecimalPipe, RouterLink], template: `
@if (status(); as s) {
  <div class="alert-summary" [class.alarm-active]="s.alarmState === 'ACTIVE' && s.enabled" role="status">
    <div><strong>{{dataStatusText(s)}}</strong>
    @if (s.enabled) {<span>Trung bình {{s.windowMinutes}} phút: <b>{{s.averageC === null ? '—' : (s.averageC | number:'1.1-1')}} °C</b> · Báo khi &gt;{{s.thresholdC | number:'1.1-1'}} °C · Phục hồi ≤{{s.recoveryThresholdC | number:'1.1-1'}} °C</span>}
    @if (s.enabled && s.dataStatus !== 'READY' && s.alarmState === 'ACTIVE') {<small>Đợt báo động trước vẫn được giữ; đang chờ đủ dữ liệu để đánh giá lại.</small>}
    </div>
    @if (auth.user()?.role === 'ADMIN') {<a routerLink="/admin/alerts">Cài đặt cảnh báo</a>}
  </div>
} @else if (failed()) {<p class="muted loading-note" role="status">Chưa tải được trạng thái cảnh báo; hệ thống sẽ thử lại.</p>}
`})
export class AlertSummary implements OnChanges, OnDestroy {
  @Input() deviceId = '';
  private api = inject(Api); auth = inject(Auth);
  status = signal<AlertStatus | null>(null); failed = signal(false); dataStatusText = dataStatusText;
  private timer?: ReturnType<typeof setInterval>; private generation = 0; private destroyed = false;
  ngOnChanges() {
    clearInterval(this.timer); this.generation++; this.status.set(null); this.failed.set(false);
    if (this.deviceId) { void this.refresh(); this.timer = setInterval(() => void this.refresh(), 10_000); }
  }
  private async refresh() {
    const generation = this.generation, id = this.deviceId;
    try { const result = await this.api.alertStatus(id); if (!this.destroyed && generation === this.generation) { this.status.set(result); this.failed.set(false); } }
    catch { if (!this.destroyed && generation === this.generation) this.failed.set(true); }
  }
  ngOnDestroy() { this.destroyed = true; clearInterval(this.timer); }
}
