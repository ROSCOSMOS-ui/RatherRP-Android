#pragma once
#include <string>
#include <utility>
#include <vector>

namespace Haptics {
  void vibrate(int ms, int strength);
}

namespace RatherBridge {
  struct SettingUpdate {
    std::string section;
    std::string key;
    std::string strVal;
    int         intVal   = 0;
    float       floatVal = 0.f;
    int         kind     = 0; // 0 = int, 1 = float, 2 = string
    };

  void openChat();
  void showKick(const std::string& title, const std::string& message);
  void showDialog(const std::string& json);
  void showPauseMenu();
  void copyToClipboard(const std::string& text);
  std::string getNick();
  std::string getServer();
  bool consumeReconnect();
  int  consumeChatScroll();
  int  getLiveChatSize();
  std::vector<std::string>   drainChat();
  std::vector<std::string>   drainDialogResults();
  std::vector<SettingUpdate> drainSettingUpdates();
}
