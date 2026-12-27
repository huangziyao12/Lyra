'use strict';
// 网易云音乐接口封装（迁移自 Android 版 NeteaseApi.kt / Models.kt / Crypto.kt）
const store = require('./store');
const { weapi, md5, anonymousUsername } = require('./crypto');

const BASE = 'https://music.163.com';
const UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36';

class ApiError extends Error {
  constructor(message, code) {
    super(message);
    this.name = 'ApiError';
    this.code = code || 0;
  }
}

/* ------------------------------ HTTP 基础 ------------------------------ */

function encode(v) {
  return encodeURIComponent(String(v)).replace(/\+/g, '%20');
}

function buildQuery(params) {
  return Object.entries(params || {})
    .filter(([, v]) => v !== undefined && v !== null)
    .map(([k, v]) => `${encode(k)}=${encode(v)}`)
    .join('&');
}

async function request(url, method = 'GET', opts = {}) {
  const headers = {
    'User-Agent': UA,
    Referer: 'https://music.163.com/',
    Accept: 'application/json, text/plain, */*',
    'Accept-Language': 'zh-CN,zh;q=0.9',
    Cookie: store.cookieHeader(opts.extraCookie),
  };
  if (opts.contentType) headers['Content-Type'] = opts.contentType;
  let res;
  try {
    res = await fetch(url, {
      method,
      headers,
      body: opts.body,
      redirect: 'follow',
      signal: AbortSignal.timeout(opts.timeout || 20000),
    });
  } catch (e) {
    throw new ApiError(e && e.name === 'TimeoutError' ? '网络超时，请稍后再试' : '网络连接失败，请检查网络');
  }
  const setCookies = typeof res.headers.getSetCookie === 'function' ? res.headers.getSetCookie() : [];
  store.mergeCookies(setCookies);
  const text = await res.text();
  if (!res.ok) {
    let msg = '';
    let jsonCode = 0;
    try {
      const obj = JSON.parse(text);
      msg = obj.message || obj.msg || (obj.data && obj.data.blockText) || '';
      jsonCode = obj.code || 0;
    } catch (_) { /* ignore */ }
    if (jsonCode === -462) throw new ApiError('需要安全验证，请完成验证后重试', -462);
    throw new ApiError(msg || `服务器返回 HTTP ${res.status}`, res.status);
  }
  return text;
}

const cache = new Map();
const CACHE_MAX = 400;

function cacheKey(url) {
  const d = store.get();
  const c = md5(d.cookie || '');
  return c + '|' + url;
}

function cacheTtl(url) {
  if (url.includes('/song/lyric') || url.includes('/song/chorus')) return 6 * 3600 * 1000;
  if (url.includes('/song/enhance/player/url')) return 5 * 60 * 1000;
  if (url.includes('/api/user/playlist') || url.includes('/nuser/account/get')) return 30 * 1000;
  return 10 * 60 * 1000;
}

function cacheGet(key) {
  const hit = cache.get(key);
  if (!hit) return null;
  if (Date.now() > hit.expire) {
    cache.delete(key);
    return null;
  }
  return hit.value;
}

function cachePut(key, value) {
  if (cache.size > CACHE_MAX) {
    const first = cache.keys().next().value;
    cache.delete(first);
  }
  cache.set(key, { value, expire: Date.now() + cacheTtl(key.split('|').slice(1).join('|')) });
}

function clearCache() {
  cache.clear();
}

async function getJson(url, opts = {}) {
  const key = cacheKey(url);
  if (!opts.noCache) {
    const cached = cacheGet(key);
    if (cached) {
      try { return JSON.parse(cached); } catch (_) { /* ignore */ }
    }
  }
  const text = await request(url, 'GET', opts);
  if (!text || !text.trim()) throw new ApiError('网易云没有返回内容，请稍后再试');
  let json;
  try { json = JSON.parse(text); } catch (_) { throw new ApiError('返回数据异常，请稍后再试'); }
  if (!opts.noCache) cachePut(key, text);
  return json;
}

