'use strict';
/* 在线更新：GitHub Releases 检查 + 自动镜像测速加速下载 + SHA256 校验 + 拉起安装包
 * 公开仓库无需 Token；下载镜像（gh-proxy / ghproxy.net 等）会并发测速，挑最快的一条，失败自动换下一条并断点续传。 */
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const http = require('http');
const https = require('https');
const { URL } = require('url');
const { app } = require('electron');
const store = require('./store');

const REPO = 'huangziyao12/Lyra';
const UA = 'Lyra-Desktop-Updater/1.0';
const RELEASE_PAGE = `https://github.com/${REPO}/releases/latest`;

// 镜像前缀：原始 GitHub 地址直接拼在前缀后面（按实测可用性排序，真正的选择由并发测速决定）
const DEFAULT_MIRRORS = [
  { id: 'ghproxy-net', name: 'ghproxy.net', prefix: 'https://ghproxy.net/' },
  { id: 'gh-proxy', name: 'gh-proxy.com', prefix: 'https://gh-proxy.com/' },
  { id: 'hk-gh-proxy', name: 'hk.gh-proxy.com', prefix: 'https://hk.gh-proxy.com/' },
  { id: 'ghfast', name: 'ghfast.top', prefix: 'https://ghfast.top/' },
  { id: 'ghproxy-cfd', name: 'ghproxy.cfd', prefix: 'https://ghproxy.cfd/' },
];
// 候选源持续低于该速度（且有备用源）就自动切换，避免卡在很慢的直连上
const MIN_SOURCE_SPEED = 250 * 1024; // bytes/s
const PROBE_BYTES = 262144;
// 多源分段并发：把安装包切成 2MB 段，最多 4 条连接同时从测速最快的可用镜像拉取（支持 Range 的源）
const PARALLEL_CHUNK = 2 * 1024 * 1024;
const PARALLEL_CONNS = 4;
const CHUNK_MIN_SPEED = 32 * 1024; // 单条连接低于 32KB/s 且持续 10 秒 → 换源续传
const CHUNK_STALL_MS = 15000;

function mirrors() {
  if (process.env.LYRA_UPDATE_MIRRORS) {
    try { return JSON.parse(process.env.LYRA_UPDATE_MIRRORS); } catch (_) { /* 忽略非法配置 */ }
  }
  return DEFAULT_MIRRORS;
}

function apiUrl() {
  return process.env.LYRA_UPDATE_API || `https://api.github.com/repos/${REPO}/releases/latest`;
}

function updatesDir() {
  if (process.env.LYRA_UPDATE_DIR) return process.env.LYRA_UPDATE_DIR;
  return path.join(app.getPath('downloads'), 'Lyra', 'updates');
}

/* ------------------------------ HTTP 工具 ------------------------------ */

function openStream(url, { headers = {}, timeout = 15000, redirects = 5 } = {}) {
  return new Promise((resolve, reject) => {
    let parsed;
    try { parsed = new URL(url); } catch (_) { reject(new Error('无效地址')); return; }
    const lib = parsed.protocol === 'http:' ? http : https;
    let req;
    try {
      req = lib.get(parsed, { headers: { 'User-Agent': UA, ...headers } }, (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
          res.resume();
          if (redirects <= 0) { reject(new Error('重定向次数过多')); return; }
          const next = new URL(res.headers.location, url).toString();
          openStream(next, { headers, timeout, redirects: redirects - 1 }).then(resolve, reject);
          return;
        }
        resolve({ res, req, url });
      });
    } catch (e) { reject(e); return; }
    req.setTimeout(timeout, () => req.destroy(new Error('连接超时')));
    req.on('error', reject);
  });
}

async function fetchJson(url, timeout = 8000) {
  const { res } = await openStream(url, { headers: { Accept: 'application/vnd.github+json' }, timeout });
  if (res.statusCode !== 200) { res.resume(); throw new Error('HTTP ' + res.statusCode); }
  const chunks = [];
  let size = 0;
  for await (const c of res) {
    chunks.push(c);
    size += c.length;
    if (size > 2 * 1024 * 1024) { res.destroy(); break; }
  }
  return JSON.parse(Buffer.concat(chunks).toString('utf8'));
}

