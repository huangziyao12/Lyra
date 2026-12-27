'use strict';
/* 通用工具函数 */
window.U = (() => {
  const $ = (sel, root = document) => root.querySelector(sel);
  const $$ = (sel, root = document) => Array.from(root.querySelectorAll(sel));

  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }

  function icon(name, cls = '') {
    return `<svg class="${cls}"><use href="#i-${name}"/></svg>`;
  }

  function cover(url, size) {
    if (!url) return '';
    const u = String(url).replace(/^http:\/\//, 'https://');
    return u + (u.includes('?') ? '&' : '?') + 'param=' + size + 'y' + size;
  }

  function fmtDuration(ms) {
    const total = Math.max(0, Math.floor((ms || 0) / 1000));
    const m = Math.floor(total / 60);
    const s = total % 60;
    return String(m).padStart(2, '0') + ':' + String(s).padStart(2, '0');
  }

  function fmtPlayCount(n) {
    n = Number(n || 0);
    if (n >= 1e8) return (n / 1e8).toFixed(1) + '亿';
    if (n >= 1e4) return (n / 1e4).toFixed(1) + '万';
    return String(n);
  }

  function fmtBytes(n) {
    n = Number(n || 0);
    if (n >= 1024 * 1024 * 1024) return (n / 1024 / 1024 / 1024).toFixed(2) + ' GB';
    if (n >= 1024 * 1024) return (n / 1024 / 1024).toFixed(1) + ' MB';
    if (n >= 1024) return (n / 1024).toFixed(0) + ' KB';
    return n + ' B';
  }

  function fmtDate(ts) {
    if (!ts) return '';
    const d = new Date(ts);
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  }

  function debounce(fn, wait = 200) {
    let t = null;
    return function (...args) {
      clearTimeout(t);
      t = setTimeout(() => fn.apply(this, args), wait);
    };
  }

  function cleanError(e) {
    let msg = (e && e.message) || String(e || '操作失败');
    msg = msg.replace(/^Error invoking remote method '[^']+':\s*/i, '');
    msg = msg.replace(/^(ApiError|Error):\s*/i, '');
    return msg || '操作失败';
  }

  function toast(msg, type = 'info', duration = 2600) {
    const root = document.getElementById('toasts');
    if (!root) return;
    const div = document.createElement('div');
    div.className = 'toast ' + (type === 'ok' ? 'ok' : type === 'err' ? 'err' : '');
    div.innerHTML = (type === 'ok' ? icon('check') : type === 'err' ? icon('close') : icon('note')) + `<span>${esc(msg)}</span>`;
    root.appendChild(div);
    requestAnimationFrame(() => div.classList.add('show'));
    setTimeout(() => {
      div.classList.remove('show');
      setTimeout(() => div.remove(), 320);
    }, duration);
  }

  function skeletonCards(n = 8) {
    return `<div class="grid-cards">${Array.from({ length: n }).map(() => `<div class="card"><div class="skeleton sk-card"></div><div class="skeleton sk-line" style="width:82%"></div><div class="skeleton sk-line" style="width:52%"></div></div>`).join('')}</div>`;
  }

  function skeletonRows(n = 8) {
    return `<div class="songs">${Array.from({ length: n }).map(() => `<div class="skeleton sk-row"></div>`).join('')}</div>`;
  }

  function loadingHTML(text = '正在加载…') {
    return `<div class="loading"><span class="spinner"></span>${esc(text)}</div>`;
  }

  function emptyHTML(title, sub = '', iconName = 'note') {
    return `<div class="empty"><div class="empty-icon">${icon(iconName)}</div><b>${esc(title)}</b>${sub ? `<span>${esc(sub)}</span>` : ''}</div>`;
  }

  function errorHTML(msg) {
    return `<div class="error-box"><div class="empty-icon">${icon('wifi')}</div><b>加载失败</b><span style="font-size:12.5px;color:var(--text-3)">${esc(msg)}</span><button class="btn btn-sm" onclick="App.reload()">${icon('sync')}重试</button></div>`;
  }

  function avatar(url, size = 64) {
    return url ? `<img src="${esc(cover(url, size))}" alt="" />` : icon('user');
  }

  return {
    $, $$, esc, icon, cover, fmtDuration, fmtPlayCount, fmtBytes, fmtDate,
    debounce, cleanError, toast, skeletonCards, skeletonRows, loadingHTML, emptyHTML, errorHTML, avatar,
  };
})();

// 图片加载失败时移除，露出占位底色
document.addEventListener('error', (e) => {
  const t = e.target;
  if (t && t.tagName === 'IMG') {
    t.style.opacity = '0';
  }
}, true);