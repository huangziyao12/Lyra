'use strict';
// 网易云 weapi 参数加密：AES-128-CBC 两次 + 无填充 RSA（BigInt modPow）
const crypto = require('crypto');

const IV = '0102030405060708';
const PRESET_KEY = '0CoJUm6Qyw8W8jud';
const PUB_KEY = '010001';
const MODULUS =
  '00e0b509f6259df8642dbc35662901477df22677ec152b5ff68ace615bb7b725152b3ab17a876aea8a5aa76d2e417629ec4ee341f56135fccf695280104e0312ecbda92557c93870114af6c9d05c4f7f0c3685b7a46bee255932575cce10b424d813cfe4875d3e82047b97ddef52741d546b8e289dc6935b3ece0462db0a22b8e7';
const CHARS = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789';

function aes(text, key) {
  const cipher = crypto.createCipheriv('aes-128-cbc', Buffer.from(key, 'utf8'), Buffer.from(IV, 'utf8'));
  return Buffer.concat([cipher.update(text, 'utf8'), cipher.final()]).toString('base64');
}

function modPow(base, exp, mod) {
  let result = 1n;
  base %= mod;
  while (exp > 0n) {
    if (exp & 1n) result = (result * base) % mod;
    exp >>= 1n;
    base = (base * base) % mod;
  }
  return result;
}

function rsa(text) {
  const bytes = Buffer.from(text, 'utf8');
  const reversed = Buffer.from(bytes).reverse();
  const value = BigInt('0x' + (reversed.toString('hex') || '0'));
  const mod = BigInt('0x' + MODULUS);
  const exp = BigInt('0x' + PUB_KEY);
  return modPow(value, exp, mod).toString(16).padStart(256, '0');
}

function randomKey() {
  const bytes = crypto.randomBytes(16);
  let out = '';
  for (let i = 0; i < 16; i++) out += CHARS[bytes[i] % CHARS.length];
  return out;
}

function weapi(obj) {
  const text = JSON.stringify(obj);
  const key = randomKey();
  const params = aes(aes(text, PRESET_KEY), key);
  return { params, encSecKey: rsa(key) };
}

function md5(text) {
  return crypto.createHash('md5').update(text, 'utf8').digest('hex');
}

// 匿名登录用：username = base64(deviceId + ' ' + base64(md5(xor(deviceId, key))))
function anonymousUsername(deviceId) {
  const key = '3go8&$8*3*3h0k(2)2';
  let xored = '';
  for (let i = 0; i < deviceId.length; i++) {
    xored += String.fromCharCode(deviceId.charCodeAt(i) ^ key.charCodeAt(i % key.length));
  }
  const hash = crypto.createHash('md5').update(xored, 'utf8').digest('base64');
  return Buffer.from(deviceId + ' ' + hash, 'utf8').toString('base64');
}

module.exports = { weapi, md5, anonymousUsername };