function sha256File(file) {
  return new Promise((resolve, reject) => {
    const h = crypto.createHash('sha256');
    const rs = fs.createReadStream(file);
    rs.on('data', (c) => h.update(c));
    rs.on('error', reject);
    rs.on('end', () => resolve(h.digest('hex')));
  });
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const dbg = (...a) => { if (process.env.LYRA_UPDATE_DEBUG) console.log('[updater]', ...a); };

/* ------------------------------ 版本比较 ------------------------------ */

function parseVersion(v) {
  const s = String(v || '').trim().replace(/^v/i, '').split('-')[0];
  return s.split('.').map((n) => parseInt(n, 10) || 0);
}

function compareVersions(a, b) {
  const pa = parseVersion(a);
  const pb = parseVersion(b);
  const len = Math.max(pa.length, pb.length);
  for (let i = 0; i < len; i++) {
    const d = (pa[i] || 0) - (pb[i] || 0);
    if (d !== 0) return d > 0 ? 1 : -1;
  }
  return 0;
}

function pickAsset(release, arch = process.arch) {
  const assets = Array.isArray(release.assets) ? release.assets : [];
  const want = arch === 'ia32' ? 'ia32' : 'x64';
  const other = want === 'ia32' ? 'x64' : 'ia32';
  const pick = (kind) => {
    const re = new RegExp('^Lyra-' + kind + '-.*\\.exe$', 'i');
    const list = assets.filter((a) => re.test(a.name || ''));
    if (!list.length) return null;
    // 优先同架构附件：Lyra-Setup-2.6.8-x64.exe / Lyra-Setup-2.6.8-ia32.exe
    const exact = list.find((a) => new RegExp('-' + want + '\\.exe$', 'i').test(a.name || ''));
    if (exact) return exact;
    // 兼容旧版不带架构后缀的附件（v2.6.7 之前只有 x64）
    const plain = list.find((a) => !new RegExp('-' + other + '\\.exe$', 'i').test(a.name || ''));
    return plain || null;
  };
  return pick('Setup') || pick('Portable');
}

/* ------------------------------ 状态 ------------------------------ */

function emptyState() {
  return {
    status: 'idle', // idle | checking | up-to-date | available | downloading | downloaded | installing | error
    currentVersion: app.getVersion(),
    latest: null, // { version, tag, name, notes, pageUrl, publishedAt, asset: { name, size, url, digest } }
    file: '',
    progress: { received: 0, total: 0, percent: 0, speed: 0, mirrorId: '', mirrorName: '', sources: [] },
    error: '',
    checkedAt: 0,
  };
}

let state = emptyState();
let emit = () => {};
let checking = null;
let downloading = null;

function snapshot() {
  return JSON.parse(JSON.stringify(state));
}

function setState(patch) {
  state = Object.assign({}, state, patch);
  try { emit(snapshot()); } catch (_) { /* 渲染层可能已关闭 */ }
}

function init(opts = {}) {
  emit = (opts && opts.onChange) || (() => {});
}

/* ------------------------------ 检查更新 ------------------------------ */

function check(manual = false) {
  if (downloading || state.status === 'downloaded' || state.status === 'installing') return Promise.resolve(snapshot());
  if (checking) return checking;
  checking = (async () => {
    setState({ status: 'checking', error: '', currentVersion: app.getVersion() });
    const direct = apiUrl();
    const list = [direct];
    if (!process.env.LYRA_UPDATE_API) {
      for (const m of mirrors()) list.push(m.prefix + direct);
    }
    let data = null;
    let lastErr = null;
    for (const u of list) {
      try {
        const d = await fetchJson(u);
        if (d && d.tag_name) { data = d; break; }
      } catch (e) { lastErr = e; }
    }
    const finishAt = Date.now();
    try {
      const d = store.get();
      d.updateLastCheck = finishAt;
      store.save();
    } catch (_) {}
    if (!data) {
      const msg = manual ? '检查更新失败：' + ((lastErr && lastErr.message) || '网络异常') : '';
      setState({ status: 'error', error: msg, checkedAt: finishAt });
      return snapshot();
    }
    const tag = String(data.tag_name || '');
    const version = tag.replace(/^v/i, '');
    const asset = pickAsset(data);
    const current = app.getVersion();
    if (!version || compareVersions(version, current) <= 0) {
      setState({ status: 'up-to-date', latest: null, file: '', checkedAt: finishAt, error: '',
        progress: { received: 0, total: 0, percent: 0, speed: 0, mirrorId: '', mirrorName: '', sources: [] } });
      return snapshot();
    }
    if (!asset || !asset.browser_download_url) {
      setState({ status: 'error', error: '发现新版本 ' + version + '，但发布页缺少 Windows 安装包附件', checkedAt: finishAt });
      return snapshot();
    }
    setState({
      status: 'available',
      checkedAt: finishAt,
      error: '',
      latest: {
        version,
        tag,
        name: data.name || ('Lyra ' + version),
        notes: data.body || '',
        pageUrl: data.html_url || RELEASE_PAGE,
        publishedAt: data.published_at || '',
        asset: {
          name: asset.name,
          size: Number(asset.size) || 0,
          url: asset.browser_download_url,
          digest: asset.digest || '',
        },
      },
      progress: { received: 0, total: Number(asset.size) || 0, percent: 0, speed: 0, mirrorId: '', mirrorName: '', sources: [] },
    });
    return snapshot();
  })();
  checking.finally(() => { checking = null; });
  return checking;
}

/* ------------------------------ 镜像测速 ------------------------------ */

function probeSource(src) {
  return new Promise((resolve) => {
    const t0 = Date.now();
    let settled = false;
    const done = (r) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      resolve(Object.assign({}, src, r));
    };
    // 部分镜像首字节要等 5~10 秒，放宽到 9 秒；下载阶段如果一直很慢还有换源看门狗兜底
    const timer = setTimeout(() => done({ ok: false, error: 'timeout' }), 9000);
    openStream(src.url, { headers: { Range: `bytes=0-${PROBE_BYTES - 1}`, Accept: '*/*' }, timeout: 8500 }).then(({ res }) => {
      const status = res.statusCode;
      if (status !== 200 && status !== 206) { res.resume(); done({ ok: false, error: 'HTTP ' + status }); return; }
      let received = 0;
      let ttfb = 0;
      const summary = (extra) => {
        if (!ttfb) ttfb = Date.now() - t0;
        // 吞吐量只算收到首字节之后的传输阶段，避免高延迟但很快的镜像被误杀
        const bodyMs = Math.max(1, Date.now() - t0 - ttfb + 1);
        done(Object.assign({ ok: received > 0, status, ranged: status === 206, ttfb, speed: received / bodyMs }, extra || {}));
      };
      res.on('data', (c) => {
        if (!ttfb) ttfb = Date.now() - t0;
        received += c.length;
        if (received >= PROBE_BYTES) { summary({ sample: received }); try { res.destroy(); } catch (_) {} }
      });
      res.on('end', () => summary({ sample: received, small: true }));
      res.on('error', () => summary({ sample: received }));
      res.on('aborted', () => summary({ sample: received }));
    }).catch((e) => done({ ok: false, error: e.message }));
  });
}

