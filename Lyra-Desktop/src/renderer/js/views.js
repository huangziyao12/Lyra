'use strict';
/* 页面视图：首页 / 私人FM / 搜索 / 歌单 / 歌手 / 专辑 / 喜欢 / 历史 / 下载 / 我的 / 设置 */
window.Views = (() => {
  const { $, $$, esc, icon, cover, fmtDuration, fmtPlayCount, fmtBytes, fmtDate, debounce, cleanError, toast, skeletonCards, skeletonRows, loadingHTML, emptyHTML, errorHTML } = U;

  const QUALITIES = [
    { key: 'standard', label: '标准音质', detail: '128 kbps · MP3', vip: false },
    { key: 'higher', label: '较高音质', detail: '192 kbps · MP3', vip: false },
    { key: 'exhigh', label: '极高音质', detail: '320 kbps · MP3', vip: false },
    { key: 'lossless', label: '无损 SQ', detail: '48kHz/16bit · FLAC', vip: true },
    { key: 'hires', label: '高解析度无损', detail: '96kHz/24bit · Hi-Res', vip: true },
    { key: 'sky', label: '沉浸环绕声', detail: '空间音频 · SVIP', vip: true },
    { key: 'jyeffect', label: '高清臻音', detail: '臻音增强 · SVIP', vip: true },
    { key: 'jymaster', label: '超清母带', detail: '192kHz/24bit · SVIP', vip: true },
  ];
  const QUALITY_LABEL = {
    standard: '标准', higher: '较高', exhigh: '极高', lossless: '无损 SQ',
    hires: 'Hi-Res', sky: '沉浸环绕', jyeffect: '臻音', jymaster: '超清母带',
  };

  const cache = new Map();
  async function cached(key, ttl, fn, force) {
    const hit = cache.get(key);
    if (!force && hit && Date.now() - hit.t < ttl) return hit.v;
    const v = await fn();
    cache.set(key, { t: Date.now(), v });
    return v;
  }
  function dropCache(prefix) {
    for (const k of Array.from(cache.keys())) if (!prefix || k.startsWith(prefix)) cache.delete(k);
  }

  /* ============================ 公共组件 ============================ */

  function songTags(song) {
    let tags = '';
    if (song.fee === 1 || song.fee === 4) tags += `<span class="tag tag-vip">VIP</span>`;
    if (App.isDownloaded(song.id)) tags += `<span class="tag tag-local">已下载</span>`;
    const st = Player.state;
    if (st.current && st.current.id === song.id && st.trial) tags += `<span class="tag tag-trial">试听</span>`;
    return tags;
  }

  function songRowHTML(song, i, o = {}) {
    const st = Player.state;
    const isCur = !!(st.current && st.current.id === song.id);
    const liked = App.isLiked(song.id);
    const cls = 'song-row' + (o.compact ? ' compact' : '') + (isCur ? ' is-current ' + (st.playing ? 'playing' : 'paused') : '');
    const num = String(i + 1).padStart(2, '0');
    const idxInner = isCur
      ? `<span class="eq"><i></i><i></i><i></i></span>`
      : `<span class="idx-num">${num}</span><span class="idx-play">${icon('play')}</span>`;
    return `
      <div class="${cls}" data-index="${i}" data-num="${num}" data-id="${song.id}">
        <div class="sr-idx" data-act="play">${idxInner}</div>
        <div class="sr-main">
          <div class="sr-cover" data-act="play">${song.cover ? `<img src="${esc(cover(song.cover, 100))}" loading="lazy" alt="" />` : ''}<div class="cover-play">${icon('play')}</div></div>
          <div class="sr-text">
            <div class="sr-name"><span class="name-text">${esc(song.name)}</span>${songTags(song)}</div>
            <div class="sr-artists" data-act="artist" data-id="${song.artistId || ''}">${esc(song.artists || '未知歌手')}</div>
          </div>
        </div>
        ${o.noAlbum ? '' : `<div class="sr-album" data-act="album" data-id="${song.albumId || ''}">${esc(song.album || '')}</div>`}
        <div class="sr-dur">${fmtDuration(song.duration)}</div>
        <div class="sr-actions">
          <button class="icon-btn like-btn ${liked ? 'liked' : ''}" data-act="like" title="${liked ? '取消喜欢' : '喜欢'}">${icon(liked ? 'heart-fill' : 'heart')}</button>
          <button class="icon-btn" data-act="download" title="下载">${icon('download')}</button>
          <button class="icon-btn" data-act="more" title="更多">${icon('more')}</button>
        </div>
      </div>`;
  }

  function bindSongs(root, getSongs, ctx = {}) {
    root.addEventListener('click', (e) => {
      const row = e.target.closest('.song-row');
      if (!row) return;
      const actEl = e.target.closest('[data-act]');
      const act = actEl ? actEl.dataset.act : 'play';
      const songs = getSongs();
      const idx = Number(row.dataset.index);
      const song = songs[idx];
      if (!song) return;
      if (act === 'play') App.playList(songs, idx, ctx);
      else if (act === 'like') App.toggleLike(song);
      else if (act === 'download') App.downloadSong(song);
      else if (act === 'more') App.songMenu(song, e, ctx);
      else if (act === 'artist') { if (song.artistId) App.navigate('artist', { id: song.artistId }); }
      else if (act === 'album') { if (song.albumId) App.navigate('album', { id: song.albumId }); }
    });
    root.addEventListener('contextmenu', (e) => {
      const row = e.target.closest('.song-row');
      if (!row) return;
      e.preventDefault();
      const songs = getSongs();
      const song = songs[Number(row.dataset.index)];
      if (song) App.songMenu(song, e, ctx);
    });
  }

  function playlistCardHTML(pl, o = {}) {
    return `
      <div class="card" data-pl-id="${pl.id}">
        <div class="card-cover">
          ${pl.cover ? `<img src="${esc(cover(pl.cover, 400))}" loading="lazy" alt="" />` : ''}
          ${o.noCount ? '' : `<span class="card-count">${icon('play')}${fmtPlayCount(pl.playCount)}</span>`}
          <button class="card-play" data-act="play-pl" title="播放">${icon('play')}</button>
        </div>
        <div class="card-title">${esc(pl.name)}</div>
        ${o.sub ? `<div class="card-sub">${esc(o.sub)}</div>` : ''}
      </div>`;
  }

  function bindPlaylistCards(root, list) {
    root.addEventListener('click', (e) => {
      const card = e.target.closest('.card');
      if (!card) return;
      const id = Number(card.dataset.plId);
      const pl = list.find((p) => p.id === id);
      if (e.target.closest('[data-act="play-pl"]')) {
        e.stopPropagation();
        if (pl) App.playPlaylist(pl);
        return;
      }
      if (id) App.navigate('playlist', { id });
    });
    root.addEventListener('contextmenu', (e) => {
      const card = e.target.closest('.card');
      if (!card) return;
      e.preventDefault();
      const pl = list.find((p) => p.id === Number(card.dataset.plId));
      if (pl) App.playlistMenu(pl, e);
    });
  }

  function albumCardHTML(al) {
    return `
      <div class="card" data-al-id="${al.id}">
        <div class="card-cover">
          ${al.cover ? `<img src="${esc(cover(al.cover, 400))}" loading="lazy" alt="" />` : ''}
          <span class="card-play" data-act="go-al">${icon('play')}</span>
        </div>
        <div class="card-title">${esc(al.name)}</div>
        <div class="card-sub">${esc(al.artist || '')}</div>
      </div>`;
  }

  function artistCardHTML(ar) {
    return `
      <div class="artist-card" data-ar-id="${ar.id}">
        <div class="ar-avatar">${ar.avatar ? `<img src="${esc(cover(ar.avatar, 200))}" loading="lazy" alt="" />` : ''}</div>
        <div class="ar-name">${esc(ar.name)}</div>
        ${ar.albumSize ? `<div class="ar-sub">${ar.albumSize} 张专辑</div>` : ''}
      </div>`;
  }

  /* ============================ 首页 ============================ */

  async function home(el, _params, token) {
    const now = new Date();
    const hour = now.getHours();
    const greet = hour < 5 ? '夜深了' : hour < 11 ? '早上好' : hour < 14 ? '中午好' : hour < 18 ? '下午好' : '晚上好';
    const week = '日一二三四五六'[now.getDay()];
    const dateStr = `${now.getMonth() + 1}月${now.getDate()}日 · 星期${week}`;
    el.innerHTML = `
      <header class="page-head">
        <div><h1 class="page-title">${greet}</h1><p class="page-sub">${dateStr} · 让 Lyra 陪你听点好音乐</p></div>
        <div class="page-actions"><button class="btn" id="homeRefresh">${icon('sync')}刷新推荐</button></div>
      </header>
      <div id="homeHero"></div>
      <section class="section">
        <div class="section-head"><h2 class="section-title">推荐歌单<span class="section-sub">根据你的口味精选</span></h2></div>
        <div id="homePlaylists">${skeletonCards(10)}</div>
      </section>
      <section class="section">
        <div class="section-head"><h2 class="section-title">最新音乐<span class="section-sub">新歌速递</span></h2></div>
        <div id="homeNew">${skeletonRows(6)}</div>
      </section>`;
    $('#homeRefresh', el).onclick = () => { dropCache('home'); App.reload(); };

    let data;
    try {
      data = await cached('home:v2', 5 * 60 * 1000, async () => {
        const [playlists, news] = await Promise.all([lyra.api.personalizedPlaylists(), lyra.api.newSongs()]);
        return { playlists, news };
      });
    } catch (e) {
      if (token !== App.token) return;
      $('#homePlaylists', el).innerHTML = errorHTML(cleanError(e));
      $('#homeNew', el).innerHTML = '';
      return;
    }
    if (token !== App.token) return;

    drawHero($('#homeHero', el));
    const plEl = $('#homePlaylists', el);
    plEl.innerHTML = `<div class="grid-cards">${data.playlists.slice(0, 15).map((p) => playlistCardHTML(p)).join('')}</div>`;
    bindPlaylistCards(plEl, data.playlists);

    const newEl = $('#homeNew', el);
    newEl.innerHTML = `<div class="songs-grid">${data.news.map((s, i) => songRowHTML(s, i, { compact: true, noAlbum: true })).join('')}</div>`;
    bindSongs(newEl, () => data.news, { name: '最新音乐' });
  }

  function drawHero(root) {
    const st = App.state.store;
    const likedCount = st.likedIds.length;
    const liked = st.likedIds.map((id) => st.likedSongs[id]).filter(Boolean);
    const lastCover = liked[0] && liked[0].cover;
    root.innerHTML = `
      <div class="hero-row">
        <div class="hero-card fm">
          <div><span class="hc-tag">LYRA RADIO</span><div class="hc-title">私人 FM</div><div class="hc-sub">不知道听什么？让电台替你挑</div></div>
          <div class="hc-foot"><button class="hc-btn" id="heroFm">${icon('play')}开始播放</button><span class="hc-stat">7×24 小时无限放送</span></div>
        </div>
        <div class="hero-card liked has-cover" id="heroLiked" style="${lastCover ? `background-image:url('${esc(cover(lastCover, 600))}')` : ''}">
          <div><span class="hc-tag">MY FAVORITES</span><div class="hc-title">我喜欢的音乐</div><div class="hc-sub">${likedCount ? `已收藏 ${likedCount} 首歌曲` : '还没有收藏歌曲，点亮第一颗红心吧'}</div></div>
          <div class="hc-foot"><button class="hc-btn" id="heroLikedPlay">${icon('play')}播放全部</button><span class="hc-stat">${likedCount} 首</span></div>
        </div>
      </div>`;
    $('#heroFm', root).onclick = () => App.startFm(true);
    $('#heroLikedPlay', root).onclick = (e) => { e.stopPropagation(); App.playLiked(); };
    $('#heroLiked', root).onclick = () => App.navigate('liked');
  }

  /* ============================ 私人 FM ============================ */

  let fmBatch = [];
  async function fm(el, _params, token) {
    el.innerHTML = `
      <header class="page-head">
        <div><h1 class="page-title">私人 FM</h1><p class="page-sub">基于你的口味，无限放送好音乐</p></div>
        <div class="page-actions"><button class="btn" id="fmChange">${icon('sync')}换一批</button></div>
      </header>
      <div id="fmMain">${loadingHTML('正在为你选歌…')}</div>`;

    $('#fmChange', el).onclick = async () => {
      await App.startFm(true);
      if (token === App.token) renderFm(el);
    };

    if (!fmBatch.length) {
      try {
        fmBatch = await lyra.api.privateFm();
      } catch (e) {
        if (token === App.token) $('#fmMain', el).innerHTML = errorHTML(cleanError(e));
        return;
      }
    }
    if (token !== App.token) return;
    renderFm(el);
  }

  function renderFm(el) {
    const main = $('#fmMain', el);
    if (!main) return;
    if (!fmBatch.length) { main.innerHTML = emptyHTML('暂时没有推荐的歌曲', '登录网易云账号后可以获取更懂你的私人 FM', 'radio'); return; }
    const st = Player.state;
    const cur = st.current && st.contextName === '私人 FM' ? st.current : fmBatch[0];
    main.innerHTML = `
      <div class="fm-card">
        <div class="fm-cover">${cur.cover ? `<img src="${esc(cover(cur.cover, 500))}" alt="" />` : ''}</div>
        <div class="fm-info">
          <div class="fm-badge">${icon('radio')}PRIVATE FM · 正在为你播放</div>
          <div class="fm-name">${esc(cur.name)}</div>
          <div class="fm-artist">${esc(cur.artists)}${cur.album ? ' · ' + esc(cur.album) : ''}</div>
          <div class="fm-actions">
            <button class="btn btn-primary" id="fmPlay">${icon('play')}播放全部</button>
            <button class="btn" id="fmNext">${icon('next')}下一批</button>
            <button class="btn btn-ghost" id="fmLike">${icon(App.isLiked(cur.id) ? 'heart-fill' : 'heart')}${App.isLiked(cur.id) ? '已喜欢' : '喜欢'}</button>
          </div>
        </div>
      </div>
      <section class="section">
        <div class="section-head"><h2 class="section-title">本批推荐<span class="section-sub">共 ${fmBatch.length} 首</span></h2></div>
        <div class="songs">${fmBatch.map((s, i) => songRowHTML(s, i)).join('')}</div>
      </section>`;
    const wrap = $('.songs', main);
    bindSongs(wrap, () => fmBatch, { name: '私人 FM' });
    $('#fmPlay', main).onclick = () => App.playList(fmBatch, 0, { name: '私人 FM' });
    $('#fmNext', main).onclick = async () => { await App.startFm(true); renderFm(el); };
    $('#fmLike', main).onclick = async () => { await App.toggleLike(cur); renderFm(el); };
  }

  /* ============================ 搜索 ============================ */

  const searchState = { q: '', data: null, tab: 'songs', loading: false };

  async function search(el, params, token) {
    const q = (params.q || '').trim();
    el.innerHTML = `
      <div class="search-hero">
        <h1 class="page-title">搜索</h1>
        <p class="page-sub">发现你喜欢的歌曲、歌手、专辑和歌单</p>
        <form class="search-big" id="searchForm">
          <div class="box">${icon('search')}<input id="searchInput" placeholder="输入歌曲、歌手或歌单关键词，回车搜索" value="${esc(q)}" autocomplete="off" spellcheck="false" /></div>
          <button class="btn btn-primary" type="submit">搜索</button>
        </form>
        <div id="searchChips"></div>
      </div>
      <div id="searchResult"></div>`;

    const form = $('#searchForm', el);
    const input = $('#searchInput', el);
    form.addEventListener('submit', (e) => {
      e.preventDefault();
      const kw = input.value.trim();
      if (kw) App.doSearch(kw);
    });

    drawSearchChips(el);

    if (!q) {
      $('#searchResult', el).innerHTML = emptyHTML('输入关键词开始搜索', '支持歌曲、歌手、专辑、歌单四类结果', 'search');
      return;
    }
    if (searchState.q === q && searchState.data) { renderSearchResult(el); return; }
    $('#searchResult', el).innerHTML = loadingHTML('正在搜索…');
    try {
      const data = await lyra.api.search(q);
      if (token !== App.token) return;
      searchState.q = q;
      searchState.data = data;
      searchState.tab = 'songs';
      renderSearchResult(el);
    } catch (e) {
      if (token !== App.token) return;
      $('#searchResult', el).innerHTML = errorHTML(cleanError(e));
    }
  }

  let hotCache = null;
  async function drawSearchChips(el) {
    const box = $('#searchChips', el);
    if (!box) return;
    const hist = App.state.store.searchHistory || [];
    let html = '';
    if (hist.length) {
      html += `<div class="chips" style="margin-top:18px"><span style="font-size:12px;color:var(--text-3);align-self:center;margin-right:4px">最近搜索</span>${hist.map((k) => `<button class="chip" data-kw="${esc(k)}">${esc(k)}</button>`).join('')}<button class="chip" id="clearHist" title="清空历史">${icon('trash')}</button></div>`;
    }
    html += `<div class="chips" id="hotChips"><span style="font-size:12px;color:var(--text-3);align-self:center;margin-right:4px">热门搜索</span><span class="chip" style="pointer-events:none">加载中…</span></div>`;
    box.innerHTML = html;
    box.addEventListener('click', async (e) => {
      const chip = e.target.closest('.chip[data-kw]');
      if (chip) { App.doSearch(chip.dataset.kw); return; }
      if (e.target.closest('#clearHist')) { await App.clearSearchHistory(); drawSearchChips(el); }
    }, { once: false });
    if (!hotCache) hotCache = await lyra.api.hotSearch().catch(() => []);
    const hotBox = $('#hotChips', box);
    if (!hotBox) return;
    if (!hotCache.length) { hotBox.remove(); return; }
    hotBox.innerHTML = `<span style="font-size:12px;color:var(--text-3);align-self:center;margin-right:4px">热门搜索</span>` +
      hotCache.slice(0, 12).map((x, i) => `<button class="chip" data-kw="${esc(x.keyword)}">${i < 3 ? `<span class="hot-n">${i + 1}</span>` : ''}${esc(x.keyword)}</button>`).join('');
  }

  function renderSearchResult(el) {
    const box = $('#searchResult', el);
    if (!box) return;
    const { data, tab, q } = searchState;
    const tabs = [
      { k: 'songs', label: '歌曲', n: data.songs.length },
      { k: 'playlists', label: '歌单', n: data.playlists.length },
      { k: 'artists', label: '歌手', n: data.artists.length },
      { k: 'albums', label: '专辑', n: data.albums.length },
    ];
    let body = '';
    if (tab === 'songs') {
      body = data.songs.length
        ? `<div class="songs" id="searchSongs">${data.songs.map((s, i) => songRowHTML(s, i)).join('')}</div>`
        : emptyHTML('没有找到相关歌曲', `换个关键词试试，比如「${q} 翻唱」`, 'search');
    } else if (tab === 'playlists') {
      body = data.playlists.length
        ? `<div class="grid-cards" id="searchPlaylists">${data.playlists.map((p) => playlistCardHTML(p, { sub: `by ${p.creator || '网易云'}` })).join('')}</div>`
        : emptyHTML('没有找到相关歌单', '', 'queue');
    } else if (tab === 'artists') {
      body = data.artists.length
        ? `<div class="artist-grid" id="searchArtists">${data.artists.map(artistCardHTML).join('')}</div>`
        : emptyHTML('没有找到相关歌手', '', 'user');
    } else {
      body = data.albums.length
        ? `<div class="grid-cards" id="searchAlbums">${data.albums.map(albumCardHTML).join('')}</div>`
        : emptyHTML('没有找到相关专辑', '', 'disc');
    }
    box.innerHTML = `
      <div class="tabs-row">
        <div class="tabs">${tabs.map((t) => `<button class="tab ${t.k === tab ? 'active' : ''}" data-tab="${t.k}">${t.label}<span class="n">${t.n}</span></button>`).join('')}</div>
        <span class="count">“${esc(q)}” 的搜索结果</span>
      </div>
      ${body}`;
    box.querySelectorAll('.tab').forEach((t) => {
      t.onclick = () => { searchState.tab = t.dataset.tab; renderSearchResult(el); };
    });
    const songsEl = $('#searchSongs', box);
    if (songsEl) bindSongs(songsEl, () => searchState.data.songs, { name: '搜索：' + q });
    const plEl = $('#searchPlaylists', box);
    if (plEl) bindPlaylistCards(plEl, data.playlists);
    const alEl = $('#searchAlbums', box);
    if (alEl) alEl.onclick = (e) => { const c = e.target.closest('[data-al-id]'); if (c) App.navigate('album', { id: Number(c.dataset.alId) }); };
    const arEl = $('#searchArtists', box);
    if (arEl) arEl.onclick = (e) => { const c = e.target.closest('[data-ar-id]'); if (c) App.navigate('artist', { id: Number(c.dataset.arId) }); };
  }

  /* ============================ 歌单详情 ============================ */

  async function playlist(el, params, token) {
    const id = Number(params.id);
    el.innerHTML = loadingHTML('正在加载歌单…');
    let detail;
    try {
      detail = await cached('pl:' + id, 60 * 1000, () => lyra.api.playlistDetail(id), !!(params && params.fresh));
    } catch (e) {
      if (token === App.token) el.innerHTML = errorHTML(cleanError(e));
      return;
    }
    if (token !== App.token) return;
    const pl = { ...detail.playlist };
    const songs = detail.songs.slice();
    const profile = App.state.store.profile;
    const isOwn = !!(profile && pl.creatorId === profile.userId && !pl.subscribed);
    const progress = await lyra.invoke('progress:get', id).catch(() => null);
    if (token !== App.token) return;

    el.innerHTML = `
      <div class="detail-hero" id="plHero">
        <div class="dh-cover">${pl.cover ? `<img src="${esc(cover(pl.cover, 500))}" alt="" />` : ''}</div>
        <div class="dh-info">
          <span class="dh-kind">${icon('queue')}歌单${pl.subscribed ? ' · 已收藏' : ''}</span>
          <h1 class="dh-title">${esc(pl.name)}</h1>
          <div class="dh-meta">
            <span class="mini-avatar">${icon('user')}</span><b>${esc(pl.creator || '网易云用户')}</b>
            <span>· ${songs.length} 首歌曲</span>
            <span>· 播放 ${fmtPlayCount(pl.playCount)} 次</span>
          </div>
          ${pl.description ? `<div class="dh-desc" id="plDesc">${esc(pl.description)}</div>` : ''}
          <div class="dh-actions">
            <button class="btn btn-primary" id="plPlay">${icon('play')}播放全部</button>
            ${progress && progress.songId ? `<button class="btn" id="plContinue">${icon('radio')}继续播放</button>` : ''}
            <button class="btn" id="plDownload">${icon('download')}下载全部</button>
            <button class="btn" id="plSub">${icon(pl.subscribed ? 'check' : 'heart')}${pl.subscribed ? '已收藏' : '收藏'}</button>
            ${isOwn && pl.id > 0 ? `<button class="btn btn-danger" id="plDel">${icon('trash')}删除歌单</button>` : ''}
          </div>
        </div>
      </div>
      <div class="toolbar">
        <span class="count" id="plCount"></span>
        <div class="filter">${icon('search')}<input id="plFilter" placeholder="搜索歌单内歌曲" autocomplete="off" /></div>
      </div>
      <div id="plSongs"></div>`;

    const hero = $('#plHero', el);
    if (pl.cover) hero.style.setProperty('--hero-bg', `url("${cover(pl.cover, 700)}")`);
    const desc = $('#plDesc', el);
    if (desc) desc.onclick = () => desc.classList.toggle('open');

    let currentList = songs.slice();
    const listEl = $('#plSongs', el);
    const ctx = { playlistId: pl.id || 0, name: pl.name };
    function drawList() {
      $('#plCount', el).textContent = currentList.length === songs.length ? `共 ${songs.length} 首` : `找到 ${currentList.length} 首 / 共 ${songs.length} 首`;
      listEl.innerHTML = currentList.length
        ? `<div class="songs">${currentList.map((s, i) => songRowHTML(s, i)).join('')}</div>`
        : emptyHTML(songs.length ? '没有匹配的歌曲' : '这个歌单还是空的', songs.length ? '换个关键词试试' : '去推荐页找几首好歌吧', 'note');
      const wrap = $('.songs', listEl);
      if (wrap) bindSongs(wrap, () => currentList, ctx);
    }
    drawList();
    const filterInput = $('#plFilter', el);
    filterInput.addEventListener('input', debounce(() => {
      const kw = filterInput.value.trim().toLowerCase();
      currentList = kw ? songs.filter((s) => `${s.name} ${s.artists} ${s.album}`.toLowerCase().includes(kw)) : songs.slice();
      drawList();
    }, 160));

    $('#plPlay', el).onclick = () => {
      if (!songs.length) return toast('歌单里还没有歌曲');
      App.playList(songs, 0, ctx);
    };
    const cont = $('#plContinue', el);
    if (cont) cont.onclick = () => {
      let idx = songs.findIndex((s) => s.id === progress.songId);
      if (idx < 0) idx = Math.max(0, Math.min(songs.length - 1, progress.index || 0));
      App.playList(songs, idx, { ...ctx, position: progress.position || 0 });
    };
    $('#plDownload', el).onclick = async () => {
      if (!songs.length) return;
      const list = currentList.length ? currentList : songs;
      toast(`已加入下载队列：${list.length} 首（${QUALITY_LABEL[App.state.store.settings.quality] || '极高'}）`, 'ok');
      for (const s of list) {
        await lyra.invoke('downloads:add', s, App.state.store.settings.quality).catch(() => {});
        await new Promise((r) => setTimeout(r, 180));
      }
    };
    $('#plSub', el).onclick = async () => {
      if (!App.state.store.isLoggedIn) { toast('登录后才能收藏歌单'); App.openLogin(); return; }
      try {
        await lyra.api.subscribePlaylist(pl.id, !pl.subscribed);
        pl.subscribed = !pl.subscribed;
        toast(pl.subscribed ? '已收藏歌单' : '已取消收藏', 'ok');
        dropCache('pl:' + pl.id);
        App.refreshPlaylists();
        const btn = $('#plSub', el);
        btn.innerHTML = `${icon(pl.subscribed ? 'check' : 'heart')}${pl.subscribed ? '已收藏' : '收藏'}`;
        const kind = $('.dh-kind', el);
        if (kind) kind.innerHTML = `${icon('queue')}歌单${pl.subscribed ? ' · 已收藏' : ''}`;
      } catch (e) { toast(cleanError(e), 'err'); }
    };
    const del = $('#plDel', el);
    if (del) del.onclick = async () => {
      const ok = await App.confirmDialog('删除歌单', `确定删除歌单「${pl.name}」吗？该操作不可恢复。`, '删除');
      if (!ok) return;
      try {
        await lyra.api.deletePlaylist(pl.id);
        toast('歌单已删除', 'ok');
        dropCache('pl:' + pl.id);
        await App.refreshPlaylists();
        App.navigate('mine', null, { replace: true });
      } catch (e) { toast(cleanError(e), 'err'); }
    };
  }

  /* ============================ 歌手详情 ============================ */

  async function artist(el, params, token) {
    const id = Number(params.id);
    el.innerHTML = loadingHTML('正在加载歌手…');
    let info;
    try {
      info = await cached('ar:' + id, 5 * 60 * 1000, () => lyra.api.artistDetail(id));
    } catch (e) {
      if (token === App.token) el.innerHTML = errorHTML(cleanError(e));
      return;
    }
    if (token !== App.token) return;
    const songs = info.songs || [];
    el.innerHTML = `
      <div class="detail-hero" id="arHero">
        <div class="dh-cover round">${info.avatar ? `<img src="${esc(cover(info.avatar, 400))}" alt="" />` : ''}</div>
        <div class="dh-info">
          <span class="dh-kind">${icon('user')}歌手</span>
          <h1 class="dh-title">${esc(info.name)}</h1>
          ${info.brief ? `<div class="dh-desc" id="arBrief">${esc(info.brief)}</div>` : ''}
          <div class="dh-actions">
            <button class="btn btn-primary" id="arPlay">${icon('play')}播放热门歌曲</button>
            <span class="count" style="align-self:center">${songs.length} 首热门 · ${(info.albums || []).length} 张专辑</span>
          </div>
        </div>
      </div>
      <section class="section">
        <div class="section-head"><h2 class="section-title">热门歌曲</h2></div>
        <div class="songs" id="arSongs">${songs.slice(0, 50).map((s, i) => songRowHTML(s, i)).join('')}</div>
      </section>
      ${(info.albums || []).length ? `<section class="section"><div class="section-head"><h2 class="section-title">专辑</h2></div><div class="grid-cards" id="arAlbums">${info.albums.map(albumCardHTML).join('')}</div></section>` : ''}`;
    const hero = $('#arHero', el);
    if (info.avatar) hero.style.setProperty('--hero-bg', `url("${cover(info.avatar, 500)}")`);
    const brief = $('#arBrief', el);
    if (brief) brief.onclick = () => brief.classList.toggle('open');
    $('#arPlay', el).onclick = () => { if (songs.length) App.playList(songs.slice(0, 50), 0, { name: info.name }); };
    bindSongs($('#arSongs', el), () => songs.slice(0, 50), { name: info.name });
    const albumsEl = $('#arAlbums', el);
    if (albumsEl) albumsEl.onclick = (e) => { const c = e.target.closest('[data-al-id]'); if (c) App.navigate('album', { id: Number(c.dataset.alId) }); };
  }

  /* ============================ 专辑详情 ============================ */

  async function album(el, params, token) {
    const id = Number(params.id);
    el.innerHTML = loadingHTML('正在加载专辑…');
    let info;
    try {
      info = await cached('al:' + id, 10 * 60 * 1000, () => lyra.api.albumDetail(id));
    } catch (e) {
      if (token === App.token) el.innerHTML = errorHTML(cleanError(e));
      return;
    }
    if (token !== App.token) return;
    const songs = info.songs || [];
    el.innerHTML = `
      <div class="detail-hero" id="alHero">
        <div class="dh-cover">${info.cover ? `<img src="${esc(cover(info.cover, 500))}" alt="" />` : ''}</div>
        <div class="dh-info">
          <span class="dh-kind">${icon('disc')}专辑</span>
          <h1 class="dh-title">${esc(info.name)}</h1>
          <div class="dh-meta">
            <b>${esc(info.artist || '未知歌手')}</b>
            ${info.publishTime ? `<span>· ${fmtDate(info.publishTime)} 发行</span>` : ''}
            <span>· ${songs.length} 首歌曲</span>
          </div>
          <div class="dh-actions">
            <button class="btn btn-primary" id="alPlay">${icon('play')}播放全部</button>
            <button class="btn" id="alDl">${icon('download')}下载全部</button>
            ${info.artistId ? `<button class="btn btn-ghost" id="alArtist">${icon('user')}查看歌手</button>` : ''}
          </div>
        </div>
      </div>
      ${info.description ? `<div class="setting-card" style="margin: 4px 0 20px"><div class="dh-desc open" style="margin:0;-webkit-line-clamp:unset">${esc(info.description)}</div></div>` : ''}
      <div class="songs" id="alSongs">${songs.map((s, i) => songRowHTML(s, i)).join('')}</div>`;
    const hero = $('#alHero', el);
    if (info.cover) hero.style.setProperty('--hero-bg', `url("${cover(info.cover, 700)}")`);
    $('#alPlay', el).onclick = () => { if (songs.length) App.playList(songs, 0, { name: info.name }); };
    $('#alDl', el).onclick = async () => {
      toast(`已加入下载队列：${songs.length} 首`, 'ok');
      for (const s of songs) {
        await lyra.invoke('downloads:add', s, App.state.store.settings.quality).catch(() => {});
        await new Promise((r) => setTimeout(r, 180));
      }
    };
    const ar = $('#alArtist', el);
    if (ar) ar.onclick = () => App.navigate('artist', { id: info.artistId });
    bindSongs($('#alSongs', el), () => songs, { name: info.name });
  }

  /* ============================ 我喜欢的音乐 ============================ */

  async function liked(el, _params, token) {
    let ids = App.state.store.likedIds.slice();
    const missing = ids.filter((id) => !App.state.store.likedSongs[id]);
    if (missing.length) {
      el.innerHTML = loadingHTML('正在同步喜欢的音乐…');
      try {
        const songs = await lyra.api.songDetail(missing.slice(0, 300));
        if (token !== App.token) return;
        await App.mergeLiked([], songs);
      } catch (_) { /* 忽略，展示已有数据 */ }
      if (token !== App.token) return;
      ids = App.state.store.likedIds.slice();
    }
    const songs = ids.map((id) => App.state.store.likedSongs[id]).filter(Boolean);
    el.innerHTML = `
      <div class="detail-hero" style="--hero-bg: linear-gradient(135deg, #ff7a59, #ec4141 50%, #a91f5c)">
        <div class="dh-cover" style="display:grid;place-items:center;background:linear-gradient(135deg,#ff7566,#ec4141 52%,#b3243f)">
          <svg style="width:86px;height:86px;color:#fff"><use href="#i-heart-fill"/></svg>
        </div>
        <div class="dh-info">
          <span class="dh-kind">${icon('heart')}我的收藏</span>
          <h1 class="dh-title">我喜欢的音乐</h1>
          <div class="dh-meta"><span>共 ${songs.length} 首歌曲</span><span>· 点亮红心的歌曲会出现在这里${App.state.store.isLoggedIn ? '，并与账号同步' : ''}</span></div>
          <div class="dh-actions">
            <button class="btn btn-primary" id="lkPlay">${icon('play')}播放全部</button>
            ${songs.length ? `<button class="btn" id="lkDl">${icon('download')}下载全部</button>` : ''}
          </div>
        </div>
      </div>
      <div class="toolbar"><span class="count">共 ${songs.length} 首</span></div>
      ${songs.length
        ? `<div class="songs" id="lkSongs">${songs.map((s, i) => songRowHTML(s, i)).join('')}</div>`
        : emptyHTML('还没有喜欢的歌曲', '在任意歌曲上点一下红心，它就会出现在这里', 'heart')}`;
    const btn = $('#lkPlay', el);
    if (btn) btn.onclick = () => App.playLiked();
    const dl = $('#lkDl', el);
    if (dl) dl.onclick = async () => {
      toast(`已加入下载队列：${songs.length} 首`, 'ok');
      for (const s of songs) {
        await lyra.invoke('downloads:add', s, App.state.store.settings.quality).catch(() => {});
        await new Promise((r) => setTimeout(r, 180));
      }
    };
    const wrap = $('#lkSongs', el);
    if (wrap) bindSongs(wrap, () => songs, { playlistId: 'liked', name: '我喜欢的音乐' });
  }

  /* ============================ 最近播放 ============================ */

  async function history(el, _params, token) {
    const list = App.state.store.history || [];
    el.innerHTML = `
      <header class="page-head">
        <div><h1 class="page-title">最近播放</h1><p class="page-sub">最多保留最近 200 首</p></div>
        <div class="page-actions">
          ${list.length ? `<button class="btn" id="hiPlay">${icon('play')}播放全部</button><button class="btn btn-danger" id="hiClear">${icon('trash')}清空记录</button>` : ''}
        </div>
      </header>
      ${list.length
        ? `<div class="songs" id="hiSongs">${list.map((s, i) => songRowHTML(s, i)).join('')}</div>`
        : emptyHTML('还没有播放记录', '去推荐页听听歌吧', 'clock')}`;
    if (!list.length) return;
    const wrap = $('#hiSongs', el);
    bindSongs(wrap, () => list, { name: '最近播放' });
    $('#hiPlay', el).onclick = () => App.playList(list, 0, { name: '最近播放' });
    $('#hiClear', el).onclick = async () => {
      const ok = await App.confirmDialog('清空播放记录', '确定清空最近播放记录吗？', '清空');
      if (!ok) return;
      await lyra.invoke('history:clear');
      App.state.store.history = [];
      App.reload();
    };
  }

  /* ============================ 下载管理 ============================ */

  function dlRowHTML(r) {
    const label = QUALITY_LABEL[r.level] || r.level || '';
    let status = '';
    let actions = '';
    const pct = Math.round((r.progress || 0) * 100);
    if (r.status === 'downloading' || r.status === 'queued') {
      const size = r.total ? `${fmtBytes(r.received)} / ${fmtBytes(r.total)}` : fmtBytes(r.received);
      status = `<div class="dl-status-text"><span>${r.status === 'queued' ? '排队中…' : `下载中 · ${fmtBytes(r.speed || 0)}/s · ${size}`}</span><span class="pct">${pct}%</span></div><div class="dl-bar"><i style="width:${pct}%"></i></div>`;
      actions = `<button class="icon-btn" data-act="pause" title="暂停">${icon('pause')}</button><button class="icon-btn" data-act="cancel" title="取消">${icon('close')}</button>`;
    } else if (r.status === 'paused') {
      status = `<div class="dl-status-text"><span>已暂停 · ${fmtBytes(r.received)}${r.total ? ' / ' + fmtBytes(r.total) : ''}</span><span class="pct">${pct}%</span></div><div class="dl-bar"><i style="width:${pct}%"></i></div>`;
      actions = `<button class="icon-btn" data-act="resume" title="继续">${icon('play')}</button><button class="icon-btn" data-act="cancel" title="取消">${icon('close')}</button>`;
    } else if (r.status === 'failed') {
      status = `<div class="dl-status-text"><span>${esc(r.error || '下载失败')}</span><span class="pct">失败</span></div><div class="dl-bar"><i style="width:${pct}%"></i></div>`;
      actions = `<button class="icon-btn" data-act="retry" title="重试">${icon('sync')}</button><button class="icon-btn" data-act="remove" title="移除">${icon('trash')}</button>`;
    } else if (r.status === 'done') {
      status = `<div class="dl-status-text"><span>已完成 · ${fmtBytes(r.total)} · ${esc(label)}</span><span class="pct" style="color:var(--green)">已保存</span></div><div class="dl-bar"><i style="width:100%"></i></div>`;
      actions = `<button class="icon-btn" data-act="play" title="播放">${icon('play')}</button><button class="icon-btn" data-act="folder" title="打开所在文件夹">${icon('folder')}</button><button class="icon-btn" data-act="remove-file" title="删除文件">${icon('trash')}</button>`;
    }
    const cls = r.status === 'failed' ? ' dl-failed' : r.status === 'done' ? ' dl-done' : '';
    return `
      <div class="dl-row${cls}" data-id="${esc(r.id)}">
        <div class="dl-title">
          <div class="dl-cover">${r.song && r.song.cover ? `<img src="${esc(cover(r.song.cover, 100))}" alt="" />` : ''}</div>
          <div style="min-width:0"><div class="dl-name">${esc(r.song ? r.song.name : '未知歌曲')}</div><div class="dl-artist">${esc(r.song ? r.song.artists : '')}</div></div>
        </div>
        <div class="dl-quality"><span class="tag ${r.level === 'jymaster' || r.level === 'hires' || r.level === 'lossless' ? 'tag-sq' : 'tag-hi'}">${esc(label)}</span></div>
        <div class="dl-status">${status}</div>
        <div class="dl-actions">${actions}</div>
      </div>`;
  }

  async function downloads(el, _params, token) {
    el.innerHTML = `
      <header class="page-head">
        <div><h1 class="page-title">下载管理</h1><p class="page-sub">下载目录：<span id="dlDirText">${esc(App.state.store.downloadDir || '')}</span></p></div>
        <div class="page-actions">
          <button class="btn" id="dlOpenDir">${icon('folder')}打开下载目录</button>
          <button class="btn" id="dlClearDone">${icon('trash')}清除已完成</button>
        </div>
      </header>
      <div id="dlList"></div>`;
    const draw = () => {
      const box = $('#dlList', el);
      if (!box) return;
      const list = App.state.downloads || [];
      if (!list.length) { box.innerHTML = emptyHTML('还没有下载任务', '在歌曲上点击下载按钮，或使用「下载全部」批量离线', 'download'); return; }
      box.innerHTML = list.map(dlRowHTML).join('');
    };
    draw();
    App.onDownloads = draw;

    $('#dlOpenDir', el).onclick = () => lyra.invoke('shell:openPath', App.state.store.downloadDir);
    $('#dlClearDone', el).onclick = () => { lyra.invoke('downloads:clearDone'); };

    const listEl = $('#dlList', el);
    listEl.addEventListener('click', async (e) => {
      const btn = e.target.closest('[data-act]');
      if (!btn) return;
      const row = btn.closest('.dl-row');
      const id = row.dataset.id;
      const rec = (App.state.downloads || []).find((r) => r.id === id);
      const act = btn.dataset.act;
      if (act === 'pause') lyra.invoke('downloads:pause', id);
      else if (act === 'resume') lyra.invoke('downloads:resume', id);
      else if (act === 'cancel') lyra.invoke('downloads:cancel', id);
      else if (act === 'retry') lyra.invoke('downloads:retry', id);
      else if (act === 'remove') lyra.invoke('downloads:remove', id, false);
      else if (act === 'remove-file') {
        const ok = await App.confirmDialog('删除已下载文件', `确定删除「${rec.song.name}」的本地文件吗？`, '删除');
        if (ok) lyra.invoke('downloads:remove', id, true);
      } else if (act === 'folder') { if (rec.path) lyra.invoke('shell:showItem', rec.path); }
      else if (act === 'play') { if (rec && rec.song) App.playList([rec.song], 0, { name: '本地下载' }); }
    });
  }

  /* ============================ 我的主页 ============================ */

  async function mine(el, _params, token) {
    const st = App.state.store;
    if (!st.isLoggedIn) {
      el.innerHTML = `
        <header class="page-head"><div><h1 class="page-title">我的主页</h1><p class="page-sub">登录后同步歌单、红心与播放记录</p></div></header>
        <div class="login-card">
          <div class="lc-icon">${icon('logo')}</div>
          <div style="flex:1">
            <h2>登录网易云音乐账号</h2>
            <p>登录后可以在 Lyra 里同步你在网易云的音乐歌单、收藏与喜欢的歌曲，也能创建和收藏歌单。Lyra 是非官方客户端，只读取你授权登录的账号数据。</p>
            <div style="margin-top:18px;display:flex;gap:10px">
              <button class="btn btn-primary" id="mineLogin">${icon('user')}立即登录</button>
              <button class="btn" id="mineBrowse">${icon('home')}先去逛逛推荐</button>
            </div>
          </div>
        </div>`;
      $('#mineLogin', el).onclick = () => App.openLogin();
      $('#mineBrowse', el).onclick = () => App.navigate('home');
      return;
    }
    el.innerHTML = loadingHTML('正在加载账号信息…');
    if (!App.state.userPlaylists.length) await App.refreshPlaylists(true);
    if (token !== App.token) return;
    const profile = App.state.store.profile || await lyra.api.account().catch(() => null);
    if (token !== App.token) return;
    if (!profile) { el.innerHTML = errorHTML('账号信息加载失败'); return; }
    App.state.store.profile = profile;

    const all = App.state.userPlaylists || [];
    const created = all.filter((p) => !p.subscribed && p.id !== -1);
    const collected = all.filter((p) => p.subscribed);
    const likedCount = App.state.store.likedIds.length;

    el.innerHTML = `
      <div class="profile-card" style="margin-top:18px">
        <div class="pf-avatar">${profile.avatar ? `<img src="${esc(cover(profile.avatar, 300))}" alt="" />` : ''}</div>
        <div class="pf-info">
          <div class="pf-name">${esc(profile.nickname)}${profile.vipType ? `<span class="pf-vip">VIP ${profile.vipType}</span>` : ''}</div>
          <div class="pf-sign">${esc(profile.signature || '这个人很懒，什么都没写~')}</div>
          <div class="pf-stats">
            <div class="pf-stat"><b>${likedCount}</b><span>喜欢的音乐</span></div>
            <div class="pf-stat"><b>${created.length}</b><span>创建的歌单</span></div>
            <div class="pf-stat"><b>${collected.length}</b><span>收藏的歌单</span></div>
          </div>
        </div>
        <div class="pf-actions">
          <button class="btn" id="mineSync">${icon('sync')}同步数据</button>
          <button class="btn btn-danger" id="mineLogout">${icon('logout')}退出登录</button>
        </div>
      </div>

      <section class="section">
        <div class="section-head"><h2 class="section-title">我创建的歌单<span class="section-sub">${created.length} 个</span></h2><button class="btn btn-sm" id="mineCreate">${icon('plus')}新建歌单</button></div>
        <div id="mineCreated"></div>
      </section>
      <section class="section">
        <div class="section-head"><h2 class="section-title">我收藏的歌单<span class="section-sub">${collected.length} 个</span></h2></div>
        <div id="mineCollected"></div>
      </section>`;

    const createdEl = $('#mineCreated', el);
    createdEl.innerHTML = `<div class="grid-cards dense">${created.map((p) => playlistCardHTML(p, { sub: `${p.count} 首` })).join('')}<button class="card" id="mineCreateCard" style="text-align:left"><div class="card-cover" style="display:grid;place-items:center;background:var(--surface);border:1.5px dashed var(--border-strong);color:var(--text-2)">${icon('plus')}</div><div class="card-title single">新建歌单</div></button></div>`;
    bindPlaylistCards(createdEl, created);
    $('#mineCreateCard', createdEl).onclick = () => App.openCreatePlaylist();
    const collectedEl = $('#mineCollected', el);
    if (collected.length) {
      collectedEl.innerHTML = `<div class="grid-cards dense">${collected.map((p) => playlistCardHTML(p, { sub: `${p.count} 首 · by ${p.creator || '网易云'}` })).join('')}</div>`;
      bindPlaylistCards(collectedEl, collected);
    } else {
      collectedEl.innerHTML = `<div class="side-empty">还没有收藏别人的歌单</div>`;
    }
    $('#mineSync', el).onclick = async () => { await App.refreshPlaylists(true); await App.syncLiked(); toast('已同步账号数据', 'ok'); App.reload(); };
    $('#mineCreate', el).onclick = () => App.openCreatePlaylist();
    $('#mineLogout', el).onclick = async () => {
      const ok = await App.confirmDialog('退出登录', '确定退出当前网易云账号吗？本地喜欢的歌曲会保留。', '退出');
      if (!ok) return;
      await lyra.api.logout();
      App.state.store.isLoggedIn = false;
      App.state.store.profile = null;
      App.state.userPlaylists = [];
      App.state.likedIds = new Set(App.state.store.likedIds);
      App.renderSidebar();
      App.renderTopUser();
      App.reload();
      toast('已退出登录', 'ok');
    };
  }

  /* ============================ 设置 ============================ */

  async function settings(el, _params, token) {
    const info = await lyra.invoke('app:info');
    if (token !== App.token) return;
    const sc = await lyra.invoke('shortcuts:status').catch(() => null);
    if (token !== App.token) return;
    const s = App.state.store.settings;
    const theme = s.theme || 'dark';
    const lyrEnabled = s.desktopLyrics !== false;
    const lyrLocked = !!s.desktopLyricsLocked;
    const lyrFont = s.desktopLyricsFontSize || 'md';
    const lyrOpacity = typeof s.desktopLyricsOpacity === 'number' ? s.desktopLyricsOpacity : 0.92;
    const scEnabled = sc ? sc.enabled !== false : s.globalShortcuts !== false;

    const scStatusText = (st) => {
      if (!st) return '正在读取快捷键状态…';
      if (st.enabled === false) return '全局快捷键已关闭，媒体键与应用内快捷键仍可用';
      const ok = (st.registered || []).length;
      const bad = st.failed || [];
      if (bad.length) return `已生效 ${ok} 项；被其他程序占用 ${bad.length} 项：${bad.map((x) => x.label || x.accelerator).join('、')}`;
      return `全局快捷键已全部生效（${ok} 项）`;
    };

    const kbdRow = (keys, desc) => `<div class="shortcut-row"><span>${esc(desc)}</span><span class="keys">${keys.map((k) => `<kbd>${esc(k)}</kbd>`).join('')}</span></div>`;

    el.innerHTML = `
      <header class="page-head settings-page-head">
        <div>
          <h1 class="page-title">设置</h1>
          <p class="page-sub">音质、外观、桌面歌词与快捷键</p>
        </div>
        <div class="settings-hero-badge">${icon('logo')}<span>Lyra Desktop</span><b>v${esc(info.version)}</b></div>
      </header>
      <div class="settings-shell">
        <nav class="settings-nav" aria-label="设置分区">
          <button class="settings-nav-item active" data-target="sec-quality">${icon('note')}<span>音质</span></button>
          <button class="settings-nav-item" data-target="sec-appearance">${icon('sun')}<span>外观主题</span></button>
          <button class="settings-nav-item" data-target="sec-lyrics">${icon('lyrics')}<span>桌面歌词</span></button>
          <button class="settings-nav-item" data-target="sec-download">${icon('folder')}<span>下载</span></button>
          <button class="settings-nav-item" data-target="sec-update">${icon('sync')}<span>更新</span></button>
          <button class="settings-nav-item" data-target="sec-shortcuts">${icon('settings')}<span>快捷键</span></button>
          <button class="settings-nav-item" data-target="sec-about">${icon('logo')}<span>关于</span></button>
        </nav>
        <div class="settings-main">
          <section class="setting-card" id="sec-quality">
            <div class="setting-head">
              <span class="setting-icon">${icon('note')}</span>
              <div class="setting-head-text"><h3>默认播放与下载音质</h3><p>切换歌曲与下载时优先使用的音质档位</p></div>
            </div>
            <div class="quality-grid" id="qualityGrid">
              ${QUALITIES.map((q) => `<button class="q-item ${q.key === s.quality ? 'active' : ''}" data-q="${q.key}"><div class="q-name">${q.label}${q.vip ? '<span class="q-vip">VIP</span>' : ''}</div><div class="q-detail">${q.detail}</div></button>`).join('')}
            </div>
            <p class="form-hint" style="margin:14px 0 0">高音质歌曲需要对应会员权益；若当前音质不可用，会自动按 无损 → 极高 → 较高 → 标准 的链路降级。切换后正在播放的歌曲会立即以新音质重新加载。</p>
          </section>

          <section class="setting-card" id="sec-appearance">
            <div class="setting-head">
              <span class="setting-icon">${icon('sun')}</span>
              <div class="setting-head-text"><h3>外观主题</h3><p>选择 Lyra 的界面配色，跟随系统会随 Windows 深浅色自动切换</p></div>
            </div>
            <div class="theme-cards" id="themeCards">
              <button class="theme-card ${theme === 'dark' ? 'active' : ''}" data-theme="dark"><div class="theme-swatch dark"></div><span>深色</span></button>
              <button class="theme-card ${theme === 'light' ? 'active' : ''}" data-theme="light"><div class="theme-swatch light"></div><span>浅色</span></button>
              <button class="theme-card ${theme === 'system' ? 'active' : ''}" data-theme="system"><div class="theme-swatch system"></div><span>跟随系统</span></button>
            </div>
          </section>

          <section class="setting-card" id="sec-lyrics">
            <div class="setting-head">
              <span class="setting-icon">${icon('lyrics')}</span>
              <div class="setting-head-text"><h3>桌面歌词</h3><p>独立透明置顶浮窗，实时同步当前歌词与翻译，可拖动到任意位置</p></div>
            </div>
            <div class="setting-row">
              <div><div class="setting-label">显示桌面歌词</div><div class="setting-desc">开启后在桌面悬浮显示歌词；快捷键 Ctrl+Alt+Shift+L 可随时开关</div></div>
              <button class="switch ${lyrEnabled ? 'on' : ''}" id="lyrEnabled" role="switch" aria-checked="${lyrEnabled}" aria-label="显示桌面歌词"></button>
            </div>
            <div class="setting-row">
              <div><div class="setting-label">锁定歌词（鼠标穿透）</div><div class="setting-desc">锁定后鼠标可直接穿过歌词窗，无法误拖动；按 Ctrl+Alt+K 解锁</div></div>
              <button class="switch ${lyrLocked ? 'on' : ''}" id="lyrLock" role="switch" aria-checked="${lyrLocked}" aria-label="锁定桌面歌词"></button>
            </div>
            <div class="setting-row">
              <div><div class="setting-label">歌词字号</div><div class="setting-desc">当前行歌词的显示大小，翻译与下一句会随比例缩放</div></div>
              <div class="seg" id="lyrSize">
                <button data-lyr-size="sm" class="${lyrFont === 'sm' ? 'active' : ''}">小</button>
                <button data-lyr-size="md" class="${lyrFont === 'md' ? 'active' : ''}">标准</button>
                <button data-lyr-size="lg" class="${lyrFont === 'lg' ? 'active' : ''}">大</button>
              </div>
            </div>
            <div class="setting-row">
              <div><div class="setting-label">背景不透明度</div><div class="setting-desc">调整歌词浮窗的玻璃背景深浅，文字始终保持清晰</div></div>
              <div class="range-wrap">
                <input class="range" type="range" id="lyrOpacity" min="35" max="100" step="1" value="${Math.round(lyrOpacity * 100)}" aria-label="桌面歌词背景不透明度" />
                <span class="range-val" id="lyrOpacityVal">${Math.round(lyrOpacity * 100)}%</span>
              </div>
            </div>
            <div class="lyrics-tip-row">
              <span class="lyrics-tip">${icon('check')}拖动歌词任意位置可移动；双击歌词窗可快速锁定；窗口位置会自动记住。</span>
              <button class="ghost-btn" id="lyrReset">重置位置</button>
            </div>
          </section>

          <section class="setting-card" id="sec-download">
            <div class="setting-head">
              <span class="setting-icon">${icon('folder')}</span>
              <div class="setting-head-text"><h3>下载</h3><p>下载目录与本地优先播放策略</p></div>
            </div>
            <div class="setting-row">
              <div><div class="setting-label">下载目录</div><div class="setting-desc" style="word-break:break-all">${esc(info.downloadDir)}</div></div>
              <div style="display:flex;gap:6px;flex: none">
                <button class="btn btn-sm" id="setChooseDir">更改</button>
                <button class="btn btn-sm" id="setOpenDir">${icon('folder')}打开</button>
              </div>
            </div>
            <div class="setting-row">
              <div><div class="setting-label">已下载歌曲优先播放</div><div class="setting-desc">播放时优先使用本地已下载的最高音质文件，省流且更稳定</div></div>
              <span class="tag tag-local">已开启</span>
            </div>
          </section>

          <section class="setting-card" id="sec-update">
            <div class="setting-head">
              <span class="setting-icon">${icon('sync')}</span>
              <div class="setting-head-text"><h3>更新与下载加速</h3><p>自动检查 GitHub 最新版本，镜像并发测速并自动选择最快线路</p></div>
            </div>
            <div class="setting-row">
              <div><div class="setting-label">自动检查更新</div><div class="setting-desc">启动 6 秒后检查 GitHub 最新版本，6 小时内不重复检查</div></div>
              <button class="switch ${s.autoCheckUpdate !== false ? 'on' : ''}" id="updAuto" role="switch" aria-checked="${s.autoCheckUpdate !== false}" aria-label="自动检查更新"></button>
            </div>
            <div class="setting-row">
              <div><div class="setting-label">镜像自动加速</div><div class="setting-desc">并发测速 gh-proxy / ghproxy.net 等镜像并自动选最快的源，失败自动切换、断点续传</div></div>
              <button class="switch ${s.updateMirror !== false ? 'on' : ''}" id="updMirror" role="switch" aria-checked="${s.updateMirror !== false}" aria-label="镜像自动加速"></button>
            </div>
          </section>

          <section class="setting-card" id="sec-shortcuts">
            <div class="setting-head">
              <span class="setting-icon">${icon('settings')}</span>
              <div class="setting-head-text"><h3>快捷键</h3><p>应用内快捷键随时可用；开启全局快捷键后，Lyra 在后台也能响应</p></div>
            </div>
            <div class="setting-row">
              <div><div class="setting-label">启用全局快捷键</div><div class="setting-desc">在任意窗口下响应播放控制与桌面歌词开关；若某组按键被其他程序占用会自动提示</div></div>
              <button class="switch ${scEnabled ? 'on' : ''}" id="scGlobal" role="switch" aria-checked="${scEnabled}" aria-label="启用全局快捷键"></button>
            </div>
            <div class="sc-status ${sc && sc.enabled !== false && sc.failed && sc.failed.length ? 'warn' : ''}" id="scStatus">${esc(scStatusText(sc))}</div>
            <div class="shortcut-grid">
              <div class="shortcut-panel">
                <h4>应用内快捷键</h4>
                ${kbdRow(['空格'], '播放 / 暂停')}
                ${kbdRow(['←', '→'], '后退 / 快进 5 秒')}
                ${kbdRow(['↑', '↓'], '音量加减')}
                ${kbdRow(['Ctrl', 'K'], '聚焦搜索')}
                ${kbdRow(['Ctrl', '←'], '上一首')}
                ${kbdRow(['Ctrl', '→'], '下一首')}
                ${kbdRow(['M'], '静音 / 取消静音')}
                ${kbdRow(['F'], '喜欢 / 取消喜欢当前歌曲')}
                ${kbdRow(['L'], '显示 / 隐藏桌面歌词')}
                ${kbdRow(['Esc'], '收起播放页 / 关闭弹窗')}
              </div>
              <div class="shortcut-panel">
                <h4>系统全局快捷键</h4>
                ${kbdRow(['Ctrl', 'Alt', 'Shift', 'P'], '播放 / 暂停')}
                ${kbdRow(['Ctrl', 'Alt', '←'], '上一首')}
                ${kbdRow(['Ctrl', 'Alt', '→'], '下一首')}
                ${kbdRow(['Ctrl', 'Alt', '↑'], '音量 +')}
                ${kbdRow(['Ctrl', 'Alt', '↓'], '音量 -')}
                ${kbdRow(['Ctrl', 'Alt', 'Shift', 'L'], '显示 / 隐藏桌面歌词')}
                ${kbdRow(['Ctrl', 'Alt', 'K'], '锁定 / 解锁桌面歌词')}
                ${kbdRow(['媒体键'], '键盘上的 播放 / 上一首 / 下一首')}
              </div>
            </div>
          </section>

          <section class="setting-card" id="sec-about">
            <div class="setting-head">
              <span class="setting-icon">${icon('logo')}</span>
              <div class="setting-head-text"><h3>关于 Lyra</h3><p>版本信息与在线更新</p></div>
            </div>
            <div class="about-lines">
              <div class="about-cell"><span>版本</span><b>Lyra Desktop ${esc(info.version)}</b></div>
              <div class="about-cell"><span>运行环境</span><b>Electron ${esc(info.electron)}</b></div>
              <div class="about-cell"><span>内核</span><b>Chromium ${esc(info.chrome)}</b></div>
              <div class="about-cell"><span>Node.js</span><b>${esc(info.node)}</b></div>
            </div>
            <div class="update-box">
              <div class="update-info">
                <div class="setting-label">在线更新</div>
                <div class="setting-desc" id="updateStatus">尚未检查更新</div>
              </div>
              <button class="btn btn-sm btn-primary" id="setCheckUpdate" style="flex:none">${icon('sync')}检查更新</button>
            </div>
            <p class="form-hint" style="margin:14px 0 0">Lyra 是网易云音乐的第三方非官方桌面客户端，由 Android 版迁移优化而来，仅供个人学习与试听使用，歌曲版权归网易云音乐及版权方所有。使用非官方接口，若官方接口调整导致部分功能失效属正常现象。</p>
          </section>
        </div>
      </div>`;

    // 设置分区导航
    el.querySelectorAll('.settings-nav-item').forEach((b) => {
      b.onclick = () => {
        const target = el.querySelector('#' + b.dataset.target);
        if (target) target.scrollIntoView({ behavior: 'smooth', block: 'start' });
        el.querySelectorAll('.settings-nav-item').forEach((x) => x.classList.toggle('active', x === b));
      };
    });

    el.querySelectorAll('#qualityGrid .q-item').forEach((b) => {
      b.onclick = async () => {
        const q = b.dataset.q;
        App.state.store.settings.quality = q;
        await lyra.invoke('store:set', { settings: { quality: q } });
        el.querySelectorAll('#qualityGrid .q-item').forEach((x) => x.classList.toggle('active', x.dataset.q === q));
        App.updateQualityLabels();
        Player.setQuality(q);
        toast('默认音质已切换为「' + QUALITY_LABEL[q] + '」', 'ok');
      };
    });
    el.querySelectorAll('#themeCards .theme-card').forEach((b) => {
      b.onclick = async () => {
        const t = b.dataset.theme;
        await App.applyTheme(t);
        el.querySelectorAll('#themeCards .theme-card').forEach((x) => x.classList.toggle('active', x === b));
      };
    });
    $('#setChooseDir', el).onclick = async () => {
      const dir = await lyra.invoke('dialog:chooseDir');
      if (dir) { App.state.store.downloadDir = dir; toast('下载目录已更新', 'ok'); App.reload(); }
    };
    $('#setOpenDir', el).onclick = () => lyra.invoke('shell:openPath', App.state.store.downloadDir);

    const chk = $('#setCheckUpdate', el);
    if (chk) chk.onclick = async () => {
      chk.disabled = true;
      try { await App.checkForUpdates(true); } finally { chk.disabled = false; App.syncUpdateSettingsUI(); }
    };
    const autoBtn = $('#updAuto', el);
    if (autoBtn) autoBtn.onclick = async () => {
      const v = !(App.state.store.settings.autoCheckUpdate !== false);
      App.state.store.settings.autoCheckUpdate = v;
      await lyra.invoke('store:set', { settings: { autoCheckUpdate: v } });
      App.syncUpdateSettingsUI();
      toast(v ? '已开启自动检查更新' : '已关闭自动检查更新', 'ok', 1600);
    };
    const mirBtn = $('#updMirror', el);
    if (mirBtn) mirBtn.onclick = async () => {
      const v = !(App.state.store.settings.updateMirror !== false);
      App.state.store.settings.updateMirror = v;
      await lyra.invoke('store:set', { settings: { updateMirror: v } });
      App.syncUpdateSettingsUI();
      toast(v ? '已开启镜像自动加速' : '已关闭镜像加速，仅使用 GitHub 直连', 'ok', 1800);
    };

    // 桌面歌词设置
    const lyrEnabledBtn = $('#lyrEnabled', el);
    if (lyrEnabledBtn) lyrEnabledBtn.onclick = async () => {
      const next = !(App.state.store.settings.desktopLyrics !== false);
      try {
        const st = await lyra.invoke('lyrics:setEnabled', next);
        Object.assign(App.state.store.settings, {
          desktopLyrics: !!st.enabled,
          desktopLyricsLocked: !!st.locked,
          desktopLyricsFontSize: st.fontSize || 'md',
          desktopLyricsOpacity: typeof st.opacity === 'number' ? st.opacity : 0.92,
        });
        App.applyLyricsControls(st);
      } catch (e) { toast(cleanError(e), 'err'); }
    };
    const lyrLockBtn = $('#lyrLock', el);
    if (lyrLockBtn) lyrLockBtn.onclick = async () => {
      if (!(App.state.store.settings.desktopLyrics !== false)) {
        toast('请先开启桌面歌词', 'info', 1600);
        return;
      }
      const next = !App.state.store.settings.desktopLyricsLocked;
      try {
        const st = await lyra.invoke('lyrics:setOption', { locked: next });
        App.state.store.settings.desktopLyricsLocked = !!st.locked;
        App.applyLyricsControls(st);
      } catch (e) { toast(cleanError(e), 'err'); }
    };
    el.querySelectorAll('#lyrSize button').forEach((b) => {
      b.onclick = async () => {
        const size = b.dataset.lyrSize;
        try {
          const st = await lyra.invoke('lyrics:setOption', { fontSize: size });
          App.state.store.settings.desktopLyricsFontSize = st.fontSize || size;
          App.applyLyricsControls(st);
        } catch (e) { toast(cleanError(e), 'err'); }
      };
    });
    const opRange = $('#lyrOpacity', el);
    const opVal = $('#lyrOpacityVal', el);
    if (opRange) {
      opRange.oninput = () => { if (opVal) opVal.textContent = opRange.value + '%'; };
      opRange.onchange = async () => {
        const op = Math.max(0.35, Math.min(1, Number(opRange.value) / 100));
        try {
          const st = await lyra.invoke('lyrics:setOption', { opacity: op });
          App.state.store.settings.desktopLyricsOpacity = typeof st.opacity === 'number' ? st.opacity : op;
          App.applyLyricsControls(st);
        } catch (e) { toast(cleanError(e), 'err'); }
      };
    }
    const lyrReset = $('#lyrReset', el);
    if (lyrReset) lyrReset.onclick = async () => {
      try { await lyra.invoke('lyrics:resetPosition'); toast('桌面歌词位置已重置', 'ok', 1600); }
      catch (e) { toast(cleanError(e), 'err'); }
    };

    // 全局快捷键开关
    const scBtn = $('#scGlobal', el);
    const scEl = $('#scStatus', el);
    const renderSc = (st) => {
      if (!scEl || !st) return;
      scEl.textContent = scStatusText(st);
      scEl.classList.toggle('warn', st.enabled !== false && !!(st.failed && st.failed.length));
    };
    if (scBtn) scBtn.onclick = async () => {
      const next = !(App.state.store.settings.globalShortcuts !== false);
      try {
        const st = await lyra.invoke('shortcuts:setEnabled', next);
        App.state.store.settings.globalShortcuts = !!(st && st.enabled);
        scBtn.classList.toggle('on', !!(st && st.enabled));
        scBtn.setAttribute('aria-checked', String(!!(st && st.enabled)));
        renderSc(st);
        toast(next ? '全局快捷键已开启' : '全局快捷键已关闭', 'ok', 1600);
      } catch (e) { toast(cleanError(e), 'err'); }
    };

    App.syncUpdateSettingsUI();
    App.applyLyricsControls();
  }

  return {
    home, fm, search, playlist, artist, album, liked, history, downloads, mine, settings,
    songRowHTML, bindSongs, playlistCardHTML, bindPlaylistCards, drawHero, drawSearchChips, dropCache,
    setFmBatch(list) { fmBatch = list || []; },
    QUALITIES, QUALITY_LABEL,
  };
})();