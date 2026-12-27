'use strict';
// 2.6.8 UI 检查：歌词滚轮浏览、音质按钮位置、纯歌词模式按钮布局
const fs = require('fs');
const path = require('path');

const OUT = path.join(__dirname, 'shots');
fs.mkdirSync(OUT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const results = [];
const check = (name, ok, extra = '') => { results.push({ name, ok: !!ok }); console.log(`[ui268] ${ok ? 'PASS' : 'FAIL'} ${name}${extra ? ' — ' + extra : ''}`); };

module.exports = async function (win) {
  const logs = [];
  win.webContents.on('console-message', (_e, level, message, line, source) => {
    if (level >= 3) logs.push(`[renderer:${level}] ${message} (${source}:${line})`);
  });
  const run = (code) => win.webContents.executeJavaScript(code, true);
  const shot = async (name) => {
    const img = await win.webContents.capturePage();
    fs.writeFileSync(path.join(OUT, name), img.toPNG());
    console.log('[shot]', name, img.getSize());
  };
  const waitFor = async (expr, timeout = 20000) => {
    const start = Date.now();
    while (Date.now() - start < timeout) {
      try { if (await run(expr)) return true; } catch (_) {}
      await sleep(250);
    }
    return false;
  };

  await sleep(500);
  // 播放热歌榜第一首
  await run(`__LYRA__.App.navigate('playlist', {id: 3778678})`);
  await waitFor(`document.querySelectorAll('#plSongs .song-row').length > 0`);
  await run(`document.querySelector('#plPlay').click()`);
  await waitFor(`(() => { const s = __LYRA__.Player.state; return s.current && !s.loading; })()`);
  await run(`document.querySelector('#pbCover').click()`);
  const lyricOk = await waitFor(`document.querySelectorAll('#lyricsScroll .lyric-line').length > 12 && !!document.querySelector('.lyric-line.active')`, 20000);
  await sleep(900);
  check('歌词渲染出足够行并高亮当前行', lyricOk);
  await shot('30-overlay-268.png');
  // 暂停播放，固定歌词索引，便于稳定断言滚动位置
  await run(`__LYRA__.Player.pause()`);
  await sleep(350);

  // 1) 按钮位置：音质在倍速左侧，且不再出现在顶部
  const layout = await run(`(() => {
    const right = document.querySelector('.ov-ctrl-right');
    const kids = Array.from(right.children).map((el) => el.id || el.className);
    const q = document.querySelector('#ovQuality');
    const s = document.querySelector('#ovSpeed');
    const topQ = document.querySelector('.ov-top-right #ovQuality');
    return { kids, qLeftOfSpeed: !!(q && s && (q.compareDocumentPosition(s) & Node.DOCUMENT_POSITION_FOLLOWING)), topHasQ: !!topQ, qText: q && q.textContent };
  })()`);
  check('音质按钮位于倍速左侧（紧邻）', layout.qLeftOfSpeed && layout.kids.indexOf('ovQuality') + 1 === layout.kids.indexOf('ovSpeed'), layout.kids.join(' → '));
  check('顶部不再有音质按钮', layout.topHasQ === false);
  check('音质按钮文本正常', !!layout.qText && layout.qText.length > 0, layout.qText);

  // 2) 滚轮滑动：模拟用户滚轮后进入浏览态，不抢滚动条；停手后自动回到当前歌词
  const before = await run(`(() => {
    const box = document.querySelector('#lyricsScroll');
    const lines = box.querySelectorAll('.lyric-line');
    const active = box.querySelector('.lyric-line.active');
    return { scrollTop: box.scrollTop, scrollH: box.scrollHeight, clientH: box.clientHeight, activeTop: active ? active.offsetTop : 0, lines: lines.length };
  })()`);
  check('歌词容器可滚动（内容高于视口）', before.scrollH > before.clientH + 100, JSON.stringify(before));
  const scrollable = await run(`(() => { const b = document.querySelector('#lyricsScroll'); return getComputedStyle(b).overflowY === 'auto'; })()`);
  check('歌词容器 overflow-y 为 auto', scrollable);
  const wheelRes = await run(`(async () => {
    const box = document.querySelector('#lyricsScroll');
    const wrap = document.querySelector('#ovLyrics');
    // 模拟用户向上滚轮浏览
    const target = Math.max(0, box.scrollTop - 420);
    box.scrollTop = target;
    box.dispatchEvent(new WheelEvent('wheel', { deltaY: -120, bubbles: true }));
    const browsingNow = wrap.classList.contains('browsing');
    await new Promise((r) => setTimeout(r, 350));
    const hintVisible = getComputedStyle(document.querySelector('#lyricsHint')).opacity;
    await new Promise((r) => setTimeout(r, 900));
    const keptWhileBrowsing = Math.abs(box.scrollTop - target) < 3 && wrap.classList.contains('browsing');
    return { target, browsingNow, keptWhileBrowsing, hintVisible, scrolledTop: box.scrollTop };
  })()`);
  check('滚轮触发浏览态并显示提示', wheelRes.browsingNow === true && parseFloat(wheelRes.hintVisible) > 0.5, JSON.stringify(wheelRes));
  check('浏览期间滚动位置不被自动跟唱抢走', wheelRes.keptWhileBrowsing === true);
  await shot('31-overlay-lyrics-browsing.png');
  await sleep(3700);
  const after = await run(`(async () => {
    const box = document.querySelector('#lyricsScroll');
    const wrap = document.querySelector('#ovLyrics');
    await new Promise((r) => setTimeout(r, 1200));
    const active = box.querySelector('.lyric-line.active') || box.querySelector('.lyric-line');
    const want = Math.max(0, Math.round(active.offsetTop + active.offsetHeight / 2 - box.clientHeight / 2));
    return { browsing: wrap.classList.contains('browsing'), scrollTop: Math.round(box.scrollTop), want: Math.round(want), hintOpacity: getComputedStyle(document.querySelector('#lyricsHint')).opacity };
  })()`);
  check('停手后自动退出浏览态并回到当前歌词', after.browsing === false && Math.abs(after.scrollTop - after.want) <= 4 && parseFloat(after.hintOpacity) < 0.5, JSON.stringify(after));

  // 3) 点击歌词行：跳转并回到自动跟随
  const clickRes = await run(`(async () => {
    const box = document.querySelector('#lyricsScroll');
    const lines = box.querySelectorAll('.lyric-line');
    const pick = lines[Math.min(lines.length - 3, 8)];
    const oldTop = document.querySelector('.ov-main').classList.contains('x') ? -1 : box.scrollTop;
    box.scrollTop = oldTop;
    box.dispatchEvent(new WheelEvent('wheel', { deltaY: 200, bubbles: true }));
    pick.click();
    await new Promise((r) => setTimeout(r, 200));
    // 刚跳转可能触发歌词行更新，等平滑滚动结束再测
    const boxNow = document.querySelector('#lyricsScroll');
    const active = boxNow.querySelector('.lyric-line.active');
    const want = active ? Math.max(0, Math.round(active.offsetTop + active.offsetHeight / 2 - boxNow.clientHeight / 2)) : -1;
    await new Promise((r) => setTimeout(r, 900));
    const finalTop = Math.round(boxNow.scrollTop);
    return { picked: pick.dataset.i, activeIdx: active && active.dataset.i, browsing: document.querySelector('#ovLyrics').classList.contains('browsing'), scrollTop: finalTop, want: Math.round(want) };
  })()`);
  check('点击歌词行跳转并退出浏览态', clickRes.browsing === false && clickRes.activeIdx === clickRes.picked && Math.abs(clickRes.scrollTop - clickRes.want) <= 6, JSON.stringify(clickRes));

  // 4) 纯歌词模式：按钮位置同样保持「音质在倍速左侧」、按钮文案切换
  await run(`document.querySelector('#ovPureLyrics').click()`);
  await sleep(900);
  const pure = await run(`(() => {
    const ov = document.querySelector('#playerOverlay');
    const right = document.querySelector('.ov-ctrl-right');
    const kids = Array.from(right.children).map((el) => el.id || el.className);
    const pureBtn = document.querySelector('#ovPureLyrics');
    const q = document.querySelector('#ovQuality');
    const s = document.querySelector('#ovSpeed');
    const box = document.querySelector('#lyricsScroll');
    const active = box.querySelector('.lyric-line.active');
    const vis = (el) => { const r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0; };
    return {
      pure: ov.classList.contains('pure'),
      kids,
      qBeforeSpeed: !!(q && s && (q.compareDocumentPosition(s) & Node.DOCUMENT_POSITION_FOLLOWING)) && kids.indexOf('ovQuality') + 1 === kids.indexOf('ovSpeed'),
      pureVisible: vis(q) && vis(s) && vis(pureBtn),
      pureBtnText: pureBtn.textContent.trim(),
      pureBtnOn: pureBtn.classList.contains('on'),
      leftHidden: !vis(document.querySelector('.ov-left')),
      centered: (() => { const lr = document.querySelector('.ov-lyrics').getBoundingClientRect(); return Math.abs((lr.left + lr.width / 2) - window.innerWidth / 2) < 4; })(),
      lyricCenterDelta: active ? Math.round(Math.abs((active.getBoundingClientRect().top + active.getBoundingClientRect().height / 2) - (box.getBoundingClientRect().top + box.getBoundingClientRect().height / 2))) : -1,
    };
  })()`);
  check('纯歌词模式：左侧唱片隐藏、歌词居中', pure.pure && pure.leftHidden && pure.centered);
  check('纯歌词模式：音质仍在倍速左侧且可见', pure.qBeforeSpeed && pure.pureVisible === true, pure.kids.join(' → '));
  check('纯歌词按钮切换为「退出纯歌词」高亮态', pure.pureBtnOn && pure.pureBtnText === '退出纯歌词', pure.pureBtnText);
  check('纯歌词模式当前歌词行仍居中', pure.lyricCenterDelta >= 0 && pure.lyricCenterDelta <= 8, `Δ=${pure.lyricCenterDelta}px`);
  await shot('32-overlay-pure-268.png');
  // 纯歌词模式也能滚轮浏览
  const pureWheel = await run(`(async () => {
    const box = document.querySelector('#lyricsScroll');
    const wrap = document.querySelector('#ovLyrics');
    const target = Math.max(0, box.scrollTop - 300);
    box.scrollTop = target;
    box.dispatchEvent(new WheelEvent('wheel', { deltaY: -120, bubbles: true }));
    await new Promise((r) => setTimeout(r, 600));
    return { browsing: wrap.classList.contains('browsing'), kept: Math.abs(box.scrollTop - target) < 3 };
  })()`);
  check('纯歌词模式滚轮浏览可用', pureWheel.browsing && pureWheel.kept, JSON.stringify(pureWheel));
  await run(`document.querySelector('#ovPureLyrics').click()`);
  await sleep(500);
  const back = await run(`({ pure: document.querySelector('#playerOverlay').classList.contains('pure'), text: document.querySelector('#ovPureLyrics').textContent.trim(), on: document.querySelector('#ovPureLyrics').classList.contains('on') })`);
  check('退出纯歌词后按钮恢复', back.pure === false && back.text === '纯歌词' && back.on === false, JSON.stringify(back));

  // 5) 从底部歌词按钮直接进入纯歌词时按钮状态同步
  await run(`document.querySelector('#ovClose').click()`);
  await sleep(400);
  await run(`document.querySelector('#pbLyrics').click()`);
  await sleep(700);
  const direct = await run(`({ pure: document.querySelector('#playerOverlay').classList.contains('pure'), text: document.querySelector('#ovPureLyrics').textContent.trim(), on: document.querySelector('#ovPureLyrics').classList.contains('on') })`);
  check('底部歌词按钮进入纯歌词时按钮状态同步', direct.pure && direct.text === '退出纯歌词' && direct.on, JSON.stringify(direct));
  await run(`document.querySelector('#ovClose').click()`);

  const fails = results.filter((r) => !r.ok);
  console.log(`[ui268-report] 共 ${results.length} 项，通过 ${results.length - fails.length} 项，失败 ${fails.length} 项`);
  console.log('[ui268-logs]', logs.slice(0, 15).join('\n'));
  const out = results.map((r) => `${r.ok ? 'PASS' : 'FAIL'}  ${r.name}`).join('\n');
  fs.writeFileSync(path.join(__dirname, 'ui-268-report.txt'), `2.6.8 UI 测试 ${new Date().toLocaleString()}\n共 ${results.length} 项，通过 ${results.length - fails.length} 项，失败 ${fails.length} 项\n${out}\n`);
  if (fails.length) process.exitCode = 1;
};