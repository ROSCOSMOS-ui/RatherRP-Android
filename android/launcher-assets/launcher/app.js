(() => {
  "use strict";

  const LOGO_SRC = "assets/logo.webp";

  const el = {
    introOverlay:     document.getElementById("intro-overlay"),
    introLogo:        document.getElementById("intro-logo"),
    ashCanvas:        document.getElementById("ash-canvas"),
    folderGate:       document.getElementById("folder-gate"),
    gateBtn:          document.getElementById("gate-folder-btn"),
    app:              document.getElementById("app"),
    clientVer:        document.getElementById("client-ver"),
    serverVerSep:     document.getElementById("server-ver-sep"),
    serverVer:        document.getElementById("server-ver"),
    statusText:       document.getElementById("status-text"),
    refreshBtn:       document.getElementById("refresh-btn"),
    nickInput:        document.getElementById("nick-input"),
    offlineCard:      document.getElementById("offline-card"),
    offlineRetryBtn:  document.getElementById("offline-retry-btn"),
    noticeLine:       document.getElementById("notice-line"),
    playBtn:          document.getElementById("play-btn"),
    playBtnText:      document.getElementById("play-btn-text"),
    settingsBtn:      document.getElementById("settings-btn"),
    folderBtn:        document.getElementById("folder-btn"),
    settingsModal:    document.getElementById("settings-modal"),
    settingsBackdrop: document.getElementById("settings-backdrop"),
    settingsCloseBtn: document.getElementById("settings-close-btn"),
    settingsDoneBtn:  document.getElementById("settings-done-btn"),
    settingsBody:     document.getElementById("settings-body"),
    settingsToast:    document.getElementById("settings-toast"),
    settingsTabs:     Array.from(document.querySelectorAll(".settings-tab")),
  };

  const bridge = (typeof window.RatherLauncher === "object" && window.RatherLauncher)
    ? window.RatherLauncher
    : null;

  const state = {
    introDone: false,
    clientVersion: "1.3.0",
    nick: "Player",
    folderReady: false,
    serverChecked: false,
    serverOnline: false,
    players: 0,
    maxPlayers: 100,
    serverVersion: "",
    maintenance: false,
    updateMessage: "",
    settingsOpen: false,
    activeTab: "graphics",
    settings: null,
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

  /* ── Атмосферный пепел / пыль в воздухе поверх видеофона ── */
  function startAshParticles() {
    const canvas = el.ashCanvas;
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;

    let width = 0;
    let height = 0;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const COUNT = 22;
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
        r: 0.7 + Math.random() * 1.4,
        vy: -(0.12 + Math.random() * 0.26),
        vx: -0.16 + Math.random() * 0.34,
        drift: Math.random() * Math.PI * 2,
        alpha: 0.08 + Math.random() * 0.22,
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

    el.folderBtn.hidden = !!state.folderReady;

    const versionMismatch = state.serverOnline && state.serverVersion && state.serverVersion !== state.clientVersion;

    el.statusText.className = "status-text";
    if (!state.serverChecked) {
      el.statusText.textContent = "ПОДКЛЮЧЕНИЕ К СЕРВЕРУ";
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

    // Если сервер недоступен: сразу показываем табличку и полностью убираем кнопку ИГРАТЬ
    const isOffline = state.serverChecked && !state.serverOnline;
    el.offlineCard.hidden = !isOffline;

    if (isOffline) {
      el.noticeLine.hidden = true;
      el.noticeLine.textContent = "";
      el.playBtn.hidden = true;
      el.playBtn.disabled = true;
    } else if (state.maintenance) {
      el.noticeLine.hidden = false;
      el.noticeLine.className = "notice-line is-warn";
      el.noticeLine.textContent = "На сервере идут технические работы. Вход временно закрыт.";
      el.playBtn.hidden = true;
      el.playBtn.disabled = true;
    } else if (versionMismatch) {
      el.noticeLine.hidden = false;
      el.noticeLine.className = "notice-line";
      el.noticeLine.textContent = state.updateMessage
        ? `${state.updateMessage} (актуальная: v${state.serverVersion})`
        : `Требуется обновление до v${state.serverVersion}. Вход на сервер заблокирован.`;
      el.playBtn.hidden = false;
      el.playBtn.disabled = true;
      el.playBtnText.textContent = "ОБНОВИТЕ ИГРУ";
    } else if (!state.serverChecked) {
      el.noticeLine.hidden = true;
      el.noticeLine.textContent = "";
      el.playBtn.hidden = false;
      el.playBtn.disabled = true;
      el.playBtnText.textContent = "ПРОВЕРКА...";
    } else {
      el.noticeLine.hidden = true;
      el.noticeLine.textContent = "";
      el.playBtn.hidden = false;
      el.playBtn.disabled = false;
      el.playBtnText.textContent = "ИГРАТЬ";
    }

    syncScreens();
  }

  /* ── Кастомные настройки WebView ── */
  let toastTimer = null;
  function showSettingsToast(msg) {
    if (!el.settingsToast) return;
    el.settingsToast.textContent = msg;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => {
      if (el.settingsToast) el.settingsToast.textContent = "Изменения сохраняются автоматически";
    }, 2400);
  }

  function loadSettingsFromBridge() {
    if (bridge && typeof bridge.getSettingsJson === "function") {
      try {
        const raw = bridge.getSettingsJson();
        if (raw) state.settings = JSON.parse(raw);
      } catch (_) {}
    }
    if (!state.settings) {
      state.settings = {
        safeMode: false,
        resolution: 50,
        sightValue: 4,
        zVobFarClipZScale: 1.0,
        texDetailIndex: 1.0,
        shadows: 256,
        fps: 30,
        effects: 0,
        reflections: 1,
        zEnvMappingEnabled: 1,
        zCloudShadowScale: 0,
        zWindEnabled: 1,
        zWaterAniEnabled: 1,
        zFogRadial: 1,
        rain: 2,
        wetground: 2,
        zVidBrightness: 0.5,
        zVidGamma: 0.5,
        subTitles: 1,
        subTitlesPlayer: 1,
        chatsize: 100,
        buttons: 120,
        opacity: 100,
        sensitivity: 100,
        vibration: 1,
        gui: 100,
        dialogsize: 90,
        strafe: 1,
        autolock: 0,
        soundEnabled: 1,
        soundVolume: 50,
        musicEnabled: 1,
        musicVolume: 50,
        server: "127.0.0.1:7777",
        folderPath: "Не выбрана",
        folderReady: false,
        gpuDriverTitle: "Драйвер телефона",
        gpuDriverSupported: false,
      };
    }
  }

  function applyIniSetting(section, key, val, toastText) {
    if (bridge && typeof bridge.setSetting === "function") {
      try {
        const res = bridge.setSetting(section, key, String(val));
        if (res) state.settings = JSON.parse(res);
      } catch (_) {}
    }
    if (toastText) showSettingsToast(toastText);
    renderSettingsBody();
  }

  function toggleSafeMode() {
    const next = !(state.settings && state.settings.safeMode);
    if (bridge && typeof bridge.setSafeMode === "function") {
      try {
        const res = bridge.setSafeMode(next);
        if (res) state.settings = JSON.parse(res);
      } catch (_) {}
    } else if (state.settings) {
      state.settings.safeMode = next;
    }
    showSettingsToast(next ? "Безопасный режим включён" : "Стандартная графика восстановлена");
    renderSettingsBody();
  }

  function makeSectionLabel(text) {
    const div = document.createElement("div");
    div.className = "settings-section-label";
    div.textContent = text;
    return div;
  }

  function makeToggleRow(label, sub, isOn, onToggle) {
    const row = document.createElement("div");
    row.className = "setting-row";

    const info = document.createElement("div");
    info.className = "setting-info";
    const lbl = document.createElement("span");
    lbl.className = "setting-label";
    lbl.textContent = label;
    info.appendChild(lbl);
    if (sub) {
      const s = document.createElement("span");
      s.className = "setting-sub";
      s.textContent = sub;
      info.appendChild(s);
    }

    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "toggle-btn" + (isOn ? " is-on" : "");
    btn.textContent = isOn ? "ВКЛ" : "ВЫКЛ";
    btn.addEventListener("click", onToggle);

    row.appendChild(info);
    row.appendChild(btn);
    return row;
  }

  function makeStepperRow(label, sub, options, currentIndex, onSelect) {
    const row = document.createElement("div");
    row.className = "setting-row";

    const info = document.createElement("div");
    info.className = "setting-info";
    const lbl = document.createElement("span");
    lbl.className = "setting-label";
    lbl.textContent = label;
    info.appendChild(lbl);
    if (sub) {
      const s = document.createElement("span");
      s.className = "setting-sub";
      s.textContent = sub;
      info.appendChild(s);
    }

    const idx = Math.max(0, Math.min(options.length - 1, currentIndex));
    const ctrl = document.createElement("div");
    ctrl.className = "stepper";

    const prevBtn = document.createElement("button");
    prevBtn.type = "button";
    prevBtn.className = "stepper-btn";
    prevBtn.textContent = "‹";
    prevBtn.addEventListener("click", () => {
      const next = (idx - 1 + options.length) % options.length;
      onSelect(options[next]);
    });

    const valSpan = document.createElement("span");
    valSpan.className = "stepper-val";
    valSpan.textContent = options[idx].label;

    const nextBtn = document.createElement("button");
    nextBtn.type = "button";
    nextBtn.className = "stepper-btn";
    nextBtn.textContent = "›";
    nextBtn.addEventListener("click", () => {
      const next = (idx + 1) % options.length;
      onSelect(options[next]);
    });

    ctrl.appendChild(prevBtn);
    ctrl.appendChild(valSpan);
    ctrl.appendChild(nextBtn);

    row.appendChild(info);
    row.appendChild(ctrl);
    return row;
  }

  function findClosestIndex(options, value) {
    let best = 0;
    let bestDist = Infinity;
    const num = Number(value);
    for (let i = 0; i < options.length; i++) {
      const d = Math.abs(Number(options[i].value) - num);
      if (d < bestDist) {
        bestDist = d;
        best = i;
      }
    }
    return best;
  }

  function renderSettingsBody() {
    if (!el.settingsBody || !state.settings) return;
    const s = state.settings;
    const frag = document.createDocumentFragment();

    if (state.activeTab === "graphics") {
      // Безопасный режим
      const safeBox = document.createElement("div");
      safeBox.className = "safe-banner" + (s.safeMode ? " is-on" : "");
      const safeTxt = document.createElement("div");
      safeTxt.className = "safe-banner-text";
      const safeTitle = document.createElement("span");
      safeTitle.className = "safe-banner-title";
      safeTitle.textContent = "БЕЗОПАСНЫЙ РЕЖИМ";
      const safeDesc = document.createElement("span");
      safeDesc.className = "safe-banner-desc";
      safeDesc.textContent = "Снижает 3D-разрешение, прорисовку, текстуры и эффекты для стабильного запуска на слабых устройствах.";
      safeTxt.appendChild(safeTitle);
      safeTxt.appendChild(safeDesc);

      const safeBtn = document.createElement("button");
      safeBtn.type = "button";
      safeBtn.className = "toggle-btn" + (s.safeMode ? " is-on" : "");
      safeBtn.textContent = s.safeMode ? "ВКЛ" : "ВЫКЛ";
      safeBtn.addEventListener("click", toggleSafeMode);
      safeBox.appendChild(safeTxt);
      safeBox.appendChild(safeBtn);
      frag.appendChild(safeBox);

      frag.appendChild(makeSectionLabel("ОРИГИНАЛЬНАЯ GOTHIC II"));

      const sightOpts = [
        { value: 1, label: "40%" },
        { value: 2, label: "60%" },
        { value: 4, label: "100%" },
        { value: 6, label: "140%" },
        { value: 8, label: "180%" },
        { value: 11, label: "240%" },
        { value: 14, label: "300%" },
      ];
      frag.appendChild(makeStepperRow(
        "Дальность прорисовки мира",
        "Влияет на дальность видимости ландшафта",
        sightOpts,
        findClosestIndex(sightOpts, s.sightValue),
        (opt) => applyIniSetting("PERFORMANCE", "sightValue", opt.value, "Прорисовка мира: " + opt.label)
      ));

      const vobOpts = [
        { value: 0.4, label: "Мин. (40%)" },
        { value: 0.7, label: "Низк. (70%)" },
        { value: 1.0, label: "Норм. (100%)" },
        { value: 1.5, label: "Высок. (150%)" },
        { value: 2.0, label: "Ультра (200%)" },
      ];
      frag.appendChild(makeStepperRow(
        "Дальность объектов",
        "Дистанция появления предметов и построек",
        vobOpts,
        findClosestIndex(vobOpts, s.zVobFarClipZScale),
        (opt) => applyIniSetting("ENGINE", "zVobFarClipZScale", opt.value.toFixed(1), "Прорисовка объектов: " + opt.label)
      ));

      const texOpts = [
        { value: 0.25, label: "Низкое" },
        { value: 0.50, label: "Среднее" },
        { value: 0.75, label: "Высокое" },
        { value: 1.00, label: "Оригинал" },
      ];
      frag.appendChild(makeStepperRow(
        "Качество текстур",
        "Детализация текстур мира и персонажей",
        texOpts,
        findClosestIndex(texOpts, s.texDetailIndex),
        (opt) => applyIniSetting("INTERNAL", "texDetailIndex", opt.value.toFixed(2), "Текстуры: " + opt.label)
      ));

      frag.appendChild(makeToggleRow("Ветер и листва", "Покачивание деревьев и травы", !!s.zWindEnabled, () =>
        applyIniSetting("ENGINE", "zWindEnabled", s.zWindEnabled ? 0 : 1, "Настройка ветра сохранена")
      ));
      frag.appendChild(makeToggleRow("Лучи солнца", "Объёмный свет и радиальный туман", !!s.zFogRadial, () =>
        applyIniSetting("RENDERER_D3D", "zFogRadial", s.zFogRadial ? 0 : 1, "Лучи солнца сохранены")
      ));
      frag.appendChild(makeToggleRow("Тени облаков", "Динамические тени от облаков на земле", !!s.zCloudShadowScale, () =>
        applyIniSetting("ENGINE", "zCloudShadowScale", s.zCloudShadowScale ? 0 : 1, "Тени облаков сохранены")
      ));
      frag.appendChild(makeToggleRow("Отражения окружения", "Блеск доспехов и металлических поверхностей", !!s.zEnvMappingEnabled, () =>
        applyIniSetting("ENGINE", "zEnvMappingEnabled", s.zEnvMappingEnabled ? 0 : 1, "Отражения окружения сохранены")
      ));
      frag.appendChild(makeToggleRow("Анимация воды", "Живая рябь и течение водоёмов", !!s.zWaterAniEnabled, () =>
        applyIniSetting("ENGINE", "zWaterAniEnabled", s.zWaterAniEnabled ? 0 : 1, "Анимация воды сохранена")
      ));

      const toneOpts = [
        { value: 0.35, label: "35%" },
        { value: 0.45, label: "45%" },
        { value: 0.50, label: "50% (Станд.)" },
        { value: 0.60, label: "60%" },
        { value: 0.70, label: "70%" },
      ];
      frag.appendChild(makeStepperRow(
        "Яркость",
        "Общая освещённость кадра",
        toneOpts,
        findClosestIndex(toneOpts, s.zVidBrightness),
        (opt) => applyIniSetting("VIDEO", "zVidBrightness", opt.value.toFixed(2), "Яркость: " + opt.label)
      ));
      frag.appendChild(makeStepperRow(
        "Гамма",
        "Контрастность тёмных областей",
        toneOpts,
        findClosestIndex(toneOpts, s.zVidGamma),
        (opt) => applyIniSetting("VIDEO", "zVidGamma", opt.value.toFixed(2), "Гамма: " + opt.label)
      ));

      frag.appendChild(makeSectionLabel("МОБИЛЬНЫЙ РЕНДЕР"));

      const resOpts = [
        { value: 25, label: "25%" },
        { value: 50, label: "50%" },
        { value: 75, label: "75%" },
        { value: 100, label: "100%" },
      ];
      frag.appendChild(makeStepperRow(
        "3D-разрешение",
        "Масштаб рендера сцены (главный фактор FPS)",
        resOpts,
        findClosestIndex(resOpts, s.resolution),
        (opt) => applyIniSetting("MOBILE", "resolution", opt.value, "3D-разрешение: " + opt.label)
      ));

      const shOpts = [
        { value: 0, label: "Выкл" },
        { value: 128, label: "Мин. (128)" },
        { value: 256, label: "Низк. (256)" },
        { value: 512, label: "Средн. (512)" },
        { value: 1024, label: "Высок. (1024)" },
        { value: 2048, label: "Ультра (2048)" },
      ];
      frag.appendChild(makeStepperRow(
        "Тени",
        "Разрешение карты теней",
        shOpts,
        findClosestIndex(shOpts, s.shadows),
        (opt) => applyIniSetting("MOBILE", "shadows", opt.value, "Тени: " + opt.label)
      ));

      const fpsOpts = [
        { value: 30, label: "30 FPS" },
        { value: 45, label: "45 FPS" },
        { value: 60, label: "60 FPS" },
      ];
      frag.appendChild(makeStepperRow(
        "Лимит FPS",
        "Ограничение частоты кадров",
        fpsOpts,
        findClosestIndex(fpsOpts, s.fps),
        (opt) => applyIniSetting("MOBILE", "fps", opt.value, "Лимит: " + opt.label)
      ));

      frag.appendChild(makeToggleRow("SSAO эффекты", "Мягкое затенение в углах и стыках", !!s.effects, () =>
        applyIniSetting("MOBILE", "effects", s.effects ? 0 : 1, "SSAO обновлён")
      ));
      frag.appendChild(makeToggleRow("Отражения воды", "Отражения неба и берега на воде", !!s.reflections, () =>
        applyIniSetting("MOBILE", "reflections", s.reflections ? 0 : 1, "Отражения воды обновлены")
      ));

      const rainOpts = [
        { value: 0, label: "Выкл" },
        { value: 1, label: "Слабый" },
        { value: 2, label: "Обычный" },
        { value: 3, label: "Сильный" },
      ];
      frag.appendChild(makeStepperRow(
        "Дождь",
        "Интенсивность осадков",
        rainOpts,
        findClosestIndex(rainOpts, s.rain),
        (opt) => applyIniSetting("MOBILE", "rain", opt.value, "Дождь: " + opt.label)
      ));

      const wetOpts = [
        { value: 0, label: "Выкл" },
        { value: 1, label: "Тёмная" },
        { value: 2, label: "С отражениями" },
      ];
      frag.appendChild(makeStepperRow(
        "Мокрая земля",
        "Эффект влажных поверхностей в дождь",
        wetOpts,
        findClosestIndex(wetOpts, s.wetground),
        (opt) => applyIniSetting("MOBILE", "wetground", opt.value, "Мокрая земля: " + opt.label)
      ));
    } else if (state.activeTab === "gameplay") {
      frag.appendChild(makeSectionLabel("СУБТИТРЫ И ДИАЛОГИ"));

      frag.appendChild(makeToggleRow(
        "Субтитры диалогов NPC",
        "Отображать текст реплик персонажей ([GAME] subTitles)",
        !!s.subTitles,
        () => applyIniSetting("GAME", "subTitles", s.subTitles ? 0 : 1, "Субтитры NPC сохранены")
      ));
      frag.appendChild(makeToggleRow(
        "Субтитры реплик героя",
        "Показывать текст ответов вашего персонажа ([GAME] subTitlesPlayer)",
        !!s.subTitlesPlayer,
        () => applyIniSetting("GAME", "subTitlesPlayer", s.subTitlesPlayer ? 0 : 1, "Субтитры героя сохранены")
      ));

      const dlgOpts = [
        { value: 70, label: "70%" },
        { value: 90, label: "90%" },
        { value: 110, label: "110%" },
        { value: 130, label: "130%" },
      ];
      frag.appendChild(makeStepperRow(
        "Размер окна диалогов",
        "Масштаб окна реплик и субтитров",
        dlgOpts,
        findClosestIndex(dlgOpts, s.dialogsize),
        (opt) => applyIniSetting("MOBILE", "dialogsize", opt.value, "Размер диалогов: " + opt.label)
      ));

      frag.appendChild(makeSectionLabel("ИНТЕРФЕЙС И УПРАВЛЕНИЕ"));

      const chatOpts = [70, 80, 90, 100, 110, 120, 130, 140, 150].map((v) => ({ value: v, label: v + "%" }));
      frag.appendChild(makeStepperRow(
        "Размер шрифта RP-чата",
        "Крупность текста в игровом чате",
        chatOpts,
        findClosestIndex(chatOpts, s.chatsize),
        (opt) => applyIniSetting("MOBILE", "chatsize", opt.value, "Шрифт чата: " + opt.label)
      ));

      const guiOpts = [60, 80, 100, 120, 140, 160].map((v) => ({ value: v, label: v + "%" }));
      frag.appendChild(makeStepperRow(
        "Масштаб интерфейса",
        "Размер полосок здоровья, маны и меню",
        guiOpts,
        findClosestIndex(guiOpts, s.gui),
        (opt) => applyIniSetting("MOBILE", "gui", opt.value, "Интерфейс: " + opt.label)
      ));

      const btnOpts = [60, 80, 100, 120, 140].map((v) => ({ value: v, label: v + "%" }));
      frag.appendChild(makeStepperRow(
        "Размер сенсорных кнопок",
        "Крупность экранных элементов управления",
        btnOpts,
        findClosestIndex(btnOpts, s.buttons),
        (opt) => applyIniSetting("MOBILE", "buttons", opt.value, "Кнопки: " + opt.label)
      ));

      const opaOpts = [30, 50, 75, 100].map((v) => ({ value: v, label: v + "%" }));
      frag.appendChild(makeStepperRow(
        "Непрозрачность кнопок",
        "Видимость сенсорных кнопок на экране",
        opaOpts,
        findClosestIndex(opaOpts, s.opacity),
        (opt) => applyIniSetting("MOBILE", "opacity", opt.value, "Прозрачность: " + opt.label)
      ));

      const sensOpts = [60, 80, 100, 120, 140, 160, 180].map((v) => ({ value: v, label: v + "%" }));
      frag.appendChild(makeStepperRow(
        "Чувствительность камеры",
        "Скорость поворота обзора пальцем",
        sensOpts,
        findClosestIndex(sensOpts, s.sensitivity),
        (opt) => applyIniSetting("MOBILE", "sensitivity", opt.value, "Чувствительность: " + opt.label)
      ));

      frag.appendChild(makeToggleRow("Кнопки стрейфа", "Отдельные кнопки шага влево и вправо", !!s.strafe, () =>
        applyIniSetting("MOBILE", "strafe", s.strafe ? 0 : 1, "Кнопки стрейфа обновлены")
      ));
      frag.appendChild(makeToggleRow("Автоприцел в бою", "Автоматический захват ближайшей цели", !!s.autolock, () =>
        applyIniSetting("MOBILE", "autolock", s.autolock ? 0 : 1, "Автоприцел обновлён")
      ));
      frag.appendChild(makeToggleRow("Виброотклик", "Лёгкая вибрация при ударах и нажатиях", !!s.vibration, () =>
        applyIniSetting("MOBILE", "vibration", s.vibration ? 0 : 1, "Вибрация обновлена")
      ));
    } else if (state.activeTab === "audio") {
      frag.appendChild(makeSectionLabel("ЗВУК И МУЗЫКА В ИГРЕ"));

      frag.appendChild(makeToggleRow("Звуки и озвучка", "Эффекты окружения, боёв и голоса NPC", !!s.soundEnabled, () =>
        applyIniSetting("SOUND", "soundEnabled", s.soundEnabled ? 0 : 1, "Звуки игры обновлены")
      ));

      const volOpts = [0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 100].map((v) => ({ value: v, label: v + "%" }));
      frag.appendChild(makeStepperRow(
        "Громкость звуков",
        "Уровень эффектов и диалогов",
        volOpts,
        findClosestIndex(volOpts, s.soundVolume),
        (opt) => applyIniSetting("SOUND", "soundVolume", (opt.value / 100).toFixed(2), "Громкость звуков: " + opt.label)
      ));

      frag.appendChild(makeToggleRow("Игровая музыка", "Оригинальный саундтрек Хориниса", !!s.musicEnabled, () =>
        applyIniSetting("SOUND", "musicEnabled", s.musicEnabled ? 0 : 1, "Музыка обновлена")
      ));

      frag.appendChild(makeStepperRow(
        "Громкость музыки",
        "Уровень фоновой музыки в игре",
        volOpts,
        findClosestIndex(volOpts, s.musicVolume),
        (opt) => applyIniSetting("SOUND", "musicVolume", (opt.value / 100).toFixed(2), "Громкость музыки: " + opt.label)
      ));
    } else if (state.activeTab === "system") {
      frag.appendChild(makeSectionLabel("ХРАНИЛИЩЕ И ОБОРУДОВАНИЕ"));

      // Папка Gothic II
      const folderRow = document.createElement("div");
      folderRow.className = "setting-row";
      const fInfo = document.createElement("div");
      fInfo.className = "setting-info";
      fInfo.innerHTML = `<span class="setting-label">Папка Gothic II</span><span class="setting-sub"></span>`;
      fInfo.querySelector(".setting-sub").textContent = s.folderPath || "Не выбрана";
      const fBtn = document.createElement("button");
      fBtn.type = "button";
      fBtn.className = "action-btn";
      fBtn.textContent = "ИЗМЕНИТЬ";
      fBtn.addEventListener("click", openFolderPicker);
      folderRow.appendChild(fInfo);
      folderRow.appendChild(fBtn);
      frag.appendChild(folderRow);

      // Драйвер GPU
      const gpuRow = document.createElement("div");
      gpuRow.className = "setting-row";
      const gInfo = document.createElement("div");
      gInfo.className = "setting-info";
      gInfo.innerHTML = `<span class="setting-label">Драйвер GPU</span><span class="setting-sub"></span>`;
      gInfo.querySelector(".setting-sub").textContent = s.gpuDriverTitle || "Драйвер телефона";
      const gBtn = document.createElement("button");
      gBtn.type = "button";
      gBtn.className = "action-btn";
      gBtn.textContent = "ВЫБРАТЬ";
      gBtn.addEventListener("click", () => {
        if (bridge && typeof bridge.openGpuDriver === "function") {
          try { bridge.openGpuDriver(); } catch (_) {}
        }
      });
      gpuRow.appendChild(gInfo);
      gpuRow.appendChild(gBtn);
      frag.appendChild(gpuRow);

      frag.appendChild(makeSectionLabel("СЕРВЕР И РАЗРАБОТКА"));

      // Адрес сервера
      const srvRow = document.createElement("div");
      srvRow.className = "setting-row";
      const srvInfo = document.createElement("div");
      srvInfo.className = "setting-info";
      srvInfo.innerHTML = `<span class="setting-label">Адрес сервера</span><span class="setting-sub">IP:порт для подключения</span>`;
      const srvEdit = document.createElement("div");
      srvEdit.className = "server-edit-row";
      const srvInput = document.createElement("input");
      srvInput.type = "text";
      srvInput.className = "server-input";
      srvInput.value = s.server || "127.0.0.1:7777";
      srvInput.autocomplete = "off";
      srvInput.spellcheck = false;
      const srvSave = document.createElement("button");
      srvSave.type = "button";
      srvSave.className = "action-btn";
      srvSave.textContent = "СОХРАНИТЬ";
      srvSave.addEventListener("click", () => {
        const val = srvInput.value.trim();
        if (!val) return;
        if (bridge && typeof bridge.saveServer === "function") {
          try {
            const res = bridge.saveServer(val);
            if (res) state.settings = JSON.parse(res);
          } catch (_) {}
        } else {
          state.settings.server = val;
        }
        showSettingsToast("Адрес сервера сохранён");
        triggerStatusRefresh();
      });
      srvEdit.appendChild(srvInput);
      srvEdit.appendChild(srvSave);
      srvRow.appendChild(srvInfo);
      srvRow.appendChild(srvEdit);
      frag.appendChild(srvRow);

      // Моды
      const modRow = document.createElement("div");
      modRow.className = "setting-row";
      const mInfo = document.createElement("div");
      mInfo.className = "setting-info";
      mInfo.innerHTML = `<span class="setting-label">Моды (coop.zip)</span><span class="setting-sub">Обновление встроенного модуля</span>`;
      const mBtn = document.createElement("button");
      mBtn.type = "button";
      mBtn.className = "action-btn";
      mBtn.textContent = "ОТКРЫТЬ";
      mBtn.addEventListener("click", () => {
        if (bridge && typeof bridge.openMods === "function") {
          try { bridge.openMods(); } catch (_) {}
        }
      });
      modRow.appendChild(mInfo);
      modRow.appendChild(mBtn);
      frag.appendChild(modRow);
    }

    el.settingsBody.innerHTML = "";
    el.settingsBody.appendChild(frag);
  }

  function openSettingsModal() {
    loadSettingsFromBridge();
    state.settingsOpen = true;
    renderSettingsBody();
    el.settingsModal.hidden = false;
    requestAnimationFrame(() => el.settingsModal.classList.add("is-open"));
  }

  function closeSettingsModal() {
    state.settingsOpen = false;
    el.settingsModal.classList.remove("is-open");
    setTimeout(() => {
      if (!state.settingsOpen) el.settingsModal.hidden = true;
    }, 220);
  }

  function triggerStatusRefresh() {
    el.refreshBtn.classList.add("is-spinning");
    if (bridge && typeof bridge.refreshStatus === "function") {
      try { bridge.refreshStatus(); } catch (_) {}
    }
    setTimeout(() => el.refreshBtn.classList.remove("is-spinning"), 1800);
  }

  /* ── API для Android WebView (LauncherActivity.java) ── */
  window.RatherUI = {
    applyInit(jsonStr) {
      try {
        const d = typeof jsonStr === "string" ? JSON.parse(jsonStr) : jsonStr;
        if (!d) return;
        if (d.clientVersion) state.clientVersion = String(d.clientVersion);
        if (typeof d.folderReady === "boolean") state.folderReady = d.folderReady;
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

    applySettings(jsonStr) {
      try {
        const d = typeof jsonStr === "string" ? JSON.parse(jsonStr) : jsonStr;
        if (!d) return;
        state.settings = d;
        if (state.settingsOpen) renderSettingsBody();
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
  el.settingsBtn.addEventListener("click", openSettingsModal);
  el.settingsCloseBtn.addEventListener("click", closeSettingsModal);
  el.settingsDoneBtn.addEventListener("click", closeSettingsModal);
  el.settingsBackdrop.addEventListener("click", closeSettingsModal);

  el.settingsTabs.forEach((tabBtn) => {
    tabBtn.addEventListener("click", () => {
      const tab = tabBtn.getAttribute("data-tab") || "graphics";
      state.activeTab = tab;
      el.settingsTabs.forEach((b) => {
        const active = b === tabBtn;
        b.classList.toggle("is-active", active);
        b.setAttribute("aria-selected", active ? "true" : "false");
      });
      renderSettingsBody();
    });
  });

  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape" && state.settingsOpen) closeSettingsModal();
  });

  el.refreshBtn.addEventListener("click", triggerStatusRefresh);
  el.offlineRetryBtn.addEventListener("click", triggerStatusRefresh);

  el.playBtn.addEventListener("click", () => {
    if (el.playBtn.disabled || el.playBtn.hidden) return;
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

  /* ── Загрузка -> интро -> выбор папки или главное меню ── */
  async function boot() {
    if (bridge && typeof bridge.getInitialState === "function") {
      try { window.RatherUI.applyInit(bridge.getInitialState()); } catch (_) {}
    } else {
      el.nickInput.value = state.nick;
      renderState();
    }

    await Promise.all([
      preloadImage(LOGO_SRC),
      waitFonts(1100),
    ]);

    startAshParticles();

    // 1. Появление логотипа на тёмном экране
    await new Promise((r) => setTimeout(r, 120));
    el.introLogo.classList.add("is-visible");

    // 2. Пауза показа логотипа
    await new Promise((r) => setTimeout(r, 950));

    // 3. Плавное исчезновение логотипа
    el.introLogo.classList.add("is-fading");
    await new Promise((r) => setTimeout(r, 540));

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