function buildSources(assetUrl) {
  let host = '';
  try { host = new URL(assetUrl).hostname.toLowerCase(); } catch (_) {}
  const isGithub = /(^|\.)github\.com$/.test(host) || /(^|\.)githubusercontent\.com$/.test(host);
  const direct = { id: 'direct', name: 'GitHub 直连', url: assetUrl, mirror: false };
  if (!isGithub) return [direct];
  const mirrorOn = store.get().settings.updateMirror !== false;
  if (!mirrorOn) return [direct];
  const list = mirrors().map((m) => ({ id: m.id, name: m.name, url: m.prefix + assetUrl, mirror: true }));
  list.push(direct);
  return list;
}

async function pickSources(assetUrl, total) {
  const all = buildSources(assetUrl);
  if (all.length === 1) return all;
  const results = await Promise.all(all.map((s) => probeSource(s)));
  dbg('probe:', results.map((r) => `${r.id}:${r.ok ? 'ok' : 'x'} ttfb=${r.ttfb || '-'} speed=${r.speed ? (r.speed).toFixed(1) : '-'}B/ms ${r.error || ''}`).join(' | '));
  const ok = results.filter((r) => r.ok).sort((a, b) => {
    // 传输吞吐量优先（直连打 0.45 折，同等速度下优先走镜像），首字节延迟作为次要因素
    const score = (r) => r.speed * (r.mirror ? 1 : 0.45) - r.ttfb * 0.0005;
    return score(b) - score(a);
  });
  const bad = results.filter((r) => !r.ok);
  return ok.concat(bad);
}

