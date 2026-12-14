import {Component, inject, signal} from '@angular/core';
import {FormsModule} from '@angular/forms';
import {Router, RouterLink} from '@angular/router';
import {MatButtonModule} from '@angular/material/button';
import {MatFormFieldModule} from '@angular/material/form-field';
import {MatInputModule} from '@angular/material/input';
import {Auth} from './auth';
import {Api} from './api';
import {errorText} from './models';
import {MonitorIcon} from './monitor-icon';

@Component({standalone: true, imports: [FormsModule, MatButtonModule, MatFormFieldModule, MatInputModule, MonitorIcon], templateUrl: './login.html'})
export class Login {
  private auth = inject(Auth); private router = inject(Router);
  username = ''; password = ''; busy = signal(false); error = signal('');
  async submit() {
    if (this.busy() || !this.username.trim() || !this.password) return;
    this.busy.set(true); this.error.set('');
    try { await this.auth.login(this.username, this.password); this.password = ''; await this.router.navigateByUrl(this.auth.user()!.mustChangePassword ? '/password' : '/dashboard'); }
    catch (e) { this.error.set(errorText(e)); } finally { this.busy.set(false); }
  }
}

@Component({standalone: true, imports: [FormsModule, MatButtonModule, MatFormFieldModule, MatInputModule, RouterLink, MonitorIcon], templateUrl: './password.html'})
export class Password {
  auth = inject(Auth); private api = inject(Api); private router = inject(Router);
  current = ''; next = ''; confirm = ''; busy = signal(false); error = signal('');
  async submit() {
    if (this.busy() || !this.current || this.next.length < 12 || this.next !== this.confirm) return;
    this.busy.set(true); this.error.set('');
    try { await this.api.password(this.current, this.next); this.auth.clear(); await this.router.navigateByUrl('/login'); }
    catch (e) { this.error.set(errorText(e)); } finally { this.busy.set(false); }
  }
}
