import {Component, inject, OnDestroy, OnInit, signal} from '@angular/core';
import {DatePipe} from '@angular/common';
import {NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet} from '@angular/router';
import {Subscription} from 'rxjs';
import {MonitorDisplay} from './monitor-display';
import {MonitorIcon} from './monitor-icon';
import {Auth} from './auth';
import {Live} from './live';

@Component({selector: 'app-root', standalone: true, imports: [RouterOutlet, RouterLink, RouterLinkActive, DatePipe, MonitorIcon], template: `
  @if (auth.user() && !auth.user()!.mustChangePassword) {
    <div class="workspace" [class.monitor-workspace]="monitorRoute()" [class.monitor-wall]="monitorRoute() && display.wall()"><aside class="sidebar">
      <a class="brand" routerLink="/dashboard"><span class="brand-symbol">t<span>°</span></span><span>thermo<span class="brand-light">link</span><small>ESP32 MONITORING</small></span></a>
      <div class="nav-label">Không gian làm việc</div>
      <nav aria-label="Điều hướng chính"><a routerLink="/dashboard" routerLinkActive="selected" title="Tổng quan" aria-label="Tổng quan"><span class="nav-symbol"><app-monitor-icon name="grid"/></span><span class="nav-text">Tổng quan</span></a>
      @if (auth.user()!.role === 'ADMIN') {
        <div class="nav-group-label">Quản lý hệ thống</div>
        <a routerLink="/admin/devices" routerLinkActive="selected" title="Thiết bị ESP32" aria-label="Thiết bị ESP32"><span class="nav-symbol"><app-monitor-icon name="device"/></span><span class="nav-text">Thiết bị ESP32</span></a>
        <a routerLink="/admin/users" routerLinkActive="selected" title="Tài khoản & quyền" aria-label="Tài khoản & quyền"><span class="nav-symbol"><app-monitor-icon name="users"/></span><span class="nav-text">Tài khoản & quyền</span></a>
        <a routerLink="/admin/ble" routerLinkActive="selected" title="Cấu hình Bluetooth" aria-label="Cấu hình Bluetooth"><span class="nav-symbol"><app-monitor-icon name="bluetooth"/></span><span class="nav-text">Cấu hình Bluetooth</span></a>
        <a routerLink="/admin/alerts" routerLinkActive="selected" title="Cảnh báo & Telegram" aria-label="Cảnh báo & Telegram"><span class="nav-symbol"><app-monitor-icon name="bell"/></span><span class="nav-text">Cảnh báo & Telegram</span></a>
      }</nav>
      <div class="sidebar-bottom">
        <div class="local-note"><span class="status-dot" [class.offline]="!live.connected()"></span>{{live.connected() ? 'Đã kết nối máy chủ' : 'Đang kết nối lại…'}}</div>
        <details #accountMenu class="account-menu" (keydown.escape)="accountMenu.open = false; accountToggle.focus()">
          <summary #accountToggle aria-label="Tài khoản" title="Tài khoản"><span class="avatar">{{auth.user()!.username.slice(0, 1).toUpperCase()}}</span><span class="account-identity"><strong>{{auth.user()!.username}}</strong><small>{{auth.user()!.role === 'ADMIN' ? 'Quản trị viên' : 'Người xem'}}</small></span><app-monitor-icon name="chevron"/></summary>
          <div class="account-options"><a routerLink="/password" (click)="accountMenu.open = false"><app-monitor-icon name="lock"/>Đổi mật khẩu</a><button type="button" (click)="accountMenu.open = false; logout()"><app-monitor-icon name="logout"/>Đăng xuất</button></div>
        </details>
      </div>
    </aside><div class="workspace-main"><header class="topbar"><span class="breadcrumb"><a routerLink="/dashboard">ThermoLink</a><span>/</span>{{sectionTitle()}}</span><div class="topbar-right"><span class="live-chip" [class.disconnected]="!live.connected()"><span class="status-dot" [class.offline]="!live.connected()"></span>{{live.connected() ? 'Đã kết nối' : 'Đang kết nối lại'}}</span><span class="date-header">{{live.now() | date:'dd/MM/yyyy':'+0700'}}</span></div></header>
    <main class="page"><router-outlet/></main><footer>ThermoLink <span>·</span> Dữ liệu trực tiếp từ thiết bị của bạn <span class="footer-right">Giờ Việt Nam · UTC+7</span></footer></div></div>
  } @else { <router-outlet/> }
`})
export class AppRoot implements OnInit, OnDestroy {
  auth = inject(Auth); live = inject(Live); private router = inject(Router);
  display = inject(MonitorDisplay); monitorRoute = signal(this.router.url.split('?')[0] === '/dashboard');
  sectionTitle = signal('Không gian giám sát');
  private updateLocation(url: string) {
    const path = url.split('?')[0]; this.monitorRoute.set(path === '/dashboard');
    this.sectionTitle.set(path.startsWith('/devices/') ? 'Chi tiết thiết bị' : ({'/dashboard': 'Tổng quan', '/admin/devices': 'Thiết bị ESP32', '/admin/users': 'Tài khoản & quyền', '/admin/ble': 'Cấu hình Bluetooth', '/admin/alerts': 'Cảnh báo & Telegram', '/password': 'Bảo vệ tài khoản'} as Record<string,string>)[path] ?? 'Không gian giám sát');
  }
  private navigation = new Subscription();
  private timer?: ReturnType<typeof setInterval>;
  ngOnInit() {
    this.updateLocation(this.router.url);
    this.navigation.add(this.router.events.subscribe(event => { if (event instanceof NavigationEnd) this.updateLocation(event.urlAfterRedirects); }));
    this.timer = setInterval(() => { if (this.auth.user() && !this.auth.user()!.mustChangePassword) this.live.start(); else this.live.stop(); }, 500);
  }
  async logout() { this.live.stop(); try { await this.auth.logout(); } finally { await this.router.navigateByUrl('/login'); } }
  ngOnDestroy() { clearInterval(this.timer); this.navigation.unsubscribe(); this.live.stop(); }
}
