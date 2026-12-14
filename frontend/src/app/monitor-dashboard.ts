import {Component, computed, effect, ElementRef, HostListener, inject, OnDestroy, OnInit, signal, untracked, ViewChild} from '@angular/core';
import {DatePipe, DecimalPipe} from '@angular/common';
import {ActivatedRoute, Router, RouterLink} from '@angular/router';
import {Subscription} from 'rxjs';
import {Api} from './api';
import {Auth} from './auth';
import {Live} from './live';
import {Device, errorText, Measurement, online, readingText, connectionState, connectionTimeout, measurementFresh, connectionLabels} from './models';
import {HISTORY_WINDOW, mergeChartReadings} from './history';
import {TemperatureChart} from './chart';
import {MonitorDisplay} from './monitor-display';
import {MonitorIcon} from './monitor-icon';
import {deviceState, formatAge, MonitorDevice, MonitoringSnapshot, sparkPaths, stateLabels, telemetryMethod} from './monitor-model';

@Component({selector: 'app-monitor-dashboard', standalone: true,
  imports: [DatePipe, DecimalPipe, RouterLink, TemperatureChart, MonitorIcon],
  templateUrl: './monitor-dashboard.html', styleUrl: './monitor-dashboard.css'})
export class MonitorDashboard implements OnInit, OnDestroy {
  auth = inject(Auth); live = inject(Live); display = inject(MonitorDisplay);
  private api = inject(Api); private route = inject(ActivatedRoute); private router = inject(Router);
  @ViewChild('board') board!: ElementRef<HTMLElement>;
  selectedId = signal(''); range = signal('1h'); rotating = signal(false); fullscreen = signal(false);
  browserFullscreen = signal(false);
  viewport = signal({width: window.innerWidth, height: window.innerHeight});
  fitted = computed(() => this.display.wall() || this.fullscreen() || this.browserFullscreen());
  fitColumns = computed(() => {
    const count = this.approved().length, width = this.viewport().width;
    return Math.max(1, Math.min(count, width < 700 ? 2 : count <= 3 ? count : count === 4 ? 2 : count <= 6 ? 3 : 4));
  });
  fitRows = computed(() => Math.max(1, Math.ceil(this.approved().length / this.fitColumns())));
  private frameMode = effect(() => { document.documentElement.classList.toggle('monitor-fit-screen', this.fitted()); });
  loading = signal(false); loadingHistory = signal(false); error = signal(''); historyError = signal(''); screenError = signal('');
  snapshot = signal<MonitoringSnapshot | null>(null); monitorFailed = signal(false); monitorReceivedAt = signal(0);
  history = signal<Measurement[]>([]);
  private sparkHistory = signal<Record<string, Measurement[]>>({});
  private destroyed = false; private polling = false; private request = 0; private loadRequest = 0;
  private subscriptions = new Subscription(); private pollTimer?: ReturnType<typeof setInterval>; private rotateTimer?: ReturnType<typeof setInterval>;
  private historyTimer?: ReturnType<typeof setInterval>;
  readingText = readingText; stateLabels = stateLabels; connectionTimeout = connectionTimeout; connectionLabels = connectionLabels;
  telemetryMethod = telemetryMethod;
  ranges = [{value: '1h', label: '1 giờ'}, {value: '24h', label: '24 giờ'}, {value: '7d', label: '7 ngày'}];
  approved = computed(() => this.live.devices().filter(d => d.status === 'APPROVED'));
  monitorFresh = computed(() => !!this.snapshot() && !this.monitorFailed() && this.live.now() - this.monitorReceivedAt() < 30_000);
  monitors = computed(() => Object.fromEntries((this.snapshot()?.devices ?? []).map(d => [d.deviceId, d])) as Record<string, MonitorDevice | undefined>);
  sparks = computed(() => Object.fromEntries(this.approved().map(d => [d.id, sparkPaths(mergeChartReadings(this.sparkHistory()[d.id] ?? [], this.live.recentHistory()[d.id] ?? [], this.live.readings()[d.id], d.id, this.live.now() - 3_600_000))])));
  cards = computed(() => this.approved().map(d => {
    const reading = this.live.readings()[d.id] as Measurement | undefined, monitor = this.monitors()[d.id];
    return {device: d, reading, monitor, connection: connectionState(d, this.live.now(), this.live.connected(), monitor?.connection.timeoutSeconds), state: deviceState(d, reading, monitor, this.live.now(), this.live.connected(), this.monitorFresh()),
      color: '#65dfb7', spark: this.sparks()[d.id] ?? []};
  }));
  selected = computed(() => this.cards().find(c => c.device.id === this.selectedId()));
  onlineCount = computed(() => this.live.connected() ? this.approved().filter(d => online(d, this.live.now())).length : 0);
  delayedCount = computed(() => this.cards().filter(c => c.connection === 'delayed').length);
  freshReadings = computed(() => this.live.connected() ? this.cards().filter(c => online(c.device, this.live.now()) && c.reading?.sensorOk
    && c.reading.temperatureC !== null && Number.isFinite(c.reading.temperatureC) && measurementFresh(c.reading,this.live.now(), c.device.reportIntervalSeconds)).map(c => c.reading!) : []);
  average = computed(() => this.freshReadings().length ? this.freshReadings().reduce((n, r) => n + r.temperatureC!, 0) / this.freshReadings().length : null);
  maximum = computed(() => this.freshReadings().length ? Math.max(...this.freshReadings().map(r => r.temperatureC!)) : null);
  alarmCount = computed(() => this.monitorFresh() ? this.cards().filter(c => c.monitor?.temperature.enabled && c.monitor.temperature.alarmState === 'ACTIVE').length : null);
  offlineCount = computed(() => this.cards().filter(c => c.connection === 'offline').length);
  sensorCount = computed(() => this.cards().filter(c => c.state === 'sensor').length);
  dataIssueCount = computed(() => this.cards().filter(c => c.connection === 'delayed' || c.connection === 'offline' || c.state === 'sensor').length);
  issues = computed(() => this.cards().filter(c => c.state !== 'normal' && c.state !== 'aging').sort((a, b) =>
    ['alarm', 'offline', 'sensor', 'delayed', 'recovering', 'unknown', 'waiting'].indexOf(a.state) - ['alarm', 'offline', 'sensor', 'delayed', 'recovering', 'unknown', 'waiting'].indexOf(b.state)));
  health = computed(() => !this.live.connected() ? 'Máy chủ mất kết nối' : !this.approved().length ? 'Chưa có thiết bị' : !this.monitorFresh()
    ? 'Đang xác minh cảnh báo' : this.issues().length || this.alarmCount() ? 'Có thiết bị cần chú ý' : 'Hệ thống đang ổn định');
  latestAt = computed(() => Math.max(0, ...this.cards().map(c => c.reading?.receivedAt ?? 0)));
  chartReadings = computed(() => this.selected() ? mergeChartReadings(this.history(), this.live.recentHistory()[this.selectedId()] ?? [],
    this.live.readings()[this.selectedId()], this.selectedId(), this.live.now() - (this.range() === '1h' ? 3_600_000 : this.range() === '24h' ? 86_400_000 : HISTORY_WINDOW)) : []);
  chartStats = computed(() => {
    const valid = this.chartReadings().filter(r => r.sensorOk && r.temperatureC !== null && Number.isFinite(r.temperatureC)).map(r => r.temperatureC!);
    return {min: valid.length ? Math.min(...valid) : null, max: valid.length ? Math.max(...valid) : null};
  });
  private selection = effect(() => {
    const devices = this.approved(), id = this.selectedId();
    if (!devices.some(d => d.id === id)) {
      this.selectedId.set(devices[0]?.id ?? '');
      untracked(() => { if (this.selectedId()) void this.loadHistory(); else { this.request++; this.history.set([]); this.loadingHistory.set(false); } });
    }
  });
  ngOnInit() {
    this.viewportChanged();
    this.subscriptions.add(this.route.queryParamMap.subscribe(p => this.display.wall.set(p.get('wall') === '1')));
    this.subscriptions.add(this.live.connectionOpened.subscribe(() => { void this.refreshMonitoring(); if (this.selectedId()) void this.loadHistory(false); }));
    void this.load();
    this.pollTimer = setInterval(() => void this.refreshMonitoring(), 10_000);
    this.historyTimer = setInterval(() => { if (this.selectedId()) void this.loadHistory(false); }, 300_000);
    this.rotateTimer = setInterval(() => {
      if (!this.rotating() || this.approved().length < 2) return;
      const index = this.approved().findIndex(d => d.id === this.selectedId()); this.choose(this.approved()[(index + 1) % this.approved().length].id, false);
    }, 15_000);
  }
  age(at: number | null | undefined) { return formatAge(at, this.live.now()); }
  refreshAll() { void this.load(); if (this.selectedId()) void this.loadHistory(false); }
  isOnline(device: Device) { return this.live.connected() && online(device, this.live.now()); }
  isReadingFresh(device: Device) { return this.isOnline(device) && measurementFresh(this.live.readings()[device.id],this.live.now(), device.reportIntervalSeconds); }
  async load() {
    if (this.loading()) return; const request = ++this.loadRequest; this.loading.set(true); this.error.set('');
    try {
      const devices = await this.api.devices(); if (this.destroyed || request !== this.loadRequest) return;
      this.live.syncClock?.(devices[0]?.serverNow); this.live.devices.set(devices);
      await this.refreshMonitoring();
      // Bound concurrent Firebase requests when many ESPs are visible.
      const pending = devices.filter(d => d.status === 'APPROVED'); let failures = 0;
      await Promise.all(Array.from({length: Math.min(4, pending.length)}, async () => {
        while (pending.length && !this.destroyed) {
          const d = pending.shift()!;
          const results = await Promise.allSettled([
            this.api.latest(d.id).then(m => { if (m && !this.destroyed && this.approved().some(v => v.id === d.id)) this.live.acceptMeasurement(m,false); }),
            this.api.history(d.id, '1h').then(points => { if (!this.destroyed && this.approved().some(v => v.id === d.id)) this.sparkHistory.update(value => ({...value, [d.id]: points})); })
          ]);
          if (results.some(r => r.status === 'rejected')) failures++;
        }
      }));
      if (failures && !this.destroyed) this.error.set(`Chưa tải được số đo ban đầu của ${failures} ESP. Dữ liệu trực tiếp vẫn tiếp tục cập nhật.`);
    } catch (e) { if (!this.destroyed) this.error.set(errorText(e)); }
    finally { if (!this.destroyed) this.loading.set(false); }
  }
  async refreshMonitoring() {
    if (this.polling || this.destroyed) return; this.polling = true;
    try { const snapshot = await this.api.monitoring(); if (!this.destroyed) { this.snapshot.set(snapshot); this.monitorReceivedAt.set(this.live.now()); this.monitorFailed.set(false); } }
    catch { if (!this.destroyed) this.monitorFailed.set(true); }
    finally { this.polling = false; }
  }
  choose(id: string, manual = true) { if (manual) this.rotating.set(false); this.selectedId.set(id); void this.loadHistory(); }
  changeRange(range: string) { this.range.set(range); void this.loadHistory(); }
  private async loadHistory(clear = true) {
    const id = this.selectedId(); if (!id) return;
    const request = ++this.request; this.loadingHistory.set(true); this.historyError.set(''); if (clear) this.history.set([]);
    try { const values = await this.api.history(id, this.range()); if (!this.destroyed && request === this.request) this.history.set(values); }
    catch { if (!this.destroyed && request === this.request) this.historyError.set('Chưa tải được lịch sử. Số đo trực tiếp vẫn được hiển thị.'); }
    finally { if (!this.destroyed && request === this.request) this.loadingHistory.set(false); }
  }
  toggleWall() { void this.router.navigate([], {relativeTo: this.route, queryParams: {wall: this.display.wall() ? null : '1'}, queryParamsHandling: 'merge'}); }
  async toggleFullscreen() {
    this.screenError.set('');
    try {
      if (document.fullscreenElement) await document.exitFullscreen();
      else if (this.board.nativeElement.requestFullscreen) await this.board.nativeElement.requestFullscreen();
      else this.screenError.set('Trình duyệt chưa hỗ trợ toàn màn hình. Dùng chế độ TV và phím F11 trên máy tính.');
    } catch { this.screenError.set('Chưa mở được toàn màn hình. Bạn có thể dùng chế độ TV hoặc F11.'); }
  }
  @HostListener('document:fullscreenchange') fullscreenChanged() { this.fullscreen.set(document.fullscreenElement === this.board?.nativeElement); }
  @HostListener('window:resize') viewportChanged() {
    this.viewport.set({width: window.innerWidth, height: window.innerHeight});
    this.browserFullscreen.set(window.matchMedia?.('(display-mode: fullscreen)').matches === true ||
      (window.screen.height > 0 && window.innerHeight >= window.screen.height - 4 && window.innerWidth >= window.screen.width - 4));
  }
  ngOnDestroy() {
    this.destroyed = true; this.request++; this.loadRequest++; this.selection.destroy(); this.frameMode.destroy(); this.subscriptions.unsubscribe();
    document.documentElement.classList.remove('monitor-fit-screen');
    clearInterval(this.pollTimer); clearInterval(this.rotateTimer); clearInterval(this.historyTimer); this.display.wall.set(false);
    if (document.fullscreenElement === this.board?.nativeElement) void document.exitFullscreen().catch(() => {});
  }
}
