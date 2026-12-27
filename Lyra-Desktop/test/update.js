'use strict';
// 更新逻辑测试：版本比较 / 真实 GitHub 检查 / 模拟新版 feed / 镜像测速选优 / 卡断换源断点续传 / SHA256 校验 / 界面弹窗
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const crypto = require('crypto');

const OUT = path.join(__dirname, 'shots');
fs.mkdirSync(OUT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const updater = require(path.join(__dirname, '../src/main/updater.js'));
const APP_VER = require('../package.json').version;

const results = [];
const check = (name, ok, extra = '') => { results.push({ name, ok: !!ok, extra }); console.log('[update-test]', ok ? 'PASS' : 'FAIL', name, extra); };

// 4MB 确定性测试安装包内容
const FILE_BUF = Buffer.alloc(4 * 1024 * 1024);
for (let i = 0; i < FILE_BUF.length; i++) FILE_BUF[i] = (i * 31 + (i >> 8)) & 0xff;
const FILE_SHA = crypto.createHash('sha256').update(FILE_BUF).digest('hex');
const ASSET_NAME = 'Lyra-Setup-9.9.9.exe';
const GH_ASSET_URL = `https://github.com/huangziyao12/Lyra/releases/download/v9.9.9/${ASSET_NAME}`;

function rangeOf(req, total) {
  const h = req.headers.range || '';
  const m = /bytes=(\d+)-(\d*)/.exec(h);
  if (!m) return null;
  const start = parseInt(m[1], 10);
  const end = m[2] ? Math.min(parseInt(m[2], 10), total - 1) : total - 1;
  return { start, end, probe: m[1] === '0' && (m[2] === '131071' || m[2] === '262143') };
}

function sendBuf(req, res, buf, opts = {}) {
  const total = buf.length;
  const rg = rangeOf(req, total);
  const start = rg ? rg.start : 0;
  const end = rg ? rg.end : total - 1;
  const headers = { 'Content-Type': 'application/octet-stream', 'Accept-Ranges': 'bytes', 'Content-Length': end - start + 1 };
  if (rg) res.writeHead(206, Object.assign(headers, { 'Content-Range': `bytes ${start}-${end}/${total}` }));
  else res.writeHead(200, headers);
  if (opts.delayStart) {
    setTimeout(() => res.end(buf.subarray(start, end + 1)), opts.delayStart);
    return;
  }
  res.end(buf.subarray(start, end + 1));
}

function makeServer() {
  const log = [];
  const server = http.createServer((req, res) => {
    const u = decodeURIComponent(req.url || '');
    log.push(req.headers.range || '-');
    // ----- API feeds -----
    if (u.startsWith('/release')) {
      const bad = u.includes('bad');
      const old = u.includes('old');
      const ver = old ? '2.6.5' : '9.9.9';
      const payload = {
        tag_name: 'v' + ver, name: 'Lyra ' + ver, body: '## 更新内容\n- 新增「在线更新」检查与弹窗进度\n- 下载自动测速镜像加速，失败自动换源并断点续传\n- SHA256 完整性校验', html_url: `https://github.com/huangziyao12/Lyra/releases/tag/v${ver}`,
        assets: [{ name: `Lyra-Setup-${ver}.exe`, size: FILE_BUF.length, browser_download_url: GH_ASSET_URL, digest: bad ? 'sha256:' + '0'.repeat(64) : 'sha256:' + FILE_SHA }],
      };
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(payload));
      return;
    }
    // ----- mirrors：probe 为 Range bytes=0-131071 -----
    if (u.startsWith('/dead/')) { res.writeHead(503); res.end('down'); return; }
    if (u.startsWith('/slow/')) { sendBuf(req, res, FILE_BUF, { delayStart: 320 }); return; }
    if (u.startsWith('/fast/')) {
      // 测速阶段故意慢 260ms，让“会断流的镜像”先被选中，从而验证失败换源 + Range 续传
      const rg = rangeOf(req, FILE_BUF.length);
      if (rg && rg.probe) { setTimeout(() => sendBuf(req, res, FILE_BUF), 260); return; }
      sendBuf(req, res, FILE_BUF);
      return;
    }
    if (u.startsWith('/flaky/')) {
      const rg = rangeOf(req, FILE_BUF.length);
      if (rg && rg.probe) { sendBuf(req, res, FILE_BUF); return; } // 测速阶段表现最快
      // 真正下载：先发 1MB 再硬断，检验失败换源 + Range 续传
      const start = rg ? rg.start : 0;
      const end = FILE_BUF.length - 1;
      res.writeHead(206, { 'Content-Type': 'application/octet-stream', 'Accept-Ranges': 'bytes', 'Content-Range': `bytes ${start}-${end}/${FILE_BUF.length}`, 'Content-Length': end - start + 1 });
      const cut = Math.min(FILE_BUF.length, start + 1024 * 1024);
      res.write(FILE_BUF.subarray(start, cut));
      setTimeout(() => { try { res.destroy(); } catch (_) {} }, 60);
      return;
    }
    res.writeHead(404); res.end('nope');
  });
  return { server, log };
}

