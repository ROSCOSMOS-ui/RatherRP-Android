#include "modmenu.h"

#include <algorithm>
#include <cstring>

#include <imgui.h>

#include <Tempest/Event>
#include <Tempest/Painter>

#include "gothic.h"
#include "camera.h"
#include <sstream>
#include <mutex>
#include <vector>
#include "scripting/modhost.h"
#include "utils/haptics.h"

using namespace Tempest;

struct RatherNametag { std::string name; float x, y, z; };
static std::mutex sNametagMtx;
static std::vector<RatherNametag> sNametags;
static bool sHudVisible = true;
void ModMenu::setHudVisible(bool v) { sHudVisible = v; }

void ModMenu::setNametags(const std::string& data) {
  std::vector<RatherNametag> next;
  std::istringstream ss(data);
  std::string line;
  while(std::getline(ss, line)) {
    if(line.empty()) continue;
    size_t p1 = line.find("|");
    size_t p2 = p1==std::string::npos ? p1 : line.find("|", p1+1);
    size_t p3 = p2==std::string::npos ? p2 : line.find("|", p2+1);
    if(p3==std::string::npos) continue;
    RatherNametag t;
    t.name = line.substr(0, p1);
    try {
      t.x = std::stof(line.substr(p1+1, p2-p1-1));
      t.y = std::stof(line.substr(p2+1, p3-p2-1));
      t.z = std::stof(line.substr(p3+1));
      next.push_back(std::move(t));
    } catch(...) {}
  }
  std::lock_guard<std::mutex> lk(sNametagMtx);
  sNametags = std::move(next);
}

static void drawRatherNametags(float sw, float sh) {
  std::vector<RatherNametag> tags;
  { std::lock_guard<std::mutex> lk(sNametagMtx); tags = sNametags; }
  if(tags.empty()) return;
  auto* cam = Gothic::inst().camera();
  if(!cam) return;
  auto vp = cam->viewProj();
  ImDrawList* dl = ImGui::GetBackgroundDrawList();
  for(const auto& tg : tags) {
    if(tg.name.empty()) continue;
    float pw = 1.f;
    Tempest::Vec3 pos(tg.x, tg.y, tg.z);
    vp.project(pos.x, pos.y, pos.z, pw);
    if(pw <= 0.f) continue;
    pos /= pw;
    if(pos.z < 0.f || pos.z > 1.f) continue;
    const float sx = (0.5f * pos.x + 0.5f) * sw;
    const float sy = (0.5f * pos.y + 0.5f) * sh;
    if(sx < -120.f || sx > sw + 120.f || sy < -60.f || sy > sh + 60.f) continue;
    ImVec2 ts = ImGui::CalcTextSize(tg.name.c_str());
    ImVec2 p0(sx - ts.x * 0.5f - 7.f, sy - ts.y - 5.f);
    ImVec2 p1(sx + ts.x * 0.5f + 7.f, sy + 3.f);
    dl->AddRectFilled(p0, p1, IM_COL32(18, 24, 28, 175), 6.f);
    dl->AddRect(p0, p1, IM_COL32(115, 145, 138, 110), 6.f, 0, 1.f);
    dl->AddText(ImVec2(sx - ts.x * 0.5f, sy - ts.y - 1.f), IM_COL32(232, 238, 234, 245), tg.name.c_str());
  }
}


std::deque<std::string> ModMenu::chatLines;
bool                    ModMenu::chatScrollBottom = false;

ModMenu::ModMenu(TextureAtlas& atlas):backend(atlas) {
  setVisible(false);
  setFocusPolicy(NoFocus);
  }

void ModMenu::pushChat(const std::string& line) {
  if(line.empty())
    return;
  chatLines.push_back(line);
  while(chatLines.size()>60)
    chatLines.pop_front();
  chatScrollBottom = true;
  }

float ModMenu::unit() const {
  return std::min(float(w())/1000.f,float(h())/540.f)*Gothic::interfaceScale(this);
  }

/// The menu covers the window, a hidden widget is not sized by the layout
void ModMenu::fit() {
  if(auto* parent = owner()) {
    if(w()!=parent->w() || h()!=parent->h())
      resize(parent->w(),parent->h());
    setPosition(0,0);
    }
  }

void ModMenu::open() {
  if(active)
    return;
  chatOpen = false;
  active   = true;
  setVisible(true);
  fit();
  panel.reset();
  if(!paused) {
    Gothic::inst().pushPause();
    paused = true;
    }
  update();
  }

void ModMenu::close() {
  if(!active)
    return;
  active = false;
  if(paused) {
    Gothic::inst().popPause();
    paused = false;
    }
  setVisible(Gothic::inst().isInGame());
  update();
  }

void ModMenu::toggle() {
  if(active)
    close(); else
    open();
  }

void ModMenu::openChat() {
  if(active || !sHudVisible || !Gothic::inst().isInGame())
    return;
#ifdef __ANDROID__
  RatherBridge::openChat();
  return;
#endif
  chatOpen       = true;
  focusChatInput = true;
  setVisible(true);
  fit();
  update();
  }