/* ------------------------------ 下载 ------------------------------ */

function streamAttempt(src, part, total, onDelta, opts = {}) {
  return new Promise((resolve, reject) => {
    fs.stat(part, (err, st) => {
      const have = !err && st ? st.size : 0;
      const headers = { Accept: '*/*' };
      if (have > 0) headers.Range = `bytes=${have}-`;
      let settled = false;
      const fail = (e) => { if (settled) return; settled = true; clearTimeout(stallTimer); try { req && req.destroy(); } catch (_) {} try { ws && ws.destroy(); } catch (_) {} reject(e); };
      let req = null;
      let ws = null;
      let stallTimer = null;
      const kick = () => {
        clearTimeout(stallTimer);
        // 15 秒没有新数据就判定当前源卡住，换下一个镜像续传
        stallTimer = setTimeout(() => fail(new Error('下载超时')), 20000);
      };
      openStream(src.url, { headers, timeout: 30000 }).then(({ res, req: r }) => {
        req = r;
        const status = res.statusCode;
        if (status !== 200 && status !== 206) { res.resume(); fail(new Error('HTTP ' + status)); return; }
        let pos = status === 206 && have > 0 ? have : 0;
        try {
          ws = fs.createWriteStream(part, status === 206 && have > 0 ? { flags: 'a' } : { flags: 'w' });
        } catch (e) { res.resume(); fail(e); return; }
        ws.on('error', fail);
        kick();
        let winStart = Date.now();
        let winBytes = pos;
        res.on('data', (c) => {
          kick();
          pos += c.length;
          onDelta(pos);
          // 速度看门狗：连续 6 秒平均速度低于阈值且还有大文件没下完、后面还有备用源 → 主动换源续传
          const now = Date.now();
          if (opts.minSpeed && now - winStart >= 6000) {
            const sp = (pos - winBytes) / (now - winStart) * 1000;
            winStart = now;
            winBytes = pos;
            if (sp < opts.minSpeed && total && total - pos > 1024 * 1024) fail(new Error('当前源速度过慢，自动切换'));
          }
        });
        res.on('aborted', () => fail(new Error('连接中断')));
        res.on('error', (e) => fail(e));
        res.on('end', () => {
          if (settled) return;
          clearTimeout(stallTimer);
          ws.end(() => {
            if (settled) return;
            const endPos = pos;
            if (total && endPos < total) { // 提前断开也交给下一个源续传
              if (have > 0 && status === 200) { fail(new Error('下载不完整')); return; }
              settled = true; reject(new Error('下载不完整'));
              return;
            }
            settled = true;
            resolve({ received: endPos, resumed: status === 206 && have > 0 });
          });
        });
        res.pipe(ws);
      }).catch(fail);
    });
  });
}

