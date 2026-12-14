import {Component, Input} from '@angular/core';

const paths: Record<string, string> = {
  chevron: 'm6 9 6 6 6-6',
  plus: 'M12 5v14 M5 12h14',
  back: 'M19 12H5 M11 6l-6 6 6 6',
  external: 'M14 3h7v7 M21 3l-12 12 M10 3H3v18h18v-7',
  grid: 'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z',
  thermometer: 'M9 14.8V5a3 3 0 0 1 6 0v9.8a5 5 0 1 1-6 0Z M12 9v8 M10 18a2 2 0 1 0 4 0 2 2 0 0 0-4 0 M17 5h3 M17 9h2',
  device: 'M5 4h14v16H5z M9 8h6 M9 12h6 M9 16h2 M2 8h3 M2 16h3 M19 8h3 M19 16h3',
  wifi: 'M2 8a16 16 0 0 1 20 0 M5 12a11 11 0 0 1 14 0 M8.5 15.5a5.5 5.5 0 0 1 7 0 M12 19h.01',
  alert: 'm10.3 3.9-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.7-3.1l-8-14a2 2 0 0 0-3.4 0Z M12 9v4 M12 17h.01',
  bell: 'M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9 M10 21h4',
  expand: 'M8 3H3v5 M16 3h5v5 M21 16v5h-5 M8 21H3v-5',
  minimize: 'M3 8h5V3 M21 8h-5V3 M16 21v-5h5 M3 16h5v5',
  screen: 'M3 3h18v14H3z M8 21h8 M12 17v4',
  trend: 'm3 17 6-6 4 4 8-10 M15 5h6v6',
  arrow: 'M5 12h14 M13 6l6 6-6 6',
  logout: 'M9 5H4v14h5 M9 12h12 M16 7l5 5-5 5',
  shield: 'M12 3 3 7v5c0 5 6 8 9 10 3-2 9-5 9-10V7Z M8 12l3 3 5-6',
  bluetooth: 'M7 7l10 10-5 5V2l5 5L7 17',
  lock: 'M5 10h14v11H5z M8 10V6a4 4 0 0 1 8 0v4 M12 14v3',
  clock: 'M12 8v5l3 2 M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0',
  check: 'm5 12 4 4L19 6',
  refresh: 'M20 7v5h-5 M4 17v-5h5 M6.1 5.5a8 8 0 0 1 13 2 M4.9 16.5a8 8 0 0 0 13 2',
  play: 'm8 4 12 8-12 8Z',
  pause: 'M7 4h3v16H7z M14 4h3v16h-3z',
  settings: 'M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8 M9 2h6l1 3 3 1 3 3v6l-3 1-1 3-3 3H9l-1-3-3-1-3-3V9l3-1 1-3Z',
  server: 'M3 3h18v7H3z M3 14h18v7H3z M7 6.5h.01 M7 17.5h.01 M11 6.5h6 M11 17.5h6',
  users: 'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2 M13 3a4 4 0 0 1 0 8 M22 21v-2a4 4 0 0 0-3-3.9 M13 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0',
};
@Component({selector: 'app-monitor-icon', standalone: true, template: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path [attr.d]="path"/></svg>', styles: [':host{display:inline-flex;width:var(--icon-size,18px);height:var(--icon-size,18px);flex-shrink:0}svg{width:100%;height:100%}']})
export class MonitorIcon { @Input() name = 'grid'; get path() { return paths[this.name] ?? paths['grid']; } }
