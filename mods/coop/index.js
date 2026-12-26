"use strict";

const config = require("./config.json");
const { createCoop } = require("./lib/coop.js");
const { createPanel } = require("./lib/panel.js");

let clock = 0;
let worldInitialized = false;
const createdQuests = new Set();

function cleanupSavedClones() {
    for (const npc of npcs.nearby(100000)) {
        if (npc.valid && !npc.isPlayer && npc.instance === "PC_HERO") {
            npc.remove();
        }
    }
}

function initWorldOnce() {
    if (worldInitialized || !player.valid || !world.name()) return;
    worldInitialized = true;
    cleanupSavedClones();

    const w = (world.name() || "").toUpperCase();
    if (w.includes("NEWWORLD")) {
        const t = world.time ? world.time() : null;
        const xardas = npcs.find("NONE_100_XARDAS");
        if (xardas && xardas.valid) {
            const dist = Math.hypot(player.x - xardas.x, player.y - xardas.y, player.z - xardas.z);
            if (dist < 1500 && (!t || t.day === 0)) {
                player.teleport(config.spawnWaypoint || "NW_CITY_ENTRANCE_01");
            }
        }
    }

    if (config.autoConnect && coop.info().mode === "off") coop.play();
}

const env = {
    net, player, npcs,
    worldName: () => world.name() || null,
    waypoint: (name) => world.waypoint ? world.waypoint(name) : null,
    placeOnGround: (npc, wp, dx, dz) => (typeof debug !== "undefined" && debug.placeOnGround) ? debug.placeOnGround(npc, wp, dx, dz) : null,
    enterWorld: (zen, wp) => world.changeLevel(zen, wp),
    setTime: (h, m) => { if (world.setTime) world.setTime(h, m); },
    updateQuest: (id, title, entry, status) => {
        if (typeof quests === "undefined") return;
        if (!createdQuests.has(id)) { try { quests.create(id, title, 0); } catch {} createdQuests.add(id); }
        if (entry) { try { quests.addEntry(id, entry); } catch {} }
        if (status === 1) { try { quests.setStatus(id, quests.status.SUCCESS); } catch {} }
    },
    now: () => clock,
    print: (text) => screen.print(text),
    takeShots: () => world.takeShots(),
    shoot: (...shot) => world.shoot(...shot),
    log: (level, text) => (console[level] ?? console.log)(text),
    avatarInstance: (instance) => storage.get("avatar", null) ?? instance,
};

const coop = createCoop(env, config);
const saved = storage.get("name", null);
if (saved) coop.setName(saved);

if (typeof ui !== "undefined")
    ui.tab("Rather RP", createPanel(ui, coop, { saveName: (n) => storage.set("name", n) }).draw);

events.on("net:connect", (e) => coop.onConnect(e));
events.on("net:message", (e) => coop.onMessage(e));
events.on("net:disconnect", (e) => coop.onDisconnect(e));
events.on("net:error", (e) => coop.onError(e));
events.on("player:death", () => coop.onDeath());
events.on("world:change", () => { worldInitialized = false; coop.onWorldChange(); });
events.on("tick", ({ dt, time }) => { clock = time; initWorldOnce(); coop.tick(dt, time); });
events.on("shutdown", () => coop.leave());

console.log("Rather RP v0.5 ready");


// === Rather RP Offline / Kick Guard ===
let __ratherKickGuard = 0;
if (typeof timers !== "undefined" && typeof timers.setInterval === "function") {
  timers.setInterval(() => {
    const connected = (typeof netConnected !== "undefined" && netConnected) ||
                      (typeof sock !== "undefined" && sock !== null && typeof authed !== "undefined" && authed);
    if (connected) {
      __ratherKickGuard = 0;
      return;
    }
    __ratherKickGuard++;
    if (__ratherKickGuard === 2 && typeof ui !== "undefined" && typeof ui.kick === "function") {
      ui.kick("Нет соединения", "Сервер Rather недоступен или отсутствует подключение к интернету.");
    }
  }, 4000);
}

// === Rather RP SAMP Chat & Dialog Bridge ===
if (typeof events !== "undefined" && typeof events.on === "function") {
  events.on("chat:send", (text) => {
    const t = String(text || "").trim();
    if (!t) return;
    if (t === "/house" && typeof ui !== "undefined" && typeof ui.showDialog === "function") {
      ui.showDialog(JSON.stringify({
        id: "house_demo",
        type: "list",
        title: "Недвижимость Хориниса",
        subtitle: "Выбери дом для покупки",
        items: [
          { id: "house_port", title: "Хижина в порту", sub: "500 золота • Свободна" },
          { id: "house_market", title: "Дом у рыночной площади", sub: "2000 золота • Свободен" },
          { id: "house_upper", title: "Особняк в верхнем квартале", sub: "5000 золота • Свободен" }
        ],
        cancel: "Закрыть"
      }));
      return;
    }
    const nick = (typeof cfg !== "undefined" && cfg && cfg.nick) ? cfg.nick :
                 (typeof myName !== "undefined" && myName) ? myName : "Player";
    if (!t.startsWith("/") && typeof ui !== "undefined" && typeof ui.chatPush === "function") {
      ui.chatPush(nick + " говорит: " + t);
    }
    if (typeof sendPacket === "function") sendPacket({ type: "chat", text: t });
    else if (typeof sendMsg === "function") sendMsg({ type: "chat", text: t });
    else if (typeof send === "function") send({ type: "chat", text: t });
    else if (typeof sock !== "undefined" && sock && typeof sock.send === "function") {
      sock.send(JSON.stringify({ type: "chat", text: t }));
    }
  });

  events.on("dialog:result", (raw) => {
    try {
      const r = JSON.parse(String(raw || "{}"));
      if (r.id === "house_demo" && r.button === 1 && typeof ui !== "undefined" && typeof ui.chatPush === "function") {
        ui.chatPush("[Rather] Выбран дом: " + r.itemId + " (позиция #" + r.index + ")");
      }
      if (typeof sendPacket === "function") sendPacket({ type: "dialog_res", result: r });
      else if (typeof send === "function") send({ type: "dialog_res", result: r });
    } catch (e) {}
  });
}
if (typeof ui !== "undefined" && typeof ui.chatPush === "function") {
  ui.chatPush("Подключено, нажмите на чат чтобы открыть!");
}

