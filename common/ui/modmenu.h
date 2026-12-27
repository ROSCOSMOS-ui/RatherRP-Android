#pragma once

#include <deque>
#include <memory>
#include <string>

#include <Tempest/TextureAtlas>
#include <Tempest/Widget>

#include "ui/imgui/imguibackend.h"
#include "ui/modpanel.h"

/// F10: the mods of the game and SAMP-style chat overlay.
class ModMenu : public Tempest::Widget {
  public:
    explicit ModMenu(Tempest::TextureAtlas& atlas);

    bool isActive() const { return active; }
    bool isChatOpen() const { return chatOpen; }
    bool isInputActive() const { return active || chatOpen; }
    /// A field of text has the focus: the touch screen shows its keyboard
    bool wantsText() const { return (active && backend.wantsText()) || chatOpen; }

    void open();
    void close();
    void toggle();
    static void setNametags(const std::string& data);
    static void setHudVisible(bool v);

    void openChat();
    void closeChat();
    static void pushChat(const std::string& line);
    static void scrollChat(int deltaLines);
    static void wakeChat();

    /// Repaints every frame while visible: ImGui animates and draws chat HUD.
    void refresh();

    void keyDownEvent  (Tempest::KeyEvent&   e) override;
    void keyRepeatEvent(Tempest::KeyEvent&   e) override;
    void keyUpEvent    (Tempest::KeyEvent&   e) override;
    void mouseDownEvent (Tempest::MouseEvent& e) override;
    void mouseUpEvent   (Tempest::MouseEvent& e) override;
    void mouseMoveEvent (Tempest::MouseEvent& e) override;
    void mouseDragEvent (Tempest::MouseEvent& e) override;
    void mouseWheelEvent(Tempest::MouseEvent& e) override;

    // the touch screen: a tap is a click, a finger that moves scrolls
    void mobileTap(float x, float y);
    void mobileTouch(float x, float y, int phase);

  protected:
    void paintEvent(Tempest::PaintEvent& e) override;

  private:
    float unit() const;
    void  fit();
    void  feedKey(const Tempest::KeyEvent& e, bool down);
    void  drawChatHud();

    ImGuiBackend backend;
    ModPanel     panel;

    bool  active         = false;
    bool  chatOpen       = false;
    bool  focusChatInput = false;
    bool  paused         = false;
    float touchY         = 0;
    float startY         = 0;
    bool  scrolling      = false;
    char  chatBuf[256]   = {};

    static std::deque<std::string> chatLines;
    static bool                    chatScrollBottom;
    static int                     chatScrollOffset;
    static uint64_t                chatLastActivityMs;
  };
