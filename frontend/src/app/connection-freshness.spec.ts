import {describe, expect, it} from 'vitest';
import {connectionState, dataState, online, Device} from './models';

describe('contact and measurement age', () => {
  const now = 1_000_000;
  const device = {id: 'probe', status: 'APPROVED', lastSeenAt: now, lastSampledAt: now - 25_000, reportIntervalSeconds: 5} as Device;
  it('shows a newly received old measurement as aging', () => {
    expect(connectionState(device, now)).toBe('aging');
  });
  it('shows a fresh measurement as fresh and keeps the offline threshold', () => {
    expect(connectionState({...device, lastSampledAt: now - 1000}, now)).toBe('fresh');
    expect(connectionState(device, now + 120_000)).toBe('offline');
  });
  it('preserves compatibility with devices that do not yet expose sample time', () => {
    expect(connectionState({...device, lastSampledAt: undefined}, now)).toBe('fresh');
  });
  it('keeps the neutral waiting window stale and only warns at 30 seconds', () => {
    const d={...device,lastSeenAt:now,lastSampledAt:now};
    expect(dataState(d,now+11_999)).toBe('fresh');
    expect(dataState(d,now+12_000)).toBe('aging');
    expect(online(d,now+20_000)).toBe(false);
    expect(connectionState(d,now+29_999)).toBe('aging');
    expect(connectionState(d,now+30_000)).toBe('delayed');
    expect(connectionState(d,now+119_999)).toBe('delayed');
    expect(connectionState(d,now+120_000)).toBe('offline');
  });
  it('shows an open recovery separately from a fresh value and expires it', () => {
    const d={...device,lastSampledAt:now,receptionInterruptedAt:now-1000,recoveryStartedAt:now};
    expect(connectionState(d,now)).toBe('recovering');
    expect(online(d,now)).toBe(true);
    expect(connectionState(d,now+15_001)).toBe('offline');
    expect(connectionState(d,now,false)).toBe('unknown');
  });
  it('honors server policy and keeps a late sample distinct from fresh reception', () => {
    const d={...device,connectionPolicy:{freshMs:12_000,delayedMs:40_000,recoveryMinMs:3000,recoveryWindowMs:15_000}};
    expect(dataState(d,now)).toBe('aging');
    expect(dataState(d,now+15_000)).toBe('delayed');
  });
});
