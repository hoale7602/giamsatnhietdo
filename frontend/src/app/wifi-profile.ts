import {utf8} from './ble-protocol';

export type WifiType = 'personal' | 'peap';
export interface EnterpriseInput { ssid: string; username: string; password: string; identity: string; domain: string; }
export interface EnterpriseProfile extends EnterpriseInput { type: 'peap'; phase2: 'MSCHAPV2'; caMode: 'system'; unixTime: number; }
export const DEFAULT_RADIUS_DOMAIN = 'radius.tpcduyenhai.com.vn';

export function enterpriseProfile(input: EnterpriseInput, unixTime = Math.floor(Date.now() / 1000)): EnterpriseProfile {
  const username = input.username.trim(), identity = input.identity.trim(), domain = input.domain.trim().toLowerCase();
  for (const value of [input.ssid, username, input.password, identity, domain]) if (value.includes('\0')) throw new Error('Thông tin Wi-Fi không được chứa ký tự NUL.');
  if (!input.ssid || utf8(input.ssid).length > 32) throw new Error('Tên Wi-Fi cần từ 1 đến 32 byte UTF-8.');
  if (!username || utf8(username).length > 127) throw new Error('Tài khoản Enterprise cần từ 1 đến 127 byte UTF-8.');
  if (!input.password || utf8(input.password).length > 127) throw new Error('Mật khẩu Enterprise cần từ 1 đến 127 byte UTF-8.');
  if (utf8(identity).length > 127) throw new Error('Identity tối đa 127 byte UTF-8.');
  const label = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;
  if (!domain || domain.length > 253 || domain.split('.').some(part => !label.test(part)))
    throw new Error('Nhập tên miền máy chủ xác thực, ví dụ radius.tpcduyenhai.com.vn, không có http:// hoặc đường dẫn.');
  if (!Number.isInteger(unixTime) || unixTime < 1704067200 || unixTime > 4102444800) throw new Error('Đồng hồ máy tính không hợp lệ. Chỉnh ngày giờ trước khi cấu hình Enterprise.');
  const profile: EnterpriseProfile = {type: 'peap', phase2: 'MSCHAPV2', caMode: 'system', ssid: input.ssid, username, password: input.password, identity, domain, unixTime};
  if (utf8(JSON.stringify(profile)).length > 2048) throw new Error('Cấu hình Enterprise quá dài.');
  return profile;
}
export function base64Chunk(bytes: Uint8Array): string { return btoa(String.fromCharCode(...bytes)); }
