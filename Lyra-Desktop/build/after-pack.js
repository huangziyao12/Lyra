'use strict';
// electron-builder afterPack 钩子：用 rcedit 手动写入 exe 图标与版本信息
// （electron-builder 自带的 winCodeSign 解压包含 macOS 符号链接，在无开发者模式的 Windows 上解压失败）
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');

function findRcedit() {
  const root = path.join(process.env.LOCALAPPDATA || '', 'electron-builder', 'Cache', 'winCodeSign');
  if (!fs.existsSync(root)) return null;
  for (const d of fs.readdirSync(root)) {
    const p = path.join(root, d, 'rcedit-x64.exe');
    if (fs.existsSync(p)) return p;
  }
  return null;
}

module.exports = async function afterPack(context) {
  if (context.electronPlatformName !== 'win32') return;
  const productName = context.packager.appInfo.productFilename;
  const exe = path.join(context.appOutDir, `${productName}.exe`);
  if (!fs.existsSync(exe)) {
    console.warn('[after-pack] exe not found:', exe);
    return;
  }
  const rcedit = findRcedit();
  if (!rcedit) {
    console.warn('[after-pack] rcedit-x64.exe not found, skip icon/version patching');
    return;
  }
  // 把 ico 复制到纯 ASCII 临时路径，避免中文路径在 rcedit 里出现编码问题
  const iconSrc = path.join(__dirname, 'icon.ico');
  const iconTmp = path.join(os.tmpdir(), 'lyra-icon.ico');
  fs.copyFileSync(iconSrc, iconTmp);
  const version = context.packager.appInfo.version;
  const args = [
    exe,
    '--set-icon', iconTmp,
    '--set-file-version', version,
    '--set-product-version', version,
    '--set-version-string', 'ProductName', 'Lyra',
    '--set-version-string', 'FileDescription', 'Lyra - NetEase Cloud Music Desktop (Unofficial)',
    '--set-version-string', 'CompanyName', 'Lyra',
    '--set-version-string', 'LegalCopyright', 'Lyra - for personal study and preview only',
    '--set-version-string', 'OriginalFilename', 'Lyra.exe',
  ];
  try {
    execFileSync(rcedit, args, { stdio: 'pipe' });
    console.log('[after-pack] patched exe icon & version:', exe);
  } catch (e) {
    console.warn('[after-pack] rcedit failed:', e.message, e.stderr ? String(e.stderr) : '');
  }
};