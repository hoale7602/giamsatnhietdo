import {AfterViewInit, Component, ElementRef, Input, OnChanges, OnDestroy, ViewChild} from '@angular/core';
import {Chart, registerables} from 'chart.js';
import {Measurement} from './models';
Chart.register(...registerables);
// Tick arithmetic can produce 31.400000000000006; format labels without changing samples.
export function chartTemperatureLabel(value: number | string | null | undefined, unit = '°'): string {
  const number = typeof value === 'number' ? value : typeof value === 'string' && value.trim() ? Number(value) : NaN;
  if (!Number.isFinite(number)) return '—';
  const rounded = Number(number.toFixed(1)); // Also normalize a rounded negative zero.
  return `${rounded.toFixed(1)}${unit}`;
}
export function chartPoints(readings: Measurement[]): {x: number; y: number | null}[] {
  const points: {x: number; y: number | null}[] = [];
  let previous = 0;
  for (const reading of [...readings].sort((a, b) => a.sampledAt - b.sampledAt)) {
    if (previous && reading.sampledAt - previous > 90_000) points.push({x: previous + 60_000, y: null});
    points.push({x: reading.sampledAt, y: reading.sensorOk ? reading.temperatureC : null}); previous = reading.sampledAt;
  }
  return points;
}
@Component({selector: 'app-chart', standalone: true, template: '<div class="chart-canvas" [class.dark]="theme === \'dark\'" [class.compact]="compact" [class.fill]="fill"><canvas #canvas role="img" aria-label="Biểu đồ nhiệt độ theo thời gian"></canvas></div>',
  host: {'[class.fill]': 'fill'},
  styles: ['.chart-canvas.dark{height:280px}.chart-canvas.dark.compact{height:240px}@media(min-width:2200px){.chart-canvas.dark,.chart-canvas.dark.compact{height:360px}}@media(max-width:600px){.chart-canvas.dark,.chart-canvas.dark.compact{height:240px}}:host(.fill){display:block;height:100%;min-height:0}.chart-canvas.dark.fill{height:100%;min-height:0}']})
export class TemperatureChart implements AfterViewInit, OnChanges, OnDestroy {
  @Input() readings: Measurement[] = [];
  @Input() theme: 'light' | 'dark' = 'light';
  @Input() color = '#168b78';
  @Input() threshold: number | null = null;
  @Input() compact = false;
  @Input() fill = false;
  @ViewChild('canvas') canvas!: ElementRef<HTMLCanvasElement>;
  private chart?: Chart<'line', {x: number; y: number | null}[]>;
  ngAfterViewInit() {
    this.chart = new Chart(this.canvas.nativeElement, {
      type: 'line', data: {datasets: [{label: 'Nhiệt độ °C', data: [], borderColor: '#168b78', backgroundColor: 'rgba(22,139,120,.08)', fill: true, pointRadius: context => context.dataIndex === context.dataset.data.length - 1 ? 3 : 0, pointHoverRadius: 5, borderWidth: 2, tension: .15, spanGaps: false}]},
      options: {responsive: true, maintainAspectRatio: false, parsing: false, animation: false,
        interaction: {intersect: false, mode: 'nearest'}, plugins: {legend: {display: false}, decimation: {enabled: true, algorithm: 'lttb', samples: 350}, tooltip: {callbacks: {
          title: items => new Date(items[0].parsed.x ?? 0).toLocaleString('vi-VN', {timeZone: 'Asia/Ho_Chi_Minh'}),
          label: item => `${item.datasetIndex === 0 ? 'Nhiệt độ' : 'Ngưỡng tham chiếu'}: ${chartTemperatureLabel(item.parsed.y, '°C')}`
        }}},
        scales: {x: {type: 'linear', grid: {display: false}, ticks: {maxTicksLimit: 6, color: '#89969a', callback: value => new Date(Number(value)).toLocaleTimeString('vi-VN', {hour: '2-digit', minute: '2-digit', timeZone: 'Asia/Ho_Chi_Minh'})}},
          y: {grace: '15%', grid: {color: '#edf1f0'}, ticks: {precision: 1, color: '#89969a', callback: value => chartTemperatureLabel(value)}}}}
    }); this.update();
  }
  ngOnChanges() { this.update(); }
  private update() {
    if (!this.chart) return;
    const dark = this.theme === 'dark', scale = dark ? Math.min(2, Math.max(1, window.innerWidth / 1920)) : 1;
    const points = chartPoints(this.readings), dataset = this.chart.data.datasets[0];
    dataset.data = points; dataset.borderColor = this.color; dataset.backgroundColor = dark ? this.color + '12' : 'rgba(22,139,120,.08)';
    this.chart.data.datasets.splice(1);
    if (this.threshold !== null && Number.isFinite(this.threshold) && points.length) this.chart.data.datasets.push({label: 'Ngưỡng tham chiếu °C',
      data: [{x: points[0].x, y: this.threshold}, {x: points[points.length - 1].x, y: this.threshold}], borderColor: dark ? '#d6b57b' : '#b58b49',
      borderDash: [5, 5], borderWidth: 1, pointRadius: 0, fill: false});
    for (const axis of ['x', 'y'] as const) {
      const options = this.chart.options.scales![axis]!;
      options.ticks = {...options.ticks, color: dark ? '#8fa5c1' : '#89969a', font: {size: 12 * scale, family: 'Consolas, monospace'}};
      options.grid = {...options.grid, color: dark ? '#29374a' : '#edf1f0'};
      options.border = {display: false};
    }
    this.chart.update('none');
  }
  ngOnDestroy() { this.chart?.destroy(); }
}
