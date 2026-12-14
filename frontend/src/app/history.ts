import {Measurement} from './models';

const MINUTE = 60_000;
export const HISTORY_WINDOW = 7 * 24 * 60 * MINUTE;

// Keep the first valid reading in each minute, matching the server's history.
export function appendLiveHistory(previous: Measurement[], reading: Measurement): Measurement[] {
  const newest = Math.max(reading.sampledAt, previous.at(-1)?.sampledAt ?? 0);
  const points = previous.filter(p => p.deviceId === reading.deviceId && p.sampledAt >= newest - HISTORY_WINDOW);
  if (!reading.sensorOk || reading.temperatureC === null || reading.sampledAt < newest - HISTORY_WINDOW) return points;
  const minute = Math.floor(reading.sampledAt / MINUTE);
  const index = points.findIndex(p => Math.floor(p.sampledAt / MINUTE) === minute);
  if (index < 0) points.push(reading);
  else if (reading.sampledAt < points[index].sampledAt) points[index] = reading;
  return points.sort((a, b) => a.sampledAt - b.sampledAt);
}

export function mergeChartReadings(history: Measurement[], live: Measurement[], latest: Measurement | undefined,
                                   deviceId: string, since: number): Measurement[] {
  const minutes = new Map<number, Measurement>();
  // The persisted snapshot takes precedence when it includes the same minute.
  for (const point of [...live, ...history]) {
    if (point.deviceId === deviceId && point.sampledAt >= since) minutes.set(Math.floor(point.sampledAt / MINUTE), point);
  }
  const points = [...minutes.values()].sort((a, b) => a.sampledAt - b.sampledAt);
  if (latest?.deviceId === deviceId && latest.sampledAt >= since && (!points.length || latest.sampledAt > points[points.length - 1].sampledAt)) {
    points.push(latest);
  }
  return points;
}
