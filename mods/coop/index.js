// Rather RP v3 — Оптимизированный клиентский мод (событийный инвентарь, серверное время/погода, NPC, анимации, смерть)
"use strict";

const { Avatars } = require("./lib/avatars.js");
const { HostSync, GuestSync } = require("./lib/npcsync.js");
const Visual = require("./lib/visual.js");
const { Version, round } = require("./lib/protocol.js");

const GOLD_INSTANCE = "ITMI_GOLD";
const TICK_SEND_MS = 50;       // 20 Гц позиция + анимации
const NPC_SEND_MS  = 100;      // 10 Гц синхронизация NPC (если мы NPC-хост)
const INV_FALLBACK_MS = 60000; // редкая фоновая сверка (основная — событийная при изменении золота)
const CONNECT_TIMEOUT_MS = 8000;

let clock = 0;
let peer = null;
let myId = null;
let connected = false;
let isNpcHost = false;
let lastPosSent = 0;
let lastNpcSent = 0;
let lastInvFallback = 0;
let lastKnownGold = null;
let connectTimeout = null;
let deathSent = false;
let trackedItems = new Set([GOLD_INSTANCE]);

const visualTracker = new Visual.Tracker();
const playersInfo = new Map();

const env = {
  net,
  player,
  npcs,
  worldName: () => (world && world.name ? world.name() : null),
  now: () => clock,
  print: (text) => { try { screen.print(text); } catch (_) {} },
  takeShots: () => (world && world.takeShots ? world.takeShots() : []),
  shoot: (...shot) => { try { world.shoot(...shot); } catch (_) {} },
  log: (level, text) => (console[level] ?? console.log)("[RatherRP] " + text),
  avatarInstance: (inst) => inst || "PC_HERO",
};

const avatars = new Avatars(env);
const hostSync = new HostSync(env);
const guestSync = new GuestSync(env);

function chatPush(text, color) {
  try {
    if (typeof ui !== "undefined" && typeof ui.chatPush === "function") {
      ui.chatPush(String(text), color || "#d8e0dc");
      return;
    }
  } catch (_) {}
  try { screen.print(String(text)); } catch (_) {}
}

function sendMsg(obj) {
  if (peer === null) return false;
  try { return net.send(peer, JSON.stringify(obj)); } catch (_) { return false; }
}

function getServerAddress() {
  const raw = storage.get("rather_server", storage.get("server_ip", "127.0.0.1:7777"));
  const str = String(raw || "127.0.0.1:7777").trim();
  const idx = str.lastIndexOf(":");
  if (idx > 0) return { host: str.slice(0, idx), port: Number(str.slice(idx + 1)) || 7777 };
  return { host: str, port: 7777 };
}

function getNickname() {
  const n = storage.get("rather_nick", storage.get("name", "Player"));
  return String(n || "Player").trim().slice(0, 32) || "Player";
}

function applyWorldEnv(envMsg) {
  if (!envMsg) return;
  try {
    if (world && typeof world.setTime === "function" && Number.isFinite(envMsg.hour)) {
      world.setTime(envMsg.hour, envMsg.minute || 0);
    }
  } catch (_) {}
  try {
    if (typeof debug !== "undefined" && typeof debug.rain === "function" && envMsg.rain !== undefined) {
      debug.rain(envMsg.rain ? 1 : 0);
    }
  } catch (_) {}
}

