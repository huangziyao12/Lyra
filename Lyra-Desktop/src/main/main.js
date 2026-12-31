'use strict';
const { app, BrowserWindow, ipcMain, dialog, shell, Tray, Menu, globalShortcut, nativeImage, nativeTheme } = require('electron');
const path = require('path');
const fs = require('fs');
const store = require('./store');
const { api, ApiError } = require('./api');
const downloads = require('./downloads');
const updater = require('./updater');
const lyrics = require('./lyrics');

const isDev = !app.isPackaged;
let mainWindow = null;
let tray = null;
let quitting = false;

app.setName('Lyra');
if (process.platform === 'win32') app.setAppUserModelId('com.yunting.lyra');

const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
} else {
  app.on('second-instance', () => {
    if (mainWindow) {
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.show();
      mainWindow.focus();
    }
  });
}

/* ------------------------------ 窗口 ------------------------------ */

function iconPath(name) {
  const candidates = [
    path.join(__dirname, '../../build', name),
    path.join(process.resourcesPath || '', 'build', name),
  ];
  for (const p of candidates) if (fs.existsSync(p)) return p;
  return candidates[0];
}

function titleOverlayColors() {
  const theme = store.get().settings.theme || 'dark';
  const dark = theme === 'dark' || (theme === 'system' && nativeTheme.shouldUseDarkColors);
  return { color: '#00000000', symbolColor: dark ? '#D9D9E3' : '#3A3A44', height: 44 };
}

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1400,
    height: 900,
    minWidth: 1080,
    minHeight: 700,
    show: false,
    frame: false,
    titleBarStyle: 'hidden',
    titleBarOverlay: titleOverlayColors(),
    backgroundColor: '#0E0E12',
    icon: iconPath('icon.png'),
    webPreferences: {
      preload: path.join(__dirname, '../preload/preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
      webSecurity: true,
      backgroundThrottling: false,
    },
  });

  mainWindow.loadFile(path.join(__dirname, '../renderer/index.html'));

  mainWindow.once('ready-to-show', () => {
    mainWindow.show();
  });

  mainWindow.on('maximize', () => mainWindow.webContents.send('win:maximized', true));
  mainWindow.on('unmaximize', () => mainWindow.webContents.send('win:maximized', false));

  // 输入框右键菜单
  mainWindow.webContents.on('context-menu', (_e, params) => {
    if (!params.isEditable) return;
    const template = [];
    if (params.editFlags.canCut) template.push({ label: '剪切', role: 'cut' });
    if (params.editFlags.canCopy) template.push({ label: '复制', role: 'copy' });
    if (params.editFlags.canPaste) template.push({ label: '粘贴', role: 'paste' });
    template.push({ type: 'separator' }, { label: '全选', role: 'selectAll' });
    Menu.buildFromTemplate(template).popup();
  });

  // 外部链接用系统浏览器打开
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:/i.test(url)) shell.openExternal(url);
    return { action: 'deny' };
  });

  mainWindow.on('close', () => {
    store.flush();
  });

  mainWindow.on('closed', () => {
    mainWindow = null;
  });

  const testScript = process.env.LYRA_TEST;
  if (testScript) {
    mainWindow.webContents.once('did-finish-load', async () => {
      try {
        const fn = require(testScript);
        await fn(mainWindow, app);
      } catch (e) {
        console.error('[LYRA_TEST] failed', e);
      }
      quitting = true;
      store.flush();
      app.exit(0);
    });
  }
}

/* ------------------------------ 托盘 ------------------------------ */

function sendToRenderer(channel, payload) {
  if (mainWindow && !mainWindow.isDestroyed()) mainWindow.webContents.send(channel, payload);
}

function buildTrayMenu() {
  const lyr = lyrics.state();
  return Menu.buildFromTemplate([
    { label: '显示 Lyra', click: () => { if (mainWindow) { mainWindow.show(); mainWindow.focus(); } } },
    { type: 'separator' },
    { label: '播放 / 暂停', click: () => sendToRenderer('media-key', 'playpause') },
    { label: '上一首', click: () => sendToRenderer('media-key', 'prev') },
    { label: '下一首', click: () => sendToRenderer('media-key', 'next') },
    { type: 'separator' },
    { label: '桌面歌词', type: 'checkbox', checked: lyr.enabled, click: (item) => lyrics.setEnabled(item.checked) },
    { label: '锁定桌面歌词（鼠标穿透）', type: 'checkbox', checked: lyr.locked, enabled: lyr.enabled, click: (item) => lyrics.setOption({ locked: item.checked }) },
    { label: '重置歌词位置', enabled: lyr.enabled, click: () => lyrics.resetPosition() },
    { type: 'separator' },
    { label: '退出', click: () => { quitting = true; app.quit(); } },
  ]);
}