async function postForm(url, body) {
  const text = await request(url, 'POST', {
    body,
    contentType: 'application/x-www-form-urlencoded; charset=UTF-8',
  });
  if (!text || !text.trim()) throw new ApiError('网易云没有返回内容，请稍后再试');
  try { return JSON.parse(text); } catch (_) { throw new ApiError('返回数据异常，请稍后再试'); }
}

function apiGet(path, params, opts) {
  const q = buildQuery(params);
  return getJson(BASE + path + (q ? '?' + q : ''), opts);
}

async function weapiPost(path, params) {
  const csrf = store.cookieValue('__csrf');
  const body = Object.assign({}, params, { e_r: false, csrf_token: csrf });
  const { params: p, encSecKey } = weapi(body);
  return postForm(`${BASE}${path}?csrf_token=${encode(csrf)}`, `params=${encode(p)}&encSecKey=${encode(encSecKey)}`);
}

function check(json) {
  const code = Number((json && json.code) || 200);
  if (code !== 200 && ![801, 802, 803, 800].includes(code)) {
    const msg = json.message || json.msg || json.data && json.data.blockText || '';
    throw new ApiError(msg || `请求失败（${code}）`, code);
  }
}

/* ------------------------------ 数据解析 ------------------------------ */

function cleanText(v) {
  const s = (v == null ? '' : String(v)).trim();
  return s === 'null' || s === 'undefined' ? '' : s;
}

function https(u) {
  return (u || '').replace(/^http:\/\//, 'https://');
}

function parseSong(o) {
  if (!o) return null;
  let obj = o;
  if (o.song && typeof o.song === 'object') obj = o.song;
  const id = Number(obj.id || 0);
  if (id <= 0) return null;
  const ar = obj.ar || obj.artists || [];
  const artists = ar.map((a) => (typeof a === 'string' ? a : a.name)).filter(Boolean).join(' / ') || '未知歌手';
  const albumObj = obj.al || obj.album || {};
  let cover = albumObj.picUrl || obj.picUrl || obj.coverImgUrl || '';
  const artistObj = (obj.ar && obj.ar[0]) || (obj.artists && obj.artists[0]) || {};
  return {
    id,
    name: cleanText(obj.name) || '未知歌曲',
    artists,
    artistId: Number(artistObj.id || 0),
    album: cleanText(albumObj.name),
    albumId: Number(albumObj.id || 0),
    cover: https(cover),
    duration: Number(obj.dt || obj.duration || 0),
    fee: Number(obj.fee || 0),
  };
}

function parseSongs(arr) {
  if (!Array.isArray(arr)) return [];
  return arr.map(parseSong).filter(Boolean);
}

function parsePlaylist(o) {
  if (!o) return null;
  const id = Number(o.id || 0);
  if (id <= 0) return null;
  const cover = o.coverImgUrl || o.picUrl || '';
  const creatorObj = o.creator || {};
  return {
    id,
    name: cleanText(o.name) || '歌单',
    cover: https(cover),
    count: Number(o.trackCount || 0),
    playCount: Number(o.playCount || 0),
    creator: cleanText(creatorObj.nickname) || cleanText(o.creator) || '',
    creatorId: Number(creatorObj.userId || 0),
    description: cleanText(o.description),
    subscribed: !!o.subscribed,
    specialType: Number(o.specialType || 0),
  };
}

function parsePlaylists(arr) {
  if (!Array.isArray(arr)) return [];
  return arr.map(parsePlaylist).filter(Boolean);
}

function parseProfile(o) {
  if (!o || Number(o.userId || 0) <= 0) return null;
  return {
    userId: Number(o.userId),
    nickname: cleanText(o.nickname) || '网易云用户',
    avatar: https(o.avatarUrl || ''),
    signature: cleanText(o.signature),
    vipType: Number(o.vipType || 0),
  };
}

const TIME_TAG = /\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]/g;

function timeOf(m) {
  const min = parseInt(m[1], 10) || 0;
  const sec = parseInt(m[2], 10) || 0;
  const fracRaw = m[3] || '';
  let frac = 0;
  if (fracRaw.length === 1) frac = (parseInt(fracRaw, 10) || 0) * 100;
  else if (fracRaw.length === 2) frac = (parseInt(fracRaw, 10) || 0) * 10;
  else if (fracRaw.length >= 3) frac = parseInt(fracRaw.slice(0, 3), 10) || 0;
  return min * 60000 + sec * 1000 + frac;
}

