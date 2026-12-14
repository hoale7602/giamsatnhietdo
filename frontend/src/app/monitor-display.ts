import {Injectable, signal} from '@angular/core';

@Injectable({providedIn: 'root'})
export class MonitorDisplay {
  wall = signal(false);
}