/* ------------------------------ 多源分段并发下载 ------------------------------ */

function fetchChunk(srcUrl, start, end, onData) {
  return new Promise((resolve, reject) => {
    let req = null;
    let settled = false;
    let stallTimer = null;
    const fail = (e) => { if (settled) return; settled = true; clearTimeout(stallTimer); try { req && req.destroy(); } catch (_) {} reject(e); };
    const kick = () => { clearTimeout(stallTimer); stallTimer = setTimeout(() => fail(new Error('连接卡住')), CHUNK_STALL_MS); };
    openStream(srcUrl, { headers: { Range: `bytes=${start}-${end}`, Accept: '*/*' }, timeout: 15000 }).then(({ res, req: r }) => {
      req = r;
      if (res.statusCode !== 206) {
        res.resume();
        fail(new Error(res.statusCode === 200 ? '该源不支持分段' : 'HTTP ' + res.statusCode));
        return;
      }
      const m = /bytes (\d+)-/.exec(res.headers['content-range'] || '');
      if (m && parseInt(m[1], 10) !== start) { res.resume(); fail(new Error('分段起点不匹配')); return; }
      kick();
      let pos = start;
      let winStart = Date.now();
      let winBytes = pos;
      res.on('data', (c) => {
        kick();
        const len = Math.min(c.length, end + 1 - pos);
        if (len <= 0) return;
        onData(c, pos, len);
        pos += len;
        const now = Date.now();
        if (now - winStart >= 10000) {
          const sp = (pos - winBytes) / (now - winStart) * 1000;
          winStart = now; winBytes = pos;
          if (sp < CHUNK_MIN_SPEED) { fail(new Error('当前连接过慢')); return; }
        }
        if (pos > end) {
          // 分段已齐，服务器多发的字节不再理会
          if (!settled) { settled = true; clearTimeout(stallTimer); try { res.destroy(); } catch (_) {} resolve(pos); }
        }
      });
      res.on('error', (e) => fail(e));
      res.on('aborted', () => fail(new Error('连接中断')));
      res.on('end', () => { if (settled) return; settled = true; clearTimeout(stallTimer); resolve(pos); });
    }).catch(fail);
  });
}