function matchAll(line) {
  const out = [];
  TIME_TAG.lastIndex = 0;
  let m;
  while ((m = TIME_TAG.exec(line)) !== null) out.push(m);
  return out;
}

function parseLyrics(lrc, translated) {
  if (!lrc || !lrc.trim()) return { lines: [] };
  const transMap = new Map();
  if (translated) {
    for (const line of translated.split(/\r?\n/)) {
      const ms = matchAll(line);
      if (!ms.length) continue;
      const text = line.replace(TIME_TAG, '').trim();
      if (!text) continue;
      for (const m of ms) transMap.set(timeOf(m), text);
    }
  }
  const out = [];
  for (const line of lrc.split(/\r?\n/)) {
    const ms = matchAll(line);
    if (!ms.length) continue;
    const text = line.replace(TIME_TAG, '').trim();
    if (!text) continue;
    for (const m of ms) {
      const t = timeOf(m);
      out.push({ time: t, text, translation: transMap.get(t) || '' });
    }
  }
  out.sort((a, b) => a.time - b.time);
  const dedup = [];
  for (const l of out) {
    const prev = dedup[dedup.length - 1];
    if (prev && prev.time === l.time && prev.text === l.text) continue;
    dedup.push(l);
  }
  return { lines: dedup };
}

/* ------------------------------ 业务接口 ------------------------------ */

async function ensureAnonymous() {
  if (store.cookieValue('MUSIC_A')) return;
  const deviceId = store.deviceId();
  if (!deviceId) return;
  try {
    const json = await weapiPost('/weapi/register/anonimous', { username: anonymousUsername(deviceId) });
    check(json);
  } catch (_) { /* 匿名 token 仅提高登录成功率，失败不阻断 */ }
}

const QUALITY_KEYS = ['standard', 'higher', 'exhigh', 'lossless', 'hires', 'sky', 'jyeffect', 'jymaster'];