function updateTrayMenu() {
  if (tray) tray.setContextMenu(buildTrayMenu());
}

function createTray() {
  const p = iconPath('tray.png');
  if (!fs.existsSync(p)) return;
  const img = nativeImage.createFromPath(p).resize({ width: 16, height: 16 });
  tray = new Tray(img);
  tray.setToolTip('Lyra');
  updateTrayMenu();
  tray.on('click', () => {
    if (mainWindow) {
      if (mainWindow.isVisible() && mainWindow.isFocused()) mainWindow.hide();
      else { mainWindow.show(); mainWindow.focus(); }
    }
  });
}

let shortcutStatus = { enabled: true, registered: [], failed: [] };

function registerMediaKeys() {
  const map = {
    MediaPlayPause: 'playpause',
    MediaNextTrack: 'next',
    MediaPreviousTrack: 'prev',
    MediaStop: 'stop',
  };
  for (const [key, action] of Object.entries(map)) {
    try {
      globalShortcut.register(key, () => sendToRenderer('media-key', action));
    } catch (_) { /* 被其他程序占用则跳过 */ }
  }
}

function registerGlobalShortcuts() {
  try { globalShortcut.unregisterAll(); } catch (_) {}
  registerMediaKeys();
  const enabled = store.get().settings.globalShortcuts !== false;
  const status = { enabled, registered: [], failed: [] };
  if (enabled) {
    const defs = [
      { accel: 'CommandOrControl+Shift+Alt+P', label: '播放 / 暂停', run: () => sendToRenderer('media-key', 'playpause') },
      { accel: 'CommandOrControl+Alt+Left', label: '上一首', run: () => sendToRenderer('media-key', 'prev') },
      { accel: 'CommandOrControl+Alt+Right', label: '下一首', run: () => sendToRenderer('media-key', 'next') },
      { accel: 'CommandOrControl+Alt+Up', label: '音量 +', run: () => sendToRenderer('media-key', 'volumeup') },
      { accel: 'CommandOrControl+Alt+Down', label: '音量 -', run: () => sendToRenderer('media-key', 'volumedown') },
      { accel: 'CommandOrControl+Shift+Alt+L', label: '显示 / 隐藏桌面歌词', run: () => lyrics.setEnabled(!lyrics.state().enabled) },
      {
        accel: 'CommandOrControl+Alt+K',
        label: '锁定 / 解锁桌面歌词',
        run: () => {
          const st = lyrics.state();
          if (st.enabled) lyrics.setOption({ locked: !st.locked });
        },
      },
    ];
    for (const d of defs) {
      let ok = false;
      try { ok = globalShortcut.register(d.accel, d.run); } catch (_) { ok = false; }
      (ok ? status.registered : status.failed).push({ accelerator: d.accel, label: d.label });
    }
  }
  shortcutStatus = status;
  return status;
}

/* ------------------------------ IPC ------------------------------ */

