import {TestBed} from '@angular/core/testing';
import {ActivatedRoute, Router, convertToParamMap} from '@angular/router';
import {Subject} from 'rxjs';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import {Api} from './api';
import {Auth} from './auth';
import {Dashboard} from './dashboard';
import {Live} from './live';
import {chartPoints} from './chart';
import {appendLiveHistory, HISTORY_WINDOW, mergeChartReadings} from './history';
import {Device, Measurement} from './models';

const start = Date.UTC(2026, 10, 14, 8);
const reading = (offset: number, deviceId = 'probe', sensorOk = true): Measurement => ({
  deviceId, sampledAt: start + offset, receivedAt: start + offset, sensorOk, temperatureC: sensorOk ? 25 + offset / 60_000 : null
});

class FakeSocket {
  static current: FakeSocket;
  onopen?: () => void;
  onmessage?: (event: {data: string}) => void;
  onclose?: (event: {code: number}) => void;
  constructor() { FakeSocket.current = this; }
  sendMeasurement(value: Measurement) { this.onmessage?.({data: JSON.stringify({type: 'temperature', measurement: value})}); }
  close() { this.onclose?.({code: 1000}); }
}

describe('live dashboard history', () => {
  let live: Live;
  let dashboard: Dashboard;
  const api = {devices: vi.fn(), latest: vi.fn(), history: vi.fn()};
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(start);
    vi.stubGlobal('WebSocket', FakeSocket);
    api.devices.mockReset().mockResolvedValue([{id: 'probe', status: 'APPROVED', lastSeenAt: start} as Device]);
    api.latest.mockReset().mockResolvedValue(reading(0));
    api.history.mockReset().mockResolvedValue([reading(0)]);
    TestBed.configureTestingModule({providers: [Live,
      {provide: Api, useValue: api}, {provide: Auth, useValue: {clear: vi.fn()}},
      {provide: Router, useValue: {navigateByUrl: vi.fn()}},
      {provide: ActivatedRoute, useValue: {paramMap: new Subject()}}
    ]});
    live = TestBed.inject(Live);
    dashboard = TestBed.runInInjectionContext(() => new Dashboard());
    dashboard.ngOnInit();
    live.start();
    FakeSocket.current.onopen?.();
  });
  afterEach(() => {
    dashboard.ngOnDestroy();
    TestBed.resetTestingModule();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it('marks cached device state uncertain when server monitoring is unavailable and resumes on a healthy snapshot', () => {
    expect(live.connected()).toBe(true);
    FakeSocket.current.onmessage?.({data: JSON.stringify({type: 'system', state: 'UNAVAILABLE'})});
    expect(live.connected()).toBe(false);
    FakeSocket.current.onmessage?.({data: JSON.stringify({type: 'devices', devices: []})});
    expect(live.connected()).toBe(true);
  });

  it('uses server time despite a wrong browser clock and marks a silent socket uncertain', async () => {
    const serverTime=start+3_600_000;
    FakeSocket.current.onmessage?.({data:JSON.stringify({type:'devices',devices:[],serverTime})});
    expect(live.now()).toBe(serverTime);
    vi.setSystemTime(start-3_600_000);
    await vi.advanceTimersByTimeAsync(5000);
    expect(live.now()).toBe(serverTime+5000);
    await vi.advanceTimersByTimeAsync(10_000);
    expect(live.connected()).toBe(false);
    FakeSocket.current.onmessage?.({data:JSON.stringify({type:'devices',devices:[],serverTime:serverTime+15_000})});
    expect(live.connected()).toBe(true);
  });

  it('keeps drawing after five minutes of WebSocket readings without reloading the page', async () => {
    await dashboard.load();
    for (let offset = 2000; offset <= 310_000; offset += 2000) {
      vi.setSystemTime(start + offset);
      live.now.set(start + offset);
      FakeSocket.current.sendMeasurement(reading(offset));
    }
    const points = chartPoints(dashboard.chartReadings());
    expect(points.at(-1)).toEqual({x: start + 310_000, y: 25 + 310_000 / 60_000});
    expect(points.every(p => p.y !== null)).toBe(true);
    expect(points.length).toBe(7); // Six minute buckets and the current two-second sample.
    expect(api.history).toHaveBeenCalledTimes(1);
  });

  it('loads missing history after reconnect and keeps new samples received during the request', async () => {
    await dashboard.load();
    FakeSocket.current.sendMeasurement(reading(60_000));
    let finish!: (points: Measurement[]) => void;
    api.history.mockReturnValueOnce(new Promise<Measurement[]>(resolve => { finish = resolve; }));
    FakeSocket.current.close();
    await vi.advanceTimersByTimeAsync(3000);
    FakeSocket.current.onopen?.();
    expect(api.history).toHaveBeenCalledTimes(2);
    expect(dashboard.chartReadings()).toContainEqual(reading(60_000));
    FakeSocket.current.sendMeasurement(reading(240_000));
    finish([reading(0), reading(60_000), reading(120_000), reading(180_000)]);
    await Promise.resolve();
    expect(dashboard.chartReadings()).toEqual([0, 60_000, 120_000, 180_000, 240_000].map(offset => reading(offset)));
    expect(chartPoints(dashboard.chartReadings()).every(p => p.y !== null)).toBe(true);
  });

  it('does not replace the latest reading with a delayed API response and clears removed devices', async () => {
    await dashboard.load();
    FakeSocket.current.sendMeasurement(reading(120_000));
    live.acceptMeasurement(reading(60_000));
    expect(live.readings()['probe']).toEqual(reading(120_000));
    FakeSocket.current.onmessage?.({data: JSON.stringify({type: 'devices', devices: []})});
    expect(live.readings()).toEqual({});
    expect(live.recentHistory()).toEqual({});
    expect(dashboard.chartReadings()).toEqual([]);
  });
  it('does not promote a late old sample even when it has a newer receive timestamp', async () => {
    await dashboard.load();const current=reading(120_000);live.acceptMeasurement(current);
    const before=live.devices()[0].lastSeenAt;
    live.acceptMeasurement({...reading(60_000),receivedAt:start+180_000});
    expect(live.readings()['probe']).toEqual(current);expect(live.devices()[0].lastSeenAt).toBe(before);
  });
  it('does not refresh freshness on a duplicated sample', async () => {
    await dashboard.load();const current={...reading(120_000),sampleId:'same-sample'};live.acceptMeasurement(current);
    live.acceptMeasurement({...current,receivedAt:start+240_000});
    expect(live.readings()['probe']).toEqual(current);expect(live.devices()[0].lastSeenAt).toBe(current.receivedAt);
  });
  it('does not infer accepted contact from a Firebase latest API response', async () => {
    api.latest.mockResolvedValueOnce({...reading(120_000),receivedAt:start+180_000});await dashboard.load();
    expect(live.devices()[0].lastSeenAt).toBe(start);expect(live.readings()['probe'].sampledAt).toBe(start+120_000);
  });
  it('does not roll contact backward when a delayed device snapshot follows a live sample', async () => {
    await dashboard.load();live.acceptMeasurement(reading(120_000));
    FakeSocket.current.onmessage?.({data:JSON.stringify({type:'devices',devices:[{...live.devices()[0],lastSeenAt:start}]})});
    expect(live.devices()[0].lastSeenAt).toBe(start+120_000);
  });
});

describe('minute history', () => {
  it('deduplicates minute samples and lets persisted history take precedence', () => {
    let recent: Measurement[] = [];
    for (const offset of [4000, 2000, 6000, 62_000, 60_000]) recent = appendLiveHistory(recent, reading(offset));
    expect(recent).toEqual([reading(2000), reading(60_000)]);
    expect(mergeChartReadings([reading(0)], recent, reading(64_000), 'probe', start))
      .toEqual([reading(0), reading(60_000), reading(64_000)]);
  });

  it('bounds retained data, filters devices/ranges and keeps a sensor error as a gap', () => {
    const recent = appendLiveHistory([reading(0), reading(60_000)], reading(HISTORY_WINDOW + 1000));
    expect(recent).toEqual([reading(60_000), reading(HISTORY_WINDOW + 1000)]);
    expect(mergeChartReadings([reading(0), reading(60_000, 'other')], [], reading(62_000, 'probe', false), 'probe', start + 1000))
      .toEqual([reading(62_000, 'probe', false)]);
    expect(appendLiveHistory([reading(0)], reading(2000, 'probe', false))).toEqual([reading(0)]);
  });
});
