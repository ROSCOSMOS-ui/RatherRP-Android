// Rather RP v12 — Клиентский мод (лут трупов, синхронизация смертей НПС/врагов, фикс AI/Лотара, heartbeat-ресинхронизация)
"use strict";

const { Avatars } = require("./lib/avatars.js");
const { HostSync, ClientSync } = require("./lib/npcsync.js");
const Visual = require("./lib/visual.js");
const { Follower } = require("./lib/smooth.js");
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
let pendingSnapshotReq = false;
let isSitting = false;
let sitAnchor = null;
let sitGraceUntil = 0;
let lastSitHold = 0;
let isSpectating = false;
let adminSkinActive = false;
let adminSkinArmor = "";
let adminSkinTempAdded = false;
let flyModeActive = false;
let lastFlyBoost = 0;
let godModeActive = false;
let lastServerActivity = 0;
let lastPingSent = 0;
let autoReconnectAttempts = 0;
let posSeq = 0;
let netRttMs = 0;
let netJitterMs = 0;
let lastSentX = 0, lastSentY = 0, lastSentZ = 0, lastSentA = 0, lastSentHp = -1;

let lastInvMap = new Map();
let storySymbols = null;
let lastStoryMap = new Map();
let knownInfosSet = new Set();

// Учет недавних нативных pickup/drop, чтобы inv_delta не дублировал их в БД
const recentPickupBudget = new Map(); // instance -> { count, until }
const spawnedGroundIds = new Set();   // server ground_items.id, заспавненные локально
const knownTakenItems = new Map();
const knownDeadNpcs = new Map();
const reportedDeadUids = new Set();
let applyingMobSync = false;    // key -> { instance, x, y, z }

const visualTracker = new Visual.Tracker();
const playersInfo = new Map();
const avatarBubbles = new Map(); // id -> { text, style, until }
let lastLocalAttackMs = 0;
let lastHurtLogMs = 0;
let lastHitAckLogMs = 0;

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
  let nativeSrv = "";
  try {
    if (typeof ui !== "undefined" && typeof ui.ratherServer === "function") {
      nativeSrv = String(ui.ratherServer() || "").trim();
    }
  } catch (_) {}
  const raw = nativeSrv || storage.get("rather_server", storage.get("server_ip", "127.0.0.1:7777"));
  const str = String(raw || "127.0.0.1:7777").trim();
  if (nativeSrv) {
    try { storage.set("rather_server", str); } catch (_) {}
  }
  const idx = str.lastIndexOf(":");
  if (idx > 0) return { host: str.slice(0, idx), port: Number(str.slice(idx + 1)) || 7777 };
  return { host: str, port: 7777 };
}

function getNickname() {
  let nativeNick = "";
  try {
    if (typeof ui !== "undefined" && typeof ui.ratherNick === "function") {
      nativeNick = String(ui.ratherNick() || "").trim();
    }
  } catch (_) {}
  const n = nativeNick || storage.get("rather_nick", storage.get("nick", storage.get("name", "Player")));
  const clean = String(n || "Player").trim().slice(0, 28) || "Player";
  if (nativeNick) {
    try { storage.set("rather_nick", clean); } catch (_) {}
  }
  return clean;
}

function notePickupBudget(inst, count) {
  const key = String(inst || "").toUpperCase();
  const cur = recentPickupBudget.get(key);
  const nextCnt = (cur && cur.until > clock ? cur.count : 0) + Math.max(1, count);
  recentPickupBudget.set(key, { count: nextCnt, until: clock + 1500 });
}

function consumePickupBudget(inst, delta) {
  const key = String(inst || "").toUpperCase();
  const cur = recentPickupBudget.get(key);
  if (!cur || cur.until <= clock) {
    recentPickupBudget.delete(key);
    return delta;
  }
  if (cur.count >= delta) {
    cur.count -= delta;
    if (cur.count <= 0) recentPickupBudget.delete(key);
    return 0;
  }
  const rem = delta - cur.count;
  recentPickupBudget.delete(key);
  return rem;
}

function spawnGroundItemNative(id, instance, count, x, y, z) {
  if (!instance || typeof items === "undefined" || typeof items.spawn !== "function") return false;
  try {
    const ok = items.spawn(Math.trunc(Number(id) || 0), String(instance).toUpperCase(), Math.max(1, Math.trunc(Number(count) || 1)), Number(x), Number(y), Number(z));
    if (ok && id > 0) spawnedGroundIds.add(Math.trunc(Number(id)));
    return ok;
  } catch (_) {
    return false;
  }
}

function removeGroundItemNative(id, instance, x, y, z) {
  if (typeof items === "undefined") return false;
  const nid = Math.trunc(Number(id) || 0);
  if (nid > 0) spawnedGroundIds.delete(nid);
  try {
    if (nid > 0 && typeof items.remove === "function") {
      if (items.remove(nid)) return true;
    }
    if (instance && typeof items.removeAt === "function" && Number.isFinite(Number(x))) {
      return items.removeAt(String(instance).toUpperCase(), Number(x), Number(y), Number(z), 250);
    }
  } catch (_) {}
  return false;
}

function removeStaticWorldItemNative(instance, x, y, z) {
  if (!instance || typeof items === "undefined" || typeof items.removeAt !== "function") return false;
  if (!Number.isFinite(Number(x))) return false;
  try {
    return items.removeAt(String(instance).toUpperCase(), Number(x), Number(y), Number(z), 180);
  } catch (_) {
    return false;
  }
}