function applyInventorySync(msg) {
  if (!player || !player.valid) return;
  const serverMap = new Map();
  if (Array.isArray(msg.items)) {
    for (const it of msg.items) {
      if (!it || !it.instance) continue;
      const inst = String(it.instance).toUpperCase();
      serverMap.set(inst, Math.max(0, Math.trunc(Number(it.count) || 0)));
      trackedItems.add(inst);
    }
  }
  if (Number.isFinite(msg.gold)) {
    serverMap.set(GOLD_INSTANCE, Math.max(0, Math.trunc(msg.gold)));
    trackedItems.add(GOLD_INSTANCE);
  }

  for (const inst of trackedItems) {
    const target = serverMap.get(inst) || 0;
    const current = player.itemCount(inst) || 0;
    if (current < target) player.addItem(inst, target - current);
    else if (current > target) player.removeItem(inst, current - target);
  }

  lastKnownGold = player.itemCount(GOLD_INSTANCE) || 0;

  try {
    if (typeof msg.armor === "string") player.setArmor(msg.armor);
    if (typeof msg.melee_weapon === "string" || typeof msg.ranged_weapon === "string") {
      player.setEquipment(msg.melee_weapon || "", msg.ranged_weapon || "");
    }
  } catch (_) {}
}

const TALENT_IDS = {
  "1h": 1, "2h": 2, "bow": 3, "cbow": 4,
  "picklock": 5, "magic_circle": 7, "sneak": 8,
  "acrobatics": 11, "pickpocket": 12, "smithing": 13,
  "runes": 14, "alchemy": 15, "trophies": 16,
};

function applySkills(skills) {
  if (!skills || typeof debug === "undefined" || typeof debug.call !== "function") return;
  for (const [key, sk] of Object.entries(skills)) {
    const tid = TALENT_IDS[key];
    if (!tid || !sk) continue;
    try {
      if (Number.isFinite(sk.level)) debug.call("Npc_SetTalentSkill", [player, tid, sk.level]);
      if (Number.isFinite(sk.value)) debug.call("Npc_SetTalentValue", [player, tid, sk.value]);
    } catch (_) {}
  }
}

function applyProfileStats(profile) {
  if (!player || !player.valid || !profile) return;
  try {
    if (typeof debug !== "undefined" && typeof debug.call === "function") {
      const setAttr = (attrId, target, current) => {
        if (Number.isFinite(target) && Number.isFinite(current) && target !== current) {
          debug.call("Npc_ChangeAttribute", [player, attrId, target - current]);
        }
      };
      setAttr(1, profile.max_hp, player.maxHealth);
      setAttr(3, profile.max_mana, player.maxMana);
      setAttr(4, profile.strength, player.strength);
      setAttr(5, profile.dexterity, player.dexterity);
    }
  } catch (_) {}

  try {
    if (Number.isFinite(profile.hp) && profile.hp > 0) player.setHealth(profile.hp);
    if (Number.isFinite(profile.mana)) player.setMana(profile.mana);
  } catch (_) {}

  applySkills(profile.skills);
}

function connectToServer() {
  if (peer !== null) return;
  const { host, port } = getServerAddress();
  env.log("info", `Подключение к ${host}:${port}...`);
  peer = net.connect(host, port);

  if (connectTimeout) clearTimeout(connectTimeout);
  connectTimeout = setTimeout(() => {
    if (!connected && typeof ui !== "undefined" && typeof ui.kick === "function") {
      ui.kick("Сервер Rather RP недоступен или нет подключения к интернету.");
    }
  }, CONNECT_TIMEOUT_MS);
}

events.on("net:connect", (e) => {
  if (e.peer !== peer) return;
  connected = true;
  if (connectTimeout) { clearTimeout(connectTimeout); connectTimeout = null; }
  sendMsg({
    t: "hello",
    v: Version,
    name: getNickname(),
    instance: (player && player.valid && player.instance) ? player.instance : "PC_HERO",
  });
  chatPush("Подключено, нажмите на чат чтобы открыть!", "#9fb8a8");
});

events.on("net:error", (e) => {
  if (e.peer !== peer) return;
  peer = null;
  connected = false;
  if (connectTimeout) { clearTimeout(connectTimeout); connectTimeout = null; }
  if (typeof ui !== "undefined" && typeof ui.kick === "function") {
    ui.kick("Не удалось подключиться к серверу Rather RP. Проверьте интернет или статус сервера.");
  }
});