async function runParallel({ file, part, total, digest, ranged, labels }) {
  if (fs.existsSync(part)) { try { fs.unlinkSync(part); } catch (_) {} }
  const fd = fs.openSync(part, 'w');
  try { fs.ftruncateSync(fd, total); } catch (_) {}
  const chunks = [];
  for (let s = 0; s < total; s += PARALLEL_CHUNK) chunks.push({ start: s, end: Math.min(total, s + PARALLEL_CHUNK) - 1, received: 0, done: false });
  const sources = ranged.slice();
  let receivedTotal = 0;
  let failed = false;
  let firstErr = null;
  let rr = 0;
  const activeNames = new Set(sources.map((s) => s.name));
  const samples = [];
  let lastEmit = 0;
  const emitProgress = (force) => {
    const now = Date.now();
    samples.push({ t: now, pos: receivedTotal });
    while (samples.length > 2 && now - samples[0].t > 2000) samples.shift();
    if (!force && now - lastEmit < 150 && receivedTotal < total) return;
    lastEmit = now;
    const first = samples[0];
    const dt = Math.max(1, now - first.t);
    const speed = samples.length > 1 ? (receivedTotal - first.pos) / dt * 1000 : 0;
    setState({
      status: 'downloading',
      progress: {
        received: receivedTotal, total, percent: Math.min(99.9, receivedTotal / total * 100), speed,
        mirrorId: 'parallel', mirrorName: '多源并发 · ' + [...activeNames].slice(0, 3).join(' / '), sources: labels,
      },
    });
  };

  const runChunk = async (chunk) => {
    let tries = 0;
    const maxTries = Math.max(6, sources.length * 3);
    let lastErr = null;
    while (!chunk.done && tries < maxTries) {
      if (failed) throw new Error('aborted');
      const src = sources[rr++ % sources.length];
      const from = chunk.start + chunk.received;
      try {
        const pos = await fetchChunk(src.url, from, chunk.end, (buf, p, len) => {
          fs.writeSync(fd, buf, 0, len, p);
          chunk.received += len;
          receivedTotal += len;
          emitProgress(false);
        });
        if (pos > chunk.end) { chunk.done = true; break; }
        lastErr = new Error('连接提前结束'); // 保留已收内容，下一轮换源续传
      } catch (e) {
        lastErr = e;
      }
      tries++;
    }
    if (!chunk.done) throw (lastErr || new Error('分段下载失败'));
  };

  try {
    let cursor = 0;
    const worker = async () => {
      while (!failed) {
        const idx = cursor++;
        if (idx >= chunks.length) return;
        try { await runChunk(chunks[idx]); } catch (e) { failed = true; if (!firstErr) firstErr = e; return; }
      }
    };
    const workers = [];
    for (let i = 0; i < Math.min(PARALLEL_CONNS, chunks.length); i++) workers.push(worker());
    await Promise.all(workers);
    if (failed) throw (firstErr || new Error('分段下载失败'));
    emitProgress(true);
    let size = 0;
    try { size = fs.statSync(part).size; } catch (_) {}
    if (size !== total) throw new Error('文件大小不匹配');
    if (digest) {
      const got = await sha256File(part);
      if (got !== digest) { const err = new Error('SHA256 校验失败'); err.digestFail = true; throw err; }
    }
    try { fs.closeSync(fd); } catch (_) {}
    try { fs.renameSync(part, file); } catch (e) { try { fs.unlinkSync(file); fs.renameSync(part, file); } catch (_) { throw e; } }
    return { mirrorName: '多源并发 · ' + [...activeNames].slice(0, 3).join(' / ') };
  } catch (e) {
    try { fs.closeSync(fd); } catch (_) {}
    try { if (fs.existsSync(part)) fs.unlinkSync(part); } catch (_) {}
    throw e;
  }
}