function applyWorldSnapshot(msg) {
  // Удаляем локально заспавненные ранее серверные предметы (например при смене vw)
  if (typeof items !== "undefined" && typeof items.remove === "function") {
    for (const oldId of spawnedGroundIds) {
      try { items.remove(oldId); } catch (_) {}
    }
  }
  spawnedGroundIds.clear();
  knownTakenItems.clear();
  knownDeadNpcs.clear();
  reportedDeadUids.clear();

  if (Array.isArray(msg.taken_items)) {
    for (const ti of msg.taken_items) {
      if (!ti || !ti.instance) continue;
      if (ti.key) knownTakenItems.set(ti.key, ti);
      removeStaticWorldItemNative(ti.instance, ti.x, ti.y, ti.z);
    }
  }
  if (Array.isArray(msg.ground_items)) {
    for (const gi of msg.ground_items) {
      if (!gi || !gi.instance) continue;
      spawnGroundItemNative(gi.id, gi.instance, gi.count, gi.x, gi.y, gi.z);
    }
  }

  // Phase 2: Containers (unlocked state + contents)
  if (Array.isArray(msg.containers) && typeof world !== "undefined") {
    for (const c of msg.containers) {
      if (!c) continue;
      try {
        if (typeof world.setChestUnlocked === "function" && c.cracked) {
          world.setChestUnlocked(c.x, c.y, c.z, true);
        }
        if (typeof world.setChestContents === "function" && Array.isArray(c.items)) {
          world.setChestContents(c.x, c.y, c.z, c.items);
        }
      } catch (_) {}
    }
  }

  // Phase 2: Doors, switches, levers (mobsi states)
  if (Array.isArray(msg.mobsi) && typeof world !== "undefined" && typeof world.setMobStateAt === "function") {
    applyingMobSync = true;
    try {
      for (const m of msg.mobsi) {
        if (!m) continue;
        try { world.setMobStateAt(m.scheme || "", m.x, m.y, m.z, m.state); } catch (_) {}
      }
    } finally {
      applyingMobSync = false;
    }
  }

  // Phase 2/v12: Persistent dead NPCs ("если умер — то умер")
  knownDeadNpcs.clear();
  if (Array.isArray(msg.dead_npcs) && typeof npcs !== "undefined" && typeof npcs.killAt === "function") {
    for (const d of msg.dead_npcs) {
      if (!d || !d.instance) continue;
      if (d.key) knownDeadNpcs.set(d.key, d);
      try { npcs.killAt(d.instance, d.x, d.y, d.z, 500); } catch (_) {}
    }
  }
}

let worldEnvInitialized = false;
let lastRainState = -1;