function registerIpc() {
  ipcMain.handle('win:action', (_e, action) => {
    if (!mainWindow) return;
    if (action === 'minimize') mainWindow.minimize();
    else if (action === 'maximize') (mainWindow.isMaximized() ? mainWindow.unmaximize() : mainWindow.maximize());
    else if (action === 'close') mainWindow.close();
  });

  ipcMain.handle('api', async (_e, method, args) => {
    if (!api[method] || typeof api[method] !== 'function') throw new Error('未知接口: ' + method);
    return api[method](...(args || []));
  });

  ipcMain.handle('song:url', async (_e, songId, quality) => {
    const local = downloads.localFor(songId);
    if (local) {
      return { url: local.fileUrl, local: true, level: local.level, type: local.ext || 'mp3', trial: false, br: 0, size: local.total || 0 };
    }
    return api.songUrl(songId, quality);
  });

  ipcMain.handle('downloads:list', () => downloads.list());
  ipcMain.handle('downloads:add', (_e, song, level) => downloads.add(song, level));
  ipcMain.handle('downloads:pause', (_e, id) => downloads.pause(id));
  ipcMain.handle('downloads:resume', (_e, id) => downloads.resume(id));
  ipcMain.handle('downloads:cancel', (_e, id) => downloads.cancel(id));
  ipcMain.handle('downloads:remove', (_e, id, del) => downloads.remove(id, del));
  ipcMain.handle('downloads:retry', (_e, id) => downloads.retry(id));
  ipcMain.handle('downloads:clearDone', () => downloads.clearDone());

  ipcMain.handle('store:get', () => {
    const d = store.get();
    return {
      settings: d.settings,
      likedIds: d.likedIds || [],
      likedSongs: d.likedSongs || {},
      history: d.history || [],
      profile: d.profile,
      isLoggedIn: store.isLoggedIn(),
      searchHistory: d.searchHistory || [],
      downloadDir: store.downloadDir(),
    };
  });

  ipcMain.handle('store:set', (_e, patch) => {
    const d = store.get();
    if (patch.settings) Object.assign(d.settings, patch.settings);
    if (patch.likedIds) d.likedIds = patch.likedIds;
    if (patch.history) d.history = patch.history;
    if (patch.searchHistory) d.searchHistory = patch.searchHistory;
    store.save();
    return true;
  });

  ipcMain.handle('liked:toggle', (_e, song) => {
    const d = store.get();
    const id = Number(song && typeof song === 'object' ? song.id : song);
    const set = new Set((d.likedIds || []).map(Number));
    if (!d.likedSongs) d.likedSongs = {};
    let liked;
    if (set.has(id)) {
      set.delete(id);
      delete d.likedSongs[id];
      liked = false;
    } else {
      set.add(id);
      if (song && typeof song === 'object') d.likedSongs[id] = song;
      liked = true;
    }
    d.likedIds = [...set];
    store.save();
    if (store.isLoggedIn()) {
      api.likeSong(id, liked).catch((e) => console.warn('[like] sync failed', e.message));
    }
    return { liked, likedIds: d.likedIds, likedSongs: d.likedSongs };
  });

  ipcMain.handle('liked:merge', (_e, ids, songs) => {
    const d = store.get();
    const set = new Set((d.likedIds || []).map(Number));
    for (const id of ids || []) set.add(Number(id));
    if (!d.likedSongs) d.likedSongs = {};
    for (const s of songs || []) if (s && s.id) d.likedSongs[s.id] = s;
    d.likedIds = [...set];
    store.save();
    return { likedIds: d.likedIds, likedSongs: d.likedSongs };
  });

  ipcMain.handle('liked:set', (_e, ids) => {
    const d = store.get();
    d.likedIds = [...new Set((ids || []).map(Number))];
    store.save();
    return d.likedIds;
  });

  ipcMain.handle('history:add', (_e, song) => {
    const d = store.get();
    const list = (d.history || []).filter((s) => s.id !== song.id);
    list.unshift(song);
    d.history = list.slice(0, 200);
    store.save();
    return d.history;
  });

  ipcMain.handle('history:clear', () => {
    store.get().history = [];
    store.save();
    return [];
  });

  ipcMain.handle('search:add', (_e, keyword) => {
    const d = store.get();
    const list = (d.searchHistory || []).filter((k) => k !== keyword);
    list.unshift(keyword);
    d.searchHistory = list.slice(0, 12);
    store.save();
    return d.searchHistory;
  });

  ipcMain.handle('search:clear', () => {
    store.get().searchHistory = [];
    store.save();
    return [];
  });

  ipcMain.handle('progress:set', (_e, playlistId, data) => {
    const d = store.get();
    if (!d.playlistProgress) d.playlistProgress = {};
    d.playlistProgress[String(playlistId)] = { ...data, updatedAt: Date.now() };
    store.save();
    return true;
  });

  ipcMain.handle('progress:get', (_e, playlistId) => {
    const d = store.get();
    return (d.playlistProgress && d.playlistProgress[String(playlistId)]) || null;
  });

  ipcMain.handle('login:qrCreate', async () => {
    const unikey = await api.qrCreate();
    const QRCode = require('qrcode');
    const qrDataUrl = await QRCode.toDataURL(`https://music.163.com/login?codekey=${unikey}`, {
      margin: 1, width: 280, color: { dark: '#17171A', light: '#FFFFFF' },
    });
    return { unikey, qrDataUrl };
  });

  ipcMain.handle('login:qrPoll', async (_e, unikey) => {
    const code = await api.qrPoll(unikey);
    if (code === 803) {
      const profile = await api.account();
      return { code, profile };
    }
    return { code };
  });

  ipcMain.handle('login:after', async () => {
    const profile = await api.account();
    if (!profile) return null;
    return profile;
  });

  ipcMain.handle('dialog:chooseDir', async () => {
    const res = await dialog.showOpenDialog(mainWindow, {
      title: '选择下载目录',
      properties: ['openDirectory', 'createDirectory'],
      defaultPath: store.downloadDir(),
    });
    if (res.canceled || !res.filePaths[0]) return null;
    store.get().settings.downloadDir = res.filePaths[0];
    store.save(true);
    return res.filePaths[0];
  });

  ipcMain.handle('shell:openPath', (_e, p) => shell.openPath(p));
  ipcMain.handle('shell:showItem', (_e, p) => shell.showItemInFolder(p));
  ipcMain.handle('shell:openExternal', (_e, url) => {
    if (/^https?:/i.test(url)) shell.openExternal(url);
  });

  ipcMain.handle('theme:set', (_e, theme) => {
    nativeTheme.themeSource = theme === 'light' ? 'light' : theme === 'system' ? 'system' : 'dark';
    if (mainWindow) mainWindow.setTitleBarOverlay(titleOverlayColors());
    return nativeTheme.shouldUseDarkColors;
  });

  ipcMain.handle('app:info', () => ({
    version: app.getVersion(),
    electron: process.versions.electron,
    chrome: process.versions.chrome,
    node: process.versions.node,
    userData: app.getPath('userData'),
    downloadDir: store.downloadDir(),
    isDev,
  }));

  ipcMain.handle('cache:clear', () => {
    const d = store.get();
    d.history = [];
    store.save(true);
    return true;
  });

  /* -------- 在线更新 -------- */
  ipcMain.handle('update:state', () => updater.snapshot());
  ipcMain.handle('update:check', (_e, manual) => updater.check(!!manual));
  ipcMain.handle('update:download', () => updater.download());
  ipcMain.handle('update:install', () => updater.install());
  ipcMain.handle('update:openRelease', (_e, url) => {
    const target = /^https:\/\/github\.com\//i.test(url || '') ? url : updater.RELEASE_PAGE;
    shell.openExternal(target);
  });

  ipcMain.handle('shortcuts:status', () => shortcutStatus);
  ipcMain.handle('shortcuts:setEnabled', (_e, enabled) => {
    store.get().settings.globalShortcuts = !!enabled;
    store.save(true);
    return registerGlobalShortcuts();
  });
}

