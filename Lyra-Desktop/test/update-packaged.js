'use strict';
// 打包后 exe 的更新逻辑验证：只通过渲染层 IPC（lyra.invoke）驱动 asar 里真正的主进程 updater
// 覆盖：启动自动检查 → 侧栏提示 → 弹窗 → 镜像分段下载 → SHA256 → 安装 dry-run → 真实 GitHub 检查
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const crypto = require('crypto');

const OUT = path.join(__dirname, 'shots');
fs.mkdirSync(OUT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const results = [];
const check = (name, ok, extra = '') => { results.push({ name, ok: !!ok, extra }); console.log('[pkg-update-test]', ok ? 'PASS' : 'FAIL', name, extra); };

const FILE_BUF = Buffer.alloc(4 * 1024 * 1024);
for (let i = 0; i < FILE_BUF.length; i++) FILE_BUF[i] = (i * 17 + (i >> 7)) & 0xff;
const FILE_SHA = crypto.createHash('sha256').update(FILE_BUF).digest('hex');
const ASSET_NAME = 'Lyra-Setup-9.9.9.exe';
const GH_ASSET_URL = `https://github.com/huangziyao12/Lyra/releases/download/v9.9.9/${ASSET_NAME}`;

function rangeOf(req, total) {
  const m = /bytes=(\d+)-(\d*)/.exec(req.headers.range || '');
  if (!m) return null;
  const start = parseInt(m[1], 10);
  const end = m[2] ? Math.min(parseInt(m[2], 10), total - 1) : total - 1;
  return { start, end, probe: m[1] === '0' && m[2] === '262143' };
}
function sendBuf(req, res, buf, delay = 0) {
  const rg = rangeOf(req, buf.length);
  const start = rg ? rg.start : 0;
  const end = rg ? rg.end : buf.length - 1;
  const headers = { 'Content-Type': 'application/octet-stream', 'Accept-Ranges': 'bytes', 'Content-Length': end - start + 1 };
  if (rg) res.writeHead(206, Object.assign(headers, { 'Content-Range': `bytes ${start}-${end}/${buf.length}` }));
  else res.writeHead(200, headers);
  if (delay) setTimeout(() => res.end(buf.subarray(start, end + 1)), delay);
  else res.end(buf.subarray(start, end + 1));
}

function makeServer() {
  const log = [];
  const server = http.createServer((req, res) => {
    const u = decodeURIComponent(req.url || '');
    log.push(req.headers.range || '-');
    if (u.startsWith('/release')) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({
        tag_name: 'v9.9.9', name: 'Lyra 9.9.9', body: '## 更新内容\n- 打包版在线更新验证\n- 多源并发镜像加速',
        html_url: 'https://github.com/huangziyao12/Lyra/releases/tag/v9.9.9',
        assets: [{ name: ASSET_NAME, size: FILE_BUF.length, browser_download_url: GH_ASSET_URL, digest: 'sha256:' + FILE_SHA }],
      }));
      return;
    }
    if (u.startsWith('/good/')) { const rg = rangeOf(req, FILE_BUF.length); if (rg && rg.probe) { sendBuf(req, res, FILE_BUF, 120); return; } sendBuf(req, res, FILE_BUF); return; }
    if (u.startsWith('/dead/')) { res.writeHead(502); res.end('bad gateway'); return; }
    res.writeHead(404); res.end('nope');
  });
  return { server, log };
}

