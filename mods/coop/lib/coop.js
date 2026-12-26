"use strict";

const { Version, Types, decode, encode, round } = require("./protocol.js");
const { Avatars } = require("./avatars.js");
const { HostSync, ClientSync } = require("./npcsync.js");
const Visual = require("./visual.js");

const PlayerInterval = 50;
const NpcInterval    = 100;
const StatsInterval  = 1000;
const PingInterval   = 3000;
const ReconnectDelay = 3000;
const MaxText        = 200;

function createCoop(env, config) {
    const net = env.net;
    const log = env.log;

    let mode = "off", wantConnected = false, myId = 0, hostPeer = 0;
    let connected = false, isMaster = false, pingMs = -1, myName = "";
    let nextPlayerSend = 0, nextNpcSend = 0, nextStatsSend = 0, nextPingSend = 0, reconnectAt = 0;

    const players = new Map();
    const serverNpcs = new Map();
    const serverZones = [];
    const chatLog = [];

    let pendingTp = null, pendingNpcs = null, pendingZones = null, pendingGold = null, pendingInv = null;
    let activeDialog = null;
    let nearZone = null;
    let rpProfile = { gold: 0, lp: 0, level: 1, exp: 0, skills: {} };

    const look = new Visual.Tracker();
    const avatars = new Avatars(env);
    const hostSync = new HostSync(env);
    const clientSync = new ClientSync(env);

    function send(peer, message) { return net.send(peer, encode(message)); }
    function name() { return myName || env.player.name || "Player"; }
    function pushChat(line) { chatLog.push(line); if (chatLog.length > 30) chatLog.shift(); env.print(line); }
    function say(text) { pushChat(text); log("info", text); }

    function syncRealGold(target) {
        const p = env.player;
        if (!p.valid) { pendingGold = target; return; }
        const cur = p.itemCount("ITMI_GOLD") || 0;
        const diff = Math.floor(target) - cur;
        if (diff > 0) p.addItem("ITMI_GOLD", diff);
        else if (diff < 0) p.removeItem("ITMI_GOLD", -diff);
        rpProfile.gold = Math.floor(target);
        pendingGold = null;
    }

    function syncRealInventory(items) {
        const p = env.player;
        if (!p.valid) { pendingInv = items; return; }
        for (const [inst, cnt] of Object.entries(items)) {
            const cur = p.itemCount(inst) || 0;
            if (cnt > cur) { try { p.addItem(inst, cnt - cur); } catch {} }
        }
        pendingInv = null;
    }

    function resolveCoords(def) {
        if (Number.isFinite(def.x) && Number.isFinite(def.y) && Number.isFinite(def.z)) {
            return { x: def.x, y: def.y, z: def.z };
        }
        if (def.wp && env.waypoint) {
            const wp = env.waypoint(def.wp);
            if (wp) return { x: wp.x + (def.dx || 0), y: wp.y, z: wp.z + (def.dz || 0) };
        }
        if (env.player.valid) {
            return { x: env.player.x + (def.dx || 140), y: env.player.y, z: env.player.z + (def.dz || 140) };
        }
        return null;
    }

    function spawnServerNpcs(list) {
        if (!env.player.valid || !env.worldName()) { pendingNpcs = list; return; }
        for (const def of list) {
            const prev = serverNpcs.get(def.id);
            if (prev && prev.npc && prev.npc.valid) continue;
            const pos = resolveCoords(def);
            if (!pos) continue;
            const npc = env.npcs.spawn(def.instance || "PC_HERO", pos.x, pos.y, pos.z, def.a || 0, { puppet: true });
            if (npc) {
                if (def.wp && env.placeOnGround) {
                    try { env.placeOnGround(npc, def.wp, def.dx || 140, def.dz || 140); } catch {}
                }
                if (def.armor) { try { npc.setArmor(def.armor); } catch {} }
                if (def.weapon) { try { npc.setEquipment(def.weapon, ""); } catch {} }
                serverNpcs.set(def.id, { def, npc });
                log("info", `[SNPC] Spawned ${def.name} at (${Math.round(npc.x)}, ${Math.round(npc.y)}, ${Math.round(npc.z)})`);
            } else {
                log("warn", `[SNPC] Failed to spawn ${def.name} (${def.instance})`);
            }
        }
        pendingNpcs = null;
    }

    function initZones(list) {
        if (!env.player.valid || !env.worldName()) { pendingZones = list; return; }
        serverZones.length = 0;
        for (const def of list) {
            const pos = resolveCoords(def);
            if (pos) serverZones.push({ ...def, x: pos.x, y: pos.y, z: pos.z });
        }
        log("info", `[ZONES] Loaded ${serverZones.length} interactive zone(s)`);
        pendingZones = null;
    }

    function clearServerNpcs() {
        for (const entry of serverNpcs.values()) {
            if (entry.npc && entry.npc.valid) entry.npc.remove();
        }
        serverNpcs.clear();
    }

    function myState(now) {
        const p = env.player, w = env.worldName();
        if (!p.valid || !w) return null;
        const state = {
            t: Types.player, x: round(p.x), y: round(p.y), z: round(p.z), a: Math.round(p.rotation),
            hp: p.health, mhp: p.maxHealth, w,
        };
        const ws = p.weaponState ?? 0, wi = p.weaponItem ?? "", ov = p.overlays ?? [], ar = p.armor ?? "";
        const rw = p.rangedItem ?? "";
        const v = look.next(p.animation ? p.animation() : [], ws, wi, ov, ar, rw, now);
        state.ws = ws; state.wi = wi; state.ar = ar; state.rw = rw; state.in = p.instance ?? "";
        if (v) { state.an = v.an; state.ov = v.ov; }
        return state;
    }

    function play() {
        wantConnected = true; reconnectAt = 0;
        if (!env.worldName() && env.enterWorld) { try { env.enterWorld(config.worldZen, config.spawnWaypoint); } catch {} }
        if (mode === "off") {
            hostPeer = net.connect(config.host, config.port);
            mode = "client"; connected = false; isMaster = false; pingMs = -1;
            say(`Connecting to ${config.serverName}...`);
        }
    }

    function leave() {
        wantConnected = false; reconnectAt = 0;
        if (mode === "off") return;
        if (hostPeer) net.disconnect(hostPeer);
        cleanup(); say("Disconnected");
    }

    function cleanup() {
        clientSync.clear(); avatars.clear(); clearServerNpcs();
        serverZones.length = 0; nearZone = null; activeDialog = null;
        hostSync.removePeer("server"); players.clear(); net.close();
        mode = "off"; hostPeer = 0; connected = false; isMaster = false; myId = 0; pingMs = -1;
    }

    function centers() {
        const w = env.worldName(), ret = [], p = env.player;
        if (p.valid) ret.push({ x: p.x, y: p.y, z: p.z });
        for (const info of players.values())
            if (info.state && info.state.w === w) ret.push({ x: info.state.x, y: info.state.y, z: info.state.z });
        return ret;
    }

    function applyTeleport(m) {
        const p = env.player;
        if (!p.valid || !env.worldName()) { pendingTp = m; return; }
        if (m.wp) p.teleport(m.wp);
        else if (Number.isFinite(m.x) && Number.isFinite(m.y) && Number.isFinite(m.z)) {
            p.setPosition(m.x, m.y, m.z);
            if (Number.isFinite(m.a)) p.setRotation(m.a);
        }
        if (Number.isFinite(m.hp) && m.hp > 0) p.setHealth(Math.min(m.hp, p.maxHealth));
        pendingTp = null;
    }

    function onMessage({ peer, data }) {
        if (mode === "off" || peer !== hostPeer) return;
        const m = decode(data);
        if (!m) return;

        switch (m.t) {
            case Types.welcome:
                connected = true; myId = m.id; players.clear();
                for (const p of m.players)
                    if (p.id !== myId) players.set(p.id, { id: p.id, name: String(p.name), instance: String(p.instance), state: null });
                say(`Online! Players: ${players.size + 1}`);
                break;
            case Types.pong:      pingMs = Math.max(0, Math.round(env.now() - m.ts)); break;
            case Types.join:      players.set(m.id, { id: m.id, name: m.name.slice(0, 24), instance: m.instance, state: null }); say(`${m.name} joined`); break;
            case Types.leave: {
                const info = players.get(m.id);
                players.delete(m.id); avatars.remove(m.id);
                if (info) say(`${info.name} left`);
                break;
            }
            case Types.player: {
                const info = players.get(m.id);
                if (!info) break;
                info.state = { x: m.x, y: m.y, z: m.z, a: m.a, hp: m.hp, w: m.w, an: m.an, ws: m.ws, wi: m.wi, ov: m.ov, ar: m.ar, rw: m.rw, in: m.in };
                avatars.update(m.id, info, info.state);
                break;
            }
            case Types.role:
                isMaster = m.master;
                if (isMaster) { clientSync.clear(); hostSync.addPeer("server"); hostSync.resetPeer("server"); }
                else hostSync.removePeer("server");
                break;
            case Types.tp:        applyTeleport(m); break;
            case Types.time:      env.setTime?.(m.h, m.m); break;
            case Types.sync_gold: syncRealGold(m.amount); break;
            case Types.sync_inv:  syncRealInventory(m.items); break;
            case Types.profile:   rpProfile = { ...rpProfile, ...m }; break;
            case Types.snpc:      spawnServerNpcs(m.list); break;
            case Types.zones:     initZones(m.list); break;
            case Types.dialog:    activeDialog = (m.options && m.options.length > 0) ? m : null; break;
            case Types.quest:     env.updateQuest?.(m.id, m.title, m.entry, m.status); break;
            case Types.give:
                if (env.player.valid && Array.isArray(m.items)) {
                    for (const [inst, cnt] of m.items) { try { env.player.addItem(String(inst), Number(cnt) || 1); } catch {} }
                }
                break;
            case Types.npcs:
                if (!isMaster) clientSync.apply(m, env.now(), (ids) => send(hostPeer, { t: Types.need, ids }));
                break;
            case Types.need:
                if (isMaster) { const e = hostSync.describe(m.ids); if (e.length > 0) send(hostPeer, { t: Types.spawn, e, to: m.from }); }
                break;
            case Types.spawn:     if (!isMaster) clientSync.make(m, env.now()); break;
            case Types.hit:
                if (isMaster) {
                    if (m.f === 1) hostSync.finish(m.id);
                    else { const av = avatars.list.get(m.from); hostSync.hit(m.id, m.d, av ? av.npc : null); }
                }
                break;
            case Types.shot:      env.shoot(...m.s); break;
            case Types.hurt:      env.player.heal(-m.d); break;
            case Types.chat:      pushChat(`${String(m.from).slice(0, 24)}: ${String(m.text).slice(0, MaxText)}`); break;
        }
    }

    function onConnect({ peer, incoming }) {
        if (mode === "client" && peer === hostPeer && !incoming) {
            send(peer, { t: Types.hello, v: Version, name: name(), instance: env.player.instance ?? "PC_HERO" });
        }
    }

    function scheduleReconnect(reason) {
        cleanup();
        if (wantConnected) { reconnectAt = env.now() + ReconnectDelay; say(`${reason}. Reconnecting in 3s...`); }
        else say(reason);
    }

    function onDisconnect({ peer }) { if (mode === "client" && peer === hostPeer) scheduleReconnect("Connection lost"); }
    function onError({ peer, error }) { if (mode === "client" && peer === hostPeer) scheduleReconnect(`Error: ${error}`); }

    function onWorldChange() {
        clientSync.forget(); avatars.forget(); serverNpcs.clear(); serverZones.length = 0; nearZone = null;
        for (const p of players.values()) p.state = null;
        hostSync.reset();
        if (config.autoConnect && mode === "off" && env.worldName()) play();
    }

    function onDeath() { if (connected && hostPeer) send(hostPeer, { t: Types.death }); }
    function talkToNpc(npcId) { if (connected && hostPeer) send(hostPeer, { t: Types.talk_npc, npcId }); }
    function answerDialog(optId) { if (connected && hostPeer && activeDialog) send(hostPeer, { t: Types.dialog_ans, npcId: activeDialog.npcId, opt: optId }); }
    function triggerZone(zoneId) { if (connected && hostPeer) send(hostPeer, { t: Types.zone_act, zoneId }); }

    const PlayerShot = 0xFFFFFFFE;
    function pumpShots() {
        if (!env.takeShots || !connected) return;
        for (const s of env.takeShots()) {
            if (s[7] === PlayerShot) send(hostPeer, { t: Types.shot, s: [s[0], round(s[1]), round(s[2]), round(s[3]), round(s[4]), round(s[5]), round(s[6])] });
        }
    }

    function tick(dt, now) {
        if (env.player.valid && env.worldName()) {
            if (pendingTp) applyTeleport(pendingTp);
            if (pendingInv) syncRealInventory(pendingInv);
            if (pendingGold !== null) syncRealGold(pendingGold);
            if (pendingNpcs) spawnServerNpcs(pendingNpcs);
            if (pendingZones) initZones(pendingZones);

            // 1. Ловим 3D-взаимодействие с серверными NPC (нажатие Action на Менторе)
            for (const [npcId, entry] of serverNpcs) {
                if (entry.npc && entry.npc.valid && entry.npc.takeInteraction()) {
                    env.print(`Talking to ${entry.def.name} (open Mods -> Rather RP)`);
                    talkToNpc(npcId);
                }
            }

            // 2. Проверяем интерактивные зоны (жилы руды, дома и т.д.)
            let foundZone = null;
            for (const z of serverZones) {
                const d = Math.hypot(env.player.x - z.x, env.player.z - z.z);
                if (d <= z.radius) { foundZone = z; break; }
            }
            if (foundZone && (!nearZone || nearZone.id !== foundZone.id)) {
                env.print(`Zone: ${foundZone.name} (open Mods -> Rather RP)`);
            }
            nearZone = foundZone;
        }

        if (mode === "off") {
            if (wantConnected && reconnectAt > 0 && now >= reconnectAt) { reconnectAt = 0; play(); }
            return;
        }

        avatars.tick(dt, (id, d) => {
            if (connected) send(hostPeer, isMaster ? { t: Types.hurt, to: id, d } : { t: Types.pvp, to: id, d });
        });

        if (connected && now >= nextPingSend) { nextPingSend = now + PingInterval; send(hostPeer, { t: Types.ping, ts: now }); }
        if (connected && now >= nextPlayerSend) { nextPlayerSend = now + PlayerInterval; const s = myState(now); if (s) send(hostPeer, s); }
        if (connected && now >= nextStatsSend && env.player.valid) {
            nextStatsSend = now + StatsInterval;
            const p = env.player;
            send(hostPeer, {
                t: Types.stats, hp: p.health, mhp: p.maxHealth, mp: p.mana, mmp: p.maxMana,
                str: p.strength, dex: p.dexterity, lvl: p.level, exp: p.experience,
                guild: p.guild, gold: p.itemCount("ITMI_GOLD") || 0,
            });
        }

        pumpShots();

        if (connected) {
            if (isMaster) {
                if (now >= nextNpcSend) { nextNpcSend = now + NpcInterval; hostSync.tick(now, centers(), (_p, msg) => send(hostPeer, msg)); }
            } else {
                clientSync.tick(dt, now, (id, d, finish) => send(hostPeer, finish ? { t: Types.hit, id, f: 1 } : { t: Types.hit, id, d }));
            }
        }
    }

    function chat(text) {
        text = String(text).slice(0, MaxText).trim();
        if (!text || !connected) return false;
        send(hostPeer, { t: Types.chat, from: name(), text });
        if (!text.startsWith("/")) pushChat(`${name()}: ${text}`);
        return true;
    }

    function info() {
        return {
            serverName: config.serverName, serverAddr: `${config.host}:${config.port}`,
            mode, connected, isMaster, pingMs, inWorld: Boolean(env.worldName()),
            name: name(), profile: rpProfile, dialog: activeDialog, nearZone,
            players: [...players.values()].map(p => ({ name: p.name, world: p.state ? p.state.w : "" })),
            chatLog,
        };
    }

    return {
        play, leave, chat, tick, info, talkToNpc, answerDialog, triggerZone,
        notify: say, setName(n) { myName = String(n).slice(0, 24); },
        onConnect, onMessage, onDisconnect, onError, onWorldChange, onDeath,
    };
}

module.exports = { createCoop };
