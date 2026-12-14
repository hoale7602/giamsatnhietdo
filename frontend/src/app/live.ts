import {inject, Injectable, OnDestroy, signal} from '@angular/core';
import {Router} from '@angular/router';
import {Subject} from 'rxjs';
import {Auth} from './auth';
import {Device, Measurement} from './models';
import {appendLiveHistory} from './history';

@Injectable({providedIn: 'root'})
export class Live implements OnDestroy {
  private auth = inject(Auth);
  private router = inject(Router);
  devices = signal<Device[]>([]);
  readings = signal<Record<string, Measurement>>({});
  recentHistory = signal<Record<string, Measurement[]>>({});
  readonly connectionOpened = new Subject<void>();
  connected = signal(false);
  now = signal(Date.now());
  private socket?: WebSocket;
  private retry?: ReturnType<typeof setTimeout>;
  private running = false;
  private serverAnchor?: {at: number; tick: number};
  private verifiedTick?: number;
  private clock = setInterval(() => {
    this.now.set(this.serverAnchor ? this.serverAnchor.at + performance.now() - this.serverAnchor.tick : Date.now());
    if (this.verifiedTick != null && performance.now() - this.verifiedTick >= 15_000) this.connected.set(false);
  }, 1000);
  syncClock(serverNow: number | undefined) {
    if (serverNow != null && Number.isFinite(serverNow)) {
      if (this.serverAnchor && serverNow < this.serverAnchor.at) return;
      this.serverAnchor = {at: serverNow, tick: performance.now()}; this.now.set(serverNow);
    }
  }
  start() { if (!this.running) { this.running = true; this.connect(); } }
  stop() { this.running = false; clearTimeout(this.retry); this.socket?.close(); this.connected.set(false); this.devices.set([]); this.readings.set({}); this.recentHistory.set({}); }
  acceptMeasurement(m: Measurement, updateContact = true) {
    let selected=false;
    this.readings.update(previous => {
      if (!previous[m.deviceId] || previous[m.deviceId].sampledAt < m.sampledAt) { selected=true;return {...previous,[m.deviceId]:m}; }
      return previous;
    });
    this.recentHistory.update(previous => ({...previous, [m.deviceId]: appendLiveHistory(previous[m.deviceId] ?? [], m)}));
    if (selected && updateContact) this.devices.update(devices => devices.map(d => d.id === m.deviceId ? {...d, lastSeenAt: Math.max(d.lastSeenAt ?? 0, m.receivedAt), lastSampledAt: Math.max(d.lastSampledAt ?? 0, m.sampledAt)} : d));
  }
  ngOnDestroy() { this.stop(); clearInterval(this.clock); this.connectionOpened.complete(); }
  private connect() {
    if (!this.running) return;
    const ws = new WebSocket(`${location.protocol === 'https:' ? 'wss:' : 'ws:'}//${location.host}/ws/telemetry`);
    this.socket = ws;
    ws.onopen = () => { this.verifiedTick = performance.now(); this.connected.set(true); this.connectionOpened.next(); };
    ws.onmessage = event => {
      const value = JSON.parse(event.data);
      if (value.type === 'system' && value.state === 'UNAVAILABLE') this.connected.set(false);
      if (value.type === 'devices') {
        this.syncClock(value.serverTime ?? value.devices[0]?.serverNow);
        this.verifiedTick = performance.now();
        this.connected.set(true);
        const known=new Map(this.devices().map(d=>[d.id,d]));
        this.devices.set((value.devices as Device[]).map(d=>{
          const current=known.get(d.id);
          return current?.status==='APPROVED' && d.status==='APPROVED' && current.lastSeenAt!==null
            ? {...d,lastSeenAt:Math.max(current.lastSeenAt,d.lastSeenAt??0),
              lastSampledAt:current.lastSampledAt == null && d.lastSampledAt == null ? d.lastSampledAt : Math.max(current.lastSampledAt ?? 0,d.lastSampledAt ?? 0)} : d;
        }));
        const ids = new Set((value.devices as Device[]).map(d => d.id));
        this.readings.update(previous => Object.fromEntries(Object.entries(previous).filter(([id]) => ids.has(id))));
        this.recentHistory.update(previous => Object.fromEntries(Object.entries(previous).filter(([id]) => ids.has(id))));
      }
      if (value.type === 'temperature') {
        const m = value.measurement as Measurement;
        this.acceptMeasurement(m);
      }
    };
    ws.onclose = event => {
      this.connected.set(false);
      if (event.code === 4401 && this.running) {
        this.stop(); this.auth.clear(); void this.router.navigateByUrl('/login'); return;
      }
      if (this.running) this.retry = setTimeout(() => this.connect(), 3000);
    };
  }
}
