(() => {
  "use strict";

  const BACKGROUNDS = ["assets/bg1.webp", "assets/bg2.webp", "assets/bg3.webp"];
  const CHARACTERS  = ["assets/fr1.webp", "assets/fr2.webp", "assets/fr3.webp"];
  const LOGO_SRC    = "assets/logo.webp";

  const pickRandom = (arr) => arr[Math.floor(Math.random() * arr.length)];
  const chosenBg   = pickRandom(BACKGROUNDS);
  const chosenChar = pickRandom(CHARACTERS);

  const el = {
    introOverlay: document.getElementById("intro-overlay"),
    introLogo:    document.getElementById("intro-logo"),
    bgImage:      document.getElementById("bg-image"),
    charImage:    document.getElementById("char-image"),
    ashCanvas:    document.getElementById("ash-canvas"),
    folderGate:   document.getElementById("folder-gate"),
    gateBtn:      document.getElementById("gate-folder-btn"),
    app:          document.getElementById("app"),
    clientVer:    document.getElementById("client-ver"),
    serverVerSep: document.getElementById("server-ver-sep"),
    serverVer:    document.getElementById("server-ver"),
    statusText:   document.getElementById("status-text"),
    refreshBtn:   document.getElementById("refresh-btn"),
    audioBtn:     document.getElementById("audio-btn"),
    iconAudioOn:  document.getElementById("icon-audio-on"),
    iconAudioOff: document.getElementById("icon-audio-off"),
    nickInput:    document.getElementById("nick-input"),
    noticeLine:   document.getElementById("notice-line"),
    playBtn:      document.getElementById("play-btn"),
    playBtnText:  document.getElementById("play-btn-text"),
    settingsBtn:  document.getElementById("settings-btn"),
    folderBtn:    document.getElementById("folder-btn"),
  };

  const bridge = (typeof window.RatherLauncher === "object" && window.RatherLauncher)
    ? window.RatherLauncher
    : null;

  const state = {
    introDone: false,
    clientVersion: "1.3.0",
    nick: "Player",
    folderReady: false,
    bgmMuted: false,
    serverChecked: false,
    serverOnline: false,
    players: 0,
    maxPlayers: 100,
    serverVersion: "",
    maintenance: false,
    updateMessage: "",
  };

  function preloadImage(src) {
    return new Promise((resolve) => {
      const img = new Image();
      const done = () => resolve(src);
      img.onload = done;
      img.onerror = done;
      img.src = src;
    });
  }

  function waitFonts(timeoutMs = 1100) {
    if (!document.fonts || !document.fonts.ready) return Promise.resolve();
    return Promise.race([
      document.fonts.ready.catch(() => {}),
      new Promise((r) => setTimeout(r, timeoutMs)),
    ]);
  }

  function sanitizeNick(raw) {
    return String(raw || "").replace(/[\r\n\t|]/g, "").trim().slice(0, 28);
  }

  /* ── Атмосферный пепел / пыль в воздухе (Skyrim-вайб, лёгкий 60fps canvas) ── */
  function startAshParticles() {
    const canvas = el.ashCanvas;
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;

    let width = 0;
    let height = 0;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const COUNT = 26;
    const motes = [];

    function resize() {
      width = window.innerWidth;
      height = window.innerHeight;
      canvas.width = Math.floor(width * dpr);
      canvas.height = Math.floor(height * dpr);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    }

    function spawn(randomY) {
      return {
        x: Math.random() * width,
        y: randomY ? Math.random() * height : height + 10 + Math.random() * 40,
        r: 0.7 + Math.random() * 1.5,
        vy: -(0.12 + Math.random() * 0.28),
        vx: -0.18 + Math.random() * 0.38,
        drift: Math.random() * Math.PI * 2,
        alpha: 0.08 + Math.random() * 0.24,
      };
    }

    resize();
    for (let i = 0; i < COUNT; i++) motes.push(spawn(true));
    window.addEventListener("resize", resize, { passive: true });

    function tick() {
      if (!document.hidden) {
        ctx.clearRect(0, 0, width, height);
        for (let i = 0; i < motes.length; i++) {
          const m = motes[i];
          m.drift += 0.008;
          m.x += m.vx + Math.sin(m.drift) * 0.14;
          m.y += m.vy;
          if (m.y < -12 || m.x < -20 || m.x > width + 20) {
            motes[i] = spawn(false);
            continue;
          }
          ctx.beginPath();
          ctx.arc(m.x, m.y, m.r, 0, Math.PI * 2);
          ctx.fillStyle = `rgba(232, 222, 200, ${m.alpha.toFixed(3)})`;
          ctx.fill();
        }
      }
      requestAnimationFrame(tick);
    }
    requestAnimationFrame(tick);
  }

  /* ── Синхронизация экрана выбора папки и главного меню ── */
  function syncScreens() {
    if (!state.introDone) return;

    if (!state.folderReady) {
      el.app.classList.remove("is-ready");
      el.app.setAttribute("aria-hidden", "true");
      el.folderGate.hidden = false;
      requestAnimationFrame(() => el.folderGate.classList.add("is-visible"));
    } else {
      el.folderGate.classList.remove("is-visible");
      setTimeout(() => {
        if (state.folderReady) el.folderGate.hidden = true;
      }, 480);
      el.app.setAttribute("aria-hidden", "false");
      el.app.classList.add("is-ready");
    }
  }

  function renderAudioIcon() {
    el.iconAudioOn.hidden = state.bgmMuted;
    el.iconAudioOff.hidden = !state.bgmMuted;
  }

  function renderState() {
    el.clientVer.textContent = "v" + state.clientVersion;

    if (state.serverOnline && state.serverVersion) {
      el.serverVer.textContent = "СЕРВЕР v" + state.serverVersion;
      el.serverVerSep.hidden = false;
      el.serverVer.hidden = false;
    } else {
      el.serverVerSep.hidden = true;
      el.serverVer.hidden = true;
    }

    // После выбора папки кнопка полностью скрыта в главном меню
    el.folderBtn.hidden = !!state.folderReady;

    renderAudioIcon();

    const versionMismatch = state.serverOnline && state.serverVersion && state.serverVersion !== state.clientVersion;

    el.statusText.className = "status-text";
    if (!state.serverChecked) {
      el.statusText.textContent = "ПОДКЛЮЧЕНИЕ К СЕРВЕРУ";
      el.statusText.classList.add("is-offline");
    } else if (!state.serverOnline) {
      el.statusText.textContent = "СЕРВЕР НЕДОСТУПЕН";
      el.statusText.classList.add("is-offline");
    } else if (state.maintenance) {
      el.statusText.textContent = "ТЕХНИЧЕСКИЕ РАБОТЫ";
      el.statusText.classList.add("is-warn");
    } else if (versionMismatch) {
      el.statusText.textContent = `В СЕТИ · ${state.players} / ${state.maxPlayers} · НУЖНО ОБНОВЛЕНИЕ`;
      el.statusText.classList.add("is-error");
    } else {
      el.statusText.textContent = `В СЕТИ · ${state.players} / ${state.maxPlayers}`;
    }

    if (state.maintenance) {
      el.noticeLine.hidden = false;
      el.noticeLine.className = "notice-line is-warn";
      el.noticeLine.textContent = "На сервере идут технические работы. Вход временно закрыт.";
    } else if (versionMismatch) {
      el.noticeLine.hidden = false;
      el.noticeLine.className = "notice-line";
      el.noticeLine.textContent = state.updateMessage
        ? `${state.updateMessage} (актуальная: v${state.serverVersion})`
        : `Требуется обновление до v${state.serverVersion}. Вход на сервер заблокирован.`;
    } else if (state.serverChecked && !state.serverOnline) {
      el.noticeLine.hidden = false;
      el.noticeLine.className = "notice-line is-warn";
      el.noticeLine.textContent = "Сервер сейчас не отвечает. Проверьте адрес в настройках или попробуйте позже.";
    } else {
      el.noticeLine.hidden = true;
      el.noticeLine.textContent = "";
    }

    if (state.maintenance) {
      el.playBtn.disabled = true;
      el.playBtnText.textContent = "ТЕХРАБОТЫ";
    } else if (versionMismatch) {
      el.playBtn.disabled = true;
      el.playBtnText.textContent = "ОБНОВИТЕ ИГРУ";
    } else {
      el.playBtn.disabled = false;
      el.playBtnText.textContent = "ИГРАТЬ";
    }

    syncScreens();
  }

  /* ── API для Android WebView (LauncherActivity.java) ── */
  window.RatherUI = {
    applyInit(jsonStr) {
      try {
        const d = typeof jsonStr === "string" ? JSON.parse(jsonStr) : jsonStr;
        if (!d) return;
        if (d.clientVersion) state.clientVersion = String(d.clientVersion);
        if (typeof d.folderReady === "boolean") state.folderReady = d.folderReady;
        if (typeof d.bgmMuted === "boolean") state.bgmMuted = d.bgmMuted;
        if (typeof d.nick === "string" && d.nick.trim()) {
          state.nick = d.nick.trim();
          if (document.activeElement !== el.nickInput) {
            el.nickInput.value = state.nick;
          }
        }
        renderState();
      } catch (_) {}
    },

    applyServerStatus(jsonStr) {
      try {
        const d = typeof jsonStr === "string" ? JSON.parse(jsonStr) : jsonStr;
        if (!d) return;
        state.serverChecked = true;
        state.serverOnline = !!d.online;
        state.players = Number(d.players) || 0;
        state.maxPlayers = Number(d.maxPlayers) || 100;
        state.serverVersion = d.serverVersion ? String(d.serverVersion) : "";
        state.maintenance = !!d.maintenance;
        state.updateMessage = d.updateMessage ? String(d.updateMessage) : "";
        el.refreshBtn.classList.remove("is-spinning");
        renderState();
      } catch (_) {}
    },
  };

  /* ── Обработчики событий ── */
  let nickTimer = null;
  el.nickInput.addEventListener("input", () => {
    clearTimeout(nickTimer);
    nickTimer = setTimeout(() => {
      const clean = sanitizeNick(el.nickInput.value);
      state.nick = clean;
      if (bridge && typeof bridge.setNick === "function") {
        try { bridge.setNick(clean); } catch (_) {}
      }
    }, 180);
  });

  function openFolderPicker() {
    if (bridge && typeof bridge.pickFolder === "function") {
      try { bridge.pickFolder(); } catch (_) {}
    }
  }

  el.gateBtn.addEventListener("click", openFolderPicker);
  el.folderBtn.addEventListener("click", openFolderPicker);

  el.settingsBtn.addEventListener("click", () => {
    if (bridge && typeof bridge.openSettings === "function") {
      try { bridge.openSettings(); } catch (_) {}
    }
  });

  el.refreshBtn.addEventListener("click", () => {
    el.refreshBtn.classList.add("is-spinning");
    if (bridge && typeof bridge.refreshStatus === "function") {
      try { bridge.refreshStatus(); } catch (_) {}
    }
    setTimeout(() => el.refreshBtn.classList.remove("is-spinning"), 1800);
  });

  el.audioBtn.addEventListener("click", () => {
    if (bridge && typeof bridge.toggleMusic === "function") {
      try {
        state.bgmMuted = !!bridge.toggleMusic();
        renderAudioIcon();
      } catch (_) {}
    } else {
      state.bgmMuted = !state.bgmMuted;
      renderAudioIcon();
    }
  });

  el.playBtn.addEventListener("click", () => {
    if (el.playBtn.disabled) return;
    const nick = sanitizeNick(el.nickInput.value) || state.nick || "Player";
    el.nickInput.value = nick;
    state.nick = nick;
    if (bridge && typeof bridge.setNick === "function") {
      try { bridge.setNick(nick); } catch (_) {}
    }
    if (bridge && typeof bridge.play === "function") {
      try { bridge.play(nick); } catch (_) {}
    }
  });

  /* ── Полная загрузка ресурсов -> интро -> выбор папки или главное меню ── */
  async function boot() {
    if (bridge && typeof bridge.getInitialState === "function") {
      try { window.RatherUI.applyInit(bridge.getInitialState()); } catch (_) {}
    } else {
      el.nickInput.value = state.nick;
      renderState();
    }

    await Promise.all([
      preloadImage(LOGO_SRC),
      preloadImage(chosenBg),
      preloadImage(chosenChar),
      waitFonts(1100),
    ]);

    el.bgImage.src = chosenBg;
    el.charImage.src = chosenChar;
    el.bgImage.classList.add("is-ready");
    startAshParticles();

    // 1. Появление логотипа на тёмном экране
    await new Promise((r) => setTimeout(r, 120));
    el.introLogo.classList.add("is-visible");

    // 2. Пауза показа логотипа
    await new Promise((r) => setTimeout(r, 1050));

    // 3. Плавное исчезновение логотипа
    el.introLogo.classList.add("is-fading");
    await new Promise((r) => setTimeout(r, 560));

    // 4. Скрытие тёмного экрана и показ либо выбора папки, либо меню
    el.introOverlay.classList.add("is-hidden");
    state.introDone = true;
    syncScreens();

    setTimeout(() => {
      if (el.introOverlay && el.introOverlay.parentNode) {
        el.introOverlay.parentNode.removeChild(el.introOverlay);
      }
    }, 800);

    if (bridge && typeof bridge.refreshStatus === "function") {
      try { bridge.refreshStatus(); } catch (_) {}
    }

    // Автообновление онлайна каждые 20 секунд
    setInterval(() => {
      if (state.introDone && !document.hidden && bridge && typeof bridge.refreshStatus === "function") {
        try { bridge.refreshStatus(); } catch (_) {}
      }
    }, 20000);
  }

  boot();
})();
