'use strict';
// 用 Electron 离屏渲染生成应用图标（运行：electron build/make-icons.js）
const { app, BrowserWindow, nativeImage } = require('electron');
const path = require('path');
const fs = require('fs');

const OUT = __dirname;

function iconHtml(size, opts = {}) {
  const radius = size * 0.23;
  const bg = opts.tray
    ? `<div style="width:100%;height:100%;display:grid;place-items:center">
         <svg viewBox="0 0 108 108" width="88%" height="88%">
           <defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#ff7d70"/><stop offset=".55" stop-color="#ec4141"/><stop offset="1" stop-color="#b3243f"/></linearGradient></defs>
           <rect x="6" y="6" width="96" height="96" rx="28" fill="url(#g)"/>
           <path fill="#fff" d="M63 30v32.5c-2.2-1.6-4.9-2.5-7.7-2.5-7 0-12.7 5.5-12.7 12.3S48.3 84.6 55.3 84.6 68 79.1 68 72.3V42l12-2.6V30Z"/>
           <circle cx="32" cy="38" r="3" fill="#fff" opacity=".55"/><circle cx="32" cy="57" r="2" fill="#fff" opacity=".4"/>
         </svg>
       </div>`
    : `<div style="width:100%;height:100%;position:relative;border-radius:${radius}px;overflow:hidden;background:linear-gradient(140deg,#ff8274 0%,#ec4141 48%,#b3243f 100%);box-shadow:inset 0 2px 0 rgba(255,255,255,.35)">
         <div style="position:absolute;left:-18%;top:-24%;width:80%;height:80%;border-radius:50%;background:radial-gradient(circle,rgba(255,255,255,.42),transparent 68%)"></div>
         <div style="position:absolute;right:-22%;bottom:-30%;width:86%;height:86%;border-radius:50%;border:${size * 0.09}px solid rgba(255,255,255,.10)"></div>
         <svg viewBox="0 0 108 108" style="position:absolute;inset:0;width:100%;height:100%">
           <path fill="#fff" d="M63 30v32.5c-2.2-1.6-4.9-2.5-7.7-2.5-7 0-12.7 5.5-12.7 12.3S48.3 84.6 55.3 84.6 68 79.1 68 72.3V42l12-2.6V30Z"/>
           <circle cx="31" cy="36" r="3" fill="#fff" opacity=".6"/><circle cx="31" cy="55" r="2" fill="#fff" opacity=".42"/><circle cx="31" cy="69" r="1.4" fill="#fff" opacity=".3"/>
         </svg>
       </div>`;
  return `<!DOCTYPE html><html><head><style>html,body{margin:0;width:100%;height:100%;background:transparent;overflow:hidden}</style></head><body>${bg}</body></html>`;
}

async function capture(html, size, file) {
  const win = new BrowserWindow({
    width: size, height: size, show: false, frame: false, transparent: true,
    webPreferences: { offscreen: true },
  });
  await win.loadURL('data:text/html;charset=utf-8,' + encodeURIComponent(html));
  await new Promise((r) => setTimeout(r, 350));
  const img = await win.webContents.capturePage({ x: 0, y: 0, width: size, height: size });
  fs.writeFileSync(path.join(OUT, file), img.toPNG());
  win.destroy();
  console.log('wrote', file, img.getSize());
}

app.whenReady().then(async () => {
  await capture(iconHtml(512), 512, 'icon.png');
  // 其余尺寸由主图标缩放生成，避免多次离屏窗口互相干扰
  const base = nativeImage.createFromPath(path.join(OUT, 'icon.png'));
  fs.writeFileSync(path.join(OUT, 'icon-256.png'), base.resize({ width: 256, height: 256, quality: 'best' }).toPNG());
  fs.writeFileSync(path.join(OUT, 'tray.png'), base.resize({ width: 32, height: 32, quality: 'best' }).toPNG());
  console.log('wrote icon-256.png, tray.png');
  app.quit();
});