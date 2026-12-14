import {describe, expect, it} from 'vitest';
import {chartPoints, chartTemperatureLabel} from './chart';
import {online, readingText, Device, Measurement} from './models';

describe('telemetry presentation', () => {
  const reading = (sampledAt: number, sensorOk = true): Measurement => ({deviceId: 'probe', sampledAt, receivedAt: sampledAt, temperatureC: sensorOk ? 25.5 : null, sensorOk});
  it('leaves a visible gap during outages and sensor errors', () => {
    expect(chartPoints([reading(200_000), reading(1000), reading(260_000, false)])).toEqual([
      {x: 1000, y: 25.5}, {x: 61_000, y: null}, {x: 200_000, y: 25.5}, {x: 260_000, y: null}
    ]);
    expect(readingText(reading(1000, false))).toBe('—');
  });
  it('does not present an unapproved or stale ESP as online', () => {
    const device = {status: 'APPROVED', lastSeenAt: 1000} as Device;
    expect(online(device, 10_999)).toBe(true);
    expect(online(device, 11_000)).toBe(false);
    expect(online({...device, status: 'REVOKED'}, 1001)).toBe(false);
  });
  it('formats fractional ticks and tooltips without floating-point tails or negative zero', () => {
    expect(chartTemperatureLabel(31.400000000000006)).toBe('31.4°');
    expect(chartTemperatureLabel(31.000000000000004)).toBe('31.0°');
    expect(chartTemperatureLabel(30.200000000000003, '°C')).toBe('30.2°C');
    expect(chartTemperatureLabel(-0.00000001)).toBe('0.0°');
    expect(chartTemperatureLabel('-12.34')).toBe('-12.3°');
    for (const value of [NaN, Infinity, null, undefined, '']) expect(chartTemperatureLabel(value)).toBe('—');
  });
  it('keeps original sample precision while displaying a single decimal', () => {
    const value = {...reading(1000), temperatureC: 30.3125};
    expect(chartPoints([value])).toEqual([{x: 1000, y: 30.3125}]);
    expect(chartTemperatureLabel(value.temperatureC, '°C')).toBe('30.3°C');
    expect(value.temperatureC).toBe(30.3125);
  });
});