const api = {
  /* 推荐 */
  async personalizedPlaylists() {
    const json = await apiGet('/api/personalized/playlist', { limit: 30 });
    check(json);
    return parsePlaylists(json.result);
  },

  async newSongs() {
    const json = await apiGet('/api/personalized/newsong', { limit: 12 });
    check(json);
    return parseSongs(json.result);
  },

  async privateFm() {
    const json = await weapiPost('/weapi/v1/radio/get', {});
    check(json);
    return parseSongs(json.data);
  },

  /* 搜索 */
  async search(keyword) {
    const key = String(keyword || '').trim();
    if (!key) return { songs: [], playlists: [], artists: [], albums: [] };
    const [songsJson, listJson, artistsJson, albumsJson] = await Promise.all([
      apiGet('/api/search/get/web', { s: key, type: 1, limit: 50, offset: 0 }),
      apiGet('/api/search/get/web', { s: key, type: 1000, limit: 12, offset: 0 }),
      apiGet('/api/search/get/web', { s: key, type: 100, limit: 12, offset: 0 }),
      apiGet('/api/search/get/web', { s: key, type: 10, limit: 12, offset: 0 }),
    ]);
    check(songsJson);
    const r1 = songsJson.result || {};
    const songs = parseSongs(r1.songs);
    const playlists = parsePlaylists(listJson.result && listJson.result.playlists);
    const artists = ((artistsJson.result && artistsJson.result.artists) || [])
      .filter((o) => o && Number(o.id) > 0)
      .map((o) => ({
        id: Number(o.id),
        name: o.name || '',
        avatar: https(o.picUrl || o.img1v1Url || ''),
        albumSize: Number(o.albumSize || 0),
      }));
    const albums = ((albumsJson.result && albumsJson.result.albums) || [])
      .filter((o) => o && Number(o.id) > 0)
      .map((o) => ({
        id: Number(o.id),
        name: o.name || '',
        cover: https(o.picUrl || ''),
        artist: (o.artist && o.artist.name) || (o.artists && o.artists[0] && o.artists[0].name) || '',
      }));
    return { songs, playlists, artists, albums };
  },

  async hotSearch() {
    try {
      const json = await apiGet('/api/hotsearchlist/get');
      const list = (json.data && json.data.list) || [];
      return list.slice(0, 20).map((x) => ({ keyword: (x.searchWord || '').trim(), score: x.score || 0 }));
    } catch (_) {
      return [];
    }
  },

  /* 账号 */
  async account() {
    if (!store.isLoggedIn()) return null;
    const json = await apiGet('/api/nuser/account/get', null, { noCache: true });
    check(json);
    const profile = parseProfile(json.profile);
    const d = store.get();
    if (profile) {
      d.profile = profile;
      store.save();
    }
    return profile;
  },

  async userPlaylists(uid) {
    const json = await apiGet('/api/user/playlist', { uid, limit: 100, offset: 0 }, { noCache: true });
    check(json);
    return parsePlaylists(json.playlist);
  },

  async createPlaylist(name) {
    if (!String(name || '').trim()) throw new ApiError('请输入歌单名称');
    const json = await weapiPost('/weapi/playlist/create', { name: String(name).trim(), privacy: '0', type: 'NORMAL' });
    check(json);
    clearCache();
    return parsePlaylist(json.playlist) || { id: 0, name, cover: '', count: 0, playCount: 0, creator: '', creatorId: 0, description: '', subscribed: false };
  },

  async subscribePlaylist(id, subscribe) {
    const json = await weapiPost('/weapi/playlist/subscribe', { id, t: subscribe ? 1 : 2 });
    check(json);
    clearCache();
    return true;
  },

  async deletePlaylist(id) {
    const json = await weapiPost('/weapi/playlist/delete', { pid: id });
    check(json);
    clearCache();
    return true;
  },

  async addToPlaylist(pid, songIds) {
    const json = await weapiPost('/weapi/playlist/manipulate/tracks', {
      op: 'add', pid, trackIds: JSON.stringify(songIds), imme: 'true',
    });
    check(json);
    clearCache();
    return json;
  },

  async removeFromPlaylist(pid, songIds) {
    const json = await weapiPost('/weapi/playlist/manipulate/tracks', {
      op: 'del', pid, trackIds: JSON.stringify(songIds), imme: 'true',
    });
    check(json);
    clearCache();
    return json;
  },

  async likedSongIds(uid) {
    const json = await apiGet('/api/song/like/get', { uid }, { noCache: true });
    check(json);
    return (json.ids || []).map(Number).filter((x) => x > 0);
  },

  async likeSong(songId, like = true) {
    const json = await weapiPost('/weapi/radio/like', { alg: 'itembased', trackId: songId, like, time: '3' });
    check(json);
    clearCache();
    return json;
  },

  async songDetail(ids) {
    const list = (ids || []).map(Number).filter((x) => x > 0);
    const out = [];
    for (let i = 0; i < list.length; i += 300) {
      const chunk = list.slice(i, i + 300);
      const json = await apiGet('/api/song/detail', { ids: `[${chunk.join(',')}]` });
      out.push(...parseSongs(json.songs));
    }
    return out;
  },

  /* 歌单 / 歌手 / 专辑 */
  async playlistDetail(id) {
    let lastErr = null;
    for (let attempt = 0; attempt < 3; attempt++) {
      try {
        return await fetchPlaylistDetail(id, '/api/v6/playlist/detail', '1000');
      } catch (e) {
        lastErr = e;
        if (attempt < 2) await new Promise((r) => setTimeout(r, 350 * (attempt + 1)));
      }
    }
    try {
      return await fetchPlaylistDetail(id, '/api/playlist/detail', '0');
    } catch (e) {
      lastErr = e;
    }
    throw lastErr || new ApiError('歌单加载失败');
  },

  async artistDetail(id) {
    const json = await apiGet('/api/artist/head/info/get', { id });
    check(json);
    const a = json.data && json.data.artist;
    if (!a) throw new ApiError('歌手不存在');
    const [songs, albums] = await Promise.all([
      api.artistTopSongs(id).catch(() => []),
      api.artistAlbums(id).catch(() => []),
    ]);
    return {
      id: Number(a.id || id),
      name: a.name || '',
      avatar: https(a.avatar || a.cover || ''),
      brief: a.briefDesc || a.trans || '',
      songs,
      albums,
    };
  },

  async artistAlbums(id) {
    const json = await apiGet(`/api/artist/albums/${id}`, { limit: 40, offset: 0, total: 'true' });
    check(json);
    const arr = json.hotAlbums || [];
    return arr.filter((a) => Number(a.id) > 0).map((a) => ({
      id: Number(a.id),
      name: a.name || '',
      cover: https(a.picUrl || ''),
      artist: (a.artists && a.artists[0] && a.artists[0].name) || a.artist || '',
    }));
  },

  async artistTopSongs(id) {
    const json = await apiGet('/api/artist/top/song', { id });
    check(json);
    return parseSongs(json.songs || json.hotSongs);
  },

  async albumDetail(id) {
    const json = await apiGet(`/api/v1/album/${id}`);
    check(json);
    const a = json.album;
    if (!a) throw new ApiError('专辑不存在');
    return {
      id,
      name: a.name || '',
      cover: https(a.picUrl || ''),
      artist: (a.artists && a.artists[0] && a.artists[0].name) || '',
      artistId: Number(a.artists && a.artists[0] && a.artists[0].id) || 0,
      description: cleanText(a.description),
      publishTime: a.publishTime || 0,
      songs: parseSongs(json.songs),
    };
  },

  /* 歌词 & 音源 */
  async lyrics(songId) {
    const json = await apiGet('/api/song/lyric', { id: songId, lv: -1, kv: -1, tv: -1 });
    const lrc = json.lrc && json.lrc.lyric;
    const tlyric = json.tlyric && json.tlyric.lyric;
    const result = parseLyrics(lrc, tlyric);
    result.hasTranslation = result.lines.some((l) => l.translation);
    return result;
  },

  async chorus(songId) {
    try {
      const json = await apiGet('/api/song/chorus', { ids: `[${songId}]` });
      const arr = json.chorus || json.data;
      if (!arr || !arr[0]) return null;
      const s = Number(arr[0].startTime);
      const e = Number(arr[0].endTime);
      if (s < 0 || e <= s) return null;
      return { start: s, end: e };
    } catch (_) {
      return null;
    }
  },

  async songUrl(songId, qualityKey) {
    const q = QUALITY_KEYS.includes(qualityKey) ? qualityKey : 'exhigh';
    const chains = {
      jymaster: ['jymaster', 'hires', 'lossless', 'exhigh', 'higher', 'standard'],
      hires: ['hires', 'lossless', 'exhigh', 'higher', 'standard'],
      lossless: ['lossless', 'exhigh', 'higher', 'standard'],
      sky: ['sky', 'lossless', 'exhigh', 'higher', 'standard'],
      jyeffect: ['jyeffect', 'lossless', 'exhigh', 'higher', 'standard'],
      exhigh: ['exhigh', 'higher', 'standard'],
      higher: ['higher', 'standard'],
      standard: ['standard'],
    };
    const chain = chains[q] || chains.exhigh;
    let lastErr = null;
    for (const level of chain) {
      try {
        const res = await fetchSongUrl(songId, level);
        if (res) return res;
      } catch (e) {
        lastErr = e;
      }
    }
    throw lastErr || new ApiError('该歌曲暂无版权或需要会员');
  },

  /* 登录 */
  async qrCreate() {
    const json = await weapiPost('/weapi/login/qrcode/unikey', { type: 1 });
    check(json);
    const unikey = json.unikey;
    if (!unikey) throw new ApiError('二维码生成失败');
    return unikey;
  },

  async qrPoll(key) {
    const json = await weapiPost('/weapi/login/qrcode/client/login', { key, type: 1 });
    return Number(json.code || 801);
  },

  async sendSmsCode(phone) {
    if (!String(phone || '').trim()) throw new ApiError('请填写手机号');
    await ensureAnonymous();
    const json = await weapiPost('/weapi/sms/captcha/sent', {
      cellphone: String(phone).trim(), ctcode: '86', secrete: 'music_middleuser_pclogin',
    });
    check(json);
    return true;
  },

  async loginCellphone(phone, captcha) {
    if (!String(phone || '').trim() || !String(captcha || '').trim()) throw new ApiError('请填写手机号和验证码');
    await ensureAnonymous();
    const json = await weapiPost('/weapi/w/login/cellphone', {
      type: '1', https: 'true', phone: String(phone).trim(), countrycode: '86',
      captcha: String(captcha).trim(), remember: 'true', secureCaptcha: '',
    });
    check(json);
    clearCache();
    return api.account();
  },

  async loginPassword(phone, password) {
    if (!String(phone || '').trim() || !String(password || '')) throw new ApiError('请填写手机号和密码');
    await ensureAnonymous();
    const json = await weapiPost('/weapi/w/login/cellphone', {
      type: '1', https: 'true', phone: String(phone).trim(), countrycode: '86',
      password: md5(String(password)), remember: 'true', secureCaptcha: '',
    });
    check(json);
    clearCache();
    return api.account();
  },

  async loginEmail(email, password) {
    if (!String(email || '').trim() || !String(password || '')) throw new ApiError('请填写邮箱和密码');
    await ensureAnonymous();
    const json = await weapiPost('/weapi/w/login', {
      type: '0', https: 'true', username: String(email).trim(),
      password: md5(String(password)), rememberLogin: 'true',
    });
    check(json);
    clearCache();
    return api.account();
  },

  async logout() {
    try {
      await weapiPost('/weapi/logout', {});
    } catch (_) { /* ignore */ }
    store.logout();
    clearCache();
    return true;
  },
};

