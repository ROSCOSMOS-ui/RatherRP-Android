(function () {
  "use strict";

  const BACKGROUNDS = ["assets/bg1.webp", "assets/bg2.webp", "assets/bg3.webp"];
  const CHARACTERS  = ["assets/fr1.webp", "assets/fr2.webp", "assets/fr3.webp"];
  const LOGO_SRC    = "assets/logo.webp";

  const state = {
    clientVersion: "1.3.0",
    serverVersion: null,
    serverOnline: false,
    onlineCount: 0,
    maxPlayers: 100,
    maintenance: false,
    updateMessage: "",
    folderReady: false,
    nick: "Player",
    ready: false,
  };

  const els = {
    bgLayer:          document.getElementById("bg-layer"),
    charImg:          document.getElementById("char-img"),
    introLogo:        document.getElementById("intro-logo"),
    versionLine:      document.getElementById("version-line"),
    clientVer:        document.getElementById("client-ver"),
    serverVer:        document.getElementById("server-ver"),
    serverDot:        document.getElementById("server-dot"),
    serverStatusText: document.getElementById("server-status-text"),
    btnRefresh:       document.getElementById("btn-refresh"),
    btnSettings:      document.getElementById("btn-settings"),
    nickInput:        document.getElementById("nick-input"),
    folderDot:        document.getElementById("folder-dot"),
    folderText:       document.getElementById("folder-text"),
    btnFolder:        document.getElementById("btn-folder"),
    alertBox:         document.getElementById("alert-box"),
    alertText:        document.getElementById("alert-text"),
    btnPlay:          document.getElementById("btn-play"),
    btnPlayLabel:     document.getElementById("btn-play-label"),
  };

  const bridge = (typeof window.RatherLauncher === "object" && window.RatherLauncher) ? window.RatherLauncher : null;

  // Fallback for Google Material Symbols when offline or CDN blocked
  function setupIconFallback() {
    if (!("fonts" in document)) {
      document.documentElement.classList.add("icons-fallback");
      return;
    }
    const check = () => {
      const loaded = [...document.fonts].some(
        (f) => f.family.includes("Material Symbols") && f.status === "loaded"
      );
      document.documentElement.classList.toggle("icons-fallback", !loaded);
    };
    const timer = setTimeout(check, 1200);
    document.fonts.ready.then(() => {
      clearTimeout(timer);
      check();
    });
  }

  function preloadImage(src) {
    return new Promise((resolve) => {
      const img = new Image();
      const done = () => resolve(src);
      img.onload = done;
      img.onerror = done;
      img.src = src;
    });
  }

  function pickRandom(list) {
    return list[Math.floor(Math.random() * list.length)];
  }

  function sanitizeNick(raw) {
    return String(raw || "").replace(/[\r\n\t\"\\]/g, "").slice(0, 24);
  }

  function isVersionMismatch() {
    return !!(state.serverOnline && state.serverVersion && state.serverVersion !== state.clientVersion);
  }

  function renderState() {
    els.clientVer.textContent = "Клиент " + state.clientVersion;

    if (!state.serverOnline) {
      els.serverVer.textContent = "Сервер недоступен";
      els.versionLine.classList.remove("is-mismatch");
      els.serverDot.className = "status-dot err";
      els.serverStatusText.textContent = "Сервер недоступен";
    } else if (state.maintenance) {
      els.serverVer.textContent = "Сервер " + (state.serverVersion || state.clientVersion);
      els.versionLine.classList.remove("is-mismatch");
      els.serverDot.className = "status-dot warn";
      els.serverStatusText.textContent = "Технические работы";
    } else if (isVersionMismatch()) {
      els.serverVer.textContent = "Сервер " + state.serverVersion;
      els.versionLine.classList.add("is-mismatch");
      els.serverDot.className = "status-dot warn";
      els.serverStatusText.textContent = "Онлайн: " + state.onlineCount + " / " + state.maxPlayers;
    } else {
      els.serverVer.textContent = "Сервер " + (state.serverVersion || state.clientVersion);
      els.versionLine.classList.remove("is-mismatch");
      els.serverDot.className = "status-dot ok";
      els.serverStatusText.textContent = "Онлайн: " + state.onlineCount + " / " + state.maxPlayers;
    }

    // Folder status
    if (state.folderReady) {
      els.folderDot.className = "status-dot ok";
      els.folderText.textContent = "Папка Gothic II готова к запуску";
    } else {
      els.folderDot.className = "status-dot warn";
      els.folderText.textContent = "Папка Gothic II не выбрана";
    }

    // Alert & Play button state
    if (isVersionMismatch()) {
      els.alertBox.className = "alert-box";
      els.alertText.textContent = state.updateMessage ||
        ("Требуется обновление приложения до версии " + state.serverVersion + ". Вход на сервер заблокирован.");
      els.btnPlay.classList.add("is-blocked");
      els.btnPlayLabel.textContent = "Требуется обновление";
    } else if (state.maintenance) {
      els.alertBox.className = "alert-box";
      els.alertText.textContent = "На сервере идут технические работы. Вход временно недоступен.";
      els.btnPlay.classList.add("is-blocked");
      els.btnPlayLabel.textContent = "Техработы";
    } else if (!state.serverOnline) {
      els.alertBox.className = "alert-box is-error";
      els.alertText.textContent = "Сервер сейчас недоступен. Проверьте подключение или адрес сервера в настройках.";
      els.btnPlay.classList.remove("is-blocked");
      els.btnPlayLabel.textContent = "Играть";
    } else {
      els.alertBox.className = "alert-box hidden";
      els.alertText.textContent = "";
      els.btnPlay.classList.remove("is-blocked");
      els.btnPlayLabel.textContent = "Играть";
    }
  }

  // Called by Android LauncherActivity whenever native state or server status updates
  window.RatherUI = {
    applyInit(jsonStr) {
      try {
        const d = typeof jsonStr === "string" ? JSON.parse(jsonStr) : jsonStr;
        if (!d) return;
        if (d.clientVersion) state.clientVersion = String(d.clientVersion);
        if (typeof d.folderReady === "boolean") state.folderReady = d.folderReady;
        if (typeof d.nick === "string" && document.activeElement !== els.nickInput) {
          state.nick = d.nick;
          els.nickInput.value = d.nick;
        }
        renderState();
      } catch (_) {}
    },

    applyServerStatus(jsonStr) {
      els.btnRefresh.classList.remove("is-spinning");
      try {
        const d = typeof jsonStr === "string" ? JSON.parse(jsonStr) : jsonStr;
        if (!d) return;
        state.serverOnline = !!d.online;
        state.onlineCount = Number(d.players) || 0;
        state.maxPlayers = Number(d.maxPlayers) || 100;
        state.serverVersion = d.serverVersion ? String(d.serverVersion) : null;
        state.maintenance = !!d.maintenance;
        state.updateMessage = d.updateMessage ? String(d.updateMessage) : "";
        renderState();
      } catch (_) {}
    },
  };

  function bindEvents() {
    els.nickInput.addEventListener("input", () => {
      const clean = sanitizeNick(els.nickInput.value);
      if (clean !== els.nickInput.value) els.nickInput.value = clean;
      state.nick = clean;
      if (bridge && typeof bridge.setNick === "function") {
        try { bridge.setNick(clean); } catch (_) {}
      }
    });

    els.btnFolder.addEventListener("click", () => {
      if (!state.ready) return;
      if (bridge && typeof bridge.pickFolder === "function") {
        try { bridge.pickFolder(); } catch (_) {}
      }
    });

    els.btnSettings.addEventListener("click", () => {
      if (!state.ready) return;
      if (bridge && typeof bridge.openSettings === "function") {
        try { bridge.openSettings(); } catch (_) {}
      }
    });

    els.btnRefresh.addEventListener("click", () => {
      if (!state.ready) return;
      els.btnRefresh.classList.add("is-spinning");
      if (bridge && typeof bridge.refreshStatus === "function") {
        try { bridge.refreshStatus(); } catch (_) {}
      } else {
        setTimeout(() => els.btnRefresh.classList.remove("is-spinning"), 600);
      }
    });

    els.btnPlay.addEventListener("click", () => {
      if (!state.ready) return;
      const nick = sanitizeNick(els.nickInput.value).trim();
      if (bridge && typeof bridge.setNick === "function") {
        try { bridge.setNick(nick); } catch (_) {}
      }
      if (bridge && typeof bridge.play === "function") {
        try { bridge.play(nick); } catch (_) {}
      }
    });
  }

  async function boot() {
    setupIconFallback();
    bindEvents();

    const chosenBg = pickRandom(BACKGROUNDS);
    const chosenFr = pickRandom(CHARACTERS);

    // Pull initial state from Android bridge if present
    if (bridge && typeof bridge.getInitialState === "function") {
      try { window.RatherUI.applyInit(bridge.getInitialState()); } catch (_) {}
    } else {
      renderState();
    }

    // Strict full-load gate: wait for logo + chosen background + chosen character + local fonts
    const fontsReady = ("fonts" in document)
      ? Promise.race([document.fonts.ready, new Promise((r) => setTimeout(r, 1400))])
      : Promise.resolve();

    await Promise.all([
      preloadImage(LOGO_SRC),
      preloadImage(chosenBg),
      preloadImage(chosenFr),
      fontsReady,
    ]);

    els.bgLayer.style.backgroundImage = "url('" + chosenBg + "')";
    els.charImg.src = chosenFr;

    // 1. Dark screen -> Logo fades in
    requestAnimationFrame(() => {
      document.body.classList.remove("is-loading");
      document.body.classList.add("intro-logo-in");
    });

    // 2. Hold logo briefly, then fade logo out
    setTimeout(() => {
      document.body.classList.add("intro-logo-out");
    }, 1150);

    // 3. Reveal animated menu and enable interactions
    setTimeout(() => {
      document.body.classList.add("intro-done");
      document.body.classList.add("menu-visible");
      state.ready = true;
      if (bridge && typeof bridge.refreshStatus === "function") {
        try { bridge.refreshStatus(); } catch (_) {}
      }
    }, 1680);

    // Periodic server status refresh every 15s while launcher is open
    setInterval(() => {
      if (state.ready && !document.hidden && bridge && typeof bridge.refreshStatus === "function") {
        try { bridge.refreshStatus(); } catch (_) {}
      }
    }, 15000);
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", boot, { once: true });
  } else {
    boot();
  }
})();
