#pragma once
#include <string>
#include <vector>

namespace Haptics {
  void vibrate(int ms, int strength);
}

namespace RatherBridge {
  void openChat();
  void showKick(const std::string& title, const std::string& message);
  void showDialog(const std::string& json);
  void showPauseMenu();
  std::string getNick();
  std::string getServer();
  bool consumeReconnect();
  int  consumeChatScroll();
  int  getLiveChatSize();
  std::vector<std::string> drainChat();
  std::vector<std::string> drainDialogResults();
}
