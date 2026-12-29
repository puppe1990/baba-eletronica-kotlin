(function () {
  'use strict';

  var $ = function (id) { return document.getElementById(id); };
  var timeFmt = new Intl.DateTimeFormat('pt-BR', { hour: '2-digit', minute: '2-digit' });
  var longDateFmt = new Intl.DateTimeFormat('pt-BR', { day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });
  var numberFmt = new Intl.NumberFormat('pt-BR', { maximumFractionDigits: 1 });

  var state = {
    inApp: false,
    offline: false,
    status: null,
    settings: null,
    events: [],
    hasMore: false,
    eventsLimit: 30,
    eventsSignature: '',
    eventsLoading: false,
    eventsReloadQueued: false,
    settingsBusy: false,
    settingsTimer: null,
    settingsSaveSeq: 0,
    busy: { status: false, torch: false, camera: false, clear: false, login: false, pin: false, photo: false, deleteEvent: false },
    streamMode: 'idle',
    imgLoaded: false,
    streamWatchdog: null,
    frameTimer: null,
    pollTimer: null,
    eventsTimer: null,
    uiTimer: null,
    audioCtx: null,
    gain: null,
    ws: null,
    listening: false,
    listenPending: false,
    nextAudioTime: 0,
    chimeSeen: {},
    chimeReady: false,
    settingsOpen: false,
    confirmOpen: false,
    fullscreen: false,
    modalEvent: null,
    lastFocus: null,
    toastTimer: null
  };

  function errorMessage(res, fallback) {
    return res && res.data && typeof res.data.error === 'string' && res.data.error ? res.data.error : fallback;
  }

  function api(path, options) {
    options = options || {};
    var init = {
      method: options.method || 'GET',
      credentials: 'same-origin',
      cache: 'no-store',
      headers: { Accept: 'application/json' }
    };
    if (options.body !== undefined) {
      init.headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(options.body);
    }
    return fetch(path, init).then(function (response) {
      return response.text().then(function (text) {
        var data = {};
        if (text) {
          try { data = JSON.parse(text); } catch (err) { data = {}; }
        }
        if (response.status === 401 && !options.allow401) {
          sessionExpired();
        }
        return { ok: response.ok, status: response.status, data: data, network: false };
      });
    }).catch(function () {
      return { ok: false, status: 0, data: {}, network: true };
    });
  }

  function toast(message) {
    var el = $('toast');
    el.textContent = message;
    el.classList.add('is-visible');
    clearTimeout(state.toastTimer);
    state.toastTimer = setTimeout(function () { el.classList.remove('is-visible'); }, 2800);
  }

  function clamp(value, min, max) {
    return Math.max(min, Math.min(max, value));
  }

  function formatDb(value) {
    var number = Number(value);
    if (!isFinite(number)) return '— dB';
    return numberFmt.format(number) + ' dB';
  }

  function formatPercent(value) {
    var number = Number(value);
    if (!isFinite(number)) return '—%';
    return numberFmt.format(number) + '%';
  }

  function formatPeak(event) {
    return event.type === 'sound' ? 'pico ' + formatDb(event.peak) : 'pico ' + formatPercent(event.peak);
  }

  function formatDuration(ms) {
    if (ms === null || ms === undefined) return null;
    var seconds = Math.max(0, Math.round(Number(ms) / 1000));
    if (seconds < 1) return 'menos de 1 s';
    if (seconds < 60) return seconds + ' s';
    var minutes = Math.floor(seconds / 60);
    var rest = seconds % 60;
    if (minutes < 60) return rest ? minutes + ' min ' + rest + ' s' : minutes + ' min';
    var hours = Math.floor(minutes / 60);
    var mins = minutes % 60;
    return mins ? hours + ' h ' + mins + ' min' : hours + ' h';
  }

  function formatFullDate(ts) {
    return longDateFmt.format(new Date(ts)).replace(/\./g, '');
  }

  function updateClock() {
    var now = new Date();
    var date = new Intl.DateTimeFormat('pt-BR', { weekday: 'short', day: 'numeric', month: 'short' }).format(now).replace(/\./g, '');
    $('clock').textContent = date + ' · ' + timeFmt.format(now);
  }

  function updateBodyScroll() {
    var eventOpen = !$('event-modal').hidden;
    var locked = state.settingsOpen || state.confirmOpen || eventOpen || state.fullscreen;
    document.body.classList.toggle('no-scroll', locked);
  }

  function makeIcon(name, className) {
    var svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('class', className || 'icon');
    svg.setAttribute('aria-hidden', 'true');
    var use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
    use.setAttribute('href', '#i-' + name);
    use.setAttribute('xlink:href', '#i-' + name);
    svg.appendChild(use);
    return svg;
  }

  // ---------- Login / sessão ----------
  function showLogin(message) {
    stopPolling();
    stopListening();
    stopStream();
    closeAllModals();
    state.inApp = false;
    state.status = null;
    state.eventsLoading = false;
    state.offline = false;
    state.modalEvent = null;
    $('app-view').hidden = true;
    $('login-view').hidden = false;
    $('login-error').textContent = message || '';
    $('pin-input').value = '';
  }

  function sessionExpired() {
    if (!state.inApp) return;
    showLogin('Sessão expirada. Entre de novo com o PIN.');
  }

  function handleLoginSubmit(event) {
    event.preventDefault();
    if (state.busy.login) return;
    var input = $('pin-input');
    var pin = (input.value || '').trim();
    var error = $('login-error');
    error.textContent = '';
    if (!/^\d{4,6}$/.test(pin)) {
      error.textContent = 'Digite os 4 a 6 dígitos do PIN.';
      return;
    }
    state.busy.login = true;
    $('login-button').disabled = true;
    $('login-button').textContent = 'Entrando…';
    api('/api/login', { method: 'POST', body: { pin: pin }, allow401: true }).then(function (res) {
      state.busy.login = false;
      $('login-button').disabled = false;
      $('login-button').textContent = 'Entrar';
      if (res.ok) {
        input.value = '';
        error.textContent = '';
        enterAppFromLogin();
      } else if (res.network) {
        error.textContent = 'S9 fora do ar. Confira se este iPhone está no mesmo Wi-Fi.';
      } else {
        error.textContent = errorMessage(res, 'PIN incorreto. Tente de novo.');
        input.focus();
        input.select();
      }
    });
  }

  function enterAppFromLogin() {
    api('/api/status', { allow401: true }).then(function (res) {
      if (res.ok) enterApp(res.data);
      else showLogin(res.network ? 'S9 fora do ar. Confira o Wi-Fi e tente de novo.' : errorMessage(res, 'Não foi possível abrir o monitor.'));
    });
  }

  function enterApp(initialStatus) {
    state.inApp = true;
    state.offline = false;
    state.imgLoaded = false;
    state.events = [];
    state.hasMore = false;
    state.eventsLimit = 30;
    state.eventsSignature = '';
    state.eventsLoading = false;
    state.chimeSeen = {};
    state.chimeReady = false;
    state.settingsBusy = false;
    state.fullscreen = false;
    $('login-view').hidden = true;
    $('app-view').hidden = false;
    applyStatus(initialStatus, true);
    renderListenButton();
    startStream();
    startPolling();
    loadEvents();
    updatePlaceholder();
  }

  function startPolling() {
    stopPolling();
    state.pollTimer = setInterval(refreshStatus, 1500);
    state.eventsTimer = setInterval(function () { loadEvents(); }, 4000);
    state.uiTimer = setInterval(function () {
      updateClock();
      checkMjpegFrame();
    }, 1000);
  }

  function stopPolling() {
    clearInterval(state.pollTimer);
    clearInterval(state.eventsTimer);
    clearInterval(state.uiTimer);
    state.pollTimer = null;
    state.eventsTimer = null;
    state.uiTimer = null;
  }

  function refreshStatus() {
    if (!state.inApp || state.busy.status) return;
    state.busy.status = true;
    api('/api/status', { allow401: true }).then(function (res) {
      state.busy.status = false;
      if (!state.inApp) return;
      if (res.ok) {
        state.offline = false;
        applyStatus(res.data, false);
      } else if (res.status === 401) {
        sessionExpired();
      } else if (res.network || res.status >= 500) {
        if (!state.offline) {
          state.offline = true;
          renderStatus();
          updatePlaceholder();
        }
      }
    });
  }

  // ---------- Status / câmera ----------
  function applyStatus(data, forceSettings) {
    if (!data) return;
    state.offline = false;
    state.status = data;
    if (forceSettings || !state.settingsBusy) state.settings = data.settings;
    renderStatus();
    syncSettingsControls();
    handleChime(data);
    checkMjpegFrame();
    updatePlaceholder();
  }

  function renderStatus() {
    var s = state.status;
    if (!s) return;
    var pill = $('status-pill');
    var label = $('status-label');
    pill.classList.remove('is-warn', 'is-off', 'is-paused');
    if (state.offline) {
      pill.classList.add('is-off');
      label.textContent = 'Reconectando';
    } else if (!s.monitoring) {
      pill.classList.add('is-paused');
      label.textContent = 'Pausado';
    } else if (!s.cameraReady) {
      pill.classList.add('is-warn');
      label.textContent = 'Sem câmera';
    } else {
      label.textContent = 'Ao vivo';
    }

    var liveBadge = $('live-badge');
    liveBadge.style.opacity = (!state.offline && s.monitoring && s.cameraReady) ? '1' : '0.45';

    var percent = clamp(Number(s.soundPercent) || 0, 0, 100);
    $('meter-fill').style.width = percent + '%';
    $('meter-threshold').style.left = clamp(Number(s.soundThresholdPercent) || 0, 0, 100) + '%';
    $('sound-value').textContent = formatDb(s.soundLevelDb);

    var active = { sound: false, motion: false };
    (s.activeEvents || []).forEach(function (event) { if (active.hasOwnProperty(event.type)) active[event.type] = true; });
    $('sound-meter').classList.toggle('is-alert', active.sound);
    $('sound-meter').setAttribute('aria-label', 'Nível de som: ' + formatDb(s.soundLevelDb) + '; limiar em ' + formatDb(s.soundThresholdDb));

    var alertLine = $('alert-line');
    if (active.sound && active.motion) {
      alertLine.hidden = false;
      $('alert-text').textContent = 'Som e movimento detectados agora';
    } else if (active.sound) {
      alertLine.hidden = false;
      $('alert-text').textContent = 'Som detectado agora';
    } else if (active.motion) {
      alertLine.hidden = false;
      $('alert-text').textContent = 'Movimento detectado agora';
    } else {
      alertLine.hidden = true;
    }

    var torchBtn = $('torch-button');
    var torchUnavailable = !s.cameraReady || s.camera === 'front';
    torchBtn.classList.toggle('is-on', !!s.torch);
    torchBtn.setAttribute('aria-pressed', s.torch ? 'true' : 'false');
    torchBtn.classList.toggle('is-disabled', torchUnavailable);
    torchBtn.setAttribute('aria-disabled', torchUnavailable ? 'true' : 'false');

    var cameraBtn = $('camera-button');
    cameraBtn.classList.toggle('is-disabled', !s.cameraReady);
    cameraBtn.setAttribute('aria-disabled', s.cameraReady ? 'false' : 'true');

    var details = 'Os eventos ficam salvos no SQLite do ' + (s.deviceName || 'S9');
    if (typeof s.battery === 'number') {
      details += ' · bateria ' + s.battery + '%' + (s.charging ? ' (carregando)' : '');
    }
    details += '.';
    $('device-label').textContent = details;
  }

  function updatePlaceholder() {
    var s = state.status;
    var show = true;
    var text = 'Abrindo a câmera…';
    if (state.offline) {
      text = 'Reconectando ao S9…';
    } else if (!s) {
      text = 'Abrindo a câmera…';
    } else if (!s.monitoring) {
      text = 'Monitoramento pausado no S9.';
    } else if (!s.cameraReady) {
      text = 'Câmera indisponível no S9.';
    } else if (!state.imgLoaded) {
      text = 'Abrindo a câmera…';
    } else {
      show = false;
    }
    $('stage-placeholder').hidden = !show;
    $('placeholder-text').textContent = text;
    $('stream').classList.toggle('is-dimmed', show && state.imgLoaded);
    if (state.imgLoaded) $('stream').classList.remove('is-hidden');
  }

  function startStream() {
    stopStream();
    if (!state.inApp) return;
    state.streamMode = 'mjpeg';
    state.imgLoaded = false;
    var img = $('stream');
    img.classList.add('is-hidden');
    img.classList.remove('is-dimmed');
    img.onload = function () {
      markFrame();
      if (state.streamMode === 'poll') schedulePoll(650);
    };
    img.onerror = function () {
      if (!state.inApp) return;
      if (state.streamMode === 'mjpeg') switchToPolling();
      else schedulePoll(1500);
    };
    img.src = '/stream.mjpg?t=' + Date.now();
    state.streamWatchdog = setTimeout(function () {
      if (state.inApp && state.streamMode === 'mjpeg' && !state.imgLoaded) switchToPolling();
    }, 4000);
    updatePlaceholder();
  }

  function stopStream() {
    clearTimeout(state.streamWatchdog);
    clearTimeout(state.frameTimer);
    state.streamWatchdog = null;
    state.frameTimer = null;
    state.streamMode = 'idle';
    var img = $('stream');
    if (img) {
      img.onload = null;
      img.onerror = null;
      img.removeAttribute('src');
      img.classList.remove('is-dimmed');
    }
  }

  function markFrame() {
    state.imgLoaded = true;
    clearTimeout(state.streamWatchdog);
    $('stream').classList.remove('is-hidden');
    updatePlaceholder();
  }

  function checkMjpegFrame() {
    if (!state.inApp || state.streamMode !== 'mjpeg' || state.imgLoaded) return;
    var img = $('stream');
    if (img.naturalWidth > 0) markFrame();
  }

  function switchToPolling() {
    if (state.streamMode === 'poll') return;
    clearTimeout(state.streamWatchdog);
    state.streamMode = 'poll';
    schedulePoll(0);
  }

  function schedulePoll(delay) {
    clearTimeout(state.frameTimer);
    state.frameTimer = setTimeout(function () {
      if (state.streamMode !== 'poll' || !state.inApp) return;
      $('stream').src = '/api/frame.jpg?t=' + Date.now();
    }, delay);
  }

  function setFullscreen(on) {
    state.fullscreen = !!on;
    $('stage-card').classList.toggle('is-fullscreen', state.fullscreen);
    $('fullscreen-button').setAttribute('aria-pressed', state.fullscreen ? 'true' : 'false');
    $('fullscreen-button').setAttribute('aria-label', state.fullscreen ? 'Sair da tela cheia' : 'Tela cheia');
    $('fullscreen-icon').setAttribute('href', state.fullscreen ? '#i-compress' : '#i-expand');
    updateBodyScroll();
  }

  // ---------- Áudio ao vivo ----------
  function ensureAudio() {
    var AudioCtor = window.AudioContext || window.webkitAudioContext;
    if (!AudioCtor) return Promise.reject(new Error('AudioContext indisponível'));
    if (!state.audioCtx) {
      state.audioCtx = new AudioCtor();
      state.gain = state.audioCtx.createGain();
      state.gain.gain.value = 1;
      state.gain.connect(state.audioCtx.destination);
    }
    if (state.audioCtx.state === 'suspended') {
      return Promise.resolve(state.audioCtx.resume()).then(function () { return state.audioCtx; });
    }
    return Promise.resolve(state.audioCtx);
  }

  function unlockAudioOnce() {
    ensureAudio().catch(function () {});
  }

  function toggleListen() {
    if (state.listening || state.listenPending) {
      stopListening();
      return;
    }
    if (state.status && state.status.microphoneReady === false) {
      toast('O microfone do S9 está indisponível.');
      return;
    }
    state.listenPending = true;
    renderListenButton();
    ensureAudio().then(function () {
      if (!state.inApp) {
        state.listenPending = false;
        renderListenButton();
        return;
      }
      connectAudio();
    }).catch(function () {
      state.listenPending = false;
      renderListenButton();
      toast('Este navegador não liberou o áudio.');
    });
  }

  function connectAudio() {
    var protocol = location.protocol === 'https:' ? 'wss://' : 'ws://';
    var ws;
    try {
      ws = new WebSocket(protocol + location.host + '/ws/audio');
    } catch (err) {
      state.listenPending = false;
      renderListenButton();
      toast('Áudio ao vivo indisponível.');
      return;
    }
    ws.binaryType = 'arraybuffer';
    state.ws = ws;
    ws.onopen = function () {
      if (state.ws !== ws) return;
      state.listening = true;
      state.listenPending = false;
      state.nextAudioTime = 0;
      renderListenButton();
    };
    ws.onmessage = function (event) {
      if (event.data instanceof ArrayBuffer) playPcm(event.data);
    };
    ws.onerror = function () {
      if (state.ws !== ws) return;
      toast('Áudio ao vivo indisponível.');
    };
    ws.onclose = function () {
      if (state.ws !== ws) return;
      state.ws = null;
      state.listening = false;
      state.listenPending = false;
      renderListenButton();
    };
  }

  function stopListening() {
    var ws = state.ws;
    state.ws = null;
    state.listening = false;
    state.listenPending = false;
    if (ws) {
      try { ws.close(); } catch (err) { /* ignore */ }
    }
    if ($('listen-label')) renderListenButton();
  }

  function playPcm(buffer) {
    var ctx = state.audioCtx;
    if (!ctx || !state.gain || buffer.byteLength < 2) return;
    var samples = Math.floor(buffer.byteLength / 2);
    if (samples <= 0) return;
    var view = new DataView(buffer);
    var audioBuffer = ctx.createBuffer(1, samples, 16000);
    var channel = audioBuffer.getChannelData(0);
    for (var i = 0; i < samples; i++) channel[i] = view.getInt16(i * 2, true) / 32768;
    var source = ctx.createBufferSource();
    source.buffer = audioBuffer;
    source.connect(state.gain);
    var now = ctx.currentTime;
    if (state.nextAudioTime < now + 0.06 || state.nextAudioTime > now + 1.2) {
      state.nextAudioTime = now + 0.16;
    }
    source.start(state.nextAudioTime);
    state.nextAudioTime += audioBuffer.duration;
  }

  function renderListenButton() {
    var button = $('listen-button');
    var label = $('listen-label');
    if (!button || !label) return;
    button.classList.toggle('is-on', state.listening);
    button.setAttribute('aria-pressed', state.listening ? 'true' : 'false');
    var micReady = !state.status || state.status.microphoneReady !== false;
    button.classList.toggle('is-disabled', !micReady && !state.listening);
    if (state.listenPending) label.textContent = 'Conectando…';
    else if (state.listening) label.textContent = 'Pausar';
    else label.textContent = 'Ouvir';
  }

  function playChime(kind) {
    ensureAudio().then(function (ctx) {
      var now = ctx.currentTime + 0.03;
      var notes = kind === 'motion' ? [[523.25, 0]] : [[659.25, 0], [880, 0.18]];
      notes.forEach(function (note) {
        var osc = ctx.createOscillator();
        var gain = ctx.createGain();
        osc.type = 'sine';
        osc.frequency.value = note[0];
        var start = now + note[1];
        gain.gain.setValueAtTime(0.0001, start);
        gain.gain.exponentialRampToValueAtTime(0.16, start + 0.025);
        gain.gain.exponentialRampToValueAtTime(0.0001, start + 0.42);
        osc.connect(gain);
        gain.connect(ctx.destination);
        osc.start(start);
        osc.stop(start + 0.45);
      });
    }).catch(function () {});
  }

  function handleChime(data) {
    var keys = {};
    (data.activeEvents || []).forEach(function (event) { keys[event.type + ':' + event.startedAt] = true; });
    if (!state.chimeReady) {
      state.chimeSeen = keys;
      state.chimeReady = true;
      return;
    }
    var newSound = false;
    var newMotion = false;
    Object.keys(keys).forEach(function (key) {
      if (state.chimeSeen[key]) return;
      if (key.indexOf('sound:') === 0) newSound = true;
      else if (key.indexOf('motion:') === 0) newMotion = true;
    });
    state.chimeSeen = keys;
    var settings = state.settings || {};
    if (newSound && settings.soundAlert) playChime('sound');
    else if (newMotion && settings.motionAlert) playChime('motion');
  }

  // ---------- Ajustes ----------
  function syncSettingsControls() {
    var s = state.settings;
    if (!s) return;
    setSwitch('toggle-sound-detection', !!s.soundDetection);
    setSwitch('toggle-motion-detection', !!s.motionDetection);
    setSwitch('toggle-sound-alert', !!s.soundAlert);
    setSwitch('toggle-motion-alert', !!s.motionAlert);
    $('slider-sound').value = String(s.soundSensitivity);
    $('slider-motion').value = String(s.motionSensitivity);
    $('sound-sens-value').textContent = String(s.soundSensitivity);
    $('motion-sens-value').textContent = String(s.motionSensitivity);
    $('sound-sens-help').textContent = 'Dispara acima de ' + formatDb(-12 - 0.36 * Number(s.soundSensitivity)) + '.';
  }

  function setSwitch(id, checked) {
    $(id).setAttribute('aria-checked', checked ? 'true' : 'false');
  }

  function changeSetting(field, value) {
    if (!state.settings) return;
    state.settings[field] = value;
    state.settingsBusy = true;
    syncSettingsControls();
    if (field === 'soundSensitivity') {
      var threshold = -12 - 0.36 * Number(value);
      $('meter-threshold').style.left = clamp((threshold + 60) / 60 * 100, 0, 100) + '%';
    }
    clearTimeout(state.settingsTimer);
    state.settingsTimer = setTimeout(saveSettings, 200);
  }

  function saveSettings() {
    clearTimeout(state.settingsTimer);
    state.settingsTimer = null;
    var s = state.settings;
    if (!s) return;
    var seq = ++state.settingsSaveSeq;
    var payload = {
      soundDetection: !!s.soundDetection,
      motionDetection: !!s.motionDetection,
      soundSensitivity: Number(s.soundSensitivity),
      motionSensitivity: Number(s.motionSensitivity),
      soundAlert: !!s.soundAlert,
      motionAlert: !!s.motionAlert
    };
    api('/api/settings', { method: 'POST', body: payload }).then(function (res) {
      if (seq !== state.settingsSaveSeq) return;
      state.settingsBusy = false;
      if (res.ok) {
        applyStatus(res.data, true);
      } else if (res.status !== 401) {
        toast(errorMessage(res, 'Não foi possível salvar os ajustes.'));
        refreshStatus();
      }
    });
  }

  function onSwitchClick(id, field, chimeKind) {
    if (!state.settings) return;
    var next = !state.settings[field];
    if (next && chimeKind) {
      ensureAudio().then(function () { playChime(chimeKind); }).catch(function () {});
    }
    changeSetting(field, next);
  }

  function openSettings() {
    if (state.settingsOpen) return;
    state.settingsOpen = true;
    state.lastFocus = document.activeElement;
    syncSettingsControls();
    $('settings-backdrop').hidden = false;
    $('settings-sheet').hidden = false;
    updateBodyScroll();
    $('settings-close').focus();
  }

  function closeSettings() {
    if (!state.settingsOpen) return;
    state.settingsOpen = false;
    $('settings-backdrop').hidden = true;
    $('settings-sheet').hidden = true;
    updateBodyScroll();
    if (state.lastFocus && typeof state.lastFocus.focus === 'function') state.lastFocus.focus();
  }

  function handlePinSubmit(event) {
    event.preventDefault();
    if (state.busy.pin) return;
    var input = $('new-pin');
    var feedback = $('pin-feedback');
    var pin = (input.value || '').trim();
    feedback.classList.remove('is-error', 'is-ok');
    if (!/^\d{4,6}$/.test(pin)) {
      feedback.textContent = 'Use de 4 a 6 dígitos numéricos.';
      feedback.classList.add('is-error');
      return;
    }
    state.busy.pin = true;
    $('pin-submit').disabled = true;
    api('/api/pin', { method: 'POST', body: { pin: pin } }).then(function (res) {
      state.busy.pin = false;
      $('pin-submit').disabled = false;
      if (res.ok) {
        input.value = '';
        feedback.textContent = 'PIN atualizado. Os outros aparelhos saíram.';
        feedback.classList.add('is-ok');
        toast('PIN atualizado.');
      } else if (res.status !== 401) {
        feedback.textContent = errorMessage(res, 'Não foi possível trocar o PIN.');
        feedback.classList.add('is-error');
      }
    });
  }

  function handleLogout() {
    api('/api/logout', { method: 'POST', allow401: true }).then(function (res) {
      if (res.ok || res.status === 401) {
        showLogin('');
        toast('Você saiu deste aparelho.');
      } else {
        toast('Não foi possível sair agora. Tente de novo.');
      }
    });
  }

  // ---------- Eventos ----------
  function loadEvents() {
    if (!state.inApp) return;
    if (state.eventsLoading) {
      state.eventsReloadQueued = true;
      return;
    }
    state.eventsLoading = true;
    api('/api/events?limit=' + state.eventsLimit).then(function (res) {
      state.eventsLoading = false;
      if (!state.inApp) return;
      if (res.ok) {
        state.events = res.data.events || [];
        state.hasMore = !!res.data.hasMore;
        renderEvents();
      }
      if (state.eventsReloadQueued) {
        state.eventsReloadQueued = false;
        loadEvents();
      }
    });
  }

  function loadMoreEvents() {
    if (!state.hasMore || state.eventsLoading) return;
    state.eventsLimit = Math.min(200, state.eventsLimit + 30);
    loadEvents();
  }

  function startOfDay(value) {
    var date = new Date(value);
    return new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime();
  }

  function dayLabel(ts) {
    var today = startOfDay(Date.now());
    var day = startOfDay(ts);
    var diff = Math.round((today - day) / 86400000);
    if (diff === 0) return 'Hoje';
    if (diff === 1) return 'Ontem';
    var text = new Intl.DateTimeFormat('pt-BR', { weekday: 'long', day: 'numeric', month: 'long' }).format(new Date(ts));
    return text.charAt(0).toUpperCase() + text.slice(1);
  }

  function eventTitle(event) {
    if (event.type === 'sound') return event.endedAt == null ? 'Som agora' : 'Som alto';
    return event.endedAt == null ? 'Movimento agora' : 'Movimento';
  }

  function eventSubtitle(event) {
    var parts = [];
    var start = timeFmt.format(new Date(event.startedAt));
    if (event.endedAt == null) {
      parts.push('começou às ' + start);
    } else {
      var end = timeFmt.format(new Date(event.endedAt));
      parts.push(start === end ? start : start + ' – ' + end);
      var duration = formatDuration(event.durationMs);
      if (duration) parts.push(duration);
    }
    parts.push(formatPeak(event));
    return parts.join(' · ');
  }

  function buildEventRow(event) {
    var row = document.createElement('button');
    row.type = 'button';
    row.className = 'event-row' + (event.endedAt == null ? ' is-active' : '');
    row.setAttribute('aria-label', 'Ver detalhes: ' + eventTitle(event));

    var icon = document.createElement('span');
    icon.className = 'event-icon event-icon--' + (event.type === 'sound' ? 'sound' : 'motion');
    icon.appendChild(makeIcon(event.type === 'sound' ? 'sound' : 'motion'));
    row.appendChild(icon);

    var main = document.createElement('span');
    main.className = 'event-main';
    var title = document.createElement('span');
    title.className = 'event-title';
    if (event.endedAt == null) {
      var dot = document.createElement('span');
      dot.className = 'event-title-dot';
      title.appendChild(dot);
    }
    title.appendChild(document.createTextNode(eventTitle(event)));
    main.appendChild(title);
    var sub = document.createElement('span');
    sub.className = 'event-sub';
    sub.textContent = eventSubtitle(event);
    main.appendChild(sub);
    row.appendChild(main);

    if (event.hasSnapshot) {
      var thumb = document.createElement('img');
      thumb.className = 'event-thumb';
      thumb.alt = '';
      thumb.loading = 'lazy';
      thumb.src = '/api/events/' + event.id + '/snapshot.jpg';
      thumb.addEventListener('error', function () {
        if (thumb.parentNode) thumb.parentNode.replaceChild(makeIcon('chevron', 'event-chevron'), thumb);
      });
      row.appendChild(thumb);
    } else {
      row.appendChild(makeIcon('chevron', 'event-chevron'));
    }

    row.addEventListener('click', function () { openEventModal(event); });
    return row;
  }

  function renderEvents() {
    var signature = JSON.stringify(state.events) + '|' + (state.hasMore ? '1' : '0');
    if (signature === state.eventsSignature) return;
    state.eventsSignature = signature;

    var list = $('events-list');
    var empty = $('events-empty');
    $('clear-events-button').disabled = state.events.length === 0;
    $('load-more').hidden = !state.hasMore;
    list.innerHTML = '';

    if (state.events.length === 0) {
      empty.hidden = false;
      return;
    }
    empty.hidden = true;

    var currentDay = null;
    var group = null;
    state.events.forEach(function (event) {
      var key = String(startOfDay(event.startedAt));
      if (key !== currentDay) {
        currentDay = key;
        group = document.createElement('div');
        group.className = 'day-group';
        var label = document.createElement('p');
        label.className = 'day-label';
        label.textContent = dayLabel(event.startedAt);
        group.appendChild(label);
        list.appendChild(group);
      }
      group.appendChild(buildEventRow(event));
    });
  }

  function openEventModal(event) {
    state.modalEvent = event;
    state.lastFocus = document.activeElement;
    var isSound = event.type === 'sound';
    $('event-eyebrow').textContent = isSound ? 'Som' : 'Movimento';
    $('event-modal-title').textContent = eventTitle(event);
    $('event-when').textContent = formatFullDate(event.startedAt);
    $('event-duration').textContent = event.endedAt == null ? 'Em andamento' : (formatDuration(event.durationMs) || '—');
    $('event-peak').textContent = isSound ? formatDb(event.peak) : formatPercent(event.peak);
    $('event-status').textContent = event.endedAt == null ? 'Acontecendo agora' : 'Encerrado às ' + timeFmt.format(new Date(event.endedAt));

    var media = $('event-media');
    var image = $('event-image');
    image.onerror = function () { media.hidden = true; };
    if (event.hasSnapshot) {
      media.hidden = false;
      image.src = '/api/events/' + event.id + '/snapshot.jpg?t=' + Date.now();
    } else {
      media.hidden = true;
      image.removeAttribute('src');
    }
    $('event-backdrop').hidden = false;
    $('event-modal').hidden = false;
    updateBodyScroll();
    $('event-close').focus();
  }

  function closeEventModal() {
    if ($('event-modal').hidden) return;
    $('event-modal').hidden = true;
    $('event-backdrop').hidden = true;
    $('event-image').removeAttribute('src');
    state.modalEvent = null;
    updateBodyScroll();
    if (state.lastFocus && typeof state.lastFocus.focus === 'function') state.lastFocus.focus();
  }

  function deleteModalEvent() {
    if (!state.modalEvent || state.busy.deleteEvent) return;
    var id = state.modalEvent.id;
    state.busy.deleteEvent = true;
    $('event-delete').disabled = true;
    api('/api/events/' + id, { method: 'DELETE' }).then(function (res) {
      state.busy.deleteEvent = false;
      $('event-delete').disabled = false;
      if (res.ok || res.status === 404) {
        closeEventModal();
        toast('Evento excluído.');
        loadEvents();
      } else if (res.status !== 401) {
        toast(errorMessage(res, 'Não foi possível excluir o evento.'));
      }
    });
  }

  function openConfirm() {
    if (state.events.length === 0 || state.confirmOpen) return;
    state.confirmOpen = true;
    state.lastFocus = document.activeElement;
    $('confirm-backdrop').hidden = false;
    $('confirm-modal').hidden = false;
    updateBodyScroll();
    $('confirm-cancel').focus();
  }

  function closeConfirm() {
    if (!state.confirmOpen) return;
    state.confirmOpen = false;
    $('confirm-backdrop').hidden = true;
    $('confirm-modal').hidden = true;
    updateBodyScroll();
    if (state.lastFocus && typeof state.lastFocus.focus === 'function') state.lastFocus.focus();
  }

  function clearEvents() {
    if (state.busy.clear) return;
    state.busy.clear = true;
    $('confirm-ok').disabled = true;
    api('/api/events/clear', { method: 'POST', body: {} }).then(function (res) {
      state.busy.clear = false;
      $('confirm-ok').disabled = false;
      if (res.ok) {
        closeConfirm();
        state.eventsLimit = 30;
        state.eventsSignature = '';
        loadEvents();
        toast('Histórico apagado.');
      } else if (res.status !== 401) {
        toast(errorMessage(res, 'Não foi possível limpar o histórico.'));
      }
    });
  }

  function closeAllModals() {
    state.settingsOpen = false;
    state.confirmOpen = false;
    state.fullscreen = false;
    $('settings-backdrop').hidden = true;
    $('settings-sheet').hidden = true;
    $('confirm-backdrop').hidden = true;
    $('confirm-modal').hidden = true;
    $('event-backdrop').hidden = true;
    $('event-modal').hidden = true;
    $('event-image').removeAttribute('src');
    $('stage-card').classList.remove('is-fullscreen');
    $('fullscreen-button').setAttribute('aria-pressed', 'false');
    $('fullscreen-icon').setAttribute('href', '#i-expand');
    updateBodyScroll();
  }

  // ---------- Controles da câmera ----------
  function handleTorch() {
    var s = state.status;
    if (!s || state.busy.torch) return;
    if (!s.cameraReady) {
      toast('A câmera está indisponível no S9.');
      return;
    }
    if (s.camera !== 'back') {
      toast('A lanterna fica na câmera traseira.');
      return;
    }
    state.busy.torch = true;
    $('torch-button').classList.add('is-disabled');
    api('/api/torch', { method: 'POST', body: { on: !s.torch } }).then(function (res) {
      state.busy.torch = false;
      if (res.ok) {
        applyStatus(res.data, false);
        toast(res.data.torch ? 'Lanterna ligada.' : 'Lanterna desligada.');
      } else if (res.status !== 401) {
        toast(errorMessage(res, 'Não foi possível controlar a lanterna.'));
        refreshStatus();
      }
    });
  }

  function handleCameraSwitch() {
    var s = state.status;
    if (!s || state.busy.camera) return;
    if (!s.cameraReady) {
      toast('A câmera está indisponível no S9.');
      return;
    }
    var next = s.camera === 'front' ? 'back' : 'front';
    state.busy.camera = true;
    $('camera-button').classList.add('is-disabled');
    api('/api/camera', { method: 'POST', body: { facing: next } }).then(function (res) {
      state.busy.camera = false;
      if (res.ok) {
        applyStatus(res.data, false);
        toast(res.data.camera === 'front' ? 'Câmera frontal.' : 'Câmera traseira.');
      } else if (res.status !== 401) {
        toast(errorMessage(res, 'Não foi possível trocar a câmera.'));
        refreshStatus();
      }
    });
  }

  function timestampForFile(date) {
    function pad(n) { return n < 10 ? '0' + n : String(n); }
    return date.getFullYear() + pad(date.getMonth() + 1) + pad(date.getDate()) + '-' + pad(date.getHours()) + pad(date.getMinutes()) + pad(date.getSeconds());
  }

  function handlePhoto() {
    if (state.busy.photo) return;
    state.busy.photo = true;
    fetch('/api/frame.jpg?t=' + Date.now(), { credentials: 'same-origin', cache: 'no-store' }).then(function (response) {
      if (response.status === 401) {
        sessionExpired();
        return null;
      }
      if (!response.ok) throw new Error('sem quadro');
      return response.blob();
    }).then(function (blob) {
      if (!blob) {
        state.busy.photo = false;
        return;
      }
      var url = URL.createObjectURL(blob);
      var link = document.createElement('a');
      link.href = url;
      link.download = 'baba-eletronica-' + timestampForFile(new Date()) + '.jpg';
      document.body.appendChild(link);
      link.click();
      document.body.removeChild(link);
      setTimeout(function () { URL.revokeObjectURL(url); }, 4000);
      state.busy.photo = false;
      toast('Foto salva.');
    }).catch(function () {
      state.busy.photo = false;
      toast('Não foi possível capturar a foto.');
    });
  }

  function handleKeydown(event) {
    if (event.key !== 'Escape' && event.key !== 'Esc') return;
    if (state.confirmOpen) closeConfirm();
    else if (!$('event-modal').hidden) closeEventModal();
    else if (state.settingsOpen) closeSettings();
    else if (state.fullscreen) setFullscreen(false);
  }

  function bindEvents() {
    $('login-form').addEventListener('submit', handleLoginSubmit);
    $('settings-button').addEventListener('click', openSettings);
    $('settings-close').addEventListener('click', closeSettings);
    $('settings-backdrop').addEventListener('click', closeSettings);
    $('toggle-sound-detection').addEventListener('click', function () {
      changeSetting('soundDetection', !(state.settings && state.settings.soundDetection));
    });
    $('toggle-motion-detection').addEventListener('click', function () {
      changeSetting('motionDetection', !(state.settings && state.settings.motionDetection));
    });
    $('toggle-sound-alert').addEventListener('click', function () { onSwitchClick('toggle-sound-alert', 'soundAlert', 'sound'); });
    $('toggle-motion-alert').addEventListener('click', function () { onSwitchClick('toggle-motion-alert', 'motionAlert', 'motion'); });
    $('slider-sound').addEventListener('input', function (event) { changeSetting('soundSensitivity', Number(event.target.value)); });
    $('slider-motion').addEventListener('input', function (event) { changeSetting('motionSensitivity', Number(event.target.value)); });
    $('pin-form').addEventListener('submit', handlePinSubmit);
    $('logout-button').addEventListener('click', handleLogout);

    $('listen-button').addEventListener('click', toggleListen);
    $('torch-button').addEventListener('click', handleTorch);
    $('camera-button').addEventListener('click', handleCameraSwitch);
    $('photo-button').addEventListener('click', handlePhoto);
    $('fullscreen-button').addEventListener('click', function () { setFullscreen(!state.fullscreen); });

    $('clear-events-button').addEventListener('click', openConfirm);
    $('load-more').addEventListener('click', loadMoreEvents);
    $('confirm-cancel').addEventListener('click', closeConfirm);
    $('confirm-backdrop').addEventListener('click', closeConfirm);
    $('confirm-ok').addEventListener('click', clearEvents);
    $('event-close').addEventListener('click', closeEventModal);
    $('event-backdrop').addEventListener('click', closeEventModal);
    $('event-delete').addEventListener('click', deleteModalEvent);

    document.addEventListener('keydown', handleKeydown);
    document.addEventListener('pointerdown', unlockAudioOnce, { once: true, passive: true });
    document.addEventListener('visibilitychange', function () {
      if (!document.hidden && state.inApp) {
        refreshStatus();
        loadEvents();
      }
    });
    window.addEventListener('pagehide', stopListening);
  }

  function init() {
    bindEvents();
    updateClock();
    setInterval(updateClock, 15000);
    api('/api/status', { allow401: true }).then(function (res) {
      if (res.ok) {
        enterApp(res.data);
      } else if (res.network) {
        showLogin('Não foi possível falar com o S9. Confira se este iPhone está no mesmo Wi-Fi.');
      } else {
        showLogin('');
      }
    });
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();