async function runDownload(info) {
  const asset = info.asset;
  const dir = updatesDir();
  fs.mkdirSync(dir, { recursive: true });
  const file = path.join(dir, asset.name);
  const part = file + '.part';
  const digest = String(asset.digest || '').replace(/^sha256:/i, '').toLowerCase();
  const total = Number(asset.size) || 0;

  if (fs.existsSync(file)) {
    if (!digest || (await sha256File(file)) === digest) {
      setState({
        status: 'downloaded', file, error: '',
        progress: { received: total || fs.statSync(file).size, total: total || fs.statSync(file).size, percent: 100, speed: 0, mirrorId: 'local', mirrorName: '本地已有安装包', sources: [] },
      });
      return;
    }
    try { fs.unlinkSync(file); } catch (_) {}
  }

  setState({
    status: 'downloading', error: '', file: '',
    progress: { received: 0, total, percent: 0, speed: 0, mirrorId: '', mirrorName: '正在测速选择最快的下载源…', sources: [] },
  });
  let sources = [];
  try {
    sources = await pickSources(asset.url, total);
  } catch (e) {
    sources = buildSources(asset.url);
  }
  const labels = sources.map((s) => `${s.name}${s.ok === false ? '（不可用）' : ''}`);
  const ranged = sources.filter((s) => s.ok !== false && s.ranged);
  // 大文件且存在支持 Range 的可用镜像 → 多源分段并发（聚合多条连接带宽，自动换源续传）
  if (total >= 4 * 1024 * 1024 && ranged.length > 0) {
    setState({ status: 'downloading', error: '', file: '', progress: { received: 0, total, percent: 0, speed: 0, mirrorId: 'parallel', mirrorName: '镜像并发测速下载中…', sources: labels } });
    try {
      const r = await runParallel({ file, part, total, digest, ranged, labels });
      setState({
        status: 'downloaded', file, error: '',
        progress: { received: total, total, percent: 100, speed: 0, mirrorId: 'parallel', mirrorName: r.mirrorName, sources: labels },
      });
      return;
    } catch (e) {
      if (e && e.digestFail) { setState({ status: 'error', error: '下载失败：安装包 SHA256 校验失败，已丢弃损坏文件' }); return; }
      dbg('parallel failed, fallback sequential:', e && e.message);
      try { if (fs.existsSync(part)) fs.unlinkSync(part); } catch (_) {}
    }
  }
  let lastErr = null;
  let digestFails = 0;
  let digestErr = null;
  const samples = [];
  // 只对测速通过的源做下载队列（测速失败的源不再浪费 30 秒超时）；全部失败时才硬着头皮逐个试
  // 队列跑两轮：第一轮全部失败后，第二轮从最优源开始用 Range 断点续传
  const okSources = sources.filter((s) => s.ok !== false);
  const queue = okSources.length ? okSources.concat(okSources) : sources;

  for (let si = 0; si < queue.length; si++) {
    const src = queue[si];
    const isLast = si === queue.length - 1;
    let lastEmit = 0;
    const onDelta = (pos) => {
      const now = Date.now();
      samples.push({ t: now, pos });
      while (samples.length > 2 && now - samples[0].t > 2000) samples.shift();
      if (now - lastEmit < 150 && (!total || pos < total)) return;
      lastEmit = now;
      const first = samples[0];
      const dt = Math.max(1, now - first.t);
      const speed = samples.length > 1 ? (pos - first.pos) / dt * 1000 : 0; // bytes/s
      setState({
        status: 'downloading',
        progress: {
          received: pos, total, percent: total ? Math.min(99.9, pos / total * 100) : 0,
          speed, mirrorId: src.id, mirrorName: src.name, sources: labels,
        },
      });
    };
    const t0 = Date.now();
    try {
      dbg('attempt start', si, src.id, 'have=', fs.existsSync(part) ? fs.statSync(part).size : 0, 'minSpeed=', isLast ? 0 : MIN_SOURCE_SPEED);
      const r = await streamAttempt(src, part, total, onDelta, { minSpeed: isLast ? 0 : MIN_SOURCE_SPEED });
      dbg('attempt ok', si, src.id, 'received=', r.received, 'took=', ((Date.now() - t0) / 1000).toFixed(1) + 's');
      let actual = r.received;
      try { actual = fs.statSync(part).size; } catch (_) {}
      if (total && actual < total) throw new Error('下载不完整');
      if (digest) {
        const got = await sha256File(part);
        if (got !== digest) {
          try { fs.unlinkSync(part); } catch (_) {}
          digestFails++;
          digestErr = '下载失败：安装包 SHA256 校验失败，已丢弃损坏文件';
          // 不同镜像拿到同一份坏文件，连续两次校验失败就在外层停止换源
          throw new Error('SHA256 校验失败');
        }
      }
      try { fs.renameSync(part, file); } catch (e) { try { fs.unlinkSync(file); fs.renameSync(part, file); } catch (_) { throw e; } }
      samples.length = 0;
      setState({
        status: 'downloaded', file, error: '',
        progress: { received: total || actual, total: total || actual, percent: 100, speed: 0, mirrorId: src.id, mirrorName: src.name, sources: labels },
      });
      return;
    } catch (e) {
      lastErr = e;
      dbg('attempt fail', si, src.id, e.message, 'took=', ((Date.now() - t0) / 1000).toFixed(1) + 's', 'part=', fs.existsSync(part) ? fs.statSync(part).size : 0);
      samples.length = 0;
      // 校验失败已删除 .part，其它错误保留 .part 让下一个源断点续传
      if (digestFails >= 2) break;
    }
  }
  if (digestErr) {
    setState({ status: 'error', error: digestErr });
  } else {
    setState({ status: 'error', error: '下载失败：' + ((lastErr && lastErr.message) || '所有下载源均不可用') });
  }
}