events.on("net:disconnect", (e) => {
  if (e.peer !== peer) return;
  peer = null;
  connected = false;
  isNpcHost = false;
  avatars.clear();
  guestSync.clear();
  hostSync.reset();
  if (typeof ui !== "undefined" && typeof ui.kick === "function") {
    ui.kick("Соединение с сервером Rather RP потеряно.");
  }
});

events.on("net:message", (e) => {
  if (e.peer !== peer) return;
  let msg;
  try { msg = JSON.parse(e.data); } catch (_) { return; }
  if (!msg || typeof msg.t !== "string") return;

  switch (msg.t) {
    case "welcome": {
      myId = msg.id;
      playersInfo.clear();
      if (Array.isArray(msg.players)) {
        for (const p of msg.players) playersInfo.set(p.id, p);
      }
      if (msg.world_env) applyWorldEnv(msg.world_env);
      if (msg.profile) {
        const pr = msg.profile;
        const curWorld = env.worldName();
        if (pr.world && curWorld && pr.world.toUpperCase() !== curWorld.toUpperCase()) {
          try { world.changeLevel(pr.world, ""); } catch (_) {}
        }
        if (player && player.valid && Number.isFinite(pr.x)) {
          player.setPosition(pr.x, pr.y, pr.z);
          if (Number.isFinite(pr.rot)) player.setRotation(pr.rot);
        }
        applyProfileStats(pr);
      }
      break;
    }

    case "world_env":
      applyWorldEnv(msg);
      break;

    case "inv_sync":
      applyInventorySync(msg);
      break;

    case "skills_sync":
      applySkills(msg.skills);
      break;

    case "tp":
      if (player && player.valid && Number.isFinite(msg.x)) {
        player.setPosition(msg.x, msg.y, msg.z);
        if (Number.isFinite(msg.rot)) player.setRotation(msg.rot);
      }
      break;

    case "respawn":
      deathSent = false;
      if (player && player.valid) {
        const curWorld = env.worldName();
        if (msg.world && curWorld && msg.world.toUpperCase() !== curWorld.toUpperCase()) {
          try { world.changeLevel(msg.world, ""); } catch (_) {}
        }
        player.setHealth(msg.hp || msg.max_hp || 40);
        if (Number.isFinite(msg.mana)) player.setMana(msg.mana);
        player.setPosition(msg.x, msg.y, msg.z);
        if (Number.isFinite(msg.rot)) player.setRotation(msg.rot);
        try {
          if (msg.armor) player.setArmor(msg.armor);
          player.setEquipment(msg.melee_weapon || "", msg.ranged_weapon || "");
        } catch (_) {}
      }
      break;

    case "join":
      playersInfo.set(msg.id, { name: msg.name, instance: msg.instance, admin_level: msg.admin_level || 0 });
      break;

    case "leave":
      playersInfo.delete(msg.id);
      avatars.remove(msg.id);
      break;

    case "p": {
      if (msg.id === myId) break;
      const info = playersInfo.get(msg.id) || { name: msg.name || ("Player#" + msg.id), instance: "PC_HERO" };
      if (msg.name) info.name = msg.name;
      avatars.update(msg.id, info, msg);
      break;
    }

    case "npc_role":
      isNpcHost = !!msg.host;
      if (isNpcHost) {
        guestSync.clear();
        hostSync.reset();
        hostSync.addPeer(peer);
      } else {
        hostSync.removePeer(peer);
      }
      break;

    case "n":
      if (!isNpcHost) guestSync.onNpcs(msg, clock);
      break;

    case "spawn":
      if (!isNpcHost) guestSync.onSpawn(msg);
      break;

    case "need":
      if (isNpcHost && Array.isArray(msg.ids)) {
        const out = hostSync.onNeed(msg.ids);
        if (out) sendMsg(out);
      }
      break;

    case "hit":
      if (isNpcHost) {
        const npc = npcs.byId(msg.id);
        if (npc && npc.valid) {
          if (msg.f === 1 && typeof npc.finish === "function") npc.finish();
          else if (Number.isFinite(msg.d)) npc.heal(-msg.d);
        }
      }
      break;

    case "hurt":
      if (player && player.valid && Number.isFinite(msg.d)) player.heal(-msg.d);
      break;

    case "shot":
      if (Array.isArray(msg.s) && msg.s.length === 7) env.shoot(...msg.s);
      break;

    case "chat":
      chatPush(msg.text, msg.color);
      break;

    case "kick":
      if (typeof ui !== "undefined" && typeof ui.kick === "function") {
        ui.kick(msg.reason || "Вы были отключены от сервера.");
      }
      break;
  }
});

