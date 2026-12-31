'use strict';
// 持久化配置：userData/lyra-data.json
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { app } = require('electron');

let dataFile = null;
let data = null;

function defaults() {
  return {
    cookie: '',
    deviceCookie: '',
    nmtid: '',
    profile: null,
    settings: {
      quality: 'exhigh',
      theme: 'dark',
      downloadDir: '',
      playMode: 'list',
      volume: 0.8,
      defaultPlaylist: 'liked',
      autoCheckUpdate: true,
      updateMirror: true,
      desktopLyrics: true,
      desktopLyricsLocked: false,
      desktopLyricsFontSize: 'md',
      desktopLyricsOpacity: 0.92,
      globalShortcuts: true,
    },
    likedIds: [],
    likedSongs: {},
    history: [],
    downloads: [],
    searchHistory: [],
    playlistProgress: {},
  };
}

function load() {
  if (data) return data;
  dataFile = path.join(app.getPath('userData'), 'lyra-data.json');
  let raw = null;
  try {
    raw = JSON.parse(fs.readFileSync(dataFile, 'utf8'));
  } catch (_) {
    raw = null;
  }
  data = Object.assign(defaults(), raw || {});
  data.settings = Object.assign(defaults().settings, (raw && raw.settings) || {});
  return data;
}

let saveTimer = null;
function save(immediate) {
  if (!data) return;
  const write = () => {
    try {
      fs.mkdirSync(path.dirname(dataFile), { recursive: true });
      fs.writeFileSync(dataFile, JSON.stringify(data, null, 2), 'utf8');
    } catch (e) {
      console.error('[store] save failed', e);
    }
  };
  if (immediate) {
    clearTimeout(saveTimer);
    write();
    return;
  }
  clearTimeout(saveTimer);
  saveTimer = setTimeout(write, 300);
}

function flush() {
  save(true);
}

function get() {
  return load();
}

function hex(n, upper = false) {
  const b = crypto.randomBytes(n).toString('hex');
  return upper ? b.toUpperCase() : b;
}

// 生成安卓端同款的 PC 设备身份 Cookie
function baseCookie() {
  const d = load();
  if (d.deviceCookie && d.deviceCookie.includes('%2C')) return d.deviceCookie;
  const nuid = hex(32);
  const chars = 'abcdefghijklmnopqrstuvwxyz';
  let wnm = '';
  for (let i = 0; i < 6; i++) wnm += chars[crypto.randomInt(chars.length)];
  wnm += '.' + Date.now() + '.01.0';
  d.deviceCookie =
    'os=pc; appver=3.1.17.204416; ' +
    'osver=Microsoft-Windows-10-Professional-build-19045-64bit; ' +
    'channel=netease; __remember_me=true; ntes_kaola_ad=1; ' +
    `_ntes_nuid=${nuid}; _ntes_nnid=${nuid}%2C${Date.now()}; ` +
    `WNMCID=${wnm}; WEVNSM=1.0.0; deviceId=${hex(26, true)}; ` +
    `NMTID=00O${hex(19)}`;
  if (!d.nmtid) d.nmtid = '00O' + hex(19);
  save();
  return d.deviceCookie;
}

function deviceId() {
  const m = baseCookie().match(/deviceId=([^;]+)/);
  return m ? m[1] : '';
}

function parseCookie(str) {
  const map = {};
  for (const part of (str || '').split(';')) {
    const p = part.trim();
    const i = p.indexOf('=');
    if (i > 0) map[p.slice(0, i).trim()] = p.slice(i + 1).trim();
  }
  return map;
}

// 请求头 Cookie：设备 Cookie + 登录 Cookie，强制 os=pc / appver / channel
function cookieHeader(extra) {
  const d = load();
  const map = Object.assign(parseCookie(baseCookie()), parseCookie(d.cookie));
  if (extra) Object.assign(map, parseCookie(extra));
  map.os = 'pc';
  map.appver = '3.1.17.204416';
  map.channel = 'netease';
  if (!map.NMTID) {
    if (!d.nmtid) d.nmtid = '00O' + hex(19);
    map.NMTID = d.nmtid;
  }
  return Object.entries(map).map(([k, v]) => `${k}=${v}`).join('; ');
}

function cookieValue(name) {
  const d = load();
  return parseCookie(d.cookie)[name] || '';
}

function mergeCookies(setCookies) {
  if (!setCookies || !setCookies.length) return;
  const d = load();
  const map = parseCookie(d.cookie);
  for (const raw of setCookies) {
    const first = raw.split(';')[0].trim();
    const i = first.indexOf('=');
    if (i <= 0) continue;
    const name = first.slice(0, i).trim();
    const value = first.slice(i + 1).trim();
    if (!name) continue;
    if (!value || value.toLowerCase() === 'deleted') delete map[name];
    else map[name] = value;
  }
  d.cookie = Object.entries(map).map(([k, v]) => `${k}=${v}`).join('; ');
  save();
}

function isLoggedIn() {
  return !!cookieValue('MUSIC_U');
}

function logout() {
  const d = load();
  d.cookie = '';
  d.profile = null;
  save(true);
}

function downloadDir() {
  const d = load();
  if (d.settings.downloadDir) return d.settings.downloadDir;
  return path.join(app.getPath('downloads'), 'Lyra');
}

module.exports = {
  get, save, flush, baseCookie, deviceId, cookieHeader, cookieValue, mergeCookies,
  isLoggedIn, logout, parseCookie, downloadDir, defaults,
};