function download() {
  if (downloading) return downloading;
  if (!state.latest || !state.latest.asset) {
    setState({ status: 'error', error: '没有可下载的更新' });
    return Promise.resolve(snapshot());
  }
  const info = state.latest;
  downloading = runDownload(info).catch((e) => {
    setState({ status: 'error', error: '下载失败：' + (e.message || '未知错误') });
  }).finally(() => { downloading = null; });
  return downloading.then(() => snapshot());
}

function install() {
  const info = state.latest;
  const file = state.file || (info && info.asset ? path.join(updatesDir(), info.asset.name) : '');
  if (!file || !fs.existsSync(file)) {
    setState({ status: 'error', error: '安装包不存在，请重新下载' });
    return { ok: false, error: '安装包不存在' };
  }
  if (process.env.LYRA_UPDATE_INSTALL_DRYRUN) {
    setState({ status: 'downloaded' });
    return { ok: true, dryRun: true, file };
  }
  // 更新前必须关闭原程序：先让用户确认退出 Lyra，再由后台脚本等待本进程完全退出后才拉起安装包
  let choice = 1;
  try {
    const { dialog } = require('electron');
    choice = dialog.showMessageBoxSync({
      type: 'warning',
      title: '更新 Lyra',
      message: '更新前需要先关闭当前 Lyra 程序',
      detail: '安装新版本前必须先退出正在运行的 Lyra（包括右下角托盘图标）。\n\n点击「退出并安装」后，Lyra 会自动保存设置并完全退出，待进程结束后启动安装程序；点击「取消」则保持当前版本继续使用。',
      buttons: ['退出并安装', '取消'],
      defaultId: 0,
      cancelId: 1,
      noLink: true,
    });
  } catch (_) { choice = 1; }
  if (choice !== 0) {
    return { ok: false, cancelled: true, error: '已取消更新：请先关闭 Lyra 后再安装' };
  }
  try {
    const { spawn } = require('child_process');
    const pid = process.pid;
    const target = String(file).replace(/'/g, "''");
    // 经 PowerShell 隐藏等待本进程退出后再启动安装包，避免旧进程占用文件导致安装器卡住
    const script = `Wait-Process -Id ${pid} -Timeout 60 -ErrorAction SilentlyContinue; Start-Sleep -Milliseconds 700; Start-Process -FilePath '${target}'`;
    const encoded = Buffer.from(script, 'utf16le').toString('base64');
    const child = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-WindowStyle', 'Hidden', '-EncodedCommand', encoded], {
      detached: true, stdio: 'ignore', windowsHide: true,
    });
    child.unref();
    setState({ status: 'installing', error: '' });
    setTimeout(() => { try { app.quit(); } catch (_) {} }, 300);
    const forceTimer = setTimeout(() => { try { app.exit(0); } catch (_) {} }, 4000);
    if (forceTimer.unref) forceTimer.unref();
    return { ok: true, file, willClose: true };
  } catch (e) {
    setState({ status: 'error', error: '无法启动安装包：' + e.message });
    return { ok: false, error: e.message };
  }
}

function reset() {
  state = emptyState();
  setState({});
}

function scheduleAutoCheck() {
  if (process.env.LYRA_TEST && process.env.LYRA_UPDATE_AUTO !== '1') return;
  const s = store.get().settings || {};
  if (s.autoCheckUpdate === false) return;
  const last = Number(store.get().updateLastCheck) || 0;
  // LYRA_UPDATE_AUTO=1 仅用于自动化测试：绕过 6 小时节流
  if (process.env.LYRA_UPDATE_AUTO !== '1' && Date.now() - last < 6 * 3600 * 1000) return;
  const t = setTimeout(() => { check(false).catch(() => {}); }, 6000);
  if (t.unref) t.unref();
}

module.exports = {
  init, check, download, install, reset, scheduleAutoCheck, snapshot,
  compareVersions, pickAsset, RELEASE_PAGE, REPO,
  get state() { return state; },
};