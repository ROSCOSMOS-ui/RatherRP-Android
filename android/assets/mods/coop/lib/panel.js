// Вкладка подключения Rather RP (оформление в едином готическом стиле лаунчера)
"use strict";

const Gold   = [0.776, 0.706, 0.549, 1]; // #c6b48c
const Ivory  = [0.922, 0.894, 0.839, 1]; // #ebe4d6
const Sage   = [0.541, 0.722, 0.659, 1]; // #8ab8a8
const Amber  = [0.780, 0.663, 0.435, 1]; // #c7a96f
const Crimson = [0.761, 0.471, 0.431, 1]; // #c2786e

function createPanel(ui, coop, env = {}) {
    let nameField = "";
    let lastName = null;
    let addressField = "";
    let joinPort = "7777";
    let hostPort = "7777";

    function attempt(fn) {
        try {
            fn();
        } catch (e) {
            coop.notify(e.message);
        }
    }

    function name(s) {
        if (!ui.anyActive() && s.name !== lastName) {
            nameField = s.name;
            lastName = s.name;
        }
        ui.withColor(Gold, () => ui.text("RATHER RP"));
        ui.textDisabled("Имя персонажа");
        ui.setNextWidth(-(ui.textWidth("Сохранить") + ui.fontSize() * 2.4));
        nameField = ui.inputText("##coopname", nameField);
        ui.sameLine();
        if (ui.button("Сохранить") && nameField.trim() !== "") {
            coop.setName(nameField.trim());
            env.saveName?.(nameField.trim());
        }
        ui.separator();
    }

    function offline(s, line) {
        ui.withColor(Gold, () => ui.text("Подключение к серверу"));
        ui.textDisabled("Адрес сервера (например 127.0.0.1 или IP:порт)");
        ui.setNextWidth(-ui.fontSize() * 7.5);
        addressField = ui.inputText("##coopaddr", addressField);
        ui.sameLine();
        ui.setNextWidth(ui.fontSize() * 5);
        joinPort = ui.inputText("##coopport", joinPort, "decimal");
        if (ui.button("Подключиться", -1, line) && addressField.trim() !== "")
            attempt(() => coop.join(addressField.trim(), Number(joinPort || 7777)));

        if (s.recent.length > 0) {
            ui.spacing();
            ui.textDisabled("Недавние серверы");
            s.recent.forEach((entry, i) => {
                ui.withId("recent" + i, () => {
                    if (!ui.button(entry, -1, line)) return;
                    const at = entry.lastIndexOf(":");
                    addressField = at < 0 ? entry : entry.slice(0, at);
                    joinPort = at < 0 ? "7777" : entry.slice(at + 1);
                    attempt(() => coop.join(addressField, Number(joinPort)));
                });
            });
        }

        ui.spacing();
        ui.separator();
        ui.withColor(Gold, () => ui.text("Локальный хост (LAN)"));
        ui.setNextWidth(ui.fontSize() * 6);
        hostPort = ui.inputText("Порт##host", hostPort, "decimal");
        ui.sameLine();
        if (ui.button("Создать", -1, line))
            attempt(() => coop.host(Number(hostPort || 7777)));
    }

    function online(s, line) {
        if (s.mode === "host") {
            ui.withColor(Sage, () => ui.text(`Хост запущен на порту ${s.port}`));
            if (s.addresses.length === 0) {
                ui.textWrapped("IP устройства не определён — проверь настройки Wi-Fi.");
            } else {
                ui.textWrapped("Адрес для подключения:");
                for (const a of s.addresses)
                    ui.withColor(Gold, () => ui.withScale(1.25, () => ui.text(`${a}:${s.port}`)));
            }
        } else if (s.connected) {
            ui.withColor(Sage, () => ui.text("Подключено к серверу Rather RP"));
        } else {
            ui.withColor(Amber, () => ui.text("Подключение к серверу..."));
        }

        ui.spacing();
        ui.withColor(Gold, () => ui.text("Игроки онлайн"));
        ui.withColor(Ivory, () => ui.bullet(`${s.name} (вы)`));
        for (const p of s.players)
            ui.bullet(p.world ? `${p.name} — ${p.world}` : p.name);

        if (s.mode === "client" && s.connected && s.mismatch > 0) {
            ui.withColor(Crimson, () => ui.textWrapped(`Несовпадение объектов: ${s.mismatch}`));
        }

        ui.spacing();
        if (ui.button(s.mode === "host" ? "Остановить хост" : "Отключиться", -1, line))
            attempt(() => coop.leave());
    }

    function draw() {
        const s = coop.info();
        const line = ui.fontSize() * 2.3;

        name(s);
        if (s.mode === "off") offline(s, line); else online(s, line);

        if (s.message) {
            ui.spacing();
            ui.separator();
            ui.textWrapped(s.message);
        }
    }

    return { draw };
}

module.exports = { createPanel };