void ModMenu::closeChat() {
  if(!chatOpen)
    return;
  chatOpen       = false;
  focusChatInput = false;
  update();
  }

void ModMenu::refresh() {
  for(const auto& msg : RatherBridge::drainChat()) {
    Scripting::ModHost::inst().emit("chat:send", [msg](JSContext* ctx) {
      return JS_NewString(ctx, msg.c_str());
      });
    }
  for(const auto& res : RatherBridge::drainDialogResults()) {
    Scripting::ModHost::inst().emit("dialog:result", [res](JSContext* ctx) {
      return JS_NewString(ctx, res.c_str());
      });
    }
  if(RatherBridge::consumeReconnect()) {
    Scripting::ModHost::inst().emit("rather:reconnect", [](JSContext*) {
      return JS_UNDEFINED;
      });
    }
  const bool showHud = Gothic::inst().isInGame();
  const bool need    = active || chatOpen || showHud;
  if(isVisible()!=need)
    setVisible(need);
  if(!need)
    return;
  fit();
  update();
  }

void ModMenu::drawChatHud() {
  const float W  = float(w());
  const float H  = float(h());
  const float x  = W*0.13f;
  const float y  = H*0.015f;
  const float bw = W*0.56f;
  const float bh = chatOpen ? H*0.36f : H*0.25f;

  ImGui::SetNextWindowPos(ImVec2(x,y), ImGuiCond_Always);
  ImGui::SetNextWindowSize(ImVec2(bw,bh), ImGuiCond_Always);

  ImGuiWindowFlags flags = ImGuiWindowFlags_NoTitleBar | ImGuiWindowFlags_NoResize |
                           ImGuiWindowFlags_NoMove | ImGuiWindowFlags_NoCollapse |
                           ImGuiWindowFlags_NoSavedSettings | ImGuiWindowFlags_NoScrollbar;
  if(!chatOpen)
    flags |= ImGuiWindowFlags_NoInputs;

  ImGui::PushStyleColor(ImGuiCol_WindowBg, chatOpen ? ImVec4(0.07f,0.10f,0.12f,0.88f)
                                                    : ImVec4(0.06f,0.08f,0.10f,0.44f));
  ImGui::PushStyleColor(ImGuiCol_Border,   chatOpen ? ImVec4(0.38f,0.52f,0.50f,0.90f)
                                                    : ImVec4(0.30f,0.40f,0.42f,0.22f));
  ImGui::PushStyleVar(ImGuiStyleVar_WindowBorderSize, chatOpen ? 1.2f : 0.8f);
  ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(10.f,6.f));
  ImGui::PushStyleVar(ImGuiStyleVar_WindowRounding, 8.f);

  if(ImGui::Begin("##rather_samp_chat", nullptr, flags)) {
    ImGui::SetWindowFontScale(0.76f);
    const float inputH = chatOpen ? (ImGui::GetFrameHeightWithSpacing() + 8.f) : 0.f;
    if(ImGui::BeginChild("##chat_scroll", ImVec2(0, -inputH), false, ImGuiWindowFlags_NoBackground)) {
      if(chatLines.empty()) {
        ImGui::TextColored(ImVec4(0.66f,0.76f,0.74f,0.88f), "Подключено, нажмите на чат чтобы открыть!");
        } else {
        for(const auto& line : chatLines) {
          ImVec4 col(0.86f,0.89f,0.90f,0.96f);
          if(line.rfind("[Rather",0)==0 || line.rfind("[Сервер",0)==0 || line.rfind("[Система",0)==0)
            col = ImVec4(0.62f,0.78f,0.71f,1.f);
          else if(line.rfind("[Ошибка",0)==0 || line.rfind("Error",0)==0)
            col = ImVec4(0.82f,0.48f,0.46f,1.f);
          ImGui::PushStyleColor(ImGuiCol_Text, col);
          ImGui::TextWrapped("%s", line.c_str());
          ImGui::PopStyleColor();
          }
        }
      if(chatScrollBottom || !chatOpen) {
        ImGui::SetScrollHereY(1.f);
        chatScrollBottom = false;
        }
      }
    ImGui::EndChild();

    if(chatOpen) {
      const float btnW = std::max(120.f, bw*0.26f);
      ImGui::SetNextItemWidth(std::max(60.f, ImGui::GetContentRegionAvail().x - btnW));
      if(focusChatInput) {
        ImGui::SetKeyboardFocusHere();
        focusChatInput = false;
        }
      bool submit = ImGui::InputText("##chat_in", chatBuf, sizeof(chatBuf), ImGuiInputTextFlags_EnterReturnsTrue);
      ImGui::SameLine();
      ImGui::PushStyleColor(ImGuiCol_Button, ImVec4(0.78f,0.60f,0.24f,0.95f));
      ImGui::PushStyleColor(ImGuiCol_Text,   ImVec4(0.08f,0.06f,0.04f,1.f));
      if(ImGui::Button("Отпр.", ImVec2(btnW*0.60f, 0.f)))
        submit = true;
      ImGui::PopStyleColor(2);
      ImGui::SameLine();
      if(ImGui::Button("X", ImVec2(btnW*0.32f, 0.f)))
        closeChat();

      if(submit) {
        std::string msg(chatBuf);
        chatBuf[0] = '\0';
        closeChat();
        const auto first = msg.find_first_not_of(" \t\r\n");
        if(first!=std::string::npos) {
          const auto last = msg.find_last_not_of(" \t\r\n");
          msg = msg.substr(first, last-first+1);
          Scripting::ModHost::inst().emit("chat:send", [msg](JSContext* ctx) {
            return JS_NewString(ctx, msg.c_str());
            });
          }
        }
      }
    ImGui::SetWindowFontScale(1.f);
    }
  ImGui::End();

  ImGui::PopStyleVar(3);
  ImGui::PopStyleColor(2);
  }

