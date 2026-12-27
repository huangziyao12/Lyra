'use strict';
// 真实公网镜像测速验证：mock 一个“新版本” feed，但安装包地址/大小/SHA256 都指向 GitHub v2.6.6 的真实 Release 附件
// 走真实的 gh-proxy.com / ghproxy.net / hk.gh-proxy.com / ghfast.top / GitHub 直连 并发测速，自动选最快的下载并校验哈希
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const https = require('https');
const crypto = require('crypto');

const updater = require(path.join(__dirname, '../src/main/updater.js'));
const OUT = path.join(__dirname, 'shots');
fs.mkdirSync(OUT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function httpsJson(url) {
  return new Promise((resolve, reject) => {
    https.get(url, { headers: { 'User-Agent': 'Lyra-Desktop-Updater/1.0', Accept: 'application/vnd.github+json' } }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        try { resolve(JSON.parse(Buffer.concat(chunks).toString('utf8'))); } catch (e) { reject(e); }
      });
    }).on('error', reject);
  });
}

module.exports = async function (win) {
  const run = (c) => win.webContents.executeJavaScript(c, true);
  const lines = [];
  const log = (...a) => { const s = a.join(' '); lines.push(s); console.log('[update-real]', s); };
  const envKeys = ['LYRA_UPDATE_API', 'LYRA_UPDATE_MIRRORS', 'LYRA_UPDATE_DIR', 'LYRA_UPDATE_INSTALL_DRYRUN'];
  const save = {};
  for (const k of envKeys) save[k] = process.env[k];
  let server = null;
  const tmpDir = path.join(os.tmpdir(), 'lyra-update-real-' + Date.now());
  try {
    // 从 GitHub API 现取真实附件信息
    const rel = await httpsJson('https://api.github.com/repos/huangziyao12/Lyra/releases/tags/v2.6.6');
    const asset = (rel.assets || []).find((a) => /^Lyra-Setup-2\.6\.6\.exe$/i.test(a.name || ''));
    if (!asset) throw new Error('未找到 v2.6.6 Setup 附件');
    log('真实附件:', asset.name, (asset.size / 1048576).toFixed(1) + 'MB', asset.digest);
    log('附件直链:', asset.browser_download_url);

    const feed = {
      tag_name: 'v9.9.9', name: 'Lyra 9.9.9 (real-mirror-test)', body: '真实镜像测速验证', html_url: rel.html_url,
      assets: [{ name: asset.name, size: asset.size, browser_download_url: asset.browser_download_url, digest: asset.digest }],
    };
    server = http.createServer((req, res) => { res.writeHead(200, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(feed)); });
    await new Promise((r) => server.listen(0, '127.0.0.1', r));
    const port = server.address().port;

    updater.reset();
    process.env.LYRA_UPDATE_API = `http://127.0.0.1:${port}/release`;
    delete process.env.LYRA_UPDATE_MIRRORS; // 用默认真实镜像表
    process.env.LYRA_UPDATE_DIR = tmpDir;
    process.env.LYRA_UPDATE_INSTALL_DRYRUN = '1';

    let st = await updater.check(true);
    log('check:', st.status, st.latest && st.latest.version, 'asset size', st.latest && st.latest.asset.size);
    if (st.status !== 'available') throw new Error('check 未返回 available: ' + st.status + ' ' + st.error);

    // 把主进程最新的更新状态同步给渲染层（测试里直接调了 updater.check，不经过 IPC 的 check 返回值）
    win.webContents.send('update:state', updater.snapshot());
    await run(`__LYRA__.App.showUpdateDialog()`);
    await sleep(700);
    const t0 = Date.now();
    await run(`document.querySelector('#updAction').click()`);
    let done = null;
    let midShot = false;
    let lastKey = '';
    let lastPctLog = 0;
    for (let i = 0; i < 1100; i++) {
      const s = updater.snapshot();
      const key = s.status + '|' + s.progress.mirrorId + '|' + (s.error || '');
      const now = Date.now();
      if (key !== lastKey || (s.status === 'downloading' && now - lastPctLog > 5000)) {
        lastKey = key;
        lastPctLog = now;
        log(`  [${((now - t0) / 1000).toFixed(1)}s] ${s.status} mirror=${s.progress.mirrorId || '-'} pct=${(s.progress.percent || 0).toFixed(1)}% recv=${((s.progress.received || 0) / 1048576).toFixed(1)}MB speed=${((s.progress.speed || 0) / 1048576).toFixed(2)}MB/s ${s.error || ''}`);
      }
      if (!midShot && s.status === 'downloading' && s.progress.percent > 8 && s.progress.mirrorName) {
        midShot = true;
        const img = await win.webContents.capturePage(); fs.writeFileSync(path.join(OUT, '24-update-real-progress.png'), img.toPNG());
        log('下载中:', `pct=${s.progress.percent.toFixed(1)}%`, `mirror=${s.progress.mirrorName}`, `speed=${(s.progress.speed / 1048576).toFixed(2)}MB/s`, 'sources=' + JSON.stringify(s.progress.sources));
      }
      if (s.status === 'downloaded' || s.status === 'error') { done = s; break; }
      await sleep(250);
    }
    const elapsed = (Date.now() - t0) / 1000;
    if (!done) throw new Error('下载超时');
    log('结果:', done.status, 'mirror=' + done.progress.mirrorId, done.progress.mirrorName, 'err=' + (done.error || '-'));
    log('耗时:', elapsed.toFixed(1) + 's', '平均速度:', (asset.size / 1048576 / elapsed).toFixed(2) + 'MB/s', '备选源顺序:', JSON.stringify(done.progress.sources));
    const file = path.join(tmpDir, asset.name);
    const okFile = fs.existsSync(file);
    let shaOk = false;
    if (okFile) {
      const h = crypto.createHash('sha256');
      await new Promise((resolve, reject) => { const rs = fs.createReadStream(file); rs.on('data', (c) => h.update(c)); rs.on('end', resolve); rs.on('error', reject); });
      shaOk = ('sha256:' + h.digest('hex')) === asset.digest;
    }
    log('文件存在:', okFile, 'SHA256 与 GitHub digest 一致:', shaOk);
    await sleep(400);
    const img = await win.webContents.capturePage(); fs.writeFileSync(path.join(OUT, '25-update-real-ready.png'), img.toPNG());
    log('VERDICT:', done.status === 'downloaded' && okFile && shaOk ? 'PASS' : 'FAIL');
  } catch (e) {
    log('ERROR:', e && e.message ? e.message : String(e));
    log('VERDICT: FAIL');
  } finally {
    for (const k of envKeys) { if (save[k] === undefined) delete process.env[k]; else process.env[k] = save[k]; }
    try { server && server.close(); } catch (_) {}
    try { fs.rmSync(tmpDir, { recursive: true, force: true }); } catch (_) {}
    fs.writeFileSync(path.join(__dirname, 'update-real-report.txt'), `真实镜像下载测试 ${new Date().toLocaleString('zh-CN')}\n${lines.join('\n')}\n`, 'utf8');
  }
};