async function fetchPlaylistDetail(id, path, n) {
  const json = await apiGet(path, { id, n });
  check(json);
  const pObj = json.playlist;
  if (!pObj) throw new ApiError('歌单不存在');
  const playlist = parsePlaylist(pObj);
  if (!playlist) throw new ApiError('歌单不存在');
  let tracks = parseSongs(pObj.tracks);
  const idsArr = pObj.trackIds || [];
  if (idsArr.length && tracks.length < idsArr.length) {
    const known = new Set(tracks.map((s) => s.id));
    const missing = idsArr.map((x) => Number(x.id)).filter((x) => x > 0 && !known.has(x));
    for (let i = 0; i < missing.length; i += 300) {
      const chunk = missing.slice(i, i + 300);
      try {
        const detail = await apiGet('/api/song/detail', { ids: `[${chunk.join(',')}]` });
        tracks = tracks.concat(parseSongs(detail.songs));
      } catch (_) { /* 保留已拿到的曲目 */ }
    }
  }
  playlist.count = Math.max(playlist.count, tracks.length);
  return { playlist, songs: tracks };
}

async function fetchSongUrl(songId, level) {
  const encodeType = ['lossless', 'hires', 'sky', 'jyeffect', 'jymaster'].includes(level) ? 'flac' : 'mp3';
  const params = { ids: `[${songId}]`, level, encodeType };
  if (level === 'sky') params.immerseType = 'c51';
  let json;
  if (level === 'sky' || level === 'vivid') {
    const q = buildQuery(params);
    const text = await request(`${BASE}/api/song/enhance/player/url/v1?${q}`, 'GET', {
      extraCookie: 'os=android; appver=9.5.61',
    });
    if (!text || !text.trim()) throw new ApiError('网易云没有返回内容');
    json = JSON.parse(text);
  } else {
    json = await apiGet('/api/song/enhance/player/url/v1', params, { noCache: true });
  }
  check(json);
  const data = (json.data || [])[0];
  if (!data) throw new ApiError('没有拿到音源');
  const url = data.url;
  if (!url || url === 'null') throw new ApiError('该歌曲暂无版权或需要会员');
  const trial = data.freeTrialInfo != null;
  return {
    url: url.replace(/^http:\/\//, 'https://'),
    type: data.type || 'mp3',
    br: Number(data.br || 0),
    size: Number(data.size || 0),
    level: data.level || level,
    trial,
    requested: level,
  };
}

module.exports = { api, ApiError, QUALITY_KEYS, parseSong };