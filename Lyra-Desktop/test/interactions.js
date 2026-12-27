'use strict';
// 交互冒烟：切歌 / 模式 / 喜欢 / 右键菜单 / 歌单内搜索 / 音质切换 / 本地下载优先播放
const fs = require('fs');
const path = require('path');
const OUT = path.join(__dirname, 'shots');
fs.mkdirSync(OUT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

module.exports = async function (win) {
  const logs = [];
  win.webContents.on('console-message', (_e, level, message) => {
    if (level >= 2) logs.push(`[console:${level}] ${message}`);
  });
  const run = (c) => win.webContents.executeJavaScript(c, true);
  const shot = async (n) => { const img = await win.webContents.capturePage(); fs.writeFileSync(path.join(OUT, n), img.toPNG()); };
  const waitFor = async (expr, timeout = 20000) => {
    const start = Date.now();
    while (Date.now() - start < timeout) {
      try { if (await run(expr)) return true; } catch (_) {}
      await sleep(250);
    }
    return false;
  };
  const log = (...a) => console.log('[inter]', ...a);
  const st = () => run(`(() => { const s = __LYRA__.Player.state; return JSON.stringify({name: s.current && s.current.name, idx: s.index, playing: s.playing, loading: s.loading, mode: s.mode, level: s.level, local: s.local, t: Math.round(s.currentTime), dur: Math.round(s.duration), q: s.quality}); })()`);

  await sleep(500);
  await waitFor(`document.querySelectorAll('#homePlaylists .card').length > 0`);
  await run(`__LYRA__.App.navigate('playlist', {id: 3778678})`);
  await waitFor(`document.querySelectorAll('#plSongs .song-row').length > 10`);

  // 1. 播放第 2 首
  await run(`document.querySelectorAll('#plSongs .song-row')[1].click()`);
  await waitFor(`(() => { const s = __LYRA__.Player.state; return s.current && !s.loading; })()`);
  await sleep(1200);
  log('play #2:', await st());
  const firstName = JSON.parse(await st()).name;

  // 2. 下一首
  await run(`document.querySelector('#pbNext').click()`);
  await sleep(1500);
  const afterNext = JSON.parse(await st());
  log('after next:', afterNext.name, 'changed =', afterNext.name !== firstName, 'idx =', afterNext.index);

  // 3. 上一首（回到开头逻辑：若 >3s 先回 0）
  await run(`__LYRA__.Player.seek(0); __LYRA__.Player.prev()`);
  await sleep(1300);
  log('after prev:', await st());

  // 4. 播放模式循环
  const modes = [];
  for (let i = 0; i < 3; i++) {
    await run(`document.querySelector('#pbMode').click()`);
    await sleep(150);
    modes.push(JSON.parse(await st()).mode);
  }
  log('mode cycle:', modes.join(' -> '));

  // 5. 喜欢 / 取消喜欢
  await run(`document.querySelector('#pbLike').click()`);
  await sleep(400);
  log('liked size =', await run(`__LYRA__.S.likedIds.size`), 'like btn liked =', await run(`document.querySelector('#pbLike').classList.contains('liked')`));
  await run(`__LYRA__.App.navigate('liked')`);
  await sleep(900);
  log('liked view rows =', await run(`document.querySelectorAll('#lkSongs .song-row').length`));
  await shot('16-liked.png');

  // 6. 右键菜单（在歌单页）
  await run(`__LYRA__.App.navigate('playlist', {id: 3778678})`);
  await waitFor(`document.querySelectorAll('#plSongs .song-row').length > 10`);
  await sleep(600);
  await run(`(() => { const row = document.querySelectorAll('#plSongs .song-row')[2]; const r = row.getBoundingClientRect(); row.dispatchEvent(new MouseEvent('contextmenu', {bubbles: true, clientX: r.left + 300, clientY: r.top + 20})); })()`);
  await sleep(500);
  log('ctx menu open =', await run(`document.querySelector('#ctxMenu').classList.contains('open')`), 'items =', await run(`document.querySelectorAll('#ctxMenu .ctx-item').length`));
  await shot('17-context-menu.png');
  await run(`document.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true}))`);
  await sleep(200);

  // 7. 歌单内搜索
  await run(`(() => { const el = document.querySelector('#plFilter'); el.value = '周杰伦'; el.dispatchEvent(new Event('input', {bubbles: true})); })()`);
  await sleep(500);
  log('filter rows =', await run(`document.querySelectorAll('#plSongs .song-row').length`), 'count text =', await run(`document.querySelector('#plCount').textContent`));
  await run(`(() => { const el = document.querySelector('#plFilter'); el.value = ''; el.dispatchEvent(new Event('input', {bubbles: true})); })()`);
  await sleep(400);

  // 8. 音质切换（无损）再切回极高
  await run(`document.querySelector('#pbQuality').click()`);
  await sleep(350);
  log('quality menu open =', await run(`document.querySelector('#ctxMenu').classList.contains('open')`), 'items =', await run(`document.querySelectorAll('#ctxMenu .ctx-item').length`));
  await shot('18-quality-menu.png');
  await run(`document.querySelector('#ctxMenu .ctx-item[data-key="q:lossless"]').click()`);
  await sleep(3500);
  log('after switch lossless:', await st(), 'label =', await run(`document.querySelector('#pbQuality').textContent`));
  await run(`document.querySelector('#pbQuality').click()`);
  await sleep(300);
  await run(`document.querySelector('#ctxMenu .ctx-item[data-key="q:exhigh"]').click()`);
  await sleep(3000);
  log('back exhigh:', await st());

  // 9. 下载当前歌曲 -> 切下一首 -> 切回 -> 应优先本地文件
  const curId = JSON.parse(await st()).name;
  await run(`__LYRA__.App.downloadSong(__LYRA__.Player.state.current, 'exhigh')`);
  const done = await waitFor(`__LYRA__.S.downloads.some(d => d.status === 'done')`, 40000);
  log('download done =', done, JSON.stringify(await run(`__LYRA__.S.downloads.map(d => ({id: d.id, status: d.status, p: Math.round((d.progress||0)*100), path: d.path, err: d.error}))`)));
  await run(`document.querySelector('#pbNext').click()`);
  await sleep(1600);
  await run(`document.querySelector('#pbPrev').click()`);
  await sleep(2500);
  log('replay downloaded:', curId, '->', await st());

  // 10. 队列移除 / 添加下一首播放
  await run(`(() => { const s = __LYRA__.Player.state.current; __LYRA__.Player.addNext(s); })()`);
  await sleep(300);
  log('queue length =', await run(`__LYRA__.Player.state.queue.length`));

  // 11. 歌单收藏按钮（未登录应报错提示，不崩溃）
  await run(`document.querySelector('#plSub').click()`);
  await sleep(800);

  console.log('[inter-logs]', logs.slice(0, 15).join('\n'));
};