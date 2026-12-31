'use strict';
/* 应用入口：状态 / 路由 / 交互绑定 / 界面同步 */
(() => {
  const { $, $$, esc, icon, cover, fmtDuration, fmtBytes, fmtPlayCount, cleanError, toast } = U;

  const ROUTE_TITLE = {
    home: '推荐', fm: '私人 FM', search: '搜索', playlist: '歌单', artist: '歌手', album: '专辑',
    liked: '我喜欢的音乐', history: '最近播放', downloads: '下载管理', mine: '我的主页', settings: '设置',
  };

  const S = {
    route: 'home', params: {}, stack: [], pos: -1, token: 0,
    store: {
      settings: { quality: 'exhigh', theme: 'dark', volume: 0.8, playMode: 'list', downloadDir: '' },
      likedIds: [], likedSongs: {}, history: [], profile: null, isLoggedIn: false, searchHistory: [], downloadDir: '',
    },
    likedIds: new Set(),
    downloads: [],
    doneSongIds: new Set(),
    userPlaylists: [],
    onDownloads: null,
    update: null,
  };

  const App = {
    state: S,
    token: 0,
    navigate, back, forward, reload,
    playList, playPlaylist, playLiked, startFm, doSearch, clearSearchHistory,
    toggleLike, mergeLiked, syncLiked, isLiked, isDownloaded,
    downloadSong, refreshPlaylists, refreshDownloads, renderSidebar, renderTopUser,
    applyTheme, updateQualityLabels, songMenu, playlistMenu, openLogin, closeModal,
    openCreatePlaylist, openAddToPlaylist, confirmDialog, showMenu,
    checkForUpdates, showUpdateDialog, updateStatusText, syncUpdateSettingsUI, onUpdateState,
    syncDesktopLyrics, applyLyricsControls, toggleDesktopLyrics,
  };
  window.App = App;

  /* ============================ 初始化 ============================ */

  async function init() {
    const data = await lyra.invoke('store:get');
    S.store = data;
    S.store.settings = Object.assign({ quality: 'exhigh', theme: 'dark', volume: 0.8, playMode: 'list' }, data.settings || {});
    S.store.history = data.history || [];
    S.store.likedSongs = data.likedSongs || {};
    S.likedIds = new Set((data.likedIds || []).map(Number));

    await applyTheme(S.store.settings.theme || 'dark', true);
    Player.init({
      mode: S.store.settings.playMode || 'list',
      volume: typeof S.store.settings.volume === 'number' ? S.store.settings.volume : 0.8,
      quality: S.store.settings.quality || 'exhigh',
    });

    bindStaticEvents();
    bindPlayerEvents();
    initDesktopLyrics();
    lyra.invoke('app:info').then((info) => {
      if (info && info.version) {
        const bv = $('.brand-ver');
        if (bv) bv.textContent = 'v' + info.version;
      }
    }).catch(() => {});
    refreshDownloads();
    lyra.on('update:state', (st) => onUpdateState(st));
    lyra.invoke('update:state').then((st) => { if (st) onUpdateState(st); }).catch(() => {});
    renderSidebar();
    renderTopUser();
    updateQualityLabels();
    updatePlayUI();
    updateVolumeUI();
    updateTimeUI();

    navigate('home');

    if (S.store.isLoggedIn) {
      refreshPlaylists().catch(() => {});
      syncLiked().catch(() => {});
    } else if (S.store.profile) {
      // 登录态失效
      S.store.profile = null;
      renderTopUser();
    }
  }

  /* ============================ 路由 ============================ */

  function navigate(route, params = {}, opts = {}) {
    if (!Views[route]) route = 'home';
    if (opts.replace && S.pos >= 0) {
      S.stack[S.pos] = { route, params: params || {} };
    } else {
      S.stack = S.stack.slice(0, S.pos + 1);
      S.stack.push({ route, params: params || {} });
      S.pos = S.stack.length - 1;
    }
    renderRoute();
  }

  function renderRoute() {
    const cur = S.stack[S.pos] || { route: 'home', params: {} };
    const { route, params } = cur;
    S.route = route;
    S.params = params || {};
    const token = ++S.token;
    App.token = token;
    S.onDownloads = null;

    $$('.nav-item').forEach((n) => n.classList.toggle('active', n.dataset.route === route));
    $$('.side-pl').forEach((n) => n.classList.toggle('active', route === 'playlist' && Number(n.dataset.id) === Number(S.params.id)));

    const tbTitle = $('#tbTitle');
    let title = ROUTE_TITLE[route] || 'Lyra';
    if (route === 'playlist' && S.params.name) title = S.params.name;
    tbTitle.textContent = S.params && S.params.q && route === 'search' ? `搜索：${S.params.q}` : title;
    document.title = `${title} · Lyra`;

    const gs = $('#globalSearch');
    if (route === 'search') gs.value = S.params.q || '';
    else gs.value = '';

    $('#btnBack').disabled = S.pos <= 0;
    $('#btnForward').disabled = S.pos >= S.stack.length - 1;

    const main = $('#main');
    main.scrollTop = 0;
    const view = $('#view');
    view.style.animation = 'none';
    void view.offsetWidth;
    view.style.animation = '';
    (Views[route] || Views.home)(view, S.params, token);
  }

  function back() { if (S.pos > 0) { S.pos--; renderRoute(); } }
  function forward() { if (S.pos < S.stack.length - 1) { S.pos++; renderRoute(); } }
  function reload() { renderRoute(); }

  /* ============================ 账号 / 歌单 / 红心 ============================ */

  function renderTopUser() {
    const box = $('#tbUser');
    const st = S.store;
    if (st.isLoggedIn && st.profile) {
      box.innerHTML = `<span class="tb-avatar">${st.profile.avatar ? `<img src="${esc(cover(st.profile.avatar, 80))}" alt="" />` : icon('user')}</span><span class="tb-name">${esc(st.profile.nickname)}</span>`;
    } else {
      box.innerHTML = `<span class="tb-login">登录</span>`;
    }
  }

  function sidePlHTML(pl) {
    return `<a class="side-pl ${S.route === 'playlist' && Number(S.params.id) === pl.id ? 'active' : ''}" data-id="${pl.id}">${pl.cover ? `<img src="${esc(cover(pl.cover, 80))}" loading="lazy" alt="" />` : `<span class="ph"></span>`}<span>${esc(pl.name)}</span></a>`;
  }

  function renderSidebar() {
    $('#likedCount').textContent = S.likedIds.size ? String(S.likedIds.size) : '';
    const activeDl = S.downloads.filter((d) => d.status === 'downloading' || d.status === 'queued').length;
    $('#dlCount').textContent = activeDl ? String(activeDl) : '';
    const box = $('#sidePlaylists');
    if (!S.store.isLoggedIn) {
      box.innerHTML = `<div class="side-empty">登录后同步你的歌单</div><div style="padding:6px 8px"><button class="btn btn-sm" id="sideLogin">${icon('user')}扫码登录</button></div>`;
      const b = $('#sideLogin', box);
      if (b) b.onclick = () => openLogin();
      return;
    }
    const all = S.userPlaylists || [];
    const created = all.filter((p) => !p.subscribed && p.specialType !== 5);
    const collected = all.filter((p) => p.subscribed);
    let html = '';
    if (created.length) html += created.map(sidePlHTML).join('');
    else html += `<div class="side-empty">还没有创建歌单</div>`;
    if (collected.length) html += `<div class="side-pl-sub">收藏的歌单</div>` + collected.map(sidePlHTML).join('');
    box.innerHTML = html;
  }

  async function refreshPlaylists(force) {
    if (!S.store.isLoggedIn) {
      S.userPlaylists = [];
      renderSidebar();
      return;
    }
    if (!S.store.profile) {
      try { S.store.profile = await lyra.api.account(); } catch (_) {}
    }
    if (!S.store.profile) return;
    try {
      const list = await lyra.api.userPlaylists(S.store.profile.userId);
      S.userPlaylists = (list || []).filter((p) => p.specialType !== 5);
      renderSidebar();
    } catch (e) {
      if (force) toast(cleanError(e), 'err');
    }
  }

  async function mergeLiked(ids, songs) {
    const res = await lyra.invoke('liked:merge', ids, songs);
    S.store.likedIds = res.likedIds;
    S.store.likedSongs = res.likedSongs;
    S.likedIds = new Set(res.likedIds.map(Number));
    renderSidebar();
  }

  async function syncLiked() {
    if (!S.store.isLoggedIn || !S.store.profile) return;
    try {
      const ids = await lyra.api.likedSongIds(S.store.profile.userId);
      await mergeLiked(ids, []);
      const missing = S.likedIds ? [...S.likedIds].filter((id) => !S.store.likedSongs[id]) : [];
      for (let i = 0; i < missing.length; i += 200) {
        const chunk = missing.slice(i, i + 200);
        const songs = await lyra.api.songDetail(chunk).catch(() => []);
        if (songs.length) await mergeLiked([], songs);
      }
      S.likedIds = new Set(S.store.likedIds.map(Number));
      renderSidebar();
    } catch (e) {
      console.warn('[syncLiked]', e);
    }
  }

  function isLiked(id) { return S.likedIds.has(Number(id)); }
  function isDownloaded(id) { return S.doneSongIds.has(Number(id)); }

  async function toggleLike(song) {
    if (!song || !song.id) return;
    try {
      const res = await lyra.invoke('liked:toggle', song);
      S.store.likedIds = res.likedIds;
      S.store.likedSongs = res.likedSongs;
      S.likedIds = new Set(res.likedIds.map(Number));
      toast(res.liked ? `已喜欢《${song.name}》` : `已取消喜欢《${song.name}》`, 'ok', 1600);
      syncLikeUI(song.id, res.liked);
      renderSidebar();
      if (S.route === 'liked') reload();
      if (S.route === 'home' && !document.querySelector('#heroLiked .hc-sub')?.dataset.upd) {
        const heroBox = $('#homeHero');
        if (heroBox) Views.drawHero(heroBox);
      }
      if (S.route === 'fm') {
        const fmBtn = $('#fmLike');
        if (fmBtn && Player.state.current && Player.state.current.id === song.id) {
          fmBtn.innerHTML = `${icon(res.liked ? 'heart-fill' : 'heart')}${res.liked ? '已喜欢' : '喜欢'}`;
        }
      }
    } catch (e) { toast(cleanError(e), 'err'); }
  }

  function syncLikeUI(songId, liked) {
    $$(`.song-row[data-id="${songId}"] .like-btn`).forEach((b) => {
      b.classList.toggle('liked', liked);
      b.innerHTML = icon(liked ? 'heart-fill' : 'heart');
      b.title = liked ? '取消喜欢' : '喜欢';
    });
    const cur = Player.state.current;
    if (cur && cur.id === songId) {
      $('#pbLike').classList.toggle('liked', liked);
      $('#ovLike').classList.toggle('liked', liked);
    }
  }

  /* ============================ 播放控制 ============================ */

  function playList(songs, idx, ctx = {}) {
    if (!songs || !songs.length) return;
    Player.setQueue(songs, idx, {
      playlistId: ctx.playlistId || 0,
      contextName: ctx.name || '',
      position: ctx.position || 0,
    });
  }

  async function playPlaylist(pl) {
    try {
      const detail = await lyra.api.playlistDetail(pl.id);
      if (!detail.songs.length) { toast('这个歌单还没有歌曲'); return; }
      playList(detail.songs, 0, { playlistId: pl.id, name: pl.name });
    } catch (e) { toast(cleanError(e), 'err'); }
  }

  async function playLiked() {
    let ids = S.store.likedIds.slice();
    const missing = ids.filter((id) => !S.store.likedSongs[id]);
    if (missing.length) {
      try {
        const songs = await lyra.api.songDetail(missing.slice(0, 300));
        await mergeLiked([], songs);
      } catch (_) {}
      ids = S.store.likedIds.slice();
    }
    const songs = ids.map((id) => S.store.likedSongs[id]).filter(Boolean);
    if (!songs.length) { toast('还没有喜欢的歌曲，先点亮几颗红心吧'); return; }
    playList(songs, 0, { playlistId: 'liked', name: '我喜欢的音乐' });
  }

  async function startFm(autoPlay) {
    try {
      const songs = await lyra.api.privateFm();
      if (!songs.length) { toast('私人 FM 暂时没有歌曲'); return false; }
      Views.setFmBatch(songs);
      if (autoPlay) playList(songs, 0, { name: '私人 FM' });
      return true;
    } catch (e) { toast(cleanError(e), 'err'); return false; }
  }

  /* ============================ 下载 ============================ */

  async function refreshDownloads() {
    try {
      const list = await lyra.invoke('downloads:list');
      applyDownloads(list);
    } catch (_) {}
  }

  function applyDownloads(list) {
    S.downloads = list || [];
    S.doneSongIds = new Set(S.downloads.filter((d) => d.status === 'done').map((d) => d.songId));
    renderSidebar();
    if (typeof S.onDownloads === 'function') {
      try { S.onDownloads(); } catch (_) {}
    }
  }

  async function downloadSong(song, level) {
    const q = level || S.store.settings.quality || 'exhigh';
    try {
      await lyra.invoke('downloads:add', song, q);
      toast(`已加入下载队列：${song.name}（${Views.QUALITY_LABEL[q] || q}）`, 'ok');
      refreshDownloads();
    } catch (e) { toast(cleanError(e), 'err'); }
  }

  /* ============================ 搜索 ============================ */

  async function doSearch(kw) {
    kw = String(kw || '').trim();
    if (!kw) return;
    try {
      const hist = await lyra.invoke('search:add', kw);
      S.store.searchHistory = hist;
    } catch (_) {}
    if (S.route === 'search') navigate('search', { q: kw }, { replace: true });
    else navigate('search', { q: kw });
    const gs = $('#globalSearch');
    if (gs) gs.blur();
  }

  async function clearSearchHistory() {
    S.store.searchHistory = await lyra.invoke('search:clear');
  }

  /* ============================ 主题 / 音质 ============================ */

  const mediaDark = window.matchMedia('(prefers-color-scheme: dark)');

  async function applyTheme(theme, silent) {
    theme = ['dark', 'light', 'system'].includes(theme) ? theme : 'dark';
    S.store.settings.theme = theme;
    const dark = theme === 'dark' || (theme === 'system' && mediaDark.matches);
    document.documentElement.dataset.theme = dark ? 'dark' : 'light';
    try {
      await lyra.invoke('theme:set', theme);
      if (!silent) await lyra.invoke('store:set', { settings: { theme } });
    } catch (_) {}
  }
  mediaDark.addEventListener('change', () => {
    if (S.store.settings.theme === 'system') applyTheme('system', true);
  });

  function updateQualityLabels() {
    const q = Player.state.quality || S.store.settings.quality;
    const label = Views.QUALITY_LABEL[q] || '极高';
    const pb = $('#pbQuality'); if (pb) pb.textContent = label;
    const ov = $('#ovQuality'); if (ov) ov.textContent = label;
  }

  /* ============================ 播放器界面同步 ============================ */

  function updatePlayUI() {
    const st = Player.state;
    const playIcon = icon(st.playing ? 'pause' : 'play');
    $('#pbPlay').innerHTML = playIcon;
    $('#ovPlay').innerHTML = playIcon;
    const modeIcon = st.mode === 'single' ? 'repeat-one' : st.mode === 'shuffle' ? 'shuffle' : 'repeat';
    const modeText = st.mode === 'single' ? '单曲循环' : st.mode === 'shuffle' ? '随机播放' : '列表循环';
    $('#pbMode').innerHTML = icon(modeIcon);
    $('#pbMode').title = '播放模式：' + modeText;
    $('#ovMode').innerHTML = icon(modeIcon);
    $('#ovMode').title = '播放模式：' + modeText;
    $('#ovMode').classList.toggle('active', st.mode !== 'list');
    $('#pbMode').classList.toggle('on', st.mode !== 'list');
    $('#playerOverlay').classList.toggle('playing', st.playing);
    syncSongRows();
  }

  function updateVolumeUI() {
    const st = Player.state;
    const v = st.muted ? 0 : st.volume;
    const pb = $('#pbVolume'); const ov = $('#ovVolume');
    if (pb) pb.style.setProperty('--p', v);
    if (ov) ov.style.setProperty('--p', v);
    const ic = st.muted || st.volume <= 0.001 ? 'volume-mute' : 'volume';
    $('#pbVolIcon').innerHTML = icon(ic);
    $('#ovVolumeIcon').innerHTML = icon(ic);
  }

  function updateTimeUI() {
    const st = Player.state;
    const dur = st.duration || 0;
    const cur = Math.max(0, st.currentTime || 0);
    for (const [barId, curId, durId] of [['pbProgress', 'pbCur', 'pbDur'], ['ovProgress', 'ovCur', 'ovDur']]) {
      const bar = document.getElementById(barId);
      if (!bar) continue;
      if (!bar._dragging) {
        bar.style.setProperty('--p', dur > 0 ? Math.min(1, cur / dur) : 0);
        document.getElementById(curId).textContent = fmtDuration(cur);
      }
      document.getElementById(durId).textContent = fmtDuration(dur);
    }
  }

  function updateTrackUI() {
    const st = Player.state;
    const song = st.current;
    const pbCover = $('#pbCover');
    if (song) {
      pbCover.innerHTML = song.cover ? `<img src="${esc(cover(song.cover, 160))}" alt="" />` : icon('note');
      pbCover.classList.add('spin');
      const pbTitle = $('#pbTitle');
      pbTitle.textContent = song.name;
      pbTitle.title = song.name + ' - ' + song.artists;
      $('#pbArtists').textContent = song.artists;
      const bg = song.cover ? `url("${cover(song.cover, 800)}")` : '';
      $('#ovBg').style.backgroundImage = bg;
      const glow = $('#ovGlow');
      if (glow) {
        glow.style.backgroundImage = song.cover ? `url("${cover(song.cover, 300)}")` : '';
        glow.style.backgroundSize = 'cover';
        glow.style.backgroundPosition = 'center';
      }
      $('#ovCover').innerHTML = song.cover ? `<img src="${esc(cover(song.cover, 500))}" alt="" />` : '';
      $('#ovTitle').textContent = song.name;
      $('#ovArtists').textContent = song.artists;
      $('#ovAlbum').textContent = song.album || '';
      const liked = isLiked(song.id);
      $('#pbLike').classList.toggle('liked', liked);
      $('#ovLike').classList.toggle('liked', liked);
      // 历史记录（本地即时更新）
      S.store.history = [song, ...(S.store.history || []).filter((s) => s.id !== song.id)].slice(0, 200);
      document.title = `${song.name} - ${song.artists} · Lyra`;
    } else {
      pbCover.innerHTML = icon('note');
      pbCover.classList.remove('spin');
      $('#pbTitle').textContent = '未在播放';
      $('#pbTitle').title = '';
      $('#pbArtists').textContent = '挑一首喜欢的歌开始吧';
      $('#pbCur').textContent = '00:00'; $('#pbDur').textContent = '00:00';
      $('#ovCur').textContent = '00:00'; $('#ovDur').textContent = '00:00';
      $('#ovBg').style.backgroundImage = '';
      $('#ovTitle').textContent = '未在播放';
      $('#ovArtists').textContent = '';
      $('#ovAlbum').textContent = '';
      $('#ovCover').innerHTML = '';
      $('#pbLike').classList.remove('liked');
      $('#ovLike').classList.remove('liked');
      document.title = 'Lyra';
    }
    renderQueue();
    syncSongRows();
    renderLyrics();
    updateTrackTag();
  }

  function updateTrackTag() {
    // 试听标记即时反馈到当前播放行
    const st = Player.state;
    const song = st.current;
    if (!song) return;
    const row = document.querySelector(`.song-row[data-id="${song.id}"] .sr-name`);
    if (!row) return;
    const has = !!row.querySelector('.tag-trial');
    if (st.trial && !has) row.insertAdjacentHTML('beforeend', '<span class="tag tag-trial">试听</span>');
    if (!st.trial && has) row.querySelector('.tag-trial').remove();
  }

  function syncSongRows() {
    const st = Player.state;
    const curId = st.current ? st.current.id : null;
    $$('.song-row').forEach((row) => {
      const isCur = curId != null && Number(row.dataset.id) === curId;
      row.classList.toggle('is-current', isCur);
      row.classList.toggle('playing', isCur && st.playing);
      row.classList.toggle('paused', isCur && !st.playing);
      const idx = row.querySelector('.sr-idx');
      if (!idx) return;
      const hasEq = !!idx.querySelector('.eq');
      if (isCur && !hasEq) idx.innerHTML = `<span class="eq"><i></i><i></i><i></i></span>`;
      else if (!isCur && hasEq) idx.innerHTML = `<span class="idx-num">${row.dataset.num || ''}</span><span class="idx-play">${icon('play')}</span>`;
    });
  }

  /* ============================ 歌词 ============================ */

  // 滚轮浏览：手动滚动时暂停自动跟随，停手约 3.6 秒后平滑回到当前歌词
  let lyricBrowsing = false;
  let lyricBrowseTimer = 0;
  // 滚轮惯性：累积目标位置并用逐帧缓动逼近，避免滚轮一格一格生硬跳动
  let lyricScrollAnim = 0;
  let lyricScrollTarget = 0;
  let lyricScrollCurrent = 0;
  let lyricScrollLastT = 0;

  function stopLyricScrollInertia(resetTarget) {
    if (lyricScrollAnim) { cancelAnimationFrame(lyricScrollAnim); lyricScrollAnim = 0; }
    lyricScrollLastT = 0;
    if (resetTarget) lyricScrollTarget = 0;
  }

  function addLyricScrollImpulse(box, delta) {
    const max = Math.max(0, box.scrollHeight - box.clientHeight);
    if (!lyricScrollAnim) {
      // 取消可能仍在进行的自动跟随平滑滚动，从当前位置接管
      box.scrollTop = box.scrollTop;
      lyricScrollCurrent = box.scrollTop;
      lyricScrollTarget = lyricScrollCurrent;
      lyricScrollLastT = 0;
    }
    lyricScrollTarget = Math.max(0, Math.min(max, lyricScrollTarget + delta));
    if (lyricScrollAnim) return;
    const step = (ts) => {
      if (!lyricScrollLastT) lyricScrollLastT = ts;
      const dt = Math.min(40, Math.max(1, ts - lyricScrollLastT));
      lyricScrollLastT = ts;
      // 85ms 时间常数：滚轮每格位移会平滑追赶并带一点惯性拖尾
      const k = 1 - Math.exp(-dt / 85);
      lyricScrollCurrent += (lyricScrollTarget - lyricScrollCurrent) * k;
      if (Math.abs(lyricScrollTarget - lyricScrollCurrent) < 0.35) {
        lyricScrollCurrent = lyricScrollTarget;
        box.scrollTop = lyricScrollCurrent;
        lyricScrollAnim = 0;
        lyricScrollLastT = 0;
        return;
      }
      box.scrollTop = lyricScrollCurrent;
      lyricScrollAnim = requestAnimationFrame(step);
    };
    lyricScrollAnim = requestAnimationFrame(step);
  }

  function stopLyricBrowsing() {
    if (lyricBrowseTimer) { clearTimeout(lyricBrowseTimer); lyricBrowseTimer = 0; }
    lyricBrowsing = false;
    stopLyricScrollInertia(true);
    const wrap = $('#ovLyrics');
    if (wrap) wrap.classList.remove('browsing');
  }

  function startLyricBrowsing() {
    lyricBrowsing = true;
    const wrap = $('#ovLyrics');
    if (wrap) wrap.classList.add('browsing');
    if (lyricBrowseTimer) clearTimeout(lyricBrowseTimer);
    lyricBrowseTimer = setTimeout(() => {
      lyricBrowseTimer = 0;
      lyricBrowsing = false;
      if (wrap) wrap.classList.remove('browsing');
      updateLyricActive(true);
    }, 3600);
  }

  function renderLyrics() {
    const box = $('#lyricsScroll');
    if (!box) return;
    stopLyricBrowsing();
    const st = Player.state;
    if (!st.current) {
      box.innerHTML = `<div class="lyrics-empty" style="position:static;padding:140px 0">选择一首歌曲，开始享受歌词</div>`;
      box.scrollTop = 0;
      return;
    }
    if (!st.lyrics) {
      box.innerHTML = `<div class="lyrics-empty" style="position:static;padding:140px 0"><span class="spinner" style="margin-right:8px"></span>歌词加载中…</div>`;
      box.scrollTop = 0;
      return;
    }
    const lines = st.lyrics.lines || [];
    if (!lines.length) {
      box.innerHTML = `<div class="lyrics-empty" style="position:static;padding:140px 0">纯音乐 / 暂无歌词</div>`;
      box.scrollTop = 0;
      return;
    }
    box.innerHTML = lines.map((l, i) => `<div class="lyric-line" data-i="${i}"><div class="l-text">${esc(l.text)}</div>${l.translation ? `<div class="l-tr">${esc(l.translation)}</div>` : ''}</div>`).join('');
    box.scrollTop = Math.max(0, box.scrollHeight / 2);
    requestAnimationFrame(() => updateLyricActive(true, 'auto'));
  }

  function updateLyricActive(force, behavior) {
    const box = $('#lyricsScroll');
    if (!box) return;
    const st = Player.state;
    const lines = st.lyrics && st.lyrics.lines;
    if (!lines || !lines.length) return;
    const idx = st.lyricIndex;
    const els = box.children;
    if (els.length !== lines.length) return;
    for (let i = 0; i < els.length; i++) {
      els[i].classList.toggle('active', i === idx);
      els[i].classList.toggle('near', idx >= 0 && Math.abs(i - idx) === 1);
    }
    // 用户正在用滚轮浏览时只更新高亮，不抢滚动条
    if (lyricBrowsing && !force) return;
    const active = els[idx] || els[0];
    if (!active) return;
    const top = Math.max(0, Math.round(active.offsetTop + active.offsetHeight / 2 - box.clientHeight / 2));
    if (Math.abs(box.scrollTop - top) < 2) return;
    stopLyricScrollInertia(true);
    box.scrollTo({ top, behavior: behavior || 'smooth' });
  }

  /* ============================ 队列抽屉 ============================ */

  function renderQueue() {
    const st = Player.state;
    const list = st.queue || [];
    $('#pbQueueCount').textContent = String(list.length);
    $('#qdCount').textContent = `（${list.length}）`;
    const box = $('#qdList');
    if (!box) return;
    if (!list.length) {
      box.innerHTML = U.emptyHTML('播放队列是空的', '播放歌曲后会出现在这里', 'queue');
      return;
    }
    box.innerHTML = list.map((s, i) => {
      const cur = i === st.index;
      return `<div class="qd-item ${cur ? 'is-current' : ''}" data-i="${i}">
        <span class="qd-idx">${cur && st.playing ? `<span class="eq"><i></i><i></i><i></i></span>` : String(i + 1).padStart(2, '0')}</span>
        <div class="qd-cover">${s.cover ? `<img src="${esc(cover(s.cover, 80))}" loading="lazy" alt="" />` : ''}</div>
        <div class="qd-text"><div class="qd-name">${esc(s.name)}</div><div class="qd-artist">${esc(s.artists)}</div></div>
        <span class="qd-dur">${fmtDuration(s.duration)}</span>
        <button class="icon-btn qd-remove" data-act="remove" title="从队列移除">${icon('close')}</button>
      </div>`;
    }).join('');
  }

  function toggleQueue(force) {
    const drawer = $('#queueDrawer');
    const open = typeof force === 'boolean' ? force : !drawer.classList.contains('open');
    drawer.classList.toggle('open', open);
    if (open) renderQueue();
  }

  /* ============================ 全屏播放页 ============================ */

  function syncPureButton() {
    const pure = $('#playerOverlay').classList.contains('pure');
    const btn = $('#ovPureLyrics');
    if (!btn) return;
    btn.classList.toggle('on', pure);
    btn.textContent = pure ? '退出纯歌词' : '纯歌词';
    btn.title = pure ? '返回唱片封面视图' : '只显示歌词';
  }

  function openOverlay(pureLyrics) {
    if (pureLyrics) $('#playerOverlay').classList.add('pure');
    $('#playerOverlay').classList.add('open');
    document.body.classList.add('overlay-open');
    $('#playerOverlay').classList.toggle('playing', Player.state.playing);
    syncPureButton();
    updateLyricActive(true, 'auto');
  }

  function closeOverlay() {
    $('#playerOverlay').classList.remove('open');
    document.body.classList.remove('overlay-open');
    toggleQueue(false);
  }

  /* ============================ 在线更新 ============================ */

  let updateModalEl = null;
  const RELEASE_PAGE = 'https://github.com/huangziyao12/Lyra/releases/latest';

  function updateStatusText(st) {
    if (!st) return '尚未检查';
    const ver = st.latest ? st.latest.version : '';
    switch (st.status) {
      case 'checking': return '正在检查更新…';
      case 'up-to-date': return `已是最新版本 v${st.currentVersion}`;
      case 'available': return `发现新版本 v${ver}`;
      case 'downloading': {
        const p = st.progress || {};
        const pct = p.total ? Math.round(p.percent || 0) : 0;
        return `正在下载 v${ver} … ${pct}%${p.mirrorName ? ' · ' + p.mirrorName : ''}`;
      }
      case 'downloaded': return `新版本 v${ver} 已下载并通过校验，等待安装`;
      case 'installing': return '正在关闭 Lyra 并启动安装程序…';
      case 'error': return st.error || '检查更新失败';
      case 'idle': return `当前版本 v${st.currentVersion || ''}，点击右侧检查更新`;
      default: return '尚未检查';
    }
  }

  function renderUpdatePill() {
    const el = $('#sideUpdate');
    if (!el) return;
    const st = S.update;
    const show = !!(st && ['available', 'downloading', 'downloaded', 'installing'].includes(st.status));
    el.style.display = show ? '' : 'none';
    if (!show) return;
    const text = $('#sideUpdateText', el);
    const pct = $('#sideUpdatePct', el);
    el.classList.toggle('busy', st.status === 'downloading' || st.status === 'installing');
    if (st.status === 'available') { text.textContent = `发现新版本 v${st.latest.version}`; pct.textContent = 'NEW'; }
    else if (st.status === 'downloading') { text.textContent = '更新下载中'; pct.textContent = `${Math.round((st.progress && st.progress.percent) || 0)}%`; }
    else if (st.status === 'downloaded') { text.textContent = '更新已就绪 · 点击安装'; pct.textContent = '✓'; }
    else { text.textContent = '正在安装更新…'; pct.textContent = ''; }
  }

  function formatNotes(md) {
    let t = String(md || '').trim();
    if (!t) return '<p>本次更新暂无详细说明。</p>';
    t = t.replace(/\r/g, '').replace(/^#{1,6}\s*/gm, '').replace(/\*\*([^*]+)\*\*/g, '$1').replace(/`([^`]+)`/g, '$1').replace(/^\s*[-*]\s+/gm, '• ');
    return '<p>' + esc(t).replace(/\n/g, '<br/>') + '</p>';
  }

  function refreshUpdateModal() {
    if (!updateModalEl || !document.body.contains(updateModalEl)) return;
    const st = S.update || {};
    const body = $('#updBody', updateModalEl);
    const btn = $('#updAction', updateModalEl);
    if (!body || !btn) return;
    const latest = st.latest;
    let html = '';
    if (st.status === 'up-to-date') {
      html = `<div class="upd-hero ok">${icon('check')}<div><b>已是最新版本</b><span>当前版本 v${esc(st.currentVersion)}，你正在使用最新版 Lyra Desktop。</span></div></div>`;
      btn.disabled = true; btn.textContent = '已是最新';
    } else if (st.status === 'idle' || (!st.status && !latest)) {
      html = `<div class="upd-hero">${icon('sync')}<div><b>检查更新</b><span>当前版本 v${esc(st.currentVersion || '')}，从 GitHub 获取最新版本并自动选择最快的镜像下载。</span></div></div>`;
      btn.disabled = false; btn.textContent = '立即检查';
    } else if (st.status === 'checking' || (!latest && st.status !== 'error')) {
      html = `<div class="upd-hero">${icon('sync')}<div><b>正在检查更新…</b><span>当前版本 v${esc(st.currentVersion || '')}</span></div></div>`;
      btn.disabled = true; btn.textContent = '检查中…';
    } else if (st.status === 'error' && !latest) {
      html = `<div class="upd-hero err">${icon('close')}<div><b>检查更新失败</b><span>${esc(st.error || '网络异常')}</span></div></div>`;
      btn.disabled = false; btn.textContent = '重试检查';
    } else {
      const a = latest.asset || {};
      html = `<div class="upd-hero">${icon('download')}<div><b>发现新版本 v${esc(latest.version)}</b><span>当前 v${esc(st.currentVersion)} → 最新 v${esc(latest.version)}${a.size ? ' · 安装包 ' + fmtBytes(a.size) : ''}</span></div></div>`;
      html += `<div class="upd-notes">${formatNotes(latest.notes)}</div>`;
      const p = st.progress || {};
      if (st.status === 'downloading') {
        const pct = p.total ? Math.min(100, p.percent || 0) : 0;
        html += `<div class="upd-progress"><div class="upd-bar"><i style="width:${pct.toFixed(1)}%"></i></div><div class="upd-meta"><span>${esc(p.mirrorName || '正在连接…')}</span><span>${pct.toFixed(0)}%${p.total ? ' · ' + fmtBytes(p.received) + ' / ' + fmtBytes(p.total) : ''}${p.speed ? ' · ' + fmtBytes(p.speed) + '/s' : ''}</span></div></div>`;
        btn.disabled = true; btn.textContent = '正在下载…';
      } else if (st.status === 'downloaded') {
        html += `<div class="upd-progress"><div class="upd-bar"><i style="width:100%"></i></div><div class="upd-meta"><span>${esc(p.mirrorName ? '下载源：' + p.mirrorName : '下载完成')} · SHA256 已校验</span><span>100%</span></div></div>`;
        btn.disabled = false; btn.textContent = '关闭 Lyra 并安装';
      } else if (st.status === 'installing') {
        btn.disabled = true; btn.textContent = '正在启动安装程序…';
      } else if (st.status === 'error') {
        html += `<div class="upd-err">${icon('close')}<span>${esc(st.error || '下载失败')}</span></div>`;
        btn.disabled = false; btn.textContent = '重试下载';
      } else {
        btn.disabled = false; btn.textContent = '立即更新';
      }
    }
    body.innerHTML = html;
    const rel = $('#updRelease', updateModalEl);
    if (rel) rel.style.display = (latest && latest.pageUrl) ? '' : 'none';
  }

  function syncUpdateSettingsUI() {
    const el = $('#updateStatus');
    if (el) {
      const st = S.update;
      el.textContent = updateStatusText(st);
      el.classList.toggle('err', !!(st && st.status === 'error'));
      el.classList.toggle('ok', !!(st && (st.status === 'up-to-date' || st.status === 'downloaded')));
    }
    const s = S.store.settings || {};
    [['#updAuto', s.autoCheckUpdate !== false], ['#updMirror', s.updateMirror !== false]].forEach(([sel, on]) => {
      const b = $(sel);
      if (b) {
        b.classList.toggle('on', on);
        b.setAttribute('aria-checked', String(on));
      }
    });
  }

  function onUpdateState(st) {
    if (!st) return;
    const prev = S.update ? S.update.status : '';
    S.update = st;
    renderUpdatePill();
    if (st.status === 'available' && prev && prev !== 'available' && prev !== 'checking' && !updateModalEl) {
      toast(`发现新版本 v${st.latest.version}，点击左侧「发现新版本」即可更新`, 'ok', 3400);
    }
    if (st.status === 'error' && prev === 'downloading' && !updateModalEl) toast(st.error || '更新下载失败', 'err', 3600);
    refreshUpdateModal();
    syncUpdateSettingsUI();
  }

  function showUpdateDialog() {
    const modal = openModal(`
      <div class="modal-head"><b>软件更新</b><button class="icon-btn" data-close>${icon('close')}</button></div>
      <div class="modal-body upd-modal" id="updBody"></div>
      <div class="modal-foot">
        <button class="btn btn-ghost" id="updRelease">查看发布页</button>
        <button class="btn" id="updLater">稍后</button>
        <button class="btn btn-primary" id="updAction" style="width:auto;padding:0 22px">立即更新</button>
      </div>`);
    updateModalEl = modal;
    modalCleanup = () => { updateModalEl = null; };
    $('#updLater', modal).onclick = () => closeModal();
    $('#updRelease', modal).onclick = () => {
      const latest = S.update && S.update.latest;
      lyra.invoke('update:openRelease', (latest && latest.pageUrl) || RELEASE_PAGE).catch(() => {});
    };
    $('#updAction', modal).onclick = async () => {
      const cur = S.update || {};
      if (cur.status === 'idle' || (cur.status === 'error' && !cur.latest)) {
        checkForUpdates(true);
      } else if (cur.status === 'available' || (cur.status === 'error' && cur.latest)) {
        lyra.invoke('update:download').catch(() => {});
      } else if (cur.status === 'downloaded') {
        const res = await lyra.invoke('update:install').catch((e) => ({ ok: false, error: e.message }));
        if (res && res.ok) toast('正在关闭 Lyra 并启动安装程序…', 'ok', 1800);
        else if (!res || !res.cancelled) toast((res && res.error) || '无法启动安装程序', 'err');
      }
    };
    refreshUpdateModal();
  }

  async function checkForUpdates(manual) {
    if (manual) toast('正在检查更新…', 'info', 1500);
    let st;
    try {
      st = await lyra.invoke('update:check', !!manual);
    } catch (e) {
      st = { status: 'error', error: '检查更新失败：' + cleanError(e), currentVersion: (S.update && S.update.currentVersion) || '' };
    }
    if (st) onUpdateState(st);
    if (manual && st) {
      if (st.status === 'up-to-date') toast(`已是最新版本 v${st.currentVersion}`, 'ok', 2200);
      else if (st.status === 'error') toast(st.error || '检查更新失败', 'err', 3200);
    }
    if (st && ['available', 'downloading', 'downloaded'].includes(st.status)) showUpdateDialog();
    return st;
  }

  /* ============================ 滑块 ============================ */

  function bindSlider(el, { onInput, onCommit, onDrag } = {}) {
    const ratioFrom = (e) => {
      const rect = el.getBoundingClientRect();
      return Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
    };
    const setVisual = (r) => el.style.setProperty('--p', r);
    el.addEventListener('pointerdown', (e) => {
      if (e.button !== 0) return;
      e.preventDefault();
      el._dragging = true;
      el.classList.add('dragging');
      try { el.setPointerCapture(e.pointerId); } catch (_) {}
      const r = ratioFrom(e);
      setVisual(r);
      if (onDrag) onDrag(r);
      if (onInput) onInput(r);
    });
    el.addEventListener('pointermove', (e) => {
      if (!el._dragging) return;
      const r = ratioFrom(e);
      setVisual(r);
      if (onInput) onInput(r);
    });
    const finish = (e) => {
      if (!el._dragging) return;
      el._dragging = false;
      el.classList.remove('dragging');
      const r = ratioFrom(e);
      setVisual(r);
      if (onCommit) onCommit(r);
    };
    el.addEventListener('pointerup', finish);
    el.addEventListener('pointercancel', (e) => { el._dragging = false; el.classList.remove('dragging'); });
  }

  /* ============================ 右键菜单 ============================ */

  function showMenu(items, x, y) {
    const menu = $('#ctxMenu');
    const html = items.filter(Boolean).map((it) => {
      if (it.sep) return '<div class="ctx-sep"></div>';
      return `<button class="ctx-item ${it.danger ? 'danger' : ''}" data-key="${it.key}">${it.icon ? icon(it.icon) : '<span style="width:16px"></span>'}<span>${esc(it.label)}</span>${it.extra ? `<span class="ctx-key">${esc(it.extra)}</span>` : ''}</button>`;
    }).join('');
    menu.innerHTML = html;
    menu.classList.add('open');
    const rect = menu.getBoundingClientRect();
    const vw = window.innerWidth, vh = window.innerHeight;
    let left = x, top = y;
    if (left + rect.width > vw - 10) left = vw - rect.width - 10;
    if (top + rect.height > vh - 10) top = vh - rect.height - 10;
    menu.style.left = Math.max(8, left) + 'px';
    menu.style.top = Math.max(8, top) + 'px';
    const close = () => { menu.classList.remove('open'); document.removeEventListener('pointerdown', outside, true); };
    const outside = (e) => { if (!menu.contains(e.target)) close(); };
    setTimeout(() => document.addEventListener('pointerdown', outside, true), 0);
    menu.onclick = (e) => {
      const btn = e.target.closest('.ctx-item');
      if (!btn) return;
      const it = items.find((x) => x && x.key === btn.dataset.key);
      close();
      if (it && it.onClick) it.onClick();
    };
  }

  function songMenu(song, e, ctx = {}) {
    if (e && e.preventDefault) e.preventDefault();
    const same = Player.state.current && Player.state.current.id === song.id;
    const liked = isLiked(song.id);
    const items = [
      { key: 'play', label: '立即播放', icon: 'play', onClick: () => playList([song], 0, { name: song.name }) },
      { key: 'next', label: '下一首播放', icon: 'next', onClick: () => { Player.addNext(song); toast(`已加入下一首播放：${song.name}`, 'ok', 1600); } },
      { key: 'add', label: '添加到歌单…', icon: 'plus', onClick: () => openAddToPlaylist(song) },
      { key: 'dl', label: `下载（${Views.QUALITY_LABEL[S.store.settings.quality] || '极高'}）`, icon: 'download', onClick: () => downloadSong(song) },
      { sep: true },
      { key: 'like', label: liked ? '取消喜欢' : '喜欢', icon: liked ? 'heart-fill' : 'heart', onClick: () => toggleLike(song) },
    ];
    if (song.artistId) items.push({ key: 'artist', label: '查看歌手', icon: 'user', onClick: () => navigate('artist', { id: song.artistId }) });
    if (song.albumId) items.push({ key: 'album', label: '查看专辑', icon: 'disc', onClick: () => navigate('album', { id: song.albumId }) });
    items.push({
      key: 'copy', label: '复制歌曲链接', icon: 'external', onClick: () => {
        navigator.clipboard.writeText(`https://music.163.com/song?id=${song.id}`).then(() => toast('链接已复制', 'ok', 1500)).catch(() => {});
      },
    });
    if (ctx.fromQueue && typeof ctx.index === 'number') {
      items.push({ sep: true });
      items.push({ key: 'rm', label: '从播放队列移除', icon: 'close', danger: true, onClick: () => Player.removeAt(ctx.index) });
    }
    const x = e && e.clientX ? e.clientX : window.innerWidth / 2;
    const y = e && e.clientY ? e.clientY : 200;
    showMenu(items, x, y);
  }

  function playlistMenu(pl, e) {
    if (e && e.preventDefault) e.preventDefault();
    const profile = S.store.profile;
    const isOwn = !!(profile && pl.creatorId === profile.userId && !pl.subscribed);
    const items = [
      { key: 'play', label: '播放全部', icon: 'play', onClick: () => playPlaylist(pl) },
      { key: 'open', label: '查看歌单', icon: 'queue', onClick: () => navigate('playlist', { id: pl.id }) },
      S.store.isLoggedIn && !isOwn && {
        key: 'sub', label: pl.subscribed ? '取消收藏' : '收藏歌单', icon: pl.subscribed ? 'check' : 'heart',
        onClick: async () => {
          try {
            await lyra.api.subscribePlaylist(pl.id, !pl.subscribed);
            toast(pl.subscribed ? '已取消收藏' : '已收藏歌单', 'ok');
            Views.dropCache('pl:' + pl.id);
            refreshPlaylists();
            if (S.route === 'playlist' && Number(S.params.id) === pl.id) reload();
          } catch (err) { toast(cleanError(err), 'err'); }
        },
      },
      { key: 'copy', label: '复制歌单链接', icon: 'external', onClick: () => navigator.clipboard.writeText(`https://music.163.com/playlist?id=${pl.id}`).then(() => toast('链接已复制', 'ok', 1500)).catch(() => {}) },
    ];
    if (isOwn) {
      items.push({ sep: true });
      items.push({
        key: 'del', label: '删除歌单', icon: 'trash', danger: true,
        onClick: async () => {
          const ok = await confirmDialog('删除歌单', `确定删除歌单「${pl.name}」吗？该操作不可恢复。`, '删除');
          if (!ok) return;
          try {
            await lyra.api.deletePlaylist(pl.id);
            toast('歌单已删除', 'ok');
            Views.dropCache('pl:' + pl.id);
            await refreshPlaylists();
            if (S.route === 'playlist' && Number(S.params.id) === pl.id) navigate('mine', null, { replace: true });
            else if (S.route === 'mine') reload();
          } catch (err) { toast(cleanError(err), 'err'); }
        },
      });
    }
    showMenu(items, e.clientX, e.clientY);
  }

  /* ============================ 弹窗 ============================ */

  let modalCleanup = null;

  function openModal(html, opts = {}) {
    closeModal();
    const root = $('#modalRoot');
    root.innerHTML = `<div class="modal-mask"><div class="modal ${opts.wide ? 'wide' : ''}" role="dialog">${html}</div></div>`;
    const mask = $('.modal-mask', root);
    mask.addEventListener('pointerdown', (e) => { if (e.target === mask) closeModal(); });
    const closeBtn = $('[data-close]', root);
    if (closeBtn) closeBtn.onclick = closeModal;
    return $('.modal', root);
  }

  function closeModal() {
    if (modalCleanup) { try { modalCleanup(); } catch (_) {} modalCleanup = null; }
    const root = $('#modalRoot');
    if (root) root.innerHTML = '';
  }

  function confirmDialog(title, text, okLabel = '确定') {
    return new Promise((resolve) => {
      const modal = openModal(`
        <div class="modal-head"><b>${esc(title)}</b><button class="icon-btn" data-close>${icon('close')}</button></div>
        <div class="modal-body"><p style="font-size:13.5px;color:var(--text-2);line-height:1.7">${esc(text)}</p></div>
        <div class="modal-foot"><button class="btn" id="cfNo">取消</button><button class="btn btn-primary" id="cfYes" style="width:auto;padding:0 20px">${esc(okLabel)}</button></div>`);
      const done = (v) => { closeModal(); resolve(v); };
      $('#cfNo', modal).onclick = () => done(false);
      $('#cfYes', modal).onclick = () => done(true);
      const mask = $('.modal-mask');
      mask.addEventListener('pointerdown', (e) => { if (e.target === mask) resolve(false); });
    });
  }

  /* -------- 登录弹窗 -------- */

  function openLogin(initialTab = 'qr') {
    if (S.store.isLoggedIn) { navigate('mine'); return; }
    const modal = openModal(`
      <div class="modal-head"><b>登录网易云音乐</b><button class="icon-btn" data-close>${icon('close')}</button></div>
      <div class="modal-body">
        <div class="login-tabs">
          <button data-tab="qr">扫码登录</button>
          <button data-tab="sms">手机验证码</button>
          <button data-tab="pwd">密码登录</button>
        </div>
        <div id="loginBody"></div>
      </div>`);
    let qrTimer = null;
    let smsTimer = null;
    modalCleanup = () => { clearInterval(qrTimer); clearInterval(smsTimer); };

    const tabs = $$('.login-tabs button', modal);
    const body = $('#loginBody', modal);

    function setTab(tab) {
      clearInterval(qrTimer);
      clearInterval(smsTimer);
      tabs.forEach((t) => t.classList.toggle('active', t.dataset.tab === tab));
      if (tab === 'qr') renderQr();
      else if (tab === 'sms') renderSms();
      else renderPwd();
    }

    async function renderQr() {
      body.innerHTML = `<div class="qr-box"><div class="qr-frame" id="qrFrame"><div class="loading" style="padding:0;width:212px;height:212px"><span class="spinner"></span></div><div class="qr-expired" id="qrExpired">二维码已过期<br/>点击刷新</div></div><div class="qr-status" id="qrStatus">正在获取二维码…</div><div class="qr-tip">打开手机网易云音乐 App，扫一扫登录</div></div>`;
      let unikey = '';
      const start = async () => {
        clearInterval(qrTimer);
        const frame = $('#qrFrame', body);
        if (frame) frame.classList.remove('expired');
        const status = $('#qrStatus', body);
        if (status) status.textContent = '正在获取二维码…';
        try {
          const res = await lyra.invoke('login:qrCreate');
          unikey = res.unikey;
          if (!$('#qrFrame', body)) return;
          frame.innerHTML = `<img src="${res.qrDataUrl}" alt="二维码" /><div class="qr-expired" id="qrExpired">二维码已过期<br/>点击刷新</div>`;
          $('#qrExpired', body).onclick = start;
          status.textContent = '请使用网易云音乐 App 扫描二维码';
          qrTimer = setInterval(async () => {
            try {
              const r = await lyra.invoke('login:qrPoll', unikey);
              if (r.code === 800) { clearInterval(qrTimer); frame.classList.add('expired'); status.textContent = '二维码已过期，点击二维码刷新'; status.className = 'qr-status'; }
              else if (r.code === 802) { status.textContent = '已扫码，请在手机上确认登录'; status.className = 'qr-status'; }
              else if (r.code === 803) {
                clearInterval(qrTimer);
                status.textContent = '登录成功，正在同步数据…'; status.className = 'qr-status ok';
                const profile = r.profile || await lyra.invoke('login:after');
                if (profile) finishLogin(profile);
                else { status.textContent = '登录成功但获取账号信息失败，请重试'; status.className = 'qr-status'; }
              }
            } catch (_) { /* 网络抖动，继续轮询 */ }
          }, 1800);
        } catch (e) {
          if (status) status.textContent = '获取二维码失败：' + cleanError(e);
        }
      };
      start();
    }

    function renderSms() {
      body.innerHTML = `
        <p class="form-hint">未注册的手机号验证后自动创建账号</p>
        <div class="form-field"><input id="smsPhone" type="tel" maxlength="11" placeholder="手机号" autocomplete="off" /><button class="btn" id="smsSend" style="flex:none">获取验证码</button></div>
        <div class="form-field"><input id="smsCode" type="text" maxlength="6" placeholder="验证码" autocomplete="off" /></div>
        <button class="btn btn-primary" id="smsLogin">登录</button>`;
      const phone = $('#smsPhone', body), code = $('#smsCode', body), send = $('#smsSend', body);
      send.onclick = async () => {
        if (!/^1\d{10}$/.test(phone.value.trim())) { toast('请输入正确的 11 位手机号', 'err'); return; }
        send.disabled = true;
        try {
          await lyra.api.sendSmsCode(phone.value.trim());
          toast('验证码已发送', 'ok');
          let left = 60;
          send.textContent = `${left}s`;
          smsTimer = setInterval(() => {
            left--;
            if (left <= 0) { clearInterval(smsTimer); send.disabled = false; send.textContent = '重新获取'; }
            else send.textContent = `${left}s`;
          }, 1000);
        } catch (e) { send.disabled = false; toast(cleanError(e), 'err'); }
      };
      $('#smsLogin', body).onclick = async () => {
        if (!phone.value.trim() || !code.value.trim()) { toast('请填写手机号和验证码', 'err'); return; }
        const btn = $('#smsLogin', body);
        btn.disabled = true; btn.textContent = '登录中…';
        try {
          const profile = await lyra.api.loginCellphone(phone.value.trim(), code.value.trim());
          if (profile) finishLogin(profile); else toast('登录失败：未获取到账号信息', 'err');
        } catch (e) { toast(cleanError(e), 'err'); btn.disabled = false; btn.textContent = '登录'; }
      };
    }

    function renderPwd() {
      body.innerHTML = `
        <div class="form-field"><input id="pwdPhone" type="tel" maxlength="11" placeholder="手机号 / 邮箱" autocomplete="off" /></div>
        <div class="form-field"><input id="pwdPass" type="password" placeholder="密码" autocomplete="off" /></div>
        <button class="btn btn-primary" id="pwdLogin">登录</button>
        <p class="form-hint" style="margin:12px 0 0">密码使用 MD5 摘要后通过 weapi 加密传输，仅用于换取登录 Cookie。</p>`;
      $('#pwdLogin', body).onclick = async () => {
        const acc = $('#pwdPhone', body).value.trim();
        const pwd = $('#pwdPass', body).value;
        if (!acc || !pwd) { toast('请填写账号和密码', 'err'); return; }
        const btn = $('#pwdLogin', body);
        btn.disabled = true; btn.textContent = '登录中…';
        try {
          const profile = /@/.test(acc) ? await lyra.api.loginEmail(acc, pwd) : await lyra.api.loginPassword(acc, pwd);
          if (profile) finishLogin(profile); else toast('登录失败：未获取到账号信息', 'err');
        } catch (e) { toast(cleanError(e), 'err'); btn.disabled = false; btn.textContent = '登录'; }
      };
    }

    tabs.forEach((t) => { t.onclick = () => setTab(t.dataset.tab); });
    setTab(initialTab);
  }

  async function finishLogin(profile) {
    S.store.isLoggedIn = true;
    S.store.profile = profile;
    closeModal();
    renderTopUser();
    toast(`欢迎回来，${profile.nickname}`, 'ok');
    await refreshPlaylists(true);
    await syncLiked();
    if (['mine', 'liked', 'home', 'fm', 'history'].includes(S.route)) reload();
  }

  /* -------- 添加到歌单 -------- */

  async function openAddToPlaylist(song) {
    if (!S.store.isLoggedIn) { toast('请先登录网易云账号'); openLogin(); return; }
    if (!S.userPlaylists.length) await refreshPlaylists();
    const own = (S.userPlaylists || []).filter((p) => !p.subscribed && p.specialType !== 5);
    const modal = openModal(`
      <div class="modal-head"><b>添加到歌单</b><button class="icon-btn" data-close>${icon('close')}</button></div>
      <div class="modal-body">
        <div style="font-size:12.5px;color:var(--text-2);margin-bottom:10px">歌曲：<b style="color:var(--text)">${esc(song.name)}</b> - ${esc(song.artists)}</div>
        <div class="pl-pick-list">
          ${own.map((p) => `<button class="pl-pick" data-pid="${p.id}">${p.cover ? `<img src="${esc(cover(p.cover, 100))}" alt="" />` : '<span class="ph"></span>'}<span><div class="pp-name">${esc(p.name)}</div><div class="pp-count">${p.count} 首</div></span></button>`).join('') || '<div class="side-empty">还没有歌单，先新建一个吧</div>'}
        </div>
      </div>
      <div class="modal-foot"><button class="btn" id="addNewPl">${icon('plus')}新建歌单</button></div>`, { wide: true });
    $$('.pl-pick', modal).forEach((b) => {
      b.onclick = async () => {
        try {
          await lyra.api.addToPlaylist(Number(b.dataset.pid), [song.id]);
          const pl = own.find((p) => p.id === Number(b.dataset.pid));
          toast(`已添加到「${pl ? pl.name : '歌单'}」`, 'ok');
          closeModal();
          if (pl) { pl.count++; }
        } catch (e) { toast(cleanError(e), 'err'); }
      };
    });
    $('#addNewPl', modal).onclick = () => openCreatePlaylist(song);
  }

  /* -------- 新建歌单 -------- */

  function openCreatePlaylist(addSong) {
    if (!S.store.isLoggedIn) { toast('请先登录网易云账号'); openLogin(); return; }
    const modal = openModal(`
      <div class="modal-head"><b>新建歌单</b><button class="icon-btn" data-close>${icon('close')}</button></div>
      <div class="modal-body">
        <div class="form-field"><input id="newPlName" type="${'text'}" maxlength="40" placeholder="歌单名称" autocomplete="off" /></div>
        ${addSong ? `<p class="form-hint">创建后会把《${esc(addSong.name)}》加入该歌单</p>` : ''}
        <button class="btn btn-primary" id="newPlOk">创建歌单</button>
      </div>`);
    const input = $('#newPlName', modal);
    setTimeout(() => input.focus(), 60);
    const submit = async () => {
      const name = input.value.trim();
      if (!name) { toast('请输入歌单名称', 'err'); return; }
      const btn = $('#newPlOk', modal);
      btn.disabled = true; btn.textContent = '创建中…';
      try {
        const pl = await lyra.api.createPlaylist(name);
        if (addSong && pl && pl.id) await lyra.api.addToPlaylist(pl.id, [addSong.id]).catch(() => {});
        toast(`歌单「${name}」创建成功`, 'ok');
        closeModal();
        await refreshPlaylists(true);
        if (pl && pl.id) navigate('playlist', { id: pl.id, fresh: true });
      } catch (e) { toast(cleanError(e), 'err'); btn.disabled = false; btn.textContent = '创建歌单'; }
    };
    $('#newPlOk', modal).onclick = submit;
    input.addEventListener('keydown', (e) => { if (e.key === 'Enter') submit(); });
  }

  /* ============================ 事件绑定 ============================ */

  function bindPlayerEvents() {
    document.addEventListener('player:update', (e) => {
      const type = e.detail && e.detail.type;
      if (type === 'track') {
        stopLyricBrowsing();
        updateTrackUI();
        updatePlayUI();
        updateTimeUI();
        syncDesktopLyrics();
      } else if (type === 'state') {
        updatePlayUI();
        updateTrackTag();
        renderQueue();
        syncDesktopLyrics();
      } else if (type === 'time') {
        updateTimeUI();
      } else if (type === 'lyric') {
        updateLyricActive();
        syncDesktopLyrics();
      } else if (type === 'lyrics') {
        renderLyrics();
        syncDesktopLyrics();
      } else if (type === 'queue') {
        renderQueue();
        updatePlayUI();
      } else if (type === 'volume') {
        updateVolumeUI();
      }
    });
    // 歌词滚轮浏览：手动滚动时暂停自动跟随，停手后回到当前歌词
    const lyricsBox = $('#lyricsScroll');
    lyricsBox.addEventListener('wheel', (e) => {
      if (!lyricsBox.querySelector('.lyric-line')) return;
      e.preventDefault();
      startLyricBrowsing();
      let dy = e.deltaY;
      if (e.deltaMode === 1) dy *= 36;
      else if (e.deltaMode === 2) dy *= lyricsBox.clientHeight;
      addLyricScrollImpulse(lyricsBox, dy);
    }, { passive: false });
    // 歌词点击跳转
    lyricsBox.addEventListener('click', (e) => {
      const line = e.target.closest('.lyric-line');
      if (!line) return;
      const lines = Player.state.lyrics && Player.state.lyrics.lines;
      const i = Number(line.dataset.i);
      if (lines && lines[i]) {
        stopLyricBrowsing();
        Player.seek(lines[i].time);
        updateLyricActive(true);
      }
    });
    let resizeTimer = 0;
    window.addEventListener('resize', () => {
      clearTimeout(resizeTimer);
      resizeTimer = setTimeout(() => updateLyricActive(true, 'auto'), 160);
    });
  }

  function bindStaticEvents() {
    // 导航
    $('#btnBack').onclick = back;
    $('#btnForward').onclick = forward;
    $('#brand').onclick = () => navigate('home');
    $('#navPrimary').onclick = (e) => { const it = e.target.closest('.nav-item'); if (it) navigate(it.dataset.route); };
    $('#navMine').onclick = (e) => { const it = e.target.closest('.nav-item'); if (it) navigate(it.dataset.route); };
    $('.side-foot').onclick = (e) => {
      const it = e.target.closest('.nav-item');
      if (!it) return;
      if (it.id === 'sideUpdate') { showUpdateDialog(); return; }
      navigate(it.dataset.route);
    };
    $('#sidePlaylists').addEventListener('click', (e) => {
      const item = e.target.closest('.side-pl');
      if (item) navigate('playlist', { id: Number(item.dataset.id) });
    });
    $('#btnCreatePlaylist').onclick = () => openCreatePlaylist();
    $('#tbUser').onclick = () => { if (S.store.isLoggedIn) navigate('mine'); else openLogin(); };

    // 顶栏搜索
    const gs = $('#globalSearch');
    gs.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') { e.preventDefault(); doSearch(gs.value); }
      if (e.key === 'Escape') gs.blur();
    });

    // 底部播放栏
    $('#pbPlay').onclick = () => Player.toggle();
    $('#pbPrev').onclick = () => Player.prev();
    $('#pbNext').onclick = () => Player.next(false);
    $('#pbMode').onclick = () => { Player.cycleMode(); persistMode(); };
    $('#pbLike').onclick = () => { if (Player.state.current) toggleLike(Player.state.current); };
    $('#pbCover').onclick = () => openOverlay(false);
    $('#pbTitle').onclick = () => openOverlay(false);
    $('#pbArtists').onclick = () => { const c = Player.state.current; if (c && c.artistId) navigate('artist', { id: c.artistId }); };
    $('#pbLyrics').onclick = () => openOverlay(true);
    $('#pbLyricsDesk').onclick = () => toggleDesktopLyrics();
    $('#pbQueue').onclick = () => toggleQueue();
    $('#pbQuality').onclick = (e) => qualityMenu(e);
    $('#pbVolIcon').onclick = () => { Player.toggleMute(); persistVolume(); };

    bindSlider($('#pbProgress'), {
      onInput: (r) => { const d = Player.state.duration || 0; $('#pbCur').textContent = fmtDuration(d * r); },
      onCommit: (r) => Player.seekRatio(r),
    });
    bindSlider($('#pbVolume'), {
      onInput: (r) => Player.setVolume(r),
      onCommit: (r) => { Player.setVolume(r); persistVolume(); },
    });

    // 全屏播放页
    $('#ovClose').onclick = closeOverlay;
    $('#ovPlay').onclick = () => Player.toggle();
    $('#ovPrev').onclick = () => Player.prev();
    $('#ovNext').onclick = () => Player.next(false);
    $('#ovMode').onclick = () => { Player.cycleMode(); persistMode(); };
    $('#ovLike').onclick = () => { if (Player.state.current) toggleLike(Player.state.current); };
    $('#ovPureLyrics').onclick = () => {
      const ov = $('#playerOverlay');
      ov.classList.toggle('pure');
      syncPureButton();
      setTimeout(() => updateLyricActive(true), 300);
    };
    $('#ovQuality').onclick = (e) => qualityMenu(e);
    $('#ovQueue').onclick = () => toggleQueue();
    $('#ovVolumeIcon').onclick = () => { Player.toggleMute(); persistVolume(); };
    $('#ovSpeed').onclick = (e) => {
      e.stopPropagation();
      const speeds = [1, 1.25, 1.5, 2, 0.75];
      const next = speeds[(speeds.indexOf(Player.state.speed) + 1) % speeds.length];
      Player.setSpeed(next);
      $('#ovSpeed').textContent = next.toFixed(2).replace(/0$/, '') + 'x';
      toast(`播放速度 ${next}x`, 'ok', 1200);
    };
    bindSlider($('#ovProgress'), {
      onInput: (r) => { const d = Player.state.duration || 0; $('#ovCur').textContent = fmtDuration(d * r); },
      onCommit: (r) => Player.seekRatio(r),
    });
    bindSlider($('#ovVolume'), {
      onInput: (r) => Player.setVolume(r),
      onCommit: (r) => { Player.setVolume(r); persistVolume(); },
    });

    // 队列抽屉
    $('#qdClose').onclick = () => toggleQueue(false);
    $('#qdClear').onclick = async () => {
      if (!Player.state.queue.length) return;
      const ok = await confirmDialog('清空播放队列', '确定清空当前播放队列并停止播放吗？', '清空');
      if (ok) Player.clearQueue();
    };
    $('#qdList').addEventListener('click', (e) => {
      const item = e.target.closest('.qd-item');
      if (!item) return;
      const i = Number(item.dataset.i);
      if (e.target.closest('[data-act="remove"]')) { Player.removeAt(i); return; }
      Player.playAt(i, true);
    });
    $('#qdList').addEventListener('contextmenu', (e) => {
      const item = e.target.closest('.qd-item');
      if (!item) return;
      e.preventDefault();
      const i = Number(item.dataset.i);
      const song = Player.state.queue[i];
      if (song) songMenu(song, e, { fromQueue: true, index: i });
    });

    // 主视图内 data-nav 跳转 & 点击卡片区域外关闭菜单
    $('#view').addEventListener('click', (e) => {
      const nav = e.target.closest('[data-nav]');
      if (nav && !e.target.closest('.card')) {
        const p = {};
        if (nav.dataset.id) p.id = Number(nav.dataset.id);
        navigate(nav.dataset.nav, p);
      }
    });

    // 主进程消息
    lyra.on('downloads:update', (list) => applyDownloads(list));
    lyra.on('media-key', (action) => {
      if (action === 'playpause') Player.toggle();
      else if (action === 'next') Player.next(false);
      else if (action === 'prev') Player.prev();
      else if (action === 'stop') Player.pause();
      else if (action === 'volumeup') { Player.setVolume(Math.min(1, Player.state.volume + 0.05)); persistVolume(); }
      else if (action === 'volumedown') { Player.setVolume(Math.max(0, Player.state.volume - 0.05)); persistVolume(); }
    });
    lyra.on('lyrics:changed', (st) => {
      if (!st) return;
      const prev = S.store.settings.desktopLyrics !== false;
      S.store.settings.desktopLyrics = !!st.enabled;
      S.store.settings.desktopLyricsLocked = !!st.locked;
      S.store.settings.desktopLyricsFontSize = st.fontSize || 'md';
      S.store.settings.desktopLyricsOpacity = typeof st.opacity === 'number' ? st.opacity : 0.92;
      applyLyricsControls(st);
      if (prev !== !!st.enabled) {
        toast(st.enabled ? '桌面歌词已开启' : '桌面歌词已关闭', st.enabled ? 'ok' : 'info', 1400);
      }
    });

    // 键盘快捷键
    document.addEventListener('keydown', (e) => {
      const t = e.target;
      const editing = t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.isContentEditable);
      const ctrl = e.ctrlKey || e.metaKey;
      if (ctrl && (e.key === 'k' || e.key === 'K')) {
        e.preventDefault();
        const gs2 = $('#globalSearch');
        gs2.focus(); gs2.select();
        return;
      }
      if (e.key === 'Escape') {
        closeModal();
        $('#ctxMenu').classList.remove('open');
        if ($('#playerOverlay').classList.contains('open')) closeOverlay();
        else toggleQueue(false);
        return;
      }
      if (editing) return;
      if (e.code === 'Space') {
        e.preventDefault();
        if (Player.state.current || Player.state.queue.length) Player.toggle();
        return;
      }
      if (!ctrl && !e.altKey && (e.key === 'm' || e.key === 'M')) {
        e.preventDefault(); Player.toggleMute(); persistVolume(); return;
      }
      if (!ctrl && !e.altKey && (e.key === 'f' || e.key === 'F')) {
        e.preventDefault(); if (Player.state.current) toggleLike(Player.state.current); return;
      }
      if (!ctrl && !e.altKey && (e.key === 'l' || e.key === 'L')) {
        e.preventDefault(); toggleDesktopLyrics(); return;
      }
      if (ctrl && e.key === 'ArrowLeft') { e.preventDefault(); Player.prev(); return; }
      if (ctrl && e.key === 'ArrowRight') { e.preventDefault(); Player.next(false); return; }
      if (e.key === 'ArrowLeft') { e.preventDefault(); Player.seek(Math.max(0, Player.state.currentTime - 5000)); return; }
      if (e.key === 'ArrowRight') { e.preventDefault(); Player.seek(Player.state.currentTime + 5000); return; }
      if (e.key === 'ArrowUp') { e.preventDefault(); Player.setVolume(Math.min(1, Player.state.volume + 0.05)); persistVolume(); return; }
      if (e.key === 'ArrowDown') { e.preventDefault(); Player.setVolume(Math.max(0, Player.state.volume - 0.05)); persistVolume(); return; }
    });

    document.addEventListener('contextmenu', (e) => {
      if (e.target.closest('.song-row') || e.target.closest('.card') || e.target.closest('.qd-item')) return;
      if (e.target.closest('input, textarea')) return;
      e.preventDefault();
    });
  }

  /* ============================ 桌面歌词 ============================ */

  let lyricsInitDone = false;

  function applyLyricsControls(st) {
    if (!st) {
      const s = S.store.settings || {};
      st = {
        enabled: s.desktopLyrics !== false,
        locked: !!s.desktopLyricsLocked,
        fontSize: s.desktopLyricsFontSize || 'md',
        opacity: typeof s.desktopLyricsOpacity === 'number' ? s.desktopLyricsOpacity : 0.92,
      };
    }
    const eb = $('#lyrEnabled');
    if (eb) { eb.classList.toggle('on', !!st.enabled); eb.setAttribute('aria-checked', String(!!st.enabled)); }
    const lb = $('#lyrLock');
    if (lb) {
      lb.classList.toggle('on', !!st.locked);
      lb.setAttribute('aria-checked', String(!!st.locked));
      lb.disabled = !st.enabled;
      lb.classList.toggle('disabled', !st.enabled);
    }
    $$('#lyrSize button').forEach((b) => b.classList.toggle('active', b.dataset.lyrSize === st.fontSize));
    const r = $('#lyrOpacity');
    if (r && document.activeElement !== r) r.value = String(Math.round((Number(st.opacity) || 0.92) * 100));
    const v = $('#lyrOpacityVal');
    if (v) v.textContent = Math.round((Number(st.opacity) || 0.92) * 100) + '%';
    const pb = $('#pbLyricsDesk');
    if (pb) {
      pb.classList.toggle('on', !!st.enabled);
      pb.title = st.enabled ? '桌面歌词已开启（点击关闭）' : '桌面歌词已关闭（点击开启）';
    }
  }

  function syncDesktopLyrics() {
    const st = Player.state;
    const cur = st.current;
    const lyrics = st.lyrics;
    const lines = (lyrics && Array.isArray(lyrics.lines)) ? lyrics.lines : [];
    let idx = lines.length && Number.isFinite(st.lyricIndex) ? st.lyricIndex : 0;
    idx = Math.max(0, Math.min(lines.length - 1, idx));
    const line = lines[idx] || null;
    let text = '';
    if (!cur) text = '播放一首歌，歌词会同步显示在这里';
    else if (!lyrics) text = '歌词加载中…';
    else if (!lines.length) text = '纯音乐 · 暂无歌词';
    else text = line ? line.text : '';
    let next = lines[idx + 1] || null;
    if (next && line && next.text === line.text) next = lines[idx + 2] || null;
    const payload = {
      hasSong: !!cur,
      playing: !!st.playing,
      title: cur ? (cur.name || '') : '',
      artist: cur ? (cur.artists || cur.ar || '') : '',
      text,
      translation: line && line.translation ? line.translation : '',
      nextText: next && next.text ? next.text : '',
      index: idx,
      total: lines.length,
    };
    lyra.invoke('lyrics:sync', payload).catch(() => {});
  }

  function toggleDesktopLyrics() {
    const next = !(S.store.settings.desktopLyrics !== false);
    S.store.settings.desktopLyrics = next;
    applyLyricsControls();
    lyra.invoke('lyrics:setEnabled', next).then((st) => {
      if (st) {
        Object.assign(S.store.settings, {
          desktopLyrics: !!st.enabled,
          desktopLyricsLocked: !!st.locked,
          desktopLyricsFontSize: st.fontSize || 'md',
          desktopLyricsOpacity: typeof st.opacity === 'number' ? st.opacity : 0.92,
        });
        applyLyricsControls(st);
      }
    }).catch((e) => {
      S.store.settings.desktopLyrics = !next;
      applyLyricsControls();
      toast(cleanError(e), 'err');
    });
  }

  function initDesktopLyrics() {
    if (lyricsInitDone) return;
    lyricsInitDone = true;
    applyLyricsControls();
    syncDesktopLyrics();
    setTimeout(syncDesktopLyrics, 1200);
  }

  function persistMode() {
    const mode = Player.state.mode;
    S.store.settings.playMode = mode;
    lyra.invoke('store:set', { settings: { playMode: mode } }).catch(() => {});
    toast(mode === 'single' ? '单曲循环' : mode === 'shuffle' ? '随机播放' : '列表循环', 'ok', 1200);
  }

  function persistVolume() {
    const v = Player.state.volume;
    S.store.settings.volume = v;
    lyra.invoke('store:set', { settings: { volume: v } }).catch(() => {});
  }

  function qualityMenu(e) {
    if (e && e.preventDefault) e.preventDefault();
    const cur = Player.state.quality;
    const rect = e.currentTarget.getBoundingClientRect();
    const items = Views.QUALITIES.map((q) => ({
      key: 'q:' + q.key,
      label: `${q.label} · ${q.detail}`,
      icon: q.key === cur ? 'check' : 'note',
      onClick: async () => {
        S.store.settings.quality = q.key;
        await lyra.invoke('store:set', { settings: { quality: q.key } }).catch(() => {});
        updateQualityLabels();
        await Player.setQuality(q.key);
        updateQualityLabels();
        toast('音质已切换为「' + q.label + '」', 'ok', 1500);
      },
    }));
    showMenu(items, rect.left - 120, rect.top - items.length * 36 - 20);
  }

  /* 测试钩子 */
  window.__LYRA__ = { App, Player, Views, S };

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();