void ModMenu::paintEvent(PaintEvent& e) {
  if(w()<=0 || h()<=0)
    return;

  if(active) {
    backend.setScale(unit());
    backend.newFrame(w(),h());
    const bool keep = panel.draw(float(w()),float(h()));

    Painter p(e);
    p.setBrush(Brush(Color(0.f,0.f,0.f,0.55f)));
    p.drawRect(0,0,w(),h());
    backend.render(p);

    if(!keep)
      close();
    return;
    }

  if(Gothic::inst().isInGame() && !Gothic::inst().isPause() && sHudVisible) {
    backend.setScale(unit());
    backend.newFrame(w(),h());
    drawRatherNametags(float(w()), float(h()));
    drawChatHud();

    Painter p(e);
    backend.render(p);
    }
  }

// --- keyboard

void ModMenu::feedKey(const KeyEvent& e, bool down) {
  backend.key(e.key,down);
  }

void ModMenu::keyDownEvent(KeyEvent& e) {
  if(!isInputActive()) {
    e.ignore();
    return;
    }
  e.accept();

  if(e.key==Event::K_ESCAPE) {
    if(chatOpen) {
      closeChat();
      return;
      }
    if(!backend.wantsText()) {
      close();
      return;
      }
    }

  feedKey(e,true);
  if(e.code>=32 && e.code!=127 && e.code<0x110000 && !(e.modifier&Event::M_Ctrl)) {
    uint32_t c = e.code;
    if((e.modifier&Event::M_Shift) && c>='a' && c<='z')
      c -= 'a'-'A';
    backend.text(c);
    }
  update();
  }

void ModMenu::keyRepeatEvent(KeyEvent& e) {
  keyDownEvent(e);
  }

void ModMenu::keyUpEvent(KeyEvent& e) {
  if(!isInputActive()) {
    e.ignore();
    return;
    }
  feedKey(e,false);
  e.accept();
  }

// --- the mouse of the desktop

namespace {
int imguiButton(const MouseEvent& e) {
  return e.button==MouseEvent::ButtonRight ? 1 : e.button==MouseEvent::ButtonMid ? 2 : 0;
  }
}

void ModMenu::mouseDownEvent(MouseEvent& e) {
#ifdef OPENGOTHIC_TOUCH_UI
  e.ignore();
  return;
#endif
  if(!isInputActive()) {
    e.ignore();
    return;
    }
  e.accept();
  backend.mouseMove(float(e.x),float(e.y));
  backend.mouseButton(imguiButton(e),true);
  update();
  }

void ModMenu::mouseUpEvent(MouseEvent& e) {
  if(!isInputActive()) {
    e.ignore();
    return;
    }
  backend.mouseMove(float(e.x),float(e.y));
  backend.mouseButton(imguiButton(e),false);
  update();
  }

void ModMenu::mouseMoveEvent(MouseEvent& e) {
  if(!isInputActive())
    return;
  backend.mouseMove(float(e.x),float(e.y));
  }

void ModMenu::mouseDragEvent(MouseEvent& e) {
  if(!isInputActive())
    return;
  backend.mouseMove(float(e.x),float(e.y));
  }

void ModMenu::mouseWheelEvent(MouseEvent& e) {
  if(!isInputActive()) {
    e.ignore();
    return;
    }
  backend.mouseMove(float(e.x),float(e.y));
  backend.mouseWheel(0.f,float(e.delta)/120.f);
  update();
  }

// --- the touch screen

void ModMenu::mobileTap(float x, float y) {
  if(!isInputActive())
    return;
  if(chatOpen && !active) {
    const float W = float(w()), H = float(h());
    if(x < W*0.11f || x > W*0.72f || y > H*0.42f) {
      closeChat();
      return;
      }
    }
  backend.mouseMove(x,y);
  backend.mouseButton(0,true);
  backend.mouseButton(0,false);
  update();
  }

void ModMenu::mobileTouch(float x, float y, int phase) {
  if(!isInputActive())
    return;
  if(phase==0) {
    backend.mouseMove(x,y);
    touchY    = y;
    startY    = y;
    scrolling = false;
    return;
    }
  if(phase!=1)
    return;

  if(!scrolling) {
    if(std::abs(y-startY)<float(h())*0.025f)
      return;
    scrolling = true;
    touchY    = y;
    return;
    }
  backend.scrollByPixels(y-touchY);
  touchY = y;
  update();
  }
