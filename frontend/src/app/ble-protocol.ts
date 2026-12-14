// Espressif protocomm Security 1: session.proto/sec1.proto (ESP-IDF v5.5).
// Uses browser Web Crypto; private keys and PoP are never sent to the backend.
export type Bytes = Uint8Array<ArrayBuffer>;
export const utf8 = (value: string): Bytes => new TextEncoder().encode(value);
export function concat(...parts: Bytes[]): Bytes {
  const out = new Uint8Array(parts.reduce((sum, p) => sum + p.length, 0));
  let offset = 0; for (const p of parts) { out.set(p, offset); offset += p.length; } return out;
}
function varint(value: number): Bytes {
  if (!Number.isSafeInteger(value) || value < 0 || value > 0xffffffff) throw new Error('Giá trị giao thức không hợp lệ.');
  const bytes: number[] = []; do { const b = value & 127; value = Math.floor(value / 128); bytes.push(b | (value ? 128 : 0)); } while (value);
  return new Uint8Array(bytes);
}
export const protoNumber = (field: number, value: number): Bytes => concat(varint(field * 8), varint(value));
export const protoBytes = (field: number, value: Bytes): Bytes => concat(varint(field * 8 + 2), varint(value.length), value);
export function parseProto(data: Bytes): Map<number, number | Bytes> {
  if (data.length > 65_536) throw new Error('Phản hồi ESP quá dài.');
  let at = 0;
  const read = () => {
    let n = 0, shift = 0;
    while (at < data.length && shift < 35) { const b = data[at++]; n += (b & 127) * 2 ** shift; if (!(b & 128)) { if (n > 0xffffffff) break; return n; } shift += 7; }
    throw new Error('Phản hồi ESP bị thiếu hoặc sai định dạng.');
  };
  const fields = new Map<number, number | Bytes>();
  while (at < data.length) {
    const tag = read(), field = Math.floor(tag / 8), wire = tag & 7;
    if (!field || fields.has(field)) throw new Error('Phản hồi ESP có trường không hợp lệ.');
    if (wire === 0) fields.set(field, read());
    else if (wire === 2) { const length = read(); if (at + length > data.length) throw new Error('Phản hồi ESP bị thiếu dữ liệu.'); fields.set(field, data.slice(at, at + length)); at += length; }
    else if (wire === 1 || wire === 5) { at += wire === 1 ? 8 : 4; if (at > data.length) throw new Error('Phản hồi ESP bị thiếu dữ liệu.'); }
    else throw new Error('Kiểu dữ liệu ESP không được hỗ trợ.');
  }
  return fields;
}
export function numberField(fields: Map<number, number | Bytes>, id: number): number {
  const value = fields.get(id); if (value === undefined) return 0;
  if (typeof value !== 'number') throw new Error('Phản hồi ESP sai kiểu dữ liệu.'); return value;
}
export function bytesField(fields: Map<number, number | Bytes>, id: number): Bytes {
  const value = fields.get(id); if (!(value instanceof Uint8Array)) throw new Error('Thiếu dữ liệu xác thực ESP.'); return value;
}

/** One continuous AES-CTR stream shared by request/response, including partial blocks. */
export class CtrStream {
  private offset = 0;
  constructor(private key: CryptoKey, private iv: Bytes) { if (iv.length !== 16) throw new Error('IV không hợp lệ.'); }
  async crypt(data: Bytes): Promise<Bytes> {
    const counter = this.iv.slice(); let carry = BigInt(Math.floor(this.offset / 16));
    for (let i = 15; i >= 0; i--) { carry += BigInt(counter[i]); counter[i] = Number(carry & 255n); carry >>= 8n; }
    const prefix = this.offset % 16, padded = new Uint8Array(prefix + data.length); padded.set(data, prefix);
    const out = await crypto.subtle.encrypt({name: 'AES-CTR', counter, length: 128}, this.key, padded);
    this.offset += data.length; return new Uint8Array(out).slice(prefix);
  }
}
function session(msg: number, payloadField: number, payload: Bytes): Bytes {
  return concat(protoNumber(2, 1), protoBytes(11, concat(protoNumber(1, msg), protoBytes(payloadField, payload))));
}
function response(data: Bytes, msg: number, field: number) {
  const envelope = parseProto(data); if (numberField(envelope, 2) !== 1) throw new Error('ESP không hỗ trợ Security 1.');
  const payload = parseProto(bytesField(envelope, 11)); if (numberField(payload, 1) !== msg) throw new Error('Phản hồi xác thực ESP không hợp lệ.');
  const value = parseProto(bytesField(payload, field)); if (numberField(value, 1) !== 0) throw new Error('ESP từ chối xác thực. Kiểm tra mã PoP.'); return value;
}
export async function establishSecurity1(exchange: (bytes: Bytes) => Promise<Bytes>, pop: string): Promise<CtrStream> {
  if (!/^[0-9A-F]{8}$/.test(pop)) throw new Error('Nhập đúng mã PoP 8 ký tự viết hoa trên OLED.');
  let pair: CryptoKeyPair;
  try { pair = await crypto.subtle.generateKey({name: 'X25519'}, false, ['deriveBits']) as CryptoKeyPair; }
  catch { throw new Error('Trình duyệt chưa hỗ trợ X25519. Hãy cập nhật Chrome/Edge.'); }
  const publicKey = new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey));
  const first = response(await exchange(session(0, 20, protoBytes(1, publicKey))), 1, 21);
  const peerBytes = bytesField(first, 2), iv = bytesField(first, 3);
  if (peerBytes.length !== 32 || iv.length !== 16) throw new Error('Khóa xác thực ESP không hợp lệ.');
  const peer = await crypto.subtle.importKey('raw', peerBytes, {name: 'X25519'}, false, []);
  const shared = new Uint8Array(await crypto.subtle.deriveBits({name: 'X25519', public: peer}, pair.privateKey, 256));
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', utf8(pop)));
  for (let i = 0; i < shared.length; i++) shared[i] ^= digest[i];
  const key = await crypto.subtle.importKey('raw', shared, 'AES-CTR', false, ['encrypt']); shared.fill(0);
  const stream = new CtrStream(key, iv);
  const second = response(await exchange(session(2, 22, protoBytes(2, await stream.crypt(peerBytes)))), 3, 23);
  const verification = bytesField(second, 3); if (verification.length !== 32) throw new Error('Xác thực ESP thất bại.');
  const proof = await stream.crypt(verification);
  let difference = 0; for (let i = 0; i < 32; i++) difference |= proof[i] ^ publicKey[i];
  if (difference) throw new Error('Mã PoP không đúng hoặc không xác thực được ESP.');
  return stream;
}
export function validateLanApi(input: string): string {
  const value = input.trim().replace(/\/$/, '');
  const match = /^https?:\/\/(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?::([0-9]{1,5}))?$/.exec(value);
  if (!match) throw new Error('Nhập API dạng https://192.168.1.20:8443, không kèm đường dẫn.');
  const [a,b,c,d] = match.slice(1,5).map(Number), port = match[5] ? Number(match[5]) : 80;
  if ([a,b,c,d].some(v => v > 255) || !(a === 10 || a === 192 && b === 168 || a === 172 && b >= 16 && b <= 31) || port < 1 || port > 65535)
    throw new Error('API cần dùng địa chỉ IPv4 trong mạng LAN và cổng hợp lệ.');
  return value;
}
