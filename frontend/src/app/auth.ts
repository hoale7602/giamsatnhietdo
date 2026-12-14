import {inject, Injectable, signal} from '@angular/core';
import {CanActivateFn, Router} from '@angular/router';
import {Api} from './api';
import {User} from './models';

@Injectable({providedIn: 'root'})
export class Auth {
  private api = inject(Api);
  user = signal<User | null>(null);
  private restoring: Promise<void> | null = null;
  restore() {
    return this.restoring ??= this.api.me().then(user => { this.user.set(user); }).catch(() => { this.user.set(null); });
  }
  async login(username: string, password: string) { this.user.set(await this.api.login(username.trim(), password)); }
  async logout() {
    try { await this.api.logout(); } finally { this.user.set(null); this.restoring = null; }
  }
  clear() { this.user.set(null); this.restoring = null; }
}
export const authenticated: CanActivateFn = async route => {
  const auth = inject(Auth), router = inject(Router);
  await auth.restore();
  const user = auth.user();
  if (!user) return router.parseUrl('/login');
  if (user.mustChangePassword) return router.parseUrl('/password');
  if (route.data['admin'] && user.role !== 'ADMIN') return router.parseUrl('/dashboard');
  return true;
};
export const signedIn: CanActivateFn = async () => {
  const auth = inject(Auth), router = inject(Router);
  await auth.restore(); return auth.user() ? true : router.parseUrl('/login');
};
