'use strict';
const { contextBridge, ipcRenderer } = require('electron');
const { pathToFileURL } = require('url');

// 显式列出允许调用的接口方法（contextBridge 不序列化 Proxy，必须给普通对象）
const API_METHODS = [
  'personalizedPlaylists', 'newSongs', 'privateFm', 'search', 'hotSearch', 'account',
  'userPlaylists', 'createPlaylist', 'subscribePlaylist', 'deletePlaylist', 'addToPlaylist',
  'removeFromPlaylist', 'likedSongIds', 'likeSong', 'songDetail', 'playlistDetail',
  'artistDetail', 'artistAlbums', 'artistTopSongs', 'albumDetail', 'lyrics', 'chorus',
  'songUrl', 'qrCreate', 'qrPoll', 'sendSmsCode', 'loginCellphone', 'loginPassword',
  'loginEmail', 'logout',
];

const api = {};
for (const method of API_METHODS) {
  api[method] = (...args) => ipcRenderer.invoke('api', method, args);
}

contextBridge.exposeInMainWorld('lyra', {
  api,
  invoke: (channel, ...args) => ipcRenderer.invoke(channel, ...args),
  on: (channel, cb) => {
    const allowed = ['downloads:update', 'media-key', 'win:maximized', 'update:state', 'lyrics:changed', 'lyrics:state'];
    if (!allowed.includes(channel)) return () => {};
    const listener = (_e, payload) => cb(payload);
    ipcRenderer.on(channel, listener);
    return () => ipcRenderer.removeListener(channel, listener);
  },
  toFileUrl: (p) => (p ? pathToFileURL(p).href : ''),
  platform: process.platform,
  versions: { electron: process.versions.electron, chrome: process.versions.chrome, node: process.versions.node },
});