module.exports = async function (win, app) {
  const run = (c) => win.webContents.executeJavaScript(c, true);
  const shot = async (n) => { const img = await win.webContents.capturePage(); fs.writeFileSync(path.join(OUT, n), img.toPNG()); };
  const { server, log } = makeServer();
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const port = server.address().port;
  const base = `http://127.0.0.1:${port}`;
  const tmpDir = path.join(os.tmpdir(), 'lyra-pkg-update-' + Date.now());
  const envKeys = ['LYRA_UPDATE_API', 'LYRA_UPDATE_MIRRORS', 'LYRA_UPDATE_DIR', 'LYRA_UPDATE_INSTALL_DRYRUN', 'LYRA_UPDATE_AUTO'];
  const save = {};
  for (const k of envKeys) save[k] = process.env[k];
  const errs = [];
  win.webContents.on('console-message', (_e, level, message) => { if (level >= 2) errs.push(message); });

  try {
    await sleep(400);
    const info = JSON.parse(await run(`lyra.invoke('app:info').then(JSON.stringify)`));
    const pkgVer = require('../package.json').version;
    check('打包版版本号', info.version === pkgVer && !info.isDev, `version=${info.version} isDev=${info.isDev}`);

    // 0. 真实 GitHub：应用启动时还没有测试环境变量，手动检查应返回已是最新
    const real = JSON.parse(await run(`lyra.invoke('update:check', true).then(JSON.stringify)`));
    check('真实 GitHub 检查返回已是最新', real.status === 'up-to-date' && real.currentVersion === pkgVer, `status=${real.status} err=${real.error || '-'}`);

    // 1. 启动自动检查（6 秒定时器 + LYRA_UPDATE_AUTO=1 绕过 6h 节流）
    process.env.LYRA_UPDATE_API = `${base}/release`;
    process.env.LYRA_UPDATE_DIR = tmpDir;
    process.env.LYRA_UPDATE_INSTALL_DRYRUN = '1';
    process.env.LYRA_UPDATE_MIRRORS = JSON.stringify([
      { id: 'dead', name: '失效镜像', prefix: `${base}/dead/` },
      { id: 'good', name: '测试镜像', prefix: `${base}/good/` },
    ]);
    let auto = null;
    for (let i = 0; i < 40; i++) {
      const st = JSON.parse(await run(`lyra.invoke('update:state').then(JSON.stringify)`));
      if (st.status === 'available') { auto = st; break; }
      await sleep(300);
    }
    check('启动后自动检查发现新版本', !!auto && auto.latest && auto.latest.version === '9.9.9', `status=${auto && auto.status}`);
    await sleep(500);
    const pill = await run(`(() => { const el = document.querySelector('#sideUpdate'); return el && getComputedStyle(el).display !== 'none' ? document.querySelector('#sideUpdateText').textContent : ''; })()`);
    check('侧栏出现更新入口', /发现新版本 v9\.9\.9/.test(pill || ''), String(pill));
    await shot('26-pkg-update-pill.png');

    // 2. 点击侧栏入口 → 弹窗 → 下载 → 校验
    await run(`document.querySelector('#sideUpdate').click()`);
    await sleep(700);
    const btn0 = await run(`(document.querySelector('#updAction') || {}).textContent || ''`);
    check('弹窗按钮为「立即更新」', btn0 === '立即更新', btn0);
    await run(`document.querySelector('#updAction').click()`);
    let done = null;
    for (let i = 0; i < 80; i++) {
      const st = JSON.parse(await run(`lyra.invoke('update:state').then(JSON.stringify)`));
      if (st.status === 'downloaded' || st.status === 'error') { done = st; break; }
      await sleep(250);
    }
    check('镜像分段下载完成', !!done && done.status === 'downloaded', `status=${done && done.status} mirror=${done && done.progress.mirrorName} err=${done && done.error}`);
    const file = path.join(tmpDir, ASSET_NAME);
    const sha = fs.existsSync(file) ? crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex') : '';
    check('安装包 SHA256 与 digest 一致', sha === FILE_SHA, `size=${fs.existsSync(file) ? fs.statSync(file).size : 0}`);
    await sleep(500);
    const btn1 = await run(`(document.querySelector('#updAction') || {}).textContent || ''`);
    check('弹窗变为「立即安装并重启」', btn1 === '立即安装并重启', btn1);
    await shot('27-pkg-update-ready.png');

    // 3. 安装（dry-run，只验证走通 IPC 且不真的拉起安装器）
    await run(`document.querySelector('#updAction').click()`);
    await sleep(700);
    const afterInstall = JSON.parse(await run(`lyra.invoke('update:state').then(JSON.stringify)`));
    check('安装 dry-run 通过', afterInstall.status === 'downloaded', afterInstall.status);

    // 4. 收尾：清理测试环境变量，回到设置页
    for (const k of ['LYRA_UPDATE_API', 'LYRA_UPDATE_MIRRORS', 'LYRA_UPDATE_DIR']) delete process.env[k];
    await run(`__LYRA__.App.closeModal()`);
    await run(`__LYRA__.App.navigate('settings')`);
    await sleep(600);
    const statusText = await run(`(document.querySelector('#updateStatus') || {}).textContent || ''`);
    check('设置页显示更新已就绪', /新版本 v9\.9\.9 已下载/.test(statusText), statusText);
    check('测试源无异常报错', errs.length === 0, errs.slice(0, 2).join(' | '));
    check('测试镜像收到 Range 请求', log.some((r) => /^bytes=\d+-\d+$/.test(r) && !r.startsWith('bytes=0-262143') && !r.startsWith('bytes=0-')), log.slice(-8).join(','));
  } catch (e) {
    check('测试异常', false, e && e.stack ? e.stack.split('\n').slice(0, 4).join(' / ') : String(e));
  } finally {
    for (const k of envKeys) { if (save[k] === undefined) delete process.env[k]; else process.env[k] = save[k]; }
    try { server.close(); } catch (_) {}
    try { fs.rmSync(tmpDir, { recursive: true, force: true }); } catch (_) {}
  }
  const failed = results.filter((r) => !r.ok);
  fs.writeFileSync(path.join(__dirname, 'update-packaged-report.txt'), `打包版更新逻辑测试 ${new Date().toLocaleString('zh-CN')}\n共 ${results.length} 项，通过 ${results.length - failed.length} 项，失败 ${failed.length} 项\n\n` + results.map((r) => `${r.ok ? 'PASS' : 'FAIL'}  ${r.name}${r.extra ? '  [' + r.extra + ']' : ''}`).join('\n') + '\n', 'utf8');
  console.log(`[pkg-update-test] 共 ${results.length} 项，通过 ${results.length - failed.length}，失败 ${failed.length}`);
};