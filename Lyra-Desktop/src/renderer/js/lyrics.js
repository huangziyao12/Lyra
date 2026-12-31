'use strict';
(() => {
  const $ = (sel) => document.querySelector(sel);
  const card = $('#card');
  const titleEl = $('#title');
  const artistEl = $('#artist');
  const mainEl = $('#main');
  const transEl = $('#translation');
  const nextEl = $('#next');
  const btnLock = $('#btnLock');
  const btnClose = $('#btnClose');

  let state = { enabled: true, locked: false, fontSize: 'md', opacity: 0.92 };
  let lastPayload = null;

  function applyState(st) {
    if (!st) return;
    state = Object.assign({}, state, st);
    document.documentElement.dataset.size = state.fontSize || 'md';
    document.documentElement.style.setProperty('--dl-opacity', String(Math.max(0.35, Math.min(1, Number(state.opacity) || 0.92))));
    card.classList.toggle('locked', !!state.locked);
    btnLock.classList.toggle('on', !!state.locked);
    btnLock.title = state.locked ? '已锁定（Ctrl+Alt+K 解锁）' : '锁定歌词（鼠标穿透）';
  }

  function render(p) {
    lastPayload = p;
    if (!p) {
      document.body.classList.add('empty');
      titleEl.textContent = 'Lyra 桌面歌词';
      artistEl.textContent = '';
      mainEl.textContent = '播放一首歌，歌词会同步显示在这里';
      transEl.textContent = '';
      nextEl.textContent = '';
      return;
    }
    const hasSong = !!p.hasSong;
    document.body.classList.toggle('empty', !hasSong);
    document.body.classList.toggle('paused', !p.playing);
    titleEl.textContent = p.title || 'Lyra';
    artistEl.textContent = p.artist || '';
    mainEl.textContent = p.text || (hasSong ? '' : '播放一首歌，歌词会同步显示在这里');
    transEl.textContent = p.translation || '';
    nextEl.textContent = p.nextText ? ('下一句 · ' + p.nextText) : '';
  }

  function applyMessage(msg) {
    if (!msg) return;
    if (msg.state) applyState(msg.state);
    if ('payload' in msg) render(msg.payload);
  }

  window.lyra.on('lyrics:state', applyMessage);
  window.lyra.invoke('lyrics:getState').then(applyMessage).catch(() => {});

  btnClose.addEventListener('click', (e) => {
    e.stopPropagation();
    window.lyra.invoke('lyrics:setEnabled', false).catch(() => {});
  });
  btnLock.addEventListener('click', (e) => {
    e.stopPropagation();
    window.lyra.invoke('lyrics:setOption', { locked: !state.locked }).catch(() => {});
  });

  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && !state.locked) {
      window.lyra.invoke('lyrics:setEnabled', false).catch(() => {});
    }
  });
  // 双击任意处切换锁定（锁定后由快捷键 / 设置 / 托盘解锁）
  card.addEventListener('dblclick', (e) => {
    if (e.target.closest('button')) return;
    if (state.locked) return;
    window.lyra.invoke('lyrics:setOption', { locked: true }).catch(() => {});
  });
})();
