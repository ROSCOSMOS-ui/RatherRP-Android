#pragma once
#include <string>
#include <utility>
#include <vector>

namespace Haptics {
  void vibrate(int ms, int strength);
}

namespace RatherBridge {
  void openChat();
  void showKick(const std::string& title, const std::string& message);
  void showDialog(const std::string& json);
  void showPauseMenu();
  void copyToClipboard(const std::string& text);
  std::string getNick();
  std::string getServer();
  bool consumeReconnect();
  bool consumeOpenOriginalOptions();
  int  consumeChatScroll();
  int  getLiveChatSize();
  std::vector<std::string> drainChat();
  std::vector<std::string> drainDialogResults();
  std::vector<std::pair<std::string,int>> drainSettingUpdates();
}
