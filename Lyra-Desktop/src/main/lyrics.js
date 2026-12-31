'use strict';
/* 桌面歌词浮窗：置顶透明窗口 / 拖动记忆 / 锁定鼠标穿透 / 字体与透明度 */
const { BrowserWindow, screen, ipcMain } = require('electron');
const path = require('path');

let win = null;
let opts = null;
let lastPayload = null;
let saveBoundsTimer = null;
let current = { enabled: true, locked: false, fontSize: 'md', opacity: 0.92 };

function settings() {
  return opts.store.get().settings;
}

function normalize() {
  const s = settings();
  current = {
    enabled: s.desktopLyrics !== false,
    locked: !!s.desktopLyricsLocked,
    fontSize: ['sm', 'md', 'lg'].includes(s.desktopLyricsFontSize) ? s.desktopLyricsFontSize : 'md',
    opacity: typeof s.desktopLyricsOpacity === 'number'
      ? Math.max(0.35, Math.min(1, s.desktopLyricsOpacity))
      : 0.92,
  };
  return current;
}

function state() {
  return Object.assign({}, normalize());
}

function defaultBounds() {
  const area = screen.getPrimaryDisplay().workArea;
  const width = Math.max(420, Math.min(720, area.width - 200));
  const height = 168;
  return {
    width,
    height,
    x: Math.round(area.x + (area.width - width) / 2),
    y: Math.round(area.y + area.height - height - 104),
  };
}

function visibleOnAnyDisplay(b) {
  if (!b || !Number.isFinite(b.x) || !Number.isFinite(b.y) || !Number.isFinite(b.width) || !Number.isFinite(b.height)) return false;
  return screen.getAllDisplays().some((d) => {
    const a = d.workArea;
    const ix = Math.max(0, Math.min(b.x + b.width, a.x + a.width) - Math.max(b.x, a.x));
    const iy = Math.max(0, Math.min(b.y + b.height, a.y + a.height) - Math.max(b.y, a.y));
    return ix * iy > 4000;
  });
}

function restoreBounds() {
  const saved = settings().lyricsBounds;
  if (visibleOnAnyDisplay(saved)) {
    return {
      x: Math.round(saved.x),
      y: Math.round(saved.y),
      width: Math.max(380, Math.round(saved.width)),
      height: Math.max(112, Math.round(saved.height)),
    };
  }
  return defaultBounds();
}

function saveBounds() {
  if (!win || win.isDestroyed()) return;
  try {
    const b = win.getBounds();
    const s = settings();
    s.lyricsBounds = { x: b.x, y: b.y, width: b.width, height: b.height };
    opts.store.save();
  } catch (_) {}
}

function scheduleSaveBounds() {
  clearTimeout(saveBoundsTimer);
  saveBoundsTimer = setTimeout(saveBounds, 260);
}

function applyOptions() {
  const st = normalize();
  if (!win || win.isDestroyed()) return;
  try {
    if (st.locked) win.setIgnoreMouseEvents(true, { forward: true });
    else win.setIgnoreMouseEvents(false);
  } catch (_) {}
}

function sendState() {
  if (!win || win.isDestroyed()) return;
  try {
    win.webContents.send('lyrics:state', { state: state(), payload: lastPayload });
  } catch (_) {}
}

function createWindow() {
  if (win && !win.isDestroyed()) return win;
  const bounds = restoreBounds();
  win = new BrowserWindow({
    x: bounds.x,
    y: bounds.y,
    width: bounds.width,
    height: bounds.height,
    minWidth: 380,
    minHeight: 112,
    frame: false,
    transparent: true,
    backgroundColor: '#00000000',
    resizable: true,
    movable: true,
    minimizable: false,
    maximizable: false,
    fullscreenable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    hasShadow: false,
    show: false,
    title: 'Lyra 桌面歌词',
    webPreferences: {
      preload: opts.preloadPath,
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
      backgroundThrottling: false,
    },
  });
  try { win.setAlwaysOnTop(true, 'floating'); } catch (_) {}
  try { win.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true }); } catch (_) {}

  win.loadFile(path.join(__dirname, '../renderer/lyrics.html'));
  win.once('ready-to-show', () => {
    if (normalize().enabled) win.showInactive();
  });
  win.webContents.on('did-finish-load', () => {
    applyOptions();
    sendState();
  });
  win.on('moved', scheduleSaveBounds);
  win.on('resized', scheduleSaveBounds);
  win.on('close', (e) => {
    if (opts && opts.isQuitting && opts.isQuitting()) return;
    e.preventDefault();
    win.hide();
  });
  win.on('closed', () => { win = null; });
  applyOptions();
  return win;
}

function broadcast() {
  const st = state();
  if (win && !win.isDestroyed()) sendState();
  if (opts && opts.onChange) {
    try { opts.onChange(st); } catch (_) {}
  }
}

function setEnabled(enabled) {
  const s = settings();
  s.desktopLyrics = !!enabled;
  opts.store.save(true);
  if (!win || win.isDestroyed()) createWindow();
  if (enabled) {
    if (win.isMinimized()) win.restore();
    win.showInactive();
  } else if (win) {
    win.hide();
  }
  applyOptions();
  broadcast();
  return state();
}

function setOption(patch) {
  const s = settings();
  const p = patch || {};
  if (typeof p.locked === 'boolean') s.desktopLyricsLocked = p.locked;
  if (['sm', 'md', 'lg'].includes(p.fontSize)) s.desktopLyricsFontSize = p.fontSize;
  if (typeof p.opacity === 'number' && Number.isFinite(p.opacity)) {
    s.desktopLyricsOpacity = Math.max(0.35, Math.min(1, p.opacity));
  }
  opts.store.save(true);
  applyOptions();
  broadcast();
  return state();
}

function resetPosition() {
  if (!win || win.isDestroyed()) createWindow();
  const b = defaultBounds();
  if (win && !win.isDestroyed()) win.setBounds(b);
  const s = settings();
  s.lyricsBounds = b;
  opts.store.save(true);
  return state();
}

function init(o) {
  opts = o;
  current = normalize();
  if (current.enabled) createWindow();

  ipcMain.handle('lyrics:getState', () => ({ state: state(), payload: lastPayload }));
  ipcMain.handle('lyrics:setEnabled', (_e, enabled) => setEnabled(!!enabled));
  ipcMain.handle('lyrics:setOption', (_e, patch) => setOption(patch));
  ipcMain.handle('lyrics:resetPosition', () => resetPosition());
  ipcMain.handle('lyrics:sync', (_e, payload) => {
    lastPayload = payload || null;
    sendState();
    return true;
  });
}

module.exports = {
  init,
  state,
  setEnabled,
  setOption,
  resetPosition,
  show() { if (win && !win.isDestroyed()) win.showInactive(); },
  hide() { if (win && !win.isDestroyed()) win.hide(); },
};
