"use strict";

const Gold  = [0.82, 0.66, 0.34, 1];
const Green = [0.45, 0.85, 0.45, 1];
const Amber = [0.95, 0.78, 0.30, 1];

function createPanel(ui, coop, env = {}) {
    let nameField = "", lastName = null, chatField = "";

    function drawName(s) {
        if (!ui.anyActive() && s.name !== lastName) { nameField = s.name; lastName = s.name; }
        ui.textDisabled("Nickname");
        ui.setNextWidth(-(ui.textWidth("Save") + ui.fontSize() * 2.4));
        nameField = ui.inputText("##mpname", nameField);
        ui.sameLine();
        if (ui.button("Save") && nameField.trim() !== "") {
            coop.setName(nameField.trim());
            env.saveName?.(nameField.trim());
        }
        ui.separator();
    }

    function offline(s, line) {
        ui.withColor(Gold, () => ui.text(s.serverName));
        ui.textDisabled(`Server: ${s.serverAddr}`);
        ui.spacing();
        if (ui.button("PLAY", -1, line * 1.3)) {
            if (nameField.trim() !== "") { coop.setName(nameField.trim()); env.saveName?.(nameField.trim()); }
            coop.play();
        }
    }

    function drawDialog(d, line) {
        ui.withColor(Gold, () => ui.text(d.title));
        ui.textWrapped(d.text);
        ui.spacing();
        d.options.forEach((opt, i) => {
            ui.withId("dlg" + i, () => {
                if (ui.button(opt.label, -1, line)) coop.answerDialog(opt.id);
            });
        });
        ui.separator();
    }

    function online(s, line) {
        if (s.connected) {
            const role = s.isMaster ? "Master" : "Client";
            const ping = s.pingMs >= 0 ? ` | ${s.pingMs} ms` : "";
            ui.withColor(Green, () => ui.text(`${s.serverName} [${role}${ping}]`));
            const pr = s.profile;
            ui.withColor(Gold, () => ui.text(`Gold: ${pr.gold}g  |  Lvl: ${pr.level}  |  LP: ${pr.lp}`));
        } else {
            ui.withColor(Amber, () => ui.text(`Connecting to ${s.serverName}...`));
        }

        if (s.dialog) { ui.spacing(); drawDialog(s.dialog, line); return; }

        ui.spacing();
        if (s.nearZone) {
            ui.withColor(Green, () => {
                if (ui.button(`[ZONE] ${s.nearZone.actionLabel}`, -1, line)) {
                    coop.triggerZone(s.nearZone.id);
                }
            });
            ui.spacing();
        }

        if (ui.button("Talk to Mentor (Tutorial / Skills / Shop)", -1, line)) {
            coop.talkToNpc(90001);
        }

        ui.spacing();
        if (ui.button("Khorinis")) coop.chat("/tp khorinis");
        ui.sameLine();
        if (ui.button("Tavern")) coop.chat("/tp tavern");
        ui.sameLine();
        if (ui.button("Stats")) coop.chat("/stats");
        ui.sameLine();
        if (ui.button("Heal")) coop.chat("/heal");
        ui.sameLine();
        if (ui.button("Bot")) coop.chat("/bot");

        ui.spacing();
        ui.textDisabled(`Players (${s.players.length + 1}): ${[s.name, ...s.players.map(p => p.name)].join(", ")}`);

        ui.separator();
        ui.withColor(Gold, () => ui.text("Chat / Commands"));
        ui.child("chatbox", -1, ui.fontSize() * 5.0, () => {
            for (const msg of s.chatLog) ui.textWrapped(msg);
            ui.autoScroll();
        });
        ui.setNextWidth(-(ui.textWidth("Send") + ui.fontSize() * 2.4));
        chatField = ui.inputText("##chatinput", chatField);
        ui.sameLine();
        if (ui.button("Send") && chatField.trim() !== "") {
            coop.chat(chatField.trim());
            chatField = "";
        }

        ui.spacing();
        if (ui.button("Disconnect", -1, line)) coop.leave();
    }

    function draw() {
        const s = coop.info();
        const line = ui.fontSize() * 2.3;
        drawName(s);
        if (s.mode === "off") offline(s, line); else online(s, line);
    }

    return { draw };
}

module.exports = { createPanel };
