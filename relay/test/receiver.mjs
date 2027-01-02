import assert from 'node:assert/strict';
import { b64urlDecode as b, b64urlEncode } from '../src/webpush.js';

const subtle = globalThis.crypto.subtle;

export const cat = (...p) => { const o = new Uint8Array(p.reduce((n, x) => n + x.length, 0)); let i = 0; for (const x of p) { o.set(x, i); i += x.length; } return o; };

export function jwk(publicB64, privateB64, extra = {}) {
  const pub = b(publicB64);
  return { kty: 'EC', crv: 'P-256', x: b64urlEncode(pub.slice(1, 33)), y: b64urlEncode(pub.slice(33)), ...(privateB64 ? { d: privateB64 } : {}), ...extra };
}

/** A receiver's side of RFC 8291, to open what the relay sends. */
export async function decrypt(message, uaPublicB64, uaPrivateB64, authB64) {
  const salt = message.slice(0, 16);
  const asPublic = message.slice(21, 86);
  const uaPrivate = await subtle.importKey('jwk', jwk(uaPublicB64, uaPrivateB64), { name: 'ECDH', namedCurve: 'P-256' }, false, ['deriveBits']);
  const asKey = await subtle.importKey('raw', asPublic, { name: 'ECDH', namedCurve: 'P-256' }, false, []);
  const secret = new Uint8Array(await subtle.deriveBits({ name: 'ECDH', public: asKey }, uaPrivate, 256));
  const hmac = async (k, d) => new Uint8Array(await subtle.sign('HMAC', await subtle.importKey('raw', k, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']), d));
  const hkdf = async (s, ikm, info, n) => (await hmac(await hmac(s, ikm), cat(info, new Uint8Array([1])))).slice(0, n);
  const te = new TextEncoder();
  const ikm = await hkdf(b(authB64), secret, cat(te.encode('WebPush: info\0'), b(uaPublicB64), asPublic), 32);
  const cek = await hkdf(salt, ikm, te.encode('Content-Encoding: aes128gcm\0'), 16);
  const nonce = await hkdf(salt, ikm, te.encode('Content-Encoding: nonce\0'), 12);
  const key = await subtle.importKey('raw', cek, 'AES-GCM', false, ['decrypt']);
  const padded = new Uint8Array(await subtle.decrypt({ name: 'AES-GCM', iv: nonce }, key, message.slice(86)));
  let end = padded.length - 1;
  while (padded[end] === 0) end--;
  assert.equal(padded[end], 2, 'padding delimiter');
  return padded.slice(0, end);
}
