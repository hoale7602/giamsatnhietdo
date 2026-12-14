import {Component, computed, inject, OnInit, signal} from '@angular/core';
import {FormsModule} from '@angular/forms';
import {MatButtonModule} from '@angular/material/button';
import {MatCheckboxModule} from '@angular/material/checkbox';
import {MatFormFieldModule} from '@angular/material/form-field';
import {MatInputModule} from '@angular/material/input';
import {MatSelectModule} from '@angular/material/select';
import {MonitorIcon} from './monitor-icon';
import {Api} from './api';
import {Device, User, errorText} from './models';

@Component({standalone: true, imports: [FormsModule, MatButtonModule, MatCheckboxModule, MatFormFieldModule, MatInputModule, MatSelectModule, MonitorIcon], templateUrl: './admin-users.html'})
export class AdminUsers implements OnInit {
  private api = inject(Api);
  users = signal<User[]>([]); devices = signal<Device[]>([]); creating = signal(false); editing = signal<User | null>(null); resetting = signal<User | null>(null);
  error = signal(''); message = signal(''); busy = signal(false); selected = new Set<string>(); username = ''; password = ''; resetPassword = '';
  search = signal(''); filter = signal('ALL');
  activeCount = computed(() => this.users().filter(u => u.enabled).length);
  viewerCount = computed(() => this.users().filter(u => u.role === 'VIEWER').length);
  visibleUsers = computed(() => this.users().filter(u => u.username.toLocaleLowerCase('vi').includes(this.search().trim().toLocaleLowerCase('vi'))
    && (this.filter() === 'ALL' || (this.filter() === 'ACTIVE' ? u.enabled : !u.enabled))));
  ngOnInit() { void this.load(); }
  async load() { try { this.users.set(await this.api.users()); this.devices.set((await this.api.devices()).filter(d => d.status === 'APPROVED')); } catch (e) { this.error.set(errorText(e)); } }
  private async action(fn: () => Promise<unknown>, success: string) {
    if (this.busy()) return;
    this.error.set(''); this.message.set(''); this.busy.set(true);
    try { await fn(); this.message.set(success); await this.load(); } catch (e) { this.error.set(errorText(e)); } finally { this.busy.set(false); }
  }
  create() { return this.action(async () => { await this.api.createUser(this.username, this.password); this.password = ''; this.username = ''; this.creating.set(false); }, 'Đã tạo tài khoản. Hãy cấp quyền xem thiết bị.'); }
  openCreate() { this.closeEditor(); this.creating.set(true); this.focusEditor(); }
  edit(user: User) { this.closeEditor(); this.selected = new Set(user.deviceIds); this.editing.set(user); this.focusEditor(); }
  openReset(user: User) { this.closeEditor(); this.resetting.set(user); this.focusEditor(); }
  closeEditor() { this.creating.set(false); this.editing.set(null); this.resetting.set(null); this.password = ''; this.resetPassword = ''; }
  private focusEditor() { requestAnimationFrame(() => document.getElementById('user-editor')?.scrollIntoView?.({behavior:'smooth', block:'center'})); }
  select(id: string, checked: boolean) { if (checked) this.selected.add(id); else this.selected.delete(id); }
  saveGrants() { return this.action(async () => { await this.api.grants(this.editing()!.id, [...this.selected]); this.editing.set(null); }, 'Đã cập nhật quyền truy cập.'); }
  toggle(user: User) { return this.action(() => this.api.enabled(user.id, !user.enabled), user.enabled ? 'Đã khóa tài khoản và kết thúc các phiên đăng nhập.' : 'Đã mở khóa tài khoản.'); }
  reset() { return this.action(async () => { await this.api.resetPassword(this.resetting()!.id, this.resetPassword); this.resetPassword = ''; this.resetting.set(null); }, 'Đã đặt mật khẩu tạm và kết thúc các phiên đăng nhập cũ.'); }
}
