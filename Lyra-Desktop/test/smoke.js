'use strict';
// 冒烟测试：由 LYRA_TEST=test/smoke.js 环境变量触发，主进程在页面加载完成后执行
const fs = require('fs');
const path = require('path');

const OUT = path.join(__dirname, 'shots');
fs.mkdirSync(OUT, { recursive: true });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

module.exports = async function (win, app) {
  const logs = [];
  win.webContents.on('console-message', (_e, level, message, line, source) => {
    logs.push(`[renderer:${level}] ${message} (${source}:${line})`);
  });
  const run = (code) => win.webContents.executeJavaScript(code, true);
  const shot = async (name) => {
    const img = await win.webContents.capturePage();
    fs.writeFileSync(path.join(OUT, name), img.toPNG());
    console.log('[shot]', name, img.getSize());
  };
  const waitFor = async (expr, timeout = 15000) => {
    const start = Date.now();
    while (Date.now() - start < timeout) {
      try { if (await run(expr)) return true; } catch (_) {}
      await sleep(250);
    }
    return false;
  };
  const log = (...a) => console.log('[smoke]', ...a);

  await sleep(400);
  log('app ready, title =', await run('document.title'));
  const homeOk = await waitFor(`document.querySelectorAll('#homePlaylists .card').length > 0`);
  log('home loaded:', homeOk, 'cards =', await run(`document.querySelectorAll('#homePlaylists .card').length`));
  await sleep(1200); // 等图片加载
  await shot('01-home.png');

  // 搜索
  await run(`__LYRA__.App.navigate('search', {q: '周杰伦'})`);
  const searchOk = await waitFor(`document.querySelectorAll('#searchSongs .song-row').length > 0`);
  log('search loaded:', searchOk, 'rows =', await run(`document.querySelectorAll('#searchSongs .song-row').length`));
  await sleep(900);
  await shot('02-search.png');

  // 歌单详情（热歌榜）
  await run(`__LYRA__.App.navigate('playlist', {id: 3778678})`);
  const plOk = await waitFor(`document.querySelectorAll('#plSongs .song-row').length > 0`, 20000);
  log('playlist loaded:', plOk, 'rows =', await run(`document.querySelectorAll('#plSongs .song-row').length`));
  await sleep(1100);
  await shot('03-playlist.png');

  // 播放第一首
  await run(`document.querySelector('#plPlay').click()`);
  const playOk = await waitFor(`(() => { const s = __LYRA__.Player.state; return s.current && (s.playing || !s.loading); })()`, 20000);
  const pstate = await run(`(() => { const s = __LYRA__.Player.state; return {name: s.current && s.current.name, playing: s.playing, local: s.local, level: s.level, trial: s.trial, dur: s.duration, t: s.currentTime, lyrics: s.lyrics && s.lyrics.lines.length, src: (document.querySelector('audio') ? '' : '')}; })()`);
  log('play started:', playOk, JSON.stringify(pstate));
  await sleep(2500);
  const pstate2 = await run(`(() => { const s = __LYRA__.Player.state; return {playing: s.playing, t: Math.round(s.currentTime), dur: Math.round(s.duration), lyricIdx: s.lyricIndex, lyrics: s.lyrics && s.lyrics.lines.length, trial: s.trial, local: s.local}; })()`);
  log('after 2.5s:', JSON.stringify(pstate2));
  await shot('04-playing.png');

  // 全屏播放页
  await run(`document.querySelector('#pbCover').click()`);
  await sleep(1300);
  await shot('05-overlay.png');
  log('overlay lyrics lines =', await run(`document.querySelectorAll('.lyric-line').length`), 'active =', await run(`document.querySelectorAll('.lyric-line.active').length`));

  // 纯歌词
  await run(`document.querySelector('#ovPureLyrics').click()`);
  await sleep(700);
  await shot('06-overlay-pure.png');
  await run(`document.querySelector('#ovPureLyrics').click()`);

  // 队列
  await run(`document.querySelector('#ovQueue').click()`);
  await sleep(600);
  await shot('07-queue.png');
  await run(`document.querySelector('#ovQueue').click()`);
  await run(`document.querySelector('#ovClose').click()`);
  await sleep(500);

  // 私人 FM 页面
  await run(`__LYRA__.App.navigate('fm')`);
  await waitFor(`document.querySelector('.fm-card') !== null`, 15000);
  await sleep(900);
  await shot('08-fm.png');

  // 我的 / 登录弹窗
  await run(`__LYRA__.App.navigate('mine')`);
  await sleep(700);
  await shot('09-mine.png');
  await run(`__LYRA__.App.openLogin('qr')`);
  await waitFor(`document.querySelector('.qr-frame img') !== null`, 8000);
  await sleep(600);
  await shot('10-login-qr.png');
  await run(`__LYRA__.App.closeModal()`);

  // 设置页
  await run(`__LYRA__.App.navigate('settings')`);
  await sleep(900);
  await shot('11-settings.png');

  // 下载
  await run(`__LYRA__.App.downloadSong(__LYRA__.Player.state.current, 'exhigh')`);
  await sleep(3500);
  log('downloads =', await run(`JSON.stringify(__LYRA__.S.downloads.map(d => ({id: d.id, status: d.status, progress: Math.round((d.progress||0)*100), received: d.received, total: d.total, err: d.error})))`));
  await run(`__LYRA__.App.navigate('downloads')`);
  await sleep(900);
  await shot('12-downloads.png');

  // 最近播放
  await run(`__LYRA__.App.navigate('history')`);
  await sleep(800);
  await shot('13-history.png');

  // 浅色主题首页
  await run(`__LYRA__.App.applyTheme('light')`);
  await run(`__LYRA__.App.navigate('home')`);
  await sleep(1200);
  await shot('14-home-light.png');
  await run(`__LYRA__.App.navigate('playlist', {id: 3778678})`);
  await sleep(1400);
  await shot('15-playlist-light.png');
  await run(`__LYRA__.App.applyTheme('dark')`);

  console.log('[smoke-logs]', logs.filter((l) => !l.includes('Electron Security Warning')).slice(0, 30).join('\n'));
};