/* ------------------------------ 启动 ------------------------------ */

downloads.init();
downloads.setOnChange((list) => sendToRenderer('downloads:update', list));
updater.init({ onChange: (st) => sendToRenderer('update:state', st) });

app.whenReady().then(() => {
  Menu.setApplicationMenu(null);
  nativeTheme.themeSource = store.get().settings.theme === 'light' ? 'light' : store.get().settings.theme === 'system' ? 'system' : 'dark';
  registerIpc();
  createWindow();
  lyrics.init({
    store,
    preloadPath: path.join(__dirname, '../preload/preload.js'),
    isQuitting: () => quitting,
    onChange: (st) => {
      updateTrayMenu();
      sendToRenderer('lyrics:changed', st);
    },
  });
  try { createTray(); } catch (e) { console.warn('[tray]', e.message); }
  registerGlobalShortcuts();
  updater.scheduleAutoCheck();
});

app.on('before-quit', () => {
  quitting = true;
  store.flush();
});

app.on('will-quit', () => {
  globalShortcut.unregisterAll();
});

app.on('window-all-closed', () => {
  if (quitting) app.quit();
});

process.on('uncaughtException', (e) => {
  console.error('[uncaught]', e);
});
process.on('unhandledRejection', (e) => {
  console.error('[unhandledRejection]', e);
});