module.exports = async function (win) {
  const run = (c) => win.webContents.executeJavaScript(c, true);
  const shot = async (n) => { const img = await win.webContents.capturePage(); fs.writeFileSync(path.join(OUT, n), img.toPNG()); };
  const mainLogs = [];
  win.webContents.on('console-message', (_e, level, message) => { if (level >= 2) mainLogs.push(`[console:${level}] ${message}`); });

  const { server, log: reqLog } = makeServer();
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const port = server.address().port;
  const base = `http://127.0.0.1:${port}`;
  const tmpDir = path.join(os.tmpdir(), 'lyra-update-test-' + Date.now());

  const saveEnv = {};
  const envKeys = ['LYRA_UPDATE_API', 'LYRA_UPDATE_MIRRORS', 'LYRA_UPDATE_DIR', 'LYRA_UPDATE_INSTALL_DRYRUN'];
  for (const k of envKeys) saveEnv[k] = process.env[k];

  try {
    await sleep(600);

    // 1. 版本比较 / 附件选择（纯函数）
    check('compareVersions 2.6.6 < 2.6.7', updater.compareVersions('2.6.6', 'v2.6.7') === -1);
    check('compareVersions 2.6.6 == 2.6.6', updater.compareVersions('2.6.6', 'v2.6.6') === 0);
    check('compareVersions 2.10.0 > 2.9.9', updater.compareVersions('2.10.0', '2.9.9') === 1);
    check('pickAsset 优先 Setup', updater.pickAsset({ assets: [{ name: 'Lyra-Portable-9.exe' }, { name: 'Lyra-Setup-9.exe' }] }).name === 'Lyra-Setup-9.exe');
    check('pickAsset 回退 Portable', updater.pickAsset({ assets: [{ name: 'Lyra-Portable-9.exe' }] }).name === 'Lyra-Portable-9.exe');
    check('pickAsset x64 选 -x64 附件', updater.pickAsset({ assets: [
      { name: 'Lyra-Setup-2.6.8-ia32.exe' }, { name: 'Lyra-Setup-2.6.8-x64.exe' }, { name: 'Lyra-Portable-2.6.8-x64.exe' },
    ] }, 'x64').name === 'Lyra-Setup-2.6.8-x64.exe');
    check('pickAsset ia32 选 -ia32 附件', updater.pickAsset({ assets: [
      { name: 'Lyra-Setup-2.6.8-x64.exe' }, { name: 'Lyra-Setup-2.6.8-ia32.exe' }, { name: 'Lyra-Portable-2.6.8-ia32.exe' },
    ] }, 'ia32').name === 'Lyra-Setup-2.6.8-ia32.exe');
    check('pickAsset x64 不误选 ia32', updater.pickAsset({ assets: [
      { name: 'Lyra-Setup-2.6.8-ia32.exe' }, { name: 'Lyra-Portable-2.6.8-ia32.exe' },
    ] }, 'x64') === null);
    check('pickAsset 旧版无后缀附件兼容', updater.pickAsset({ assets: [{ name: 'Lyra-Setup-2.6.7.exe' }] }, 'ia32').name === 'Lyra-Setup-2.6.7.exe');

    // 2. 真实 GitHub（公开仓库，无 Token）：当前 2.6.6 应判定已是最新
    const real = await updater.check(true);
    check('真实 GitHub 检查', real.status === 'up-to-date' && real.currentVersion === APP_VER, `status=${real.status} current=${real.currentVersion} err=${real.error || '-'}`);

    // 3. 模拟源：发现新版本 → 弹窗界面
    updater.reset();
    process.env.LYRA_UPDATE_API = `${base}/release`;
    process.env.LYRA_UPDATE_DIR = tmpDir;
    process.env.LYRA_UPDATE_INSTALL_DRYRUN = '1';
    process.env.LYRA_UPDATE_MIRRORS = JSON.stringify([
      { id: 'dead', name: '失效镜像', prefix: `${base}/dead/` },
      { id: 'slow', name: '慢镜像', prefix: `${base}/slow/` },
      { id: 'flaky', name: '会断流的镜像', prefix: `${base}/flaky/` },
      { id: 'fast', name: '快速镜像', prefix: `${base}/fast/` },
    ]);
    let st = await updater.check(true);
    check('模拟 feed 发现新版本 9.9.9', st.status === 'available' && st.latest && st.latest.version === '9.9.9' && st.latest.asset.size === FILE_BUF.length, `status=${st.status}`);
    await sleep(400);
    const pillVisible = await run(`(() => { const el = document.querySelector('#sideUpdate'); return el && getComputedStyle(el).display !== 'none' && document.querySelector('#sideUpdateText').textContent; })()`);
    check('侧栏更新入口显示', /发现新版本 v9\.9\.9/.test(String(pillVisible || '')), String(pillVisible));
    await run(`__LYRA__.App.showUpdateDialog()`);
    await sleep(900);
    const dlg = await run(`JSON.stringify({ title: document.querySelector('.modal-head b') && document.querySelector('.modal-head b').textContent, btn: document.querySelector('#updAction') && document.querySelector('#updAction').textContent, notes: (document.querySelector('.upd-notes') || {}).textContent || '' })`);
    const dlgObj = JSON.parse(dlg);
    check('更新弹窗内容', dlgObj.title === '软件更新' && dlgObj.btn === '立即更新' && dlgObj.notes.includes('镜像加速'), dlg);
    await shot('19-update-dialog.png');

    // 4. 点击「立即更新」：镜像测速选优 → flaky 断流 → 换 fast 镜像 Range 续传 → SHA256 校验
    await run(`document.querySelector('#updAction').click()`);
    await sleep(900);
    const mid = await run(`JSON.stringify({ btn: document.querySelector('#updAction') && document.querySelector('#updAction').textContent, meta: (document.querySelector('.upd-meta') || {}).textContent || '' })`);
    await shot('20-update-progress.png');
    let done = null;
    for (let i = 0; i < 120; i++) {
      const s = updater.snapshot();
      if (s.status === 'downloaded' || (s.status === 'error' && i > 2)) { done = s; break; }
      await sleep(250);
    }
    check('下载完成（镜像并发/自动换源续传）', !!done && done.status === 'downloaded' && /快速镜像/.test(done.progress.mirrorName || ''), `status=${done && done.status} mirrorId=${done && done.progress.mirrorId} mirrorName=${done && done.progress.mirrorName} err=${done && done.error} mid=${mid}`);
    const file = path.join(tmpDir, ASSET_NAME);
    const gotHash = fs.existsSync(file) ? crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex') : '';
    check('安装包落盘且 SHA256 一致', gotHash === FILE_SHA, `size=${fs.existsSync(file) ? fs.statSync(file).size : 0}`);
    check('弹窗进入「立即安装并重启」', /^立即安装并重启$/.test(String(done && await run(`document.querySelector('#updAction').textContent`) || '')), '');
    await sleep(300);
    await shot('21-update-ready.png');

    // 5. 模拟点击安装（dry-run，不真的拉起安装器）
    await run(`document.querySelector('#updAction').click()`);
    await sleep(700);
    check('安装 dry-run 返回 ok 且文件存在', updater.snapshot().status === 'downloaded' && fs.existsSync(file), `status=${updater.snapshot().status}`);

    // 6. SHA256 被篡改：拒绝安装并提示校验失败
    updater.reset();
    fs.rmSync(tmpDir, { recursive: true, force: true });
    process.env.LYRA_UPDATE_API = `${base}/release-bad`;
    st = await updater.check(true);
    check('坏摘要 feed 发现新版本', st.status === 'available');
    const badRes = await updater.download();
    check('SHA256 不匹配被拦截', badRes.status === 'error' && /SHA256 校验失败/.test(badRes.error), `status=${badRes.status} err=${badRes.error} mirror=${badRes.progress && badRes.progress.mirrorId} sources=${JSON.stringify((badRes.progress && badRes.progress.sources) || [])} reqs=${reqLog.slice(-10).join(' | ')}`);
    check('校验失败后残留安装包已清理', !fs.existsSync(file));

    // 7. 远端更旧：判定已是最新
    updater.reset();
    process.env.LYRA_UPDATE_API = `${base}/release-old`;
    st = await updater.check(true);
    check(`远端 2.6.5 < 本地 ${APP_VER} → 已是最新`, st.status === 'up-to-date' && st.latest === null, `status=${st.status}`);

    // 8. 设置页：检查更新按钮 + 开关 + 真实 GitHub 结果
    delete process.env.LYRA_UPDATE_API;
    updater.reset();
    await run(`__LYRA__.App.closeModal()`);
    await run(`__LYRA__.App.navigate('settings')`);
    await sleep(1200);
    await shot('22-settings-update.png');
    await run(`document.querySelector('#setCheckUpdate').click()`);
    await sleep(3500);
    const setStatus = await run(`JSON.stringify({ status: (document.querySelector('#updateStatus') || {}).textContent, auto: (document.querySelector('#updAuto') || {}).textContent, mirror: (document.querySelector('#updMirror') || {}).textContent })`);
    const ss = JSON.parse(setStatus);
    check('设置页检查更新（真实 GitHub）', (ss.status || '').includes('已是最新版本 v' + APP_VER), setStatus);
    check('设置开关默认开启', ss.auto === '已开启' && ss.mirror === '已开启');
    // 切换开关持久化
    await run(`document.querySelector('#updMirror').click()`);
    await sleep(500);
    const offText = await run(`document.querySelector('#updMirror').textContent`);
    check('镜像加速开关可关闭', offText === '已关闭', offText);
    await run(`document.querySelector('#updMirror').click()`);
    await sleep(500);
    const onText = await run(`document.querySelector('#updMirror').textContent`);
    check('镜像加速开关可恢复', onText === '已开启', onText);
    await shot('23-settings-update-checked.png');

    check('渲染层无报错', mainLogs.length === 0, mainLogs.slice(0, 3).join(' | '));
    check('请求日志含 Range 续传', reqLog.some((r) => { const m = /^bytes=(\d+)-/.exec(r); return m && Number(m[1]) > 0; }), reqLog.slice(-14).join(','));
  } catch (e) {
    check('测试异常', false, e && e.stack ? e.stack.split('\n').slice(0, 4).join(' / ') : String(e));
  } finally {
    for (const k of envKeys) { if (saveEnv[k] === undefined) delete process.env[k]; else process.env[k] = saveEnv[k]; }
    server.close();
    try { fs.rmSync(tmpDir, { recursive: true, force: true }); } catch (_) {}
  }

  const failed = results.filter((r) => !r.ok);
  const report = results.map((r) => `${r.ok ? 'PASS' : 'FAIL'}  ${r.name}${r.extra ? '  [' + r.extra + ']' : ''}`).join('\n');
  fs.writeFileSync(path.join(__dirname, 'update-report.txt'), `更新逻辑测试 ${new Date().toLocaleString('zh-CN')}\n共 ${results.length} 项，通过 ${results.length - failed.length} 项，失败 ${failed.length} 项\n\n${report}\n`, 'utf8');
  console.log(`[update-test] 共 ${results.length} 项，通过 ${results.length - failed.length}，失败 ${failed.length}`);
};