function applyWorldEnv(envMsg) {
  if (!envMsg) return;
  try {
    if (world && Number.isFinite(envMsg.hour)) {
      const sDay = Number.isFinite(envMsg.day) ? Math.max(0, Math.trunc(envMsg.day)) : 1;
      const sHour = Math.max(0, Math.min(23, Math.trunc(envMsg.hour)));
      const sMin = Math.max(0, Math.min(59, Math.trunc(envMsg.minute || 0)));
      let needSync = !worldEnvInitialized || !!envMsg.manual;
      if (!needSync && typeof world.time === "function") {
        const cur = world.time();
        if (cur && Number.isFinite(cur.hour)) {
          const curTotal = (Math.trunc(cur.day || 0) * 1440) + (Math.trunc(cur.hour) * 60) + Math.trunc(cur.minute || 0);
          const srvTotal = (sDay * 1440) + (sHour * 60) + sMin;
          if (Math.abs(srvTotal - curTotal) >= 3) needSync = true;
        } else {
          needSync = true;
        }
      }
      if (needSync) {
        if (typeof world.syncTime === "function") {
          world.syncTime(sDay, sHour, sMin, false);
        } else if (typeof world.setTime === "function") {
          world.setTime(sHour, sMin, sDay, false);
        }
        worldEnvInitialized = true;
      }
    }
  } catch (_) {}
  try {
    if (typeof debug !== "undefined" && typeof debug.rain === "function" && envMsg.rain !== undefined) {
      const rainOn = envMsg.rain ? 1 : 0;
      if (rainOn !== lastRainState) {
        lastRainState = rainOn;
        debug.rain(rainOn);
      }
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

function applyInventorySync(msg) {
  if (!player || !player.valid) return;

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

  if (adminSkinActive && adminSkinArmor && adminSkinTempAdded) {
    serverMap.set(adminSkinArmor, Math.max(1, serverMap.get(adminSkinArmor) || 0));
  }

  const curMap = snapshotPlayerInventory();
  const allKeys = new Set([...curMap.keys(), ...serverMap.keys()]);
  for (const inst of allKeys) {
    const target = serverMap.get(inst) || 0;
    const current = curMap.get(inst) || 0;
    if (current < target) player.addItem(inst, target - current);
    else if (current > target) player.removeItem(inst, current - target);
  }

  // Нативная экипировка локального игрока (добавлена в v6 C++ API)
  try {
    if (typeof player.equipItem === "function") {
      const wantArmor = (adminSkinActive && adminSkinArmor) ? adminSkinArmor : msg.armor;
      if (typeof wantArmor === "string" && wantArmor && (player.armor || "").toUpperCase() !== wantArmor.toUpperCase()) {
        player.equipItem(wantArmor);
      }
      if (typeof msg.melee_weapon === "string" && msg.melee_weapon && (player.weaponItem || "").toUpperCase() !== msg.melee_weapon.toUpperCase()) {
        player.equipItem(msg.melee_weapon);
      }
      if (typeof msg.ranged_weapon === "string" && msg.ranged_weapon && (player.rangedItem || "").toUpperCase() !== msg.ranged_weapon.toUpperCase()) {
        player.equipItem(msg.ranged_weapon);
      }
    }
  } catch (_) {}

  lastInvMap = snapshotPlayerInventory();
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
      if (n !== prev && (sym !== "KAPITEL" || n > prev)) {
        lastStoryMap.set(sym, n);
        updates.push({ key: sym, value: n });
      }
    } catch (_) {}
  }
  if (updates.length > 0) {
    sendMsg({ t: "story_update", updates });
  }
}

function pollKnownInfos() {
  if (typeof world === "undefined" || typeof world.knownInfos !== "function") return;
  try {
    const list = world.knownInfos() || [];
    const newly = [];
    for (let i = 0; i < list.length; i++) {
      const k = String(list[i] || "");
      if (k && !knownInfosSet.has(k)) {
        knownInfosSet.add(k);
        newly.push(k);
      }
    }
    if (newly.length > 0) {
      sendMsg({ t: "known_infos_add", keys: newly });
    }
  } catch (_) {}
}

const lastQuestHashMap = new Map();
const lastPlayerStoryVars = new Map();
let playerQuestSymbols = null;

function discoverPlayerQuestSymbols() {
  if (playerQuestSymbols !== null) return;
  const set = new Set(["KAPITEL"]);
  if (typeof debug !== "undefined" && typeof debug.symbols === "function") {
    for (const pref of ["MIS_", "KNOWS_"]) {
      try {
        const found = debug.symbols(pref, 400) || [];
        for (const row of found) {
          const name = Array.isArray(row) ? row[0] : (row && row.name ? row.name : String(row));
          if (name && name.startsWith(pref)) set.add(name);
        }
      } catch (_) {}
    }
  }
  playerQuestSymbols = Array.from(set);
  for (const sym of playerQuestSymbols) {
    try {
      const v = debug.symbol(sym);
      if (Number.isFinite(Number(v))) lastPlayerStoryVars.set(sym, Math.trunc(Number(v)));
    } catch (_) {}
  }
}

function restorePlayerQuests(pr) {
  lastQuestHashMap.clear();
  if (pr && Array.isArray(pr.quests) && pr.quests.length > 0) {
    try {
      if (typeof world !== "undefined" && typeof world.setQuests === "function") {
        world.setQuests(pr.quests);
      }
    } catch (_) {}
    for (const q of pr.quests) {
      if (!q || !q.name) continue;
      const entries = Array.isArray(q.entries) ? q.entries : [];
      const h = `${q.section || 0}|${q.status || 1}|${entries.length}|${entries[entries.length - 1] || ""}`;
      lastQuestHashMap.set(String(q.name), h);
    }
  }
  discoverPlayerQuestSymbols();
  if (pr && Array.isArray(pr.story_vars) && pr.story_vars.length > 0 && typeof debug !== "undefined" && typeof debug.setSymbol === "function") {
    for (const sv of pr.story_vars) {
      if (!sv || !sv.key) continue;
      const v = Math.trunc(Number(sv.value) || 0);
      try {
        debug.setSymbol(sv.key, v);
        lastPlayerStoryVars.set(sv.key, v);
      } catch (_) {}
    }
  }
}

function pollPlayerQuests() {
  if (!connected || !invSyncedOnce) return;
  try {
    if (typeof world !== "undefined" && typeof world.quests === "function") {
      const list = world.quests() || [];
      const changed = [];
      for (let i = 0; i < list.length; i++) {
        const q = list[i];
        if (!q || !q.name) continue;
        const entries = Array.isArray(q.entries) ? q.entries : [];
        const h = `${q.section || 0}|${q.status || 1}|${entries.length}|${entries[entries.length - 1] || ""}`;
        if (lastQuestHashMap.get(q.name) !== h) {
          lastQuestHashMap.set(q.name, h);
          changed.push({
            name: q.name,
            section: q.section || 0,
            status: q.status || 1,
            entries,
          });
        }
      }
      if (changed.length > 0) {
        sendMsg({ t: "quest_sync", quests: changed });
      }
    }
  } catch (_) {}

  try {
    if (typeof debug !== "undefined" && typeof debug.symbol === "function") {
      discoverPlayerQuestSymbols();
      const updates = [];
      for (const sym of playerQuestSymbols) {
        try {
          const v = debug.symbol(sym);
          const n = Math.trunc(Number(v));
          if (!Number.isFinite(n)) continue;
          const prev = lastPlayerStoryVars.has(sym) ? lastPlayerStoryVars.get(sym) : 0;
          if (n !== prev && (sym !== "KAPITEL" || n > prev)) {
            lastPlayerStoryVars.set(sym, n);
            updates.push({ key: sym, value: n });
          }
        } catch (_) {}
      }
      if (updates.length > 0) {
        sendMsg({ t: "player_story_sync", updates });
      }
    }
  } catch (_) {}
}

const TALENT_IDS = {
  "1h": 1, "2h": 2, "bow": 3, "cbow": 4,
  "picklock": 5, "magic_circle": 7, "sneak": 8,
  "acrobatics": 11, "pickpocket": 12, "smithing": 13,
  "runes": 14, "alchemy": 15, "trophies": 16,
};

let lastProgHash = "";
let lastProgPoll = 0;
const PROG_POLL_MS = 1500;

function readProgressSnapshot() {
  if (!player || !player.valid) return null;
  let skills = {};
  try {
    if (typeof player.getSkills === "function") {
      skills = player.getSkills() || {};
    }
  } catch (_) {}
  return {
    level: Number.isFinite(player.level) ? Math.trunc(player.level) : 1,
    exp: Number.isFinite(player.experience) ? Math.trunc(player.experience) : 0,
    exp_next: Number.isFinite(player.experienceNext) ? Math.trunc(player.experienceNext) : 500,
    lp: Number.isFinite(player.learningPoints) ? Math.trunc(player.learningPoints) : 0,
    max_hp: Number.isFinite(player.maxHealth) ? Math.trunc(player.maxHealth) : 40,
    max_mana: Number.isFinite(player.maxMana) ? Math.trunc(player.maxMana) : 10,
    strength: Number.isFinite(player.strength) ? Math.trunc(player.strength) : 10,
    dexterity: Number.isFinite(player.dexterity) ? Math.trunc(player.dexterity) : 10,
    skills,
  };
}

function pollProgress(force = false) {
  if (!connected || !invSyncedOnce || !player || !player.valid) return;
  const snap = readProgressSnapshot();
  if (!snap) return;
  const hash = JSON.stringify(snap);
  if (!force && hash === lastProgHash) return;
  lastProgHash = hash;
  sendMsg({ t: "prog_sync", ...snap });
}

function applySkills(skills) {
  if (!skills || !player || !player.valid) return;
  try {
    if (typeof player.setSkills === "function") {
      player.setSkills(skills);
      return;
    }
  } catch (_) {}
  if (typeof debug === "undefined" || typeof debug.call !== "function") return;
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
    if (typeof player.setProgress === "function") {
      player.setProgress(
        Number.isFinite(profile.level) ? profile.level : player.level,
        Number.isFinite(profile.exp) ? profile.exp : player.experience,
        Number.isFinite(profile.exp_next) ? profile.exp_next : (player.experienceNext || 500),
        Number.isFinite(profile.lp) ? profile.lp : (player.learningPoints || 0)
      );
    }
  } catch (_) {}

  try {
    if (typeof player.setStats === "function") {
      player.setStats(profile.max_hp, profile.max_mana, profile.strength, profile.dexterity);
    } else if (typeof debug !== "undefined" && typeof debug.call === "function") {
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
  const snap = readProgressSnapshot();
  if (snap) lastProgHash = JSON.stringify(snap);
}

function playAniSafe(aniName) {
  if (!player || !player.valid || !aniName) return;
  try {
    if (typeof debug !== "undefined" && typeof debug.call === "function") {
      debug.call("AI_PlayAni", [player, aniName]);
    }
  } catch (_) {}
}

function startSitting() {
  if (!player || !player.valid || player.dead || player.health <= 0) return;
  isSitting = true;
  sitAnchor = { x: player.x, y: player.y, z: player.z };
  sitGraceUntil = clock + 1200;
  lastSitHold = clock + 850;
  playAniSafe("T_STAND_2_SIT");
  chatPush("{#8AB8A8}* {#C4D0CE}Вы присели. Введите {#D8C088}/sit {#C4D0CE}или начните движение, чтобы встать.");
}

function stopSitting(playStandAni, silent) {
  if (!isSitting) return;
  isSitting = false;
  sitAnchor = null;
  if (playStandAni) playAniSafe("T_SIT_2_STAND");
  if (!silent) chatPush("{#8AB8A8}* {#C4D0CE}Вы встали.");
}

function connectToServer() {
  if (peer !== null || connectStarted) return;
  connectStarted = true;
  const { host, port } = getServerAddress();
  env.log("info", `Подключение к ${host}:${port} (nick=${getNickname()})...`);
  peer = net.connect(host, port);

  if (connectTimeout) clearTimeout(connectTimeout);
  connectTimeout = setTimeout(() => {
    if (!connected) {
      try { if (peer !== null && typeof net.close === "function") net.close(peer); } catch (_) {}
      peer = null;
      connectStarted = false;
      if (typeof ui !== "undefined" && typeof ui.kick === "function") {
        ui.kick("Нет соединения", "Сервер Rather RP недоступен или нет подключения к интернету.");
      }
    }
  }, CONNECT_TIMEOUT_MS);
}

function reconnectNow() {
  env.log("info", "Переподключение к серверу Rather RP...");
  if (connectTimeout) { clearTimeout(connectTimeout); connectTimeout = null; }
  try { if (peer !== null && typeof net.close === "function") net.close(peer); } catch (_) {}
  peer = null;
  connected = false;
  connectStarted = false;
  isNpcHost = false;
  invSyncedOnce = false;
  spawnedGroundIds.clear();
  knownTakenItems.clear();
  knownDeadNpcs.clear();
  reportedDeadUids.clear();
  avatars.clear();
  clientSync.clear();
  hostSync.reset();
  connectToServer();
}

events.on("rather:reconnect", () => {
  reconnectNow();
});

events.on("net:connect", (e) => {
  if (e.peer !== peer) return;
  connected = true;
  lastServerActivity = clock;
  lastPingSent = clock;
  autoReconnectAttempts = 0;
  if (connectTimeout) { clearTimeout(connectTimeout); connectTimeout = null; }
  let appVer = "1.3.0";
  try {
    if (typeof storage !== "undefined" && typeof storage.get === "function") {
      const sv = storage.get("app_version");
      if (typeof sv === "string" && sv.trim()) appVer = sv.trim();
    }
  } catch (_) {}
  sendMsg({
    t: "hello",
    v: Version,
    appVersion: appVer,
    name: getNickname(),
    instance: (player && player.valid && player.instance) ? player.instance : "PC_HERO",
  });
  chatPush("{#8AB8A8}[Rather RP] {#EEF4F2}Подключено! Нажмите на чат, чтобы открыть.");
  env.log("info", "CONNECTED v12 nick=" + getNickname());
});

events.on("net:error", (e) => {
  if (e.peer !== peer) return;
  peer = null;
  connected = false;
  connectStarted = false;
  if (connectTimeout) { clearTimeout(connectTimeout); connectTimeout = null; }
  if (typeof ui !== "undefined" && typeof ui.kick === "function") {
    ui.kick("Нет соединения", "Не удалось подключиться к серверу Rather RP. Проверьте интернет или статус сервера.");
  }
});

events.on("net:disconnect", (e) => {
  if (e.peer !== peer) return;
  peer = null;
  connected = false;
  connectStarted = false;
  isNpcHost = false;
  invSyncedOnce = false;
  spawnedGroundIds.clear();
  knownTakenItems.clear();
  avatars.clear();
  clientSync.clear();
  hostSync.reset();
  if (typeof ui !== "undefined" && typeof ui.kick === "function") {
    ui.kick("Соединение потеряно", "Соединение с сервером Rather RP потеряно.");
  }
});

events.on("net:message", (e) => {
  if (e.peer !== peer) return;
  lastServerActivity = clock;
  let msg;
  try { msg = JSON.parse(e.data); } catch (_) { return; }
  if (!msg || typeof msg.t !== "string") return;
  if (msg.t === "srv_ping") {
    sendMsg({ t: "srv_pong", ts: msg.ts, seq: msg.seq });
    return;
  }
  if (msg.t === "pong") {
    if (Number.isFinite(msg.ts) && clock >= msg.ts) {
      const rtt = Math.max(0, Math.min(4000, clock - msg.ts));
      const prev = netRttMs || rtt;
      netRttMs = Math.round(prev * 0.72 + rtt * 0.28);
      netJitterMs = Math.round(netJitterMs * 0.75 + Math.abs(rtt - prev) * 0.25);
      Follower.netJitterMs = netJitterMs;
    }
    return;
  }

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
          pendingSnapshotReq = true;
        }
        if (player && player.valid && Number.isFinite(pr.x)) {
          player.setPosition(pr.x, pr.y, pr.z);
          if (Number.isFinite(pr.rot)) player.setRotation(pr.rot);
        }
        applyProfileStats(pr);
        knownInfosSet.clear();
        if (Array.isArray(pr.known_infos) && pr.known_infos.length > 0) {
          for (let i = 0; i < pr.known_infos.length; i++) knownInfosSet.add(String(pr.known_infos[i]));
          try {
            if (typeof world !== "undefined" && typeof world.setKnownInfos === "function") {
              world.setKnownInfos(pr.known_infos);
            }
          } catch (_) {}
        }
        restorePlayerQuests(pr);
      }
      break;
    }

    case "world_snapshot":
      env.log("info", `[WORLD_SNAP] ground=${(msg.ground_items||[]).length} taken=${(msg.taken_items||[]).length}`);
      applyWorldSnapshot(msg);
      break;

    case "world_env":
      applyWorldEnv(msg);
      break;

    case "story_sync":
      if (Array.isArray(msg.updates)) applyWorldStory(msg.updates);
      break;

    case "inv_sync":
      applyInventorySync(msg);
      break;

    case "ground_spawn":
      env.log("info", `[GROUND_SPAWN] id=${msg.id} ${msg.instance} x${msg.count} @ ${msg.x},${msg.y},${msg.z}`);
      if (msg.instance && Number.isFinite(Number(msg.x))) {
        spawnGroundItemNative(msg.id, msg.instance, msg.count, msg.x, msg.y, msg.z);
      }
      break;

    case "ground_remove":
      env.log("info", `[GROUND_REMOVE] id=${msg.id} ${msg.instance}`);
      removeGroundItemNative(msg.id, msg.instance, msg.x, msg.y, msg.z);
      break;

    case "world_item_remove":
      env.log("info", `[WORLD_ITEM_REMOVE] ${msg.instance} key=${msg.key || ""}`);
      if (msg.key) knownTakenItems.set(msg.key, msg);
      removeStaticWorldItemNative(msg.instance, msg.x, msg.y, msg.z);
      break;

    case "chest_sync":
      env.log("info", `[CHEST_SYNC] key=${msg.key || ""} items=${(msg.items||[]).length}`);
      if (typeof world !== "undefined") {
        try {
          if (msg.cracked && typeof world.setChestUnlocked === "function") {
            world.setChestUnlocked(msg.x, msg.y, msg.z, true);
          }
          if (Array.isArray(msg.items) && typeof world.setChestContents === "function") {
            world.setChestContents(msg.x, msg.y, msg.z, msg.items);
          }
        } catch (_) {}
      }
      break;

    case "chest_denied":
      env.log("info", `[CHEST_DENIED] holder=${msg.holder || "?"}`);
      if (typeof world !== "undefined" && typeof world.closeChest === "function") {
        try { world.closeChest(); } catch (_) {}
      }
      chatPush(`Сундук занят игроком ${msg.holder || "..."}`);
      break;

    case "chest_unlock_sync":
      env.log("info", `[CHEST_UNLOCK] key=${msg.key || ""}`);
      if (typeof world !== "undefined" && typeof world.setChestUnlocked === "function") {
        try { world.setChestUnlocked(msg.x, msg.y, msg.z, true); } catch (_) {}
      }
      break;

    case "mob_state_sync":
      env.log("info", `[MOB_STATE] ${msg.scheme || msg.tag || ""} -> ${msg.state}`);
      if (typeof world !== "undefined" && typeof world.setMobStateAt === "function") {
        applyingMobSync = true;
        try { world.setMobStateAt(msg.scheme || "", msg.x, msg.y, msg.z, msg.state); } catch (_) {}
        applyingMobSync = false;
      }
      break;

    case "npc_death_sync":
      env.log("info", `[NPC_DEATH_SYNC] uid=${msg.uid || 0} ${msg.instance} @ ${msg.x},${msg.y},${msg.z}`);
      if (msg.key) knownDeadNpcs.set(msg.key, msg);
      if (typeof npcs !== "undefined") {
        if (msg.uid && typeof npcs.byId === "function") {
          try {
            const targetNpc = npcs.byId(msg.uid);
            if (targetNpc && targetNpc.valid && !targetNpc.isPlayer && !targetNpc.dead) {
              targetNpc.setHealth(0);
              reportedDeadUids.add(msg.uid);
            }
          } catch (_) {}
        }
        if (typeof npcs.killAt === "function") {
          try { npcs.killAt(msg.instance, msg.x, msg.y, msg.z, 500); } catch (_) {}
        }
      }
      break;

    case "corpse_loot_sync":
      env.log("info", `[CORPSE_LOOT_SYNC] uid=${msg.uid} ${msg.instance} x${msg.count}`);
      if (typeof npcs !== "undefined" && typeof npcs.removeCorpseItem === "function" && msg.uid) {
        try { npcs.removeCorpseItem(msg.uid, msg.instance, msg.count || 1); } catch (_) {}
      }
      break;

    case "skills_sync":
      applySkills(msg.skills);
      break;

    case "prog_restore":
      applyProfileStats(msg);
      break;

    case "tp":
      if (player && player.valid && Number.isFinite(msg.x)) {
        stopSitting(false, true);
        const curWorld = env.worldName();
        if (msg.world && curWorld && msg.world.toUpperCase() !== curWorld.toUpperCase()) {
          try { world.changeLevel(msg.world, ""); } catch (_) {}
          pendingSnapshotReq = true;
        }
        player.setPosition(msg.x, msg.y, msg.z);
        if (Number.isFinite(msg.rot)) player.setRotation(msg.rot);
      }
      break;

    case "sit_toggle":
      if (isSpectating) {
        chatPush("{#E07A72}Нельзя сесть в режиме наблюдателя.");
        break;
      }
      if (isSitting) stopSitting(true, false);
      else startSitting();
      break;

    case "slap":
      if (player && player.valid) {
        stopSitting(false, true);
        const dx = Number.isFinite(msg.dx) ? msg.dx : 0;
        const dy = Number.isFinite(msg.dy) ? msg.dy : 240;
        const dz = Number.isFinite(msg.dz) ? msg.dz : 0;
        player.setPosition(player.x + dx, player.y + dy, player.z + dz);
      }
      break;

    case "admin_skin":
      if (player && player.valid) {
        const armorInst = String(msg.armor || "ITAR_DEMENTOR").toUpperCase();
        try {
          if (msg.on) {
            const hadCount = typeof player.itemCount === "function" ? (player.itemCount(armorInst) || 0) : 0;
            if (hadCount <= 0 && typeof player.addItem === "function") {
              player.addItem(armorInst, 1);
              adminSkinTempAdded = true;
            } else {
              adminSkinTempAdded = false;
            }
            adminSkinArmor = armorInst;
            adminSkinActive = true;
            if (typeof player.equipItem === "function") player.equipItem(armorInst);
          } else {
            const prev = typeof msg.prevArmor === "string" ? msg.prevArmor : "";
            const toRemove = adminSkinArmor || armorInst;
            adminSkinActive = false;
            adminSkinArmor = "";
            if (typeof player.unequipItem === "function" && toRemove) {
              try { player.unequipItem(toRemove); } catch (_) {}
            }
            if (adminSkinTempAdded && typeof player.removeItem === "function" && toRemove) {
              try { player.removeItem(toRemove, 1); } catch (_) {}
            }
            adminSkinTempAdded = false;
            if (prev && typeof player.equipItem === "function") {
              try { player.equipItem(prev); } catch (_) {}
            }
          }
        } catch (_) {}
        lastInvMap = snapshotPlayerInventory();
      }
      break;

    case "fly_mode":
      flyModeActive = !!msg.on;
      break;

    case "god_mode":
      godModeActive = !!msg.on;
      if (player && player.valid) {
        try {
          if (typeof player.setImmortal === "function") player.setImmortal(godModeActive);
        } catch (_) {}
        if (godModeActive) {
          deathSent = false;
          try {
            const maxHp = (Number.isFinite(msg.max_hp) && msg.max_hp > 0) ? msg.max_hp : (player.maxHealth || 40);
            if ((msg.revive || player.dead || player.unconscious) && typeof player.revive === "function") {
              player.revive(maxHp);
            } else if (player.maxHealth > 0) {
              player.setHealth(player.maxHealth);
            }
            if (player.maxMana > 0) player.setMana(player.maxMana);
          } catch (_) {}
        }
      }
      break;

    case "heal":
      if (player && player.valid) {
        deathSent = false;
        const targetHp = Number.isFinite(msg.hp) && msg.hp > 0 ? msg.hp : (player.maxHealth || 40);
        const targetMp = Number.isFinite(msg.mana) ? msg.mana : (player.maxMana || 10);
        try {
          if ((msg.revive || player.dead || player.unconscious) && typeof player.revive === "function") {
            player.revive(targetHp);
          } else {
            player.setHealth(targetHp);
          }
        } catch (_) {}
        try { player.setMana(targetMp); } catch (_) {}
      }
      break;

    case "spectate_start":
      if (player && player.valid) {
        stopSitting(false, true);
        isSpectating = true;
        const curWorld = env.worldName();
        if (msg.world && curWorld && msg.world.toUpperCase() !== curWorld.toUpperCase()) {
          try { world.changeLevel(msg.world, ""); } catch (_) {}
          pendingSnapshotReq = true;
        }
        if (Number.isFinite(msg.x)) {
          player.setPosition(msg.x, msg.y, msg.z);
          if (Number.isFinite(msg.rot)) player.setRotation(msg.rot);
        }
      }
      break;

    case "spectate_pos":
      if (isSpectating && player && player.valid && Number.isFinite(msg.x)) {
        player.setPosition(msg.x, msg.y, msg.z);
        if (Number.isFinite(msg.rot)) player.setRotation(msg.rot);
      }
      break;

    case "spectate_stop":
      isSpectating = false;
      if (player && player.valid && Number.isFinite(msg.x)) {
        const curWorld = env.worldName();
        if (msg.world && curWorld && msg.world.toUpperCase() !== curWorld.toUpperCase()) {
          try { world.changeLevel(msg.world, ""); } catch (_) {}
          pendingSnapshotReq = true;
        }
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
          pendingSnapshotReq = true;
        }
        const targetHp = msg.hp || msg.max_hp || player.maxHealth || 40;
        try {
          if (typeof player.revive === "function") player.revive(targetHp);
          else player.setHealth(targetHp);
        } catch (_) {}
        if (Number.isFinite(msg.mana)) player.setMana(msg.mana);
        player.setPosition(msg.x, msg.y, msg.z);
        if (Number.isFinite(msg.rot)) player.setRotation(msg.rot);
        try {
          if (godModeActive && typeof player.setImmortal === "function") player.setImmortal(true);
        } catch (_) {}
        try {
          if (typeof player.equipItem === "function") {
            if (msg.armor) player.equipItem(msg.armor);
            if (msg.melee_weapon) player.equipItem(msg.melee_weapon);
            if (msg.ranged_weapon) player.equipItem(msg.ranged_weapon);
          }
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
      if (player && player.valid && Number.isFinite(msg.d) && !godModeActive) {
        const dmg = Math.max(1, Math.trunc(msg.d));
        player.heal(-dmg);
        lastPosSent = 0; // мгновенно отправляем обновлённое HP атакующему
        if (msg.pvp && msg.fromName && (clock - lastHurtLogMs) >= 900) {
          lastHurtLogMs = clock;
          chatPush(`{#E07A72}⚔ ${msg.fromName} {#EEF4F2}нанёс вам {#E07A72}${dmg} {#EEF4F2}урона`);
        }
      }
      break;

    case "pvp_hit_ack":
      if (Number.isFinite(msg.targetId)) {
        avatars.setHp(msg.targetId, msg.hp, msg.mhp);
        if (msg.targetName && Number.isFinite(msg.d) && (clock - lastHitAckLogMs) >= 700) {
          lastHitAckLogMs = clock;
          chatPush(`{#D8C088}⚔ Попадание по ${msg.targetName}: {#E07A72}-${Math.trunc(msg.d)} HP`);
        }
      }
      break;

    case "bubble":
      if (Number.isFinite(msg.id) && typeof msg.text === "string" && msg.text.trim()) {
        const ttl = Math.max(2000, Math.min(9000, Number(msg.ttl) || 5500));
        avatarBubbles.set(msg.id, {
          text: msg.text.replace(/[|\n\r]/g, " ").trim().slice(0, 110),
          style: typeof msg.style === "string" ? msg.style : "say",
          until: clock + ttl,
        });
      }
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

    case "copy_clipboard":
      if (typeof ui !== "undefined" && typeof ui.copyToClipboard === "function" && msg.text) {
        try { ui.copyToClipboard(String(msg.text)); } catch (_) {}
      }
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
  env.log("info", `[DROP] ${e.instance} x${e.count} @ ${round(e.x)},${round(e.y)},${round(e.z)}`);
  const inst = String(e.instance).toUpperCase();
  const cnt = Math.max(1, Math.trunc(Number(e.count) || 1));
  sendMsg({
    t: "item_drop",
    instance: inst,
    count: cnt,
    x: round(Number(e.x) || player.x),
    y: round(Number(e.y) || player.y),
    z: round(Number(e.z) || player.z),
  });
});

