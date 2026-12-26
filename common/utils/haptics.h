#pragma once
#include <string>
#include <vector>


/// Vibration of the device. Does nothing on platforms without it.
namespace Haptics {
  /// duration in milliseconds, strength from 1 to 255
  void vibrate(int ms, int strength);
  }

namespace RatherBridge {
  void openChat();
  void showKick(const std::string& title, const std::string& message);
  std::vector<std::string> drainChat();
}
