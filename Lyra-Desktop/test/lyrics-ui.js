'use strict';
const fs = require('fs');
const path = require('path');
const { BrowserWindow } = require('electron');

const OUT = path.join(__dirname, 'shots');
fs.mkdirSync(OUT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

module.exports = async function (win, app) {
  const logs = [];
  win.webContents.on('console-message', (_e, level, message, line, source) => {
    logs.push(`[renderer:${level}] ${message} (${source}:${line})`);
  });
  const run = (code) => win.webContents.executeJavaScript(code, true);
  const waitFor = async (fn, timeout = 12000) => {
    const start = Date.now();
    while (Date.now() - start < timeout) {
      try { if (await fn()) return true; } catch (_) {}
      await sleep(250);
    }
    return false;
  };
  const shot = async (w, name) => {
    const img = await w.webContents.capturePage();
    fs.writeFileSync(path.join(OUT, name), img.toPNG());
    console.log('[shot]', name, img.getSize());
  };
  const log = (...a) => console.log('[lyrics-test]', ...a);

  await sleep(700);
  await run(`__LYRA__.App.navigate('settings')`);
  const settingsOk = await waitFor(() => run(`!!document.querySelector('.settings-shell') && !!document.querySelector('#sec-lyrics')`));
  log('settings page rendered:', settingsOk);
  log('sections:', await run(`JSON.stringify(Array.from(document.querySelectorAll('.settings-main .setting-card')).map(x => x.id))`));
  log('lyrics controls:', await run(`JSON.stringify({enabled: !!document.querySelector('#lyrEnabled'), lock: !!document.querySelector('#lyrLock'), size: document.querySelectorAll('#lyrSize button').length, range: !!document.querySelector('#lyrOpacity'), reset: !!document.querySelector('#lyrReset'), scToggle: !!document.querySelector('#scGlobal'), scStatus: (document.querySelector('#scStatus')||{}).textContent})`));
  log('global shortcuts status:', await run(`lyra.invoke('shortcuts:status')`));
  await sleep(400);
  await shot(win, '20-settings.png');

  const getLyricsWin = () => BrowserWindow.getAllWindows().find((w) => !w.isDestroyed() && w !== win && /桌面歌词/.test(w.getTitle() || ''));
  const lyrOk = await waitFor(() => !!getLyricsWin(), 8000);
  log('lyrics window exists:', lyrOk, 'visible:', lyrOk ? getLyricsWin().isVisible() : false);
  let lyr = getLyricsWin();
  if (lyr) {
    await sleep(700);
    await shot(lyr, '21-lyrics.png');
    log('lyrics DOM:', await lyr.webContents.executeJavaScript(`JSON.stringify({main: document.querySelector('#main').textContent, title: document.querySelector('#title').textContent, size: document.documentElement.dataset.size})`));
  }

  // 同步歌词数据
  await run(`lyra.invoke('lyrics:sync', {hasSong:true, playing:true, title:'晴天', artist:'周杰伦', text:'故事的小黄花', translation:'The little yellow flower of the story', nextText:'从出生那年就飘着', index:1, total:10})`);
  await sleep(400);
  if (lyr) log('lyrics synced DOM:', await lyr.webContents.executeJavaScript(`JSON.stringify({main: document.querySelector('#main').textContent, sub: document.querySelector('#translation').textContent, next: document.querySelector('#next').textContent})`));
  if (lyr) await shot(lyr, '22-lyrics-synced.png');

  // 字号切换
  await run(`document.querySelector('#lyrSize button[data-lyr-size="lg"]').click()`);
  await sleep(400);
  if (lyr) log('font size after lg:', await lyr.webContents.executeJavaScript(`getComputedStyle(document.querySelector('#main')).fontSize + ' / data-size=' + document.documentElement.dataset.size`));
  if (lyr) await shot(lyr, '23-lyrics-lg.png');

  // 关闭 / 重开
  await run(`document.querySelector('#lyrEnabled').click()`);
  await sleep(500);
  log('after disable visible:', lyr ? lyr.isVisible() : null, 'state:', await run(`lyra.invoke('lyrics:getState')`));
  await run(`document.querySelector('#lyrEnabled').click()`);
  await sleep(500);
  log('after enable visible:', lyr ? lyr.isVisible() : null, 'state:', await run(`lyra.invoke('lyrics:getState')`));

  // 锁定状态
  await run(`document.querySelector('#lyrLock').click()`);
  await sleep(300);
  log('after lock:', await run(`lyra.invoke('lyrics:getState')`));
  await run(`document.querySelector('#lyrLock').click()`);

  // 快捷键开关
  await run(`document.querySelector('#scGlobal').click()`);
  await sleep(400);
  log('sc off status:', await run(`lyra.invoke('shortcuts:status')`));
  await run(`document.querySelector('#scGlobal').click()`);
  await sleep(400);
  log('sc on status:', await run(`lyra.invoke('shortcuts:status')`));

  console.log('[logs]', logs.slice(0, 12).join('\n'));
};
