"use strict";

const Visual = require("./visual.js");
const Version = 4;

const Types = {
    hello: "hello", welcome: "welcome", join: "join", leave: "leave",
    player: "p", npcs: "n", hit: "hit", chat: "chat", need: "need",
    spawn: "spawn", shot: "shot", hurt: "hurt",
    role: "role", tp: "tp", time: "time", pvp: "pvp",
    ping: "ping", pong: "pong", death: "death", give: "give",
    sync_gold: "sync_gold", sync_inv: "sync_inv", stats: "stats",
    profile: "profile", snpc: "snpc", talk_npc: "talk_npc",
    dialog: "dialog", dialog_ans: "dialog_ans", quest: "quest",
    zones: "zones", zone_act: "zone_act",
};

function num(v) { return typeof v === "number" && Number.isFinite(v); }
function vec(m) { return num(m.x) && num(m.y) && num(m.z) && num(m.a); }

function decode(text) {
    let m;
    try { m = JSON.parse(text); } catch { return null; }
    if (m === null || typeof m !== "object" || typeof m.t !== "string") return null;

    switch (m.t) {
        case Types.hello:      if (m.v !== Version || typeof m.name !== "string") return null; break;
        case Types.welcome:    if (m.v !== Version || !num(m.id) || !Array.isArray(m.players)) return null; break;
        case Types.join:       if (!num(m.id) || typeof m.name !== "string") return null; break;
        case Types.leave:      if (!num(m.id)) return null; break;
        case Types.player:     if (!vec(m) || !Visual.validLook(m)) return null; break;
        case Types.npcs:       if (!Array.isArray(m.e)) return null; break;
        case Types.hit:        if (!num(m.id)) return null; break;
        case Types.chat:       if (typeof m.text !== "string") return null; break;
        case Types.need:       if (!Array.isArray(m.ids)) return null; break;
        case Types.spawn:      if (!Array.isArray(m.e)) return null; break;
        case Types.hurt:       if (!num(m.d) || m.d <= 0) return null; break;
        case Types.shot:       if (!Array.isArray(m.s) || m.s.length !== 7) return null; break;
        case Types.role:       if (typeof m.master !== "boolean") return null; break;
        case Types.tp:         break;
        case Types.time:       if (!num(m.h) || !num(m.m)) return null; break;
        case Types.pong:       if (!num(m.ts)) return null; break;
        case Types.give:       if (!Array.isArray(m.items)) return null; break;
        case Types.sync_gold:  if (!num(m.amount)) return null; break;
        case Types.sync_inv:   if (!m.items || typeof m.items !== "object") return null; break;
        case Types.profile:    break;
        case Types.snpc:       if (!Array.isArray(m.list)) return null; break;
        case Types.zones:      if (!Array.isArray(m.list)) return null; break;
        case Types.dialog:     break;
        case Types.quest:      if (typeof m.id !== "string") return null; break;
        default: return null;
    }
    return m;
}

function encode(m) { return JSON.stringify(m); }
function round(v) { return Math.round(v * 10) / 10; }

module.exports = { Version, Types, decode, encode, round };
