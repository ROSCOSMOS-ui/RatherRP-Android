// Rather RP v5 — Клиентский мод (полная серверная синхронизация инвентаря, выброс из инвентаря, подбор, сюжет/квесты, 3D-ники, анимации, белый чат)
"use strict";

const { Avatars } = require("./lib/avatars.js");
const { HostSync, ClientSync } = require("./lib/npcsync.js");
const Visual = require("./lib/visual.js");
const { Version, round } = require("./lib/protocol.js");

const GOLD_INSTANCE = "ITMI_GOLD";
const TICK_SEND_MS = 50;
const NPC_SEND_MS = 100;
const INV_POLL_MS = 350;
const STORY_POLL_MS = 2000;
const CONNECT_TIMEOUT_MS = 10000;

let clock = 0;
let peer = null;
let myId = null;
let connected = false;
let isNpcHost = false;
let lastPosSent = 0;
let lastNpcSent = 0;
let lastInvPoll = 0;
let lastStoryPoll = 0;
let connectTimeout = null;
let deathSent = false;
let connectStarted = false;
let invSyncedOnce = false;
let suppressInvUntil = 0;

let lastInvMap = new Map();
let lastNearbyCounts = new Map();
let storySymbols = null;
let lastStoryMap = new Map();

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
const clientSync = new ClientSync(env);

