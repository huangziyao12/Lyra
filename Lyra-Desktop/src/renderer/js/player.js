'use strict';
/* 播放引擎：队列 / 音源回退 / 歌词同步 / 媒体会话 / 播放进度持久化 */
window.Player = (() => {
  const audio = new Audio();
  audio.preload = 'auto';
  audio.crossOrigin = null;

  const state = {
    queue: [],
    index: -1,
    playing: false,
    loading: false,
    mode: 'list',        // list | single | shuffle
    speed: 1,
    volume: 0.8,
    muted: false,
    quality: 'exhigh',
    current: null,
    duration: 0,
    currentTime: 0,
    local: false,
    trial: false,
    level: '',
    lyrics: null,        // {lines:[], hasTranslation}
    lyricIndex: -1,
    playlistId: 0,
    contextName: '',
    error: '',
  };

  let loadToken = 0;
  let pendingSeek = 0;
  let queueStartPos = 0;
  let errorRetries = 0;
  let progressTimer = null;

  function emit(type, extra) {
    document.dispatchEvent(new CustomEvent('player:update', { detail: Object.assign({ type }, extra || {}) }));
  }

  function snapshot() {
    return {
      queue: state.queue, index: state.index, playing: state.playing, loading: state.loading,
      mode: state.mode, speed: state.speed, volume: state.volume, muted: state.muted,
      quality: state.quality, current: state.current, duration: state.duration,
      currentTime: state.currentTime, local: state.local, trial: state.trial, level: state.level,
      lyrics: state.lyrics, lyricIndex: state.lyricIndex, playlistId: state.playlistId,
      contextName: state.contextName,
    };
  }

  function init(opts = {}) {
    if (opts.mode) state.mode = opts.mode;
    if (typeof opts.volume === 'number') state.volume = opts.volume;
    if (opts.quality) state.quality = opts.quality;
    audio.volume = Math.max(0, Math.min(1, state.volume));
    audio.playbackRate = state.speed;
    startProgressTimer();
  }

  /* -------------------------- 队列与加载 -------------------------- */

  function setQueue(songs, startIndex = 0, opts = {}) {
    state.queue = (songs || []).filter(Boolean).slice();
    state.playlistId = opts.playlistId || 0;
    state.contextName = opts.contextName || '';
    queueStartPos = opts.position || 0;
    if (!state.queue.length) return;
    const idx = Math.max(0, Math.min(state.queue.length - 1, startIndex));
    emit('queue');
    load(idx, opts.autoplay !== false);
  }

  function playAt(index, autoplay = true) {
    if (index < 0 || index >= state.queue.length) return;
    load(index, autoplay);
  }

  async function load(index, autoplay = true) {
    const song = state.queue[index];
    if (!song) return;
    const token = ++loadToken;
    errorRetries = 0;
    pendingSeek = queueStartPos || 0;
    queueStartPos = 0;
    state.index = index;
    state.current = song;
    state.loading = true;
    state.error = '';
    state.lyricIndex = -1;
    state.lyrics = null;
    state.currentTime = pendingSeek;
    state.duration = song.duration || 0;
    state.trial = false;
    state.local = false;
    state.level = '';
    audio.pause();
    audio.removeAttribute('src');
    try { audio.load(); } catch (_) { /* ignore */ }
    emit('track');
    updateMediaSession(song);
    lyra.invoke('history:add', song).catch(() => {});

    // 歌词并行加载
    lyra.api.lyrics(song.id).then((lyrics) => {
      if (token !== loadToken) return;
      state.lyrics = lyrics && lyrics.lines && lyrics.lines.length ? lyrics : { lines: [], hasTranslation: false };
      emit('lyrics');
    }).catch(() => {
      if (token !== loadToken) return;
      state.lyrics = { lines: [], hasTranslation: false };
      emit('lyrics');
    });

    try {
      const info = await lyra.invoke('song:url', song.id, state.quality);
      if (token !== loadToken) return;
      state.local = !!info.local;
      state.trial = !!info.trial;
      state.level = info.level || '';
      state.type = info.type || 'mp3';
      audio.src = info.url;
      audio.playbackRate = state.speed;
      audio.volume = state.muted ? 0 : state.volume;
      if (autoplay) {
        try {
          await audio.play();
          state.playing = true;
        } catch (err) {
          if (token !== loadToken) return;
          state.playing = false;
        }
      }
      if (token !== loadToken) return;
      state.loading = false;
      emit('state');
    } catch (e) {
      if (token !== loadToken) return;
      state.loading = false;
      state.playing = false;
      const msg = U.cleanError(e);
      U.toast(`《${song.name}》${msg}`, 'err');
      emit('state');
      // 自动跳过无法播放的歌曲
      if (autoplay && state.queue.length > 1) {
        setTimeout(() => {
          if (token !== loadToken) return;
          const nextIdx = nextIndex(false);
          if (nextIdx !== -1 && nextIdx !== state.index) load(nextIdx, true);
        }, 900);
      }
    }
  }

  function nextIndex(auto) {
    const n = state.queue.length;
    if (!n) return -1;
    if (state.mode === 'shuffle' && n > 1) {
      let r = state.index;
      while (r === state.index) r = Math.floor(Math.random() * n);
      return r;
    }
    if (state.index + 1 < n) return state.index + 1;
    return auto || state.mode === 'list' ? 0 : -1;
  }

  function next(auto = false) {
    const n = state.queue.length;
    if (!n) return;
    if (state.mode === 'single' && auto) {
      audio.currentTime = 0;
      audio.play().catch(() => {});
      return;
    }
    const idx = nextIndex(auto);
    if (idx === -1) {
      state.playing = false;
      emit('state');
      return;
    }
    if (idx === state.index && state.queue.length === 1) {
      audio.currentTime = 0;
      audio.play().catch(() => {});
      return;
    }
    load(idx, true);
  }

  function prev() {
    if (!state.queue.length) return;
    if (state.currentTime > 3000) {
      seek(0);
      return;
    }
    const n = state.queue.length;
    const idx = state.mode === 'shuffle' && n > 1
      ? Math.floor(Math.random() * n)
      : (state.index - 1 + n) % n;
    load(idx, true);
  }

  function play() {
    if (!state.current) return;
    if (!audio.src) { load(state.index, true); return; }
    audio.play().then(() => { state.playing = true; emit('state'); }).catch(() => {});
  }

  function pause() {
    audio.pause();
    state.playing = false;
    emit('state');
  }

  function toggle() {
    if (state.playing) pause(); else play();
  }

  function seek(ms) {
    ms = Math.max(0, ms);
    if (!state.current) return;
    const dur = (isFinite(audio.duration) && audio.duration > 0 ? audio.duration * 1000 : state.duration) || ms;
    ms = Math.min(ms, dur);
    if (audio.readyState >= 1) {
      audio.currentTime = ms / 1000;
      state.currentTime = ms;
    } else {
      pendingSeek = ms;
    }
    updateLyricIndex(ms + 150, true);
    emit('time');
  }

  function seekRatio(r) {
    r = Math.max(0, Math.min(1, r));
    const dur = (isFinite(audio.duration) && audio.duration > 0 ? audio.duration * 1000 : state.duration) || 0;
    seek(dur * r);
  }

  function setVolume(v) {
    state.volume = Math.max(0, Math.min(1, v));
    if (state.muted && state.volume > 0) state.muted = false;
    audio.volume = state.muted ? 0 : state.volume;
    emit('volume');
  }

  function toggleMute() {
    state.muted = !state.muted;
    audio.volume = state.muted ? 0 : state.volume;
    emit('volume');
  }

  function setSpeed(v) {
    state.speed = v;
    audio.playbackRate = v;
    emit('state');
  }

  function cycleMode() {
    const order = ['list', 'single', 'shuffle'];
    state.mode = order[(order.indexOf(state.mode) + 1) % order.length];
    emit('state');
    return state.mode;
  }

  function setMode(m) {
    if (['list', 'single', 'shuffle'].includes(m)) state.mode = m;
    emit('state');
  }

  async function setQuality(q) {
    if (!q || q === state.quality) { state.quality = q; return; }
    state.quality = q;
    emit('state');
    if (state.current) {
      const pos = state.currentTime;
      pendingSeek = pos;
      await load(state.index, state.playing || true);
    }
  }

  /* -------------------------- 队列编辑 -------------------------- */

  function addNext(song) {
    if (!song) return;
    const exists = state.queue.findIndex((s, i) => i > state.index && s.id === song.id);
    if (exists !== -1) state.queue.splice(exists, 1);
    state.queue.splice(state.index + 1, 0, song);
    if (state.index === -1) { setQueue([song], 0); return; }
    emit('queue');
  }

  function append(song) {
    if (!song) return;
    state.queue.push(song);
    if (state.current === null) { load(state.queue.length - 1, true); }
    emit('queue');
  }

  function removeAt(i) {
    if (i < 0 || i >= state.queue.length) return;
    state.queue.splice(i, 1);
    if (i < state.index) {
      state.index--;
    } else if (i === state.index) {
      if (!state.queue.length) {
        loadToken++;
        state.index = -1; state.current = null; state.playing = false; state.lyrics = null; state.lyricIndex = -1;
        audio.pause(); audio.removeAttribute('src'); try { audio.load(); } catch (_) {}
        emit('track'); emit('state');
      } else {
        load(Math.min(i, state.queue.length - 1), state.playing);
      }
    }
    emit('queue');
  }

  function clearQueue() {
    loadToken++;
    state.queue = [];
    state.index = -1;
    state.current = null;
    state.playing = false;
    state.loading = false;
    state.lyrics = null;
    state.lyricIndex = -1;
    state.currentTime = 0;
    state.duration = 0;
    state.playlistId = 0;
    audio.pause();
    audio.removeAttribute('src');
    try { audio.load(); } catch (_) {}
    emit('track'); emit('queue'); emit('state');
  }

  /* -------------------------- 音频事件 -------------------------- */

  audio.addEventListener('play', () => { state.playing = true; emit('state'); });
  audio.addEventListener('pause', () => { if (!state.loading) { state.playing = false; emit('state'); } });
  audio.addEventListener('durationchange', () => {
    if (isFinite(audio.duration) && audio.duration > 0) state.duration = audio.duration * 1000;
    emit('time');
  });
  audio.addEventListener('loadedmetadata', () => {
    if (isFinite(audio.duration) && audio.duration > 0) state.duration = audio.duration * 1000;
    if (pendingSeek > 0) {
      try { audio.currentTime = Math.min(pendingSeek / 1000, Math.max(0, audio.duration - 0.3)); } catch (_) {}
      pendingSeek = 0;
    }
    emit('time');
  });
  audio.addEventListener('canplay', () => { if (state.loading) { state.loading = false; emit('state'); } });
  audio.addEventListener('timeupdate', () => {
    state.currentTime = audio.currentTime * 1000;
    updateLyricIndex(state.currentTime + 120, false);
    emit('time');
  });
  audio.addEventListener('ended', () => {
    if (state.mode === 'single') {
      audio.currentTime = 0;
      audio.play().catch(() => {});
      return;
    }
    next(true);
  });
  audio.addEventListener('error', () => {
    if (!state.current || state.loading || !audio.src) return;
    if (errorRetries < 1) {
      errorRetries++;
      const token = ++loadToken;
      const pos = state.currentTime;
      lyra.invoke('song:url', state.current.id, state.quality).then((info) => {
        if (token !== loadToken) return;
        pendingSeek = pos;
        audio.src = info.url;
        audio.playbackRate = state.speed;
        audio.play().then(() => { state.playing = true; emit('state'); }).catch(() => {});
      }).catch(() => {});
      return;
    }
    state.playing = false;
    state.loading = false;
    U.toast(`《${state.current.name}》播放出错，已跳过`, 'err');
    emit('state');
    if (state.queue.length > 1) {
      const idx = nextIndex(false);
      if (idx !== -1 && idx !== state.index) load(idx, true);
    }
  });

  /* -------------------------- 歌词索引 -------------------------- */

  function updateLyricIndex(timeMs, force) {
    const lines = state.lyrics && state.lyrics.lines;
    if (!lines || !lines.length) return;
    let lo = 0, hi = lines.length - 1, ans = -1;
    while (lo <= hi) {
      const mid = (lo + hi) >> 1;
      if (lines[mid].time <= timeMs) { ans = mid; lo = mid + 1; } else hi = mid - 1;
    }
    if (ans !== state.lyricIndex || force) {
      state.lyricIndex = ans;
      emit('lyric');
    }
  }

  /* -------------------------- 媒体会话（系统 SMTC） -------------------------- */

  function updateMediaSession(song) {
    if (!('mediaSession' in navigator)) return;
    try {
      navigator.mediaSession.metadata = new MediaMetadata({
        title: song.name,
        artist: song.artists,
        album: song.album || 'Lyra',
        artwork: song.cover ? [{ src: U.cover(song.cover, 512), sizes: '512x512', type: 'image/jpeg' }] : [],
      });
    } catch (_) {}
  }

  if ('mediaSession' in navigator) {
    try {
      navigator.mediaSession.setActionHandler('play', () => play());
      navigator.mediaSession.setActionHandler('pause', () => pause());
      navigator.mediaSession.setActionHandler('previoustrack', () => prev());
      navigator.mediaSession.setActionHandler('nexttrack', () => next(false));
      navigator.mediaSession.setActionHandler('seekto', (d) => { if (d && d.seekTime != null) seek(d.seekTime * 1000); });
    } catch (_) {}
  }

  /* -------------------------- 进度持久化 -------------------------- */

  function startProgressTimer() {
    clearInterval(progressTimer);
    progressTimer = setInterval(() => {
      if (!state.playing || !state.current || !state.playlistId) return;
      if (state.playlistId === 'liked') return;
      lyra.invoke('progress:set', state.playlistId, {
        songId: state.current.id,
        index: state.index,
        position: Math.round(state.currentTime),
      }).catch(() => {});
    }, 4000);
  }

  return {
    state, init, snapshot,
    setQueue, playAt, next, prev, play, pause, toggle, seek, seekRatio,
    setVolume, toggleMute, setSpeed, cycleMode, setMode, setQuality,
    addNext, append, removeAt, clearQueue,
  };
})();