events.on("player:death", () => {
  if (!connected || deathSent) return;
  deathSent = true;
  sendMsg({ t: "death" });
});

events.on("chat:send", (text) => {
  if (!connected || !text) return;
  sendMsg({ t: "chat", text: String(text) });
});

events.on("world:change", () => {
  avatars.forget();
  guestSync.forget();
  hostSync.reset();
});

events.on("tick", ({ dt, time }) => {
  clock = time;
  if (!connected || !player || !player.valid) return;

  if ((player.dead || player.health <= 0) && !deathSent) {
    deathSent = true;
    sendMsg({ t: "death" });
  } else if (!player.dead && player.health > 0 && deathSent) {
    deathSent = false;
  }

  avatars.tick(dt, (targetId, damage) => {
    if (isNpcHost && damage > 0) sendMsg({ t: "hurt", target: targetId, d: round(damage) });
  });

  if (typeof ui !== "undefined" && typeof ui.setNametags === "function") {
    const tags = [];
    for (const [id, av] of avatars.list) {
      if (av.npc && av.npc.valid) {
        tags.push(`${(av.info.name || "").replace(/[|\n]/g, " ")}|${av.follow.x}|${av.follow.y + 115}|${av.follow.z}`);
      }
    }
    try { ui.setNametags(tags.join("\n")); } catch (_) {}
  }

  if (time - lastPosSent >= TICK_SEND_MS) {
    lastPosSent = time;
    const look = visualTracker.next(
      player.animation() || [],
      player.weaponState || 0,
      player.weaponItem || "",
      player.overlays || [],
      player.armor || "",
      player.rangedItem || "",
      time
    );
    sendMsg({
      t: "p",
      w: env.worldName() || "",
      x: round(player.x),
      y: round(player.y),
      z: round(player.z),
      a: round(player.rotation),
      hp: player.health,
      mp: player.mana,
      unc: player.unconscious ? 1 : 0,
      ...(look || {}),
    });

    const shots = env.takeShots();
    for (const s of shots) {
      sendMsg({ t: "shot", s: [s[0], round(s[1]), round(s[2]), round(s[3]), round(s[4]), round(s[5]), round(s[6])] });
    }

    // Событийная сверка золота: шлём пакет ТОЛЬКО если золото реально изменилось (или раз в 60с для страховки)
    const curGold = player.itemCount(GOLD_INSTANCE) || 0;
    if (lastKnownGold !== null && (curGold !== lastKnownGold || time - lastInvFallback >= INV_FALLBACK_MS)) {
      lastKnownGold = curGold;
      lastInvFallback = time;
      sendMsg({ t: "inv_report", gold: curGold });
    }
  }

  if (time - lastNpcSent >= NPC_SEND_MS) {
    lastNpcSent = time;
    if (isNpcHost) {
      const centers = [{ x: player.x, y: player.y, z: player.z }, ...avatars.positions()];
      hostSync.tick(time, centers, (_p, msg) => sendMsg(msg));
    } else {
      guestSync.tick(dt, time, (msg) => sendMsg(msg));
    }
  }
});

events.on("shutdown", () => {
  if (connectTimeout) clearTimeout(connectTimeout);
  try { net.close(); } catch (_) {}
});

events.on("ready", () => {
  setTimeout(connectToServer, 800);
});
