import {bootstrapApplication} from '@angular/platform-browser';
import {provideHttpClient} from '@angular/common/http';
import {provideRouter} from '@angular/router';
import {AppRoot} from './app/shell';
import {authenticated, signedIn} from './app/auth';

bootstrapApplication(AppRoot, {providers: [provideHttpClient(), provideRouter([
  {path: 'login', loadComponent: () => import('./app/login').then(m => m.Login)},
  {path: 'password', canActivate: [signedIn], loadComponent: () => import('./app/login').then(m => m.Password)},
  {path: 'dashboard', canActivate: [authenticated], loadComponent: () => import('./app/monitor-dashboard').then(m => m.MonitorDashboard)},
  {path: 'devices/:id', canActivate: [authenticated], loadComponent: () => import('./app/dashboard').then(m => m.Dashboard)},
  {path: 'admin/users', canActivate: [authenticated], data: {admin: true}, loadComponent: () => import('./app/admin-users').then(m => m.AdminUsers)},
  {path: 'admin/devices', canActivate: [authenticated], data: {admin: true}, loadComponent: () => import('./app/admin-devices').then(m => m.AdminDevices)},
  {path: 'admin/ble', canActivate: [authenticated], data: {admin: true}, loadComponent: () => import('./app/ble-setup').then(m => m.BleSetup)},
  {path: 'admin/alerts', canActivate: [authenticated], data: {admin: true}, loadComponent: () => import('./app/admin-alerts').then(m => m.AdminAlerts)},
  {path: '', pathMatch: 'full', redirectTo: 'dashboard'}, {path: '**', redirectTo: 'dashboard'}
])]}).catch(error => console.error('Không thể khởi động giao diện', error));
