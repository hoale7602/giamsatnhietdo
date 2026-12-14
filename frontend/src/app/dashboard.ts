import {Component, computed, inject, OnDestroy, OnInit, signal} from '@angular/core';
import {DatePipe} from '@angular/common';
import {ActivatedRoute, RouterLink} from '@angular/router';
import {MatButtonModule} from '@angular/material/button';
import {MonitorIcon} from './monitor-icon';
import {Api} from './api';
import {Auth} from './auth';
import {Live} from './live';
import {Device, Measurement, errorText, online, readingText, connectionState, connectionLabels, connectionTimeout, measurementFresh} from './models';
import {TemperatureChart} from './chart';
import {Subscription} from 'rxjs';
import {HISTORY_WINDOW, mergeChartReadings} from './history';
import {AlertSummary} from './alert-summary';

@Component({standalone: true, imports: [DatePipe, RouterLink, MatButtonModule, MonitorIcon, TemperatureChart, AlertSummary], templateUrl: './device-detail.html'})
export class Dashboard implements OnInit, OnDestroy {
  auth = inject(Auth); live = inject(Live); private api = inject(Api); private route = inject(ActivatedRoute);
  online = online; readingText = readingText; connectionLabels = connectionLabels; connectionTimeout = connectionTimeout;
  connection(device: Device) { return connectionState(device, this.live.now(), this.live.connected()); }
  selectedId = signal(''); detail = signal(false); range = signal('24h'); history = signal<Measurement[]>([]);
  error = signal(''); loading = signal(true); loadingHistory = signal(false); private request = 0; private destroyed = false;
  private subscriptions = new Subscription();
  ranges = [{value: '1h', label: '1 giờ'}, {value: '24h', label: '24 giờ'}, {value: '7d', label: '7 ngày'}];
  approved = computed(() => this.live.devices().filter(d => d.status === 'APPROVED'));
  onlineCount = computed(() => this.approved().filter(d => online(d, this.live.now())).length);
  attention = computed(() => this.approved().filter(d => ['delayed', 'offline', 'recovering'].includes(this.connection(d)) || this.live.readings()[d.id]?.sensorOk === false).length);
  selected = computed(() => this.approved().find(d => d.id === this.selectedId()));
  chartReadings = computed(() => {
    if (!this.selected()) return [];
    const id = this.selectedId();
    const window = this.range() === '1h' ? 3_600_000 : this.range() === '24h' ? 86_400_000 : HISTORY_WINDOW;
    return mergeChartReadings(this.history(), this.live.recentHistory()[id] ?? [], this.live.readings()[id], id, this.live.now() - window);
  });
  ngOnInit() {
    this.subscriptions.add(this.live.connectionOpened.subscribe(() => { if (this.selectedId()) void this.loadHistory(false); }));
    this.subscriptions.add(this.route.paramMap.subscribe(params => { this.detail.set(params.has('id')); this.selectedId.set(params.get('id') ?? ''); void this.load(); }));
  }
  isOnline(device: Device | undefined) { return this.live.connected() && !!device && online(device, this.live.now()); }
  isReadingFresh(device: Device) { return this.isOnline(device) && measurementFresh(this.live.readings()[device.id],this.live.now(), device.reportIntervalSeconds); }
  uptime(seconds: number | null) { if (seconds === null) return '—'; const hours = Math.floor(seconds / 3600); return hours >= 24 ? `${Math.floor(hours / 24)} ngày ${hours % 24} giờ` : hours > 0 ? `${hours} giờ ${Math.floor(seconds % 3600 / 60)} phút` : `${Math.floor(seconds / 60)} phút`; }
  async load() {
    this.error.set(''); this.loading.set(true);
    try {
      const devices = await this.api.devices(); if (this.destroyed) return; this.live.syncClock?.(devices[0]?.serverNow); this.live.devices.set(devices);
      if (!this.selectedId()) this.selectedId.set(devices.find(d => d.status === 'APPROVED')?.id ?? '');
      await Promise.all(devices.filter(d => d.status === 'APPROVED' && d.id === this.selectedId()).map(async d => {
        const m = await this.api.latest(d.id);
        if (m && !this.destroyed) this.live.acceptMeasurement(m,false);
      }));
      if (this.selected()) await this.loadHistory();
    } catch (e) { if (!this.destroyed) this.error.set(errorText(e)); }
    finally { if (!this.destroyed) this.loading.set(false); }
  }
  choose(id: string) { this.selectedId.set(id); void this.loadHistory(); }
  changeRange(range: string) { this.range.set(range); void this.loadHistory(); }
  private async loadHistory(clear = true) {
    const request = ++this.request; this.loadingHistory.set(true); if (clear) this.history.set([]);
    try { const points = await this.api.history(this.selectedId(), this.range()); if (request === this.request && !this.destroyed) this.history.set(points); }
    catch (e) { if (request === this.request && !this.destroyed) this.error.set(errorText(e)); }
    finally { if (request === this.request && !this.destroyed) this.loadingHistory.set(false); }
  }
  ngOnDestroy() { this.destroyed = true; this.subscriptions.unsubscribe(); }
}
