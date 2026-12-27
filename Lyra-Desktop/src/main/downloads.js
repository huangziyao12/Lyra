'use strict';
// 下载管理：主进程直接落盘，支持进度、暂停/继续（Range 续传）、重试、删除
const fs = require('fs');
const path = require('path');
const store = require('./store');
const { api, ApiError } = require('./api');

let onChange = () => {};
function setOnChange(fn) { onChange = fn; }

function records() {
  const d = store.get();
  if (!Array.isArray(d.downloads)) d.downloads = [];
  return d.downloads;
}

let lastEmit = 0;
function emit(force) {
  const now = Date.now();
  if (!force && now - lastEmit < 250) return;
  lastEmit = now;
  try { onChange(publicList()); } catch (_) { /* ignore */ }
}

function publicList() {
  return records().map((r) => ({ ...r, fileUrl: r.path ? fileUrlOf(r.path) : '' }));
}

function fileUrlOf(p) {
  const { pathToFileURL } = require('url');
  return pathToFileURL(p).href;
}

function sanitize(name) {
  return String(name || '未知')
    .replace(/[\\/:*?"<>|\r\n\t]/g, '_')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 90) || '未知';
}

function labelOf(level) {
  return ({
    standard: '标准', higher: '较高', exhigh: '极高', lossless: '无损',
    hires: 'Hi-Res', sky: '沉浸环绕', jyeffect: '臻音', jymaster: '超清母带',
  })[level] || level;
}

function targetPath(song, level, type) {
  const dir = store.downloadDir();
  fs.mkdirSync(dir, { recursive: true });
  const ext = (type || 'mp3').toLowerCase() === 'flac' ? 'flac' : ((type || 'mp3').toLowerCase() === 'm4a' ? 'm4a' : 'mp3');
  let base = `${sanitize(song.artists)} - ${sanitize(song.name)}`;
  let file = path.join(dir, `${base}.${ext}`);
  const others = records().filter((r) => r.songId === song.id && r.status === 'done' && r.path !== file);
  if (others.length) file = path.join(dir, `${base} (${labelOf(level)}).${ext}`);
  return { file, ext };
}

const active = new Map(); // id -> { controller, res }

function find(id) {
  return records().find((r) => r.id === id);
}

async function start(rec) {
  if (active.has(rec.id)) return;
  const d = store.get();
  rec.status = 'downloading';
  rec.error = '';
  store.save();
  emit(true);

  const controller = new AbortController();
  active.set(rec.id, { controller });

  try {
    if (!rec.url) {
      const info = await api.songUrl(rec.songId, rec.level);
      rec.url = info.url;
      rec.type = info.type;
      rec.br = info.br;
      rec.size = info.size;
      rec.trial = info.trial;
    }
    const target = targetPath(rec.song, rec.level, rec.type);
    const finalPath = rec.path || target.file;
    const partPath = finalPath + '.part';
    rec.path = finalPath;
    rec.ext = target.ext;

    let startByte = 0;
    try {
      const st = fs.statSync(partPath);
      if (st.size > 0) startByte = st.size;
    } catch (_) { /* no part file */ }

    const headers = {
      'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36',
      Referer: 'https://music.163.com/',
      Cookie: store.cookieHeader(),
    };
    if (startByte > 0) headers.Range = `bytes=${startByte}-`;

    const res = await fetch(rec.url, { headers, redirect: 'follow', signal: controller.signal });
    if (!res.ok && res.status !== 206) {
      if (res.status === 416 && startByte > 0) {
        // 已经下完
        fs.renameSync(partPath, finalPath);
        finish(rec, finalPath);
        return;
      }
      throw new ApiError(`下载失败（HTTP ${res.status}）`, res.status);
    }
    if (startByte > 0 && res.status === 200) startByte = 0; // 服务端不支持续传，重下
    const lenHeader = Number(res.headers.get('content-length') || 0);
    rec.total = startByte + lenHeader || rec.size || 0;
    rec.received = startByte;

    const ws = fs.createWriteStream(partPath, { flags: startByte > 0 ? 'a' : 'w' });
    let lastTick = Date.now();
    let speedBytes = 0;
    let lastReceived = rec.received;
    try {
      for await (const chunk of res.body) {
        if (rec.status === 'paused' || rec.status === 'canceled') break;
        ws.write(chunk);
        rec.received += chunk.length;
        speedBytes += chunk.length;
        const now = Date.now();
        if (now - lastTick >= 400) {
          rec.speed = Math.round((speedBytes * 1000) / (now - lastTick));
          rec.progress = rec.total ? Math.min(1, rec.received / rec.total) : 0;
          lastTick = now;
          speedBytes = 0;
          store.save();
          emit(true);
        }
      }
    } finally {
      await new Promise((resolve) => ws.end(resolve));
    }

    if (rec.status === 'canceled') return;
    if (rec.status === 'paused') {
      store.save();
      emit(true);
      return;
    }
    if (rec.total && rec.received < rec.total - 1024) {
      throw new ApiError('下载中断，可点击继续');
    }
    fs.renameSync(partPath, finalPath);
    rec.path = finalPath;
    finish(rec, finalPath);
  } catch (e) {
    if (rec.status === 'canceled') return;
    if (rec.status === 'paused' || (e && e.name === 'AbortError' && rec.status === 'paused')) {
      store.save();
      emit(true);
      return;
    }
    rec.status = 'failed';
    rec.error = (e && e.message) || '下载失败';
    store.save();
    emit(true);
  } finally {
    active.delete(rec.id);
  }
}

function finish(rec, finalPath) {
  rec.status = 'done';
  rec.progress = 1;
  rec.received = fs.existsSync(finalPath) ? fs.statSync(finalPath).size : rec.received;
  rec.total = rec.received;
  rec.finishedAt = Date.now();
  rec.path = finalPath;
  rec.fileUrl = fileUrlOf(finalPath);
  store.save();
  emit(true);
}

const downloads = {
  setOnChange,
  list() {
    return publicList();
  },

  async add(song, level) {
    if (!song || !song.id) throw new ApiError('歌曲信息缺失');
    const q = level || store.get().settings.quality || 'exhigh';
    const id = `${song.id}_${q}`;
    let rec = find(id);
    if (rec && rec.status === 'done' && rec.path && fs.existsSync(rec.path)) {
      return publicList().find((r) => r.id === id);
    }
    if (!rec) {
      rec = {
        id,
        songId: song.id,
        level: q,
        song: {
          id: song.id, name: song.name, artists: song.artists, album: song.album,
          cover: song.cover, duration: song.duration, albumId: song.albumId, artistId: song.artistId,
        },
        status: 'queued',
        progress: 0,
        received: 0,
        total: 0,
        speed: 0,
        path: '',
        url: '',
        type: '',
        error: '',
        createdAt: Date.now(),
      };
      records().unshift(rec);
      store.save();
    } else if (rec.status === 'failed' || rec.status === 'paused') {
      rec.url = '';
    }
    emit(true);
    setTimeout(() => start(rec), 30);
    return publicList().find((r) => r.id === id);
  },

  pause(id) {
    const rec = find(id);
    if (!rec) return;
    rec.status = 'paused';
    rec.speed = 0;
    const a = active.get(id);
    if (a) a.controller.abort();
    store.save(true);
    emit(true);
  },

  resume(id) {
    const rec = find(id);
    if (!rec) return;
    if (rec.status === 'paused' || rec.status === 'failed') {
      start(rec);
    }
  },

  cancel(id) {
    const rec = find(id);
    if (!rec) return;
    rec.status = 'canceled';
    const a = active.get(id);
    if (a) a.controller.abort();
    if (rec.path) {
      try { fs.rmSync(rec.path + '.part', { force: true }); } catch (_) { /* ignore */ }
    }
    const d = store.get();
    d.downloads = d.downloads.filter((r) => r.id !== id);
    store.save(true);
    emit(true);
  },

  remove(id, deleteFile) {
    const rec = find(id);
    if (!rec) return;
    const a = active.get(id);
    if (a) { rec.status = 'canceled'; a.controller.abort(); }
    if (deleteFile && rec.path) {
      try { fs.rmSync(rec.path, { force: true }); } catch (_) { /* ignore */ }
      try { fs.rmSync(rec.path + '.part', { force: true }); } catch (_) { /* ignore */ }
    }
    const d = store.get();
    d.downloads = d.downloads.filter((r) => r.id !== id);
    store.save(true);
    emit(true);
  },

  retry(id) {
    const rec = find(id);
    if (!rec) return;
    rec.url = '';
    rec.status = 'queued';
    rec.error = '';
    start(rec);
  },

  clearDone() {
    const d = store.get();
    d.downloads = d.downloads.filter((r) => r.status !== 'done');
    store.save(true);
    emit(true);
  },

  // 查找某首歌已下载的本地文件（优先最高音质）
  localFor(songId) {
    const order = ['jymaster', 'hires', 'sky', 'lossless', 'jyeffect', 'exhigh', 'higher', 'standard'];
    const done = records().filter((r) => r.songId === songId && r.status === 'done' && r.path && fs.existsSync(r.path));
    done.sort((a, b) => order.indexOf(a.level) - order.indexOf(b.level));
    return done[0] ? { ...done[0], fileUrl: fileUrlOf(done[0].path) } : null;
  },

  // 启动时把中断的任务标记为暂停
  init() {
    let changed = false;
    for (const r of records()) {
      if (r.status === 'downloading' || r.status === 'queued') {
        r.status = 'paused';
        r.speed = 0;
        changed = true;
      }
    }
    if (changed) store.save(true);
  },
};

module.exports = downloads;