function chatPush(text) {
  try {
    if (typeof ui !== "undefined" && typeof ui.chatPush === "function") {
      ui.chatPush(String(text));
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
  const n = storage.get("rather_nick", storage.get("nick", storage.get("name", "Player")));
  return String(n || "Player").trim().slice(0, 28) || "Player";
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

function snapshotPlayerInventory() {
  const map = new Map();
  if (!player || !player.valid) return map;
  if (typeof player.inventory === "function") {
    try {
      const list = player.inventory() || [];
      for (const it of list) {
        if (!it || !it.instance) continue;
        const inst = String(it.instance).toUpperCase();
        const cnt = Math.max(0, Math.trunc(Number(it.count) || 0));
        if (cnt > 0) map.set(inst, (map.get(inst) || 0) + cnt);
      }
      return map;
    } catch (_) {}
  }
  const g = player.itemCount(GOLD_INSTANCE) || 0;
  if (g > 0) map.set(GOLD_INSTANCE, g);
  return map;
}

function snapshotNearbyGround() {
  const map = new Map();
  if (typeof items === "undefined" || typeof items.nearby !== "function") return map;
  try {
    const list = items.nearby(420) || [];
    for (const it of list) {
      if (!it || !it.instance) continue;
      const inst = String(it.instance).toUpperCase();
      map.set(inst, (map.get(inst) || 0) + (Math.trunc(Number(it.count) || 1)));
    }
  } catch (_) {}
  return map;
}

function applyInventorySync(msg) {
  if (!player || !player.valid) return;
  suppressInvUntil = clock + 450;

  const serverMap = new Map();
  if (Array.isArray(msg.items)) {
    for (const it of msg.items) {
      if (!it || !it.instance) continue;
      const inst = String(it.instance).toUpperCase();
      const cnt = Math.max(0, Math.trunc(Number(it.count) || 0));
      if (cnt > 0) serverMap.set(inst, cnt);
    }
  }
  if (Number.isFinite(msg.gold)) {
    const g = Math.max(0, Math.trunc(msg.gold));
    if (g > 0) serverMap.set(GOLD_INSTANCE, g);
    else serverMap.delete(GOLD_INSTANCE);
  }

  const curMap = snapshotPlayerInventory();
  const allKeys = new Set([...curMap.keys(), ...serverMap.keys()]);
  for (const inst of allKeys) {
    const target = serverMap.get(inst) || 0;
    const current = curMap.get(inst) || 0;
    if (current < target) player.addItem(inst, target - current);
    else if (current > target) player.removeItem(inst, current - target);
  }

  try {
    if (typeof msg.armor === "string" && msg.armor) player.setArmor(msg.armor);
    if (typeof msg.melee_weapon === "string" || typeof msg.ranged_weapon === "string") {
      player.setEquipment(msg.melee_weapon || "", msg.ranged_weapon || "");
    }
  } catch (_) {}

  lastInvMap = snapshotPlayerInventory();
  lastNearbyCounts = snapshotNearbyGround();
  invSyncedOnce = true;
}

function applyWorldStory(storyObjOrArr) {
  if (!storyObjOrArr || typeof debug === "undefined" || typeof debug.setSymbol !== "function") return;
  const entries = Array.isArray(storyObjOrArr)
    ? storyObjOrArr.map((u) => [u.key, u.value])
    : Object.entries(storyObjOrArr);
  for (const [key, val] of entries) {
    if (!key || !Number.isFinite(Number(val))) continue;
    try {
      debug.setSymbol(key, Math.trunc(Number(val)));
      lastStoryMap.set(key, Math.trunc(Number(val)));
    } catch (_) {}
  }
}

function discoverStorySymbols() {
  if (storySymbols !== null) return;
  storySymbols = ["KAPITEL"];
  if (typeof debug === "undefined" || typeof debug.symbols !== "function") return;
  try {
    const found = debug.symbols("MIS_", 250) || [];
    for (const row of found) {
      const name = Array.isArray(row) ? row[0] : (row && row.name ? row.name : String(row));
      if (name && name.startsWith("MIS_")) storySymbols.push(name);
    }
  } catch (_) {}
  for (const sym of storySymbols) {
    try {
      const v = debug.symbol(sym);
      if (Number.isFinite(Number(v))) lastStoryMap.set(sym, Math.trunc(Number(v)));
    } catch (_) {}
  }
}

function pollStoryProgress() {
  if (typeof debug === "undefined" || typeof debug.symbol !== "function") return;
  discoverStorySymbols();
  const updates = [];
  for (const sym of storySymbols) {
    try {
      const v = debug.symbol(sym);
      const n = Math.trunc(Number(v));
      if (!Number.isFinite(n)) continue;
      const prev = lastStoryMap.has(sym) ? lastStoryMap.get(sym) : 0;
      if (n > prev) {
        lastStoryMap.set(sym, n);
        updates.push({ key: sym, value: n });
      }
    } catch (_) {}
  }
  if (updates.length > 0) {
    sendMsg({ t: "story_update", updates });
  }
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
  if (peer !== null || connectStarted) return;
  connectStarted = true;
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
  chatPush("Подключено, нажмите на чат чтобы открыть!");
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
  invSyncedOnce = false;
  avatars.clear();
  clientSync.clear();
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
      discoverStorySymbols();
      if (msg.world_story) applyWorldStory(msg.world_story);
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

    case "story_sync":
      if (Array.isArray(msg.updates)) applyWorldStory(msg.updates);
      break;

    case "inv_sync":
      applyInventorySync(msg);
      break;

    case "ground_spawn": {
      if (!msg.instance) break;
      const inst = String(msg.instance).toUpperCase();
      const cnt = Math.max(1, Math.trunc(Number(msg.count) || 1));
      suppressInvUntil = clock + 450;
      try {
        if (msg.dropperId === myId && player && player.valid && typeof player.dropItem === "function") {
          player.addItem(inst, cnt);
          player.dropItem(inst, cnt);
          lastInvMap = snapshotPlayerInventory();
        } else {
          const av = avatars.list.get(msg.dropperId);
          if (av && av.npc && av.npc.valid && typeof av.npc.dropItem === "function") {
            av.npc.addItem(inst, cnt);
            av.npc.dropItem(inst, cnt);
          }
        }
      } catch (_) {}
      lastNearbyCounts = snapshotNearbyGround();
      break;
    }

    case "ground_remove": {
      if (!msg.instance || typeof items === "undefined" || typeof items.nearby !== "function") break;
      const inst = String(msg.instance).toUpperCase();
      try {
        const list = items.nearby(1500) || [];
        let bestIdx = -1;
        let bestCount = 0;
        let bestD2 = 450 * 450;
        for (const it of list) {
          if (!it || String(it.instance || "").toUpperCase() !== inst) continue;
          const dx = it.x - msg.x, dy = it.y - msg.y, dz = it.z - msg.z;
          const d2 = dx * dx + dy * dy + dz * dz;
          if (d2 <= bestD2) {
            bestD2 = d2;
            bestIdx = it.index;
            bestCount = Math.max(1, Math.trunc(Number(it.count) || 1));
          }
        }
        if (bestIdx >= 0) {
          suppressInvUntil = clock + 450;
          if (items.pickup(bestIdx, false)) {
            player.removeItem(inst, bestCount);
            lastInvMap = snapshotPlayerInventory();
          }
        }
      } catch (_) {}
      lastNearbyCounts = snapshotNearbyGround();
      break;
    }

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
        clientSync.clear();
        hostSync.reset();
        hostSync.addPeer(peer);
      } else {
        hostSync.removePeer(peer);
      }
      break;

    case "n":
      if (!isNpcHost) {
        clientSync.apply(msg, clock, (ids) => sendMsg({ t: "need", ids }));
      }
      break;

    case "spawn":
      if (!isNpcHost) clientSync.make(msg, clock);
      break;

    case "need":
      if (isNpcHost && Array.isArray(msg.ids)) {
        const e = hostSync.describe(msg.ids);
        if (e && e.length > 0) sendMsg({ t: "spawn", e });
      }
      break;

    case "hit":
      if (isNpcHost) {
        if (msg.f === 1) hostSync.finish(msg.id);
        else if (Number.isFinite(msg.d)) hostSync.hit(msg.id, msg.d);
      }
      break;

    case "hurt":
      if (player && player.valid && Number.isFinite(msg.d)) player.heal(-msg.d);
      break;

    case "shot":
      if (Array.isArray(msg.s) && msg.s.length === 7) env.shoot(...msg.s);
      break;

    case "play_anim":
      if (player && player.valid && typeof msg.ani === "string" && msg.ani.length > 0) {
        try {
          if (typeof debug !== "undefined" && typeof debug.call === "function") {
            debug.call("AI_PlayAni", [player, msg.ani]);
          }
        } catch (_) {}
      }
      break;

    case "chat":
      chatPush(msg.text);
      break;

    case "kick":
      if (typeof ui !== "undefined" && typeof ui.kick === "function") {
        ui.kick(msg.reason || "Вы были отключены от сервера.");
      }
      break;
  }
});