// Нативный подбор любого предмета в мире (из Npc::takeItem)
events.on("player:pickup", (e) => {
  if (!connected || !e || !e.instance) return;
  env.log("info", `[PICKUP] netId=${e.netId||0} ${e.instance} x${e.count} @ ${round(e.ox||e.x)},${round(e.oy||e.y)},${round(e.oz||e.z)}`);
  const inst = String(e.instance).toUpperCase();
  const cnt = Math.max(1, Math.trunc(Number(e.count) || 1));
  notePickupBudget(inst, cnt);
  sendMsg({
    t: "item_pickup",
    netId: Math.trunc(Number(e.netId) || 0),
    instance: inst,
    count: cnt,
    x: round(Number(e.x) || player.x),
    y: round(Number(e.y) || player.y),
    z: round(Number(e.z) || player.z),
    ox: round(Number(e.ox) || Number(e.x) || player.x),
    oy: round(Number(e.oy) || Number(e.y) || player.y),
    oz: round(Number(e.oz) || Number(e.z) || player.z),
    world: env.worldName() || "",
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
  spawnedGroundIds.clear();
  knownTakenItems.clear();
  storySymbols = null;
  pendingSnapshotReq = true;
});

events.on("tick", ({ dt, time }) => {
  clock = time;
  if (!player || !player.valid || !env.worldName()) return;

  if (!connectStarted) connectToServer();
  if (!connected) return;

  // Heartbeat & watchdog: при тихом обрыве связи с сервером — авто-переподключение и ресинхронизация
  if (clock - lastPingSent >= 4000) {
    lastPingSent = clock;
    sendMsg({ t: "ping", ts: clock });
  }
  if (lastServerActivity > 0 && clock - lastServerActivity > 14000) {
    lastServerActivity = clock;
    if (autoReconnectAttempts < 2) {
      autoReconnectAttempts++;
      chatPush("{#E07A72}[Сеть] {#EEF4F2}Нет ответа от сервера — переподключение и ресинхронизация...");
      reconnectNow();
      return;
    } else {
      clientSync.clear();
      if (typeof ui !== "undefined" && typeof ui.kick === "function") {
        ui.kick("Соединение потеряно", "Сервер Rather RP не отвечает. Проверьте подключение и попробуйте снова.");
      }
      return;
    }
  }

  if (pendingSnapshotReq) {
    pendingSnapshotReq = false;
    sendMsg({ t: "req_world_snapshot", world: env.worldName() });
  }

  if (isSitting) {
    if (player.dead || player.health <= 0) {
      stopSitting(false, true);
    } else if (time > sitGraceUntil) {
      const moved = sitAnchor && Math.hypot(player.x - sitAnchor.x, player.z - sitAnchor.z) > 18;
      const weaponOut = (player.weaponState || 0) !== 0;
      if (moved || weaponOut) {
        stopSitting(false, true);
      } else if (time - lastSitHold >= 450) {
        lastSitHold = time;
        const anis = player.animation() || [];
        let hasSit = false;
        for (let i = 0; i < anis.length; i++) {
          const a = String(anis[i] || "").toUpperCase();
          if (a.indexOf("SIT") !== -1) { hasSit = true; break; }
        }
        if (!hasSit) playAniSafe("S_SIT");
      }
    }
  }

  if (godModeActive && !player.dead) {
    try {
      if (player.maxHealth > 0 && player.health < player.maxHealth) player.setHealth(player.maxHealth);
      if (player.maxMana > 0 && player.mana < player.maxMana) player.setMana(player.maxMana);
    } catch (_) {}
  }

  if (flyModeActive && !isSpectating && !player.dead && time - lastFlyBoost >= 320) {
    const anis = player.animation() || [];
    let isJumping = false;
    for (let i = 0; i < anis.length; i++) {
      const layer = anis[i];
      const name = String(Array.isArray(layer) ? (layer[0] || "") : (layer || "")).toUpperCase();
      if (name.indexOf("JUMP") !== -1) { isJumping = true; break; }
    }
    if (isJumping) {
      lastFlyBoost = time;
      stopSitting(false, true);
      const rad = (Number(player.rotation) || 0) * Math.PI / 180;
      const dx = Math.cos(rad) * 340;
      const dz = Math.sin(rad) * 340;
      player.setPosition(player.x + dx, player.y + 240, player.z + dz);
    }
  }

  if (!godModeActive && (player.dead || player.health <= 0) && !deathSent) {
    deathSent = true;
    sendMsg({ t: "death" });
  } else if (!player.dead && player.health > 0 && deathSent) {
    deathSent = false;
  }

  // Мгновенная отправка выстрелов/заклинаний в каждом кадре
  const shotsNow = env.takeShots();
  if (shotsNow && shotsNow.length > 0) {
    lastLocalAttackMs = time;
    for (const s of shotsNow) {
      sendMsg({ t: "shot", s: [s[0], round(s[1]), round(s[2]), round(s[3]), round(s[4]), round(s[5]), round(s[6])] });
    }
  }
  if (player.weaponState > 0) {
    lastLocalAttackMs = time;
  }

  avatars.tick(dt, (targetId, damage) => {
    if (damage <= 0) return;
    const localCombat = (player.weaponState > 0 || (time - lastLocalAttackMs) < 2400);
    if (localCombat || isNpcHost) {
      sendMsg({ t: "hurt", target: targetId, d: round(damage), pvp: localCombat ? 1 : 0 });
    }
  });

  if (typeof ui !== "undefined" && typeof ui.setNametags === "function") {
    const tags = [];
    for (const [id, av] of avatars.list) {
      if (av.npc && av.npc.valid) {
        const cleanName = (av.info.name || "").replace(/[|\n\r]/g, " ");
        const yOff = av.unc ? 130 : 205;
        const hpFrac = (Number.isFinite(av.hp) && Number.isFinite(av.mhp) && av.mhp > 0)
          ? Math.max(0, Math.min(1, av.hp / av.mhp)).toFixed(3)
          : "";
        let bText = "";
        let bStyle = "";
        const bub = avatarBubbles.get(id);
        if (bub) {
          if (time <= bub.until) {
            bText = bub.text;
            bStyle = bub.style;
          } else {
            avatarBubbles.delete(id);
          }
        }
        tags.push(`${cleanName}|${av.follow.x}|${av.follow.y + yOff}|${av.follow.z}|${hpFrac}|${bText}|${bStyle}`);
      }
    }
    try { ui.setNametags(tags.join("\n")); } catch (_) {}
  }

  const rx = round(player.x), ry = round(player.y), rz = round(player.z), ra = round(player.rotation);
  const look = visualTracker.next(
    player.animation() || [],
    player.weaponState || 0,
    player.weaponItem || "",
    player.overlays || [],
    player.armor || "",
    player.rangedItem || "",
    time
  );
  const hpChanged = (player.health !== lastSentHp);
  const moved = (Math.abs(rx - lastSentX) >= 2 || Math.abs(ry - lastSentY) >= 2 || Math.abs(rz - lastSentZ) >= 2 || Math.abs(ra - lastSentA) >= 2);
  const sendInterval = (look !== null || hpChanged) ? 25 : (moved ? TICK_SEND_MS : 200);
  if (time - lastPosSent >= sendInterval) {
    lastPosSent = time;
    lastSentX = rx; lastSentY = ry; lastSentZ = rz; lastSentA = ra; lastSentHp = player.health;
    sendMsg({
      t: "p",
      seq: ++posSeq,
      w: env.worldName() || "",
      x: rx,
      y: ry,
      z: rz,
      a: ra,
      hp: player.health,
      mp: player.mana,
      unc: player.unconscious ? 1 : 0,
      ...(look || {}),
    });
  }

  // Синхронизация прочих изменений инвентаря (зелья, еда, торговля, квесты, лут)
  if (invSyncedOnce && time - lastInvPoll >= INV_POLL_MS) {
    lastInvPoll = time;
    const curInv = snapshotPlayerInventory();
    const gained = [];
    const lost = [];

    const allKeys = new Set([...lastInvMap.keys(), ...curInv.keys()]);
    for (const inst of allKeys) {
      const prev = lastInvMap.get(inst) || 0;
      const nowC = curInv.get(inst) || 0;
      if (nowC > prev) {
        const rem = consumePickupBudget(inst, nowC - prev);
        if (rem > 0) gained.push({ instance: inst, count: rem });
      } else if (nowC < prev) {
        lost.push({ instance: inst, count: prev - nowC });
      }
    }

    lastInvMap = curInv;

    if (gained.length > 0 || lost.length > 0) {
      sendMsg({
        t: "inv_delta",
        gained,
        lost,
        world: env.worldName() || "",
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

  // Синхронизация опыта, уровня, LP, атрибутов и всех 13 навыков
  if (invSyncedOnce && time - lastProgPoll >= PROG_POLL_MS) {
    lastProgPoll = time;
    pollProgress(false);
  }

  // Синхронизация сюжетного прогресса (KAPITEL / MIS_*)
  if (invSyncedOnce && time - lastStoryPoll >= STORY_POLL_MS) {
    lastStoryPoll = time;
    pollStoryProgress();
    pollKnownInfos();
    pollPlayerQuests();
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


// ======================== PHASE 2: NATIVE EVENT HOOKS ========================

events.on("player:chest_open", (e) => {
  if (!connected || !e) return;
  env.log("info", `[CHEST_OPEN] ${e.tag || e.scheme || ""} @ ${round(e.x)},${round(e.y)},${round(e.z)} items=${(e.items||[]).length}`);
  sendMsg({
    t: "chest_open",
    tag: String(e.tag || ""),
    scheme: String(e.scheme || ""),
    x: round(Number(e.x) || 0),
    y: round(Number(e.y) || 0),
    z: round(Number(e.z) || 0),
    cracked: !!e.cracked,
    items: Array.isArray(e.items) ? e.items : [],
  });
});

events.on("player:chest_close", (e) => {
  if (!connected || !e) return;
  env.log("info", `[CHEST_CLOSE] ${e.tag || e.scheme || ""}`);
  sendMsg({
    t: "chest_close",
    tag: String(e.tag || ""),
    scheme: String(e.scheme || ""),
    x: round(Number(e.x) || 0),
    y: round(Number(e.y) || 0),
    z: round(Number(e.z) || 0),
  });
});

events.on("player:chest_unlock", (e) => {
  if (!connected || !e) return;
  env.log("info", `[CHEST_UNLOCK_LOCAL] ${e.tag || e.scheme || ""}`);
  sendMsg({
    t: "chest_unlock",
    tag: String(e.tag || ""),
    scheme: String(e.scheme || ""),
    x: round(Number(e.x) || 0),
    y: round(Number(e.y) || 0),
    z: round(Number(e.z) || 0),
  });
});

events.on("player:chest_take", (e) => {
  if (!connected || !e || !e.instance) return;
  const inst = String(e.instance).toUpperCase();
  const cnt = Math.max(1, Math.trunc(Number(e.count) || 1));
  notePickupBudget(inst, cnt);
  env.log("info", `[CHEST_TAKE] ${inst} x${cnt}`);
  sendMsg({
    t: "chest_take",
    tag: String(e.tag || ""),
    scheme: String(e.scheme || ""),
    x: round(Number(e.x) || 0),
    y: round(Number(e.y) || 0),
    z: round(Number(e.z) || 0),
    instance: inst,
    count: cnt,
  });
});

events.on("player:chest_put", (e) => {
  if (!connected || !e || !e.instance) return;
  const inst = String(e.instance).toUpperCase();
  const cnt = Math.max(1, Math.trunc(Number(e.count) || 1));
  // Сразу уменьшаем локальный снимок, чтобы inv_delta не продублировал трату
  if (lastInvMap instanceof Map && lastInvMap.has(inst)) {
    const next = Math.max(0, (lastInvMap.get(inst) || 0) - cnt);
    if (next > 0) lastInvMap.set(inst, next);
    else lastInvMap.delete(inst);
  }
  env.log("info", `[CHEST_PUT] ${inst} x${cnt}`);
  sendMsg({
    t: "chest_put",
    tag: String(e.tag || ""),
    scheme: String(e.scheme || ""),
    x: round(Number(e.x) || 0),
    y: round(Number(e.y) || 0),
    z: round(Number(e.z) || 0),
    instance: inst,
    count: cnt,
  });
});

events.on("world:mob_state", (e) => {
  if (!connected || !e || applyingMobSync) return;
  env.log("info", `[MOB_STATE_LOCAL] ${e.scheme || e.tag || ""} state=${e.state}`);
  sendMsg({
    t: "mob_state",
    tag: String(e.tag || ""),
    scheme: String(e.scheme || ""),
    x: round(Number(e.x) || 0),
    y: round(Number(e.y) || 0),
    z: round(Number(e.z) || 0),
    state: Math.trunc(Number(e.state) || 0),
    isDoor: !!e.isDoor,
  });
});

events.on("player:corpse_loot", (e) => {
  if (!connected || !e || !e.instance) return;
  const inst = String(e.instance).toUpperCase();
  const cnt = Math.max(1, Math.trunc(Number(e.count) || 1));
  notePickupBudget(inst, cnt);
  if (lastInvMap instanceof Map) {
    lastInvMap.set(inst, (lastInvMap.get(inst) || 0) + cnt);
  }
  env.log("info", `[CORPSE_LOOT] uid=${e.uid || 0} ${inst} x${cnt}`);
  sendMsg({
    t: "corpse_loot",
    uid: Math.trunc(Number(e.uid) || 0),
    npcInstance: String(e.npcInstance || "").toUpperCase(),
    x: round(Number(e.x) || 0),
    y: round(Number(e.y) || 0),
    z: round(Number(e.z) || 0),
    instance: inst,
    count: cnt,
  });
});

// Периодическая проверка смертей НПС/монстров и повторное применение dead_npcs при подгрузке сектора
setInterval(() => {
  if (!connected || !player || !player.valid) return;
  try {
    if (typeof npcs !== "undefined" && typeof npcs.nearby === "function") {
      const near = npcs.nearby(4500);
      if (Array.isArray(near)) {
        for (const n of near) {
          if (!n || !n.valid || n.puppet || n.isPlayer) continue;
          const uid = n.id;
          if (!uid || reportedDeadUids.has(uid)) continue;
          if (n.dead || (typeof n.health === "number" && n.health <= 0)) {
            reportedDeadUids.add(uid);
            const inst = String(n.instance || "").toUpperCase();
            if (inst) {
              setTimeout(() => pollProgress(false), 300);
              sendMsg({
                t: "npc_death",
                uid,
                instance: inst,
                x: round(Number(n.x) || 0),
                y: round(Number(n.y) || 0),
                z: round(Number(n.z) || 0),
              });
            }
          }
        }
      }
    }
    if (knownDeadNpcs.size > 0 && typeof npcs !== "undefined" && typeof npcs.killAt === "function") {
      for (const d of knownDeadNpcs.values()) {
        try { npcs.killAt(d.instance, d.x, d.y, d.z, 500); } catch (_) {}
      }
    }
  } catch (_) {}
}, 800);
