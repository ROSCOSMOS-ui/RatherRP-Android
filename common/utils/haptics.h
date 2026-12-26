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
  std::vector<std::string> drainChat();
  std::vector<std::string> drainDialogResults();
}