// Нативная кнопка выброса предмета из инвентаря
events.on("player:drop", (e) => {
  if (!connected || !e || !e.instance) return;
  suppressInvUntil = clock + 450;
  sendMsg({
    t: "item_drop",
    instance: String(e.instance).toUpperCase(),
    count: Math.max(1, Math.trunc(Number(e.count) || 1)),
    x: round(Number(e.x) || player.x),
    y: round(Number(e.y) || player.y),
    z: round(Number(e.z) || player.z),
  });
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
  clientSync.forget();
  hostSync.reset();
  storySymbols = null;
});

events.on("tick", ({ dt, time }) => {
  clock = time;
  if (!player || !player.valid || !env.worldName()) return;

  if (!connectStarted) connectToServer();
  if (!connected) return;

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
        const cleanName = (av.info.name || "").replace(/[|\n\r]/g, " ");
        tags.push(`${cleanName}|${av.follow.x}|${av.follow.y + 115}|${av.follow.z}`);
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
  }

  // Полная синхронизация инвентаря (подбор предметов с земли, сундуки, торговля, квесты, расходники)
  if (invSyncedOnce && time >= suppressInvUntil && time - lastInvPoll >= INV_POLL_MS) {
    lastInvPoll = time;
    const curInv = snapshotPlayerInventory();
    const curNearby = snapshotNearbyGround();
    const gained = [];
    const lost = [];
    let fromGround = false;

    const allKeys = new Set([...lastInvMap.keys(), ...curInv.keys()]);
    for (const inst of allKeys) {
      const prev = lastInvMap.get(inst) || 0;
      const nowC = curInv.get(inst) || 0;
      if (nowC > prev) {
        gained.push({ instance: inst, count: nowC - prev });
        const prevNear = lastNearbyCounts.get(inst) || 0;
        const nowNear = curNearby.get(inst) || 0;
        if (prevNear > nowNear) fromGround = true;
      } else if (nowC < prev) {
        lost.push({ instance: inst, count: prev - nowC });
      }
    }

    lastInvMap = curInv;
    lastNearbyCounts = curNearby;

    if (gained.length > 0 || lost.length > 0) {
      sendMsg({
        t: "inv_delta",
        gained,
        lost,
        fromGround,
        world: env.worldName() || "",
        pos: { x: round(player.x), y: round(player.y), z: round(player.z) },
        armor: player.armor || "",
        melee_weapon: player.weaponItem || "",
        ranged_weapon: player.rangedItem || "",
        stats: {
          level: player.level,
          xp: player.experience,
          max_hp: player.maxHealth,
          max_mana: player.maxMana,
          strength: player.strength,
          dexterity: player.dexterity,
        },
      });
    }
  }

  // Синхронизация сюжетного прогресса (KAPITEL / MIS_*)
  if (invSyncedOnce && time - lastStoryPoll >= STORY_POLL_MS) {
    lastStoryPoll = time;
    pollStoryProgress();
  }

  if (time - lastNpcSent >= NPC_SEND_MS) {
    lastNpcSent = time;
    if (isNpcHost) {
      const centers = [{ x: player.x, y: player.y, z: player.z }, ...avatars.positions()];
      hostSync.tick(time, centers, (_p, msg) => sendMsg(msg));
    } else {
      clientSync.tick(dt, time, (id, d, f) => {
        sendMsg(f ? { t: "hit", id, f: 1 } : { t: "hit", id, d: round(d) });
      });
    }
  }
});

events.on("shutdown", () => {
  if (connectTimeout) clearTimeout(connectTimeout);
  try { net.close(); } catch (_) {}
});
