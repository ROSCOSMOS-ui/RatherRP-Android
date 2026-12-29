#include "modmenu.h"

#include <algorithm>
#include <cstring>

#include <imgui.h>

#include <Tempest/Event>
#include <Tempest/Painter>

#include "gothic.h"
#include "resources.h"
#include "camera.h"
#include <sstream>
#include <mutex>
#include <vector>
#include <chrono>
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
    dl->AddRectFilled(p0, p1, IM_COL32(9, 11, 12, 195), 4.f);
    dl->AddRect(p0, p1, IM_COL32(198, 180, 140, 135), 4.f, 0, 1.f);
    dl->AddText(ImVec2(sx - ts.x * 0.5f, sy - ts.y - 1.f), IM_COL32(235, 228, 214, 250), tg.name.c_str());
  }
}


static uint64_t steadyNowMs() {
  using namespace std::chrono;
  return uint64_t(duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count());
  }

std::deque<std::string> ModMenu::chatLines;
bool                    ModMenu::chatScrollBottom   = false;
int                     ModMenu::chatScrollOffset   = 0;
uint64_t                ModMenu::chatLastActivityMs = 0;

ModMenu::ModMenu(TextureAtlas& atlas):backend(atlas) {
  setVisible(false);
  setFocusPolicy(NoFocus);
  }

void ModMenu::wakeChat() {
  chatLastActivityMs = steadyNowMs();
  }

void ModMenu::scrollChat(int deltaLines) {
  if(deltaLines==0)
    return;
  chatLastActivityMs = steadyNowMs();
  const int maxOff = std::max(0, int(chatLines.size()) - 6);
  chatScrollOffset = std::clamp(chatScrollOffset + deltaLines, 0, maxOff);
  }

void ModMenu::pushChat(const std::string& line) {
  if(line.empty())
    return;
  chatLines.push_back(line);
  while(chatLines.size()>100)
    chatLines.pop_front();
  chatScrollOffset   = 0;
  chatScrollBottom   = true;
  chatLastActivityMs = steadyNowMs();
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
  wakeChat();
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
  if(const int sc = RatherBridge::consumeChatScroll(); sc!=0)
    scrollChat(sc);
  {
    auto updates = RatherBridge::drainSettingUpdates();
    if(!updates.empty()) {
      Resources::device().waitIdle();
      for(const auto& u : updates) {
        if(u.kind==1)
          Gothic::settingsSetF(u.section, u.key, u.floatVal);
        else if(u.kind==2)
          Gothic::settingsSetS(u.section, u.key, u.strVal);
        else
          Gothic::settingsSetI(u.section, u.key, u.intVal);
        }
      Gothic::settingsSetI("MOBILE", "version", 12);
      Gothic::flushSettings();
      }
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

static bool parseHexTag(const std::string& s, size_t pos, ImVec4& outCol) {
  if(pos + 9 > s.size() || s[pos]!='{' || s[pos+1]!='#' || s[pos+8]!='}')
    return false;
  auto hexNibble = [](char c) -> int {
    if(c>='0' && c<='9') return c - '0';
    if(c>='a' && c<='f') return 10 + (c - 'a');
    if(c>='A' && c<='F') return 10 + (c - 'A');
    return -1;
    };
  int v[6];
  for(int i=0; i<6; ++i) {
    v[i] = hexNibble(s[pos + 2 + size_t(i)]);
    if(v[i] < 0)
      return false;
    }
  const float r = float((v[0]<<4) | v[1]) / 255.f;
  const float g = float((v[2]<<4) | v[3]) / 255.f;
  const float b = float((v[4]<<4) | v[5]) / 255.f;
  outCol = ImVec4(r, g, b, 1.f);
  return true;
  }

static void drawColoredChatLine(const std::string& line, float alpha, float maxWidth) {
  ImVec4 curCol(0.92f, 0.89f, 0.84f, alpha);
  if(line.rfind("[Rather",0)==0 || line.rfind("[Сервер",0)==0 || line.rfind("[Система",0)==0)
    curCol = ImVec4(0.78f, 0.71f, 0.55f, alpha);
  else if(line.rfind("[Ошибка",0)==0 || line.rfind("Error",0)==0)
    curCol = ImVec4(0.76f, 0.47f, 0.43f, alpha);

  struct Span { std::string text; ImVec4 col; };
  std::vector<Span> spans;
  std::string buf;
  for(size_t i=0; i<line.size(); ) {
    ImVec4 parsed;
    if(parseHexTag(line, i, parsed)) {
      if(!buf.empty()) {
        spans.push_back({buf, curCol});
        buf.clear();
        }
      parsed.w = alpha;
      curCol = parsed;
      i += 9;
      continue;
      }
    buf.push_back(line[i++]);
    }
  if(!buf.empty())
    spans.push_back({buf, curCol});

  // Render spans with word-aware wrapping so multi-color lines stay clean
  float lineX = 0.f;
  bool firstOnRow = true;
  for(const auto& sp : spans) {
    size_t pos = 0;
    while(pos < sp.text.size()) {
      size_t next = sp.text.find(' ', pos);
      std::string word = (next==std::string::npos) ? sp.text.substr(pos) : sp.text.substr(pos, next - pos + 1);
      pos = (next==std::string::npos) ? sp.text.size() : (next + 1);
      const float w = ImGui::CalcTextSize(word.c_str()).x;
      if(!firstOnRow && lineX + w > maxWidth) {
        lineX = 0.f;
        firstOnRow = true;
        }
      if(!firstOnRow)
        ImGui::SameLine(0.f, 0.f);
      ImGui::PushStyleColor(ImGuiCol_Text, sp.col);
      ImGui::TextUnformatted(word.c_str());
      ImGui::PopStyleColor();
      lineX += w;
      firstOnRow = false;
      }
    }
  }

void ModMenu::drawChatHud() {
  const float W  = float(w());
  const float H  = float(h());
  const float x  = W*0.12f;
  const float y  = H*0.014f;
  const float bw = W*0.58f;
  const float bh = chatOpen ? H*0.38f : H*0.28f;

  // Smooth inactivity fade: bright for 10s, fades over 12s down to 0.28 alpha
  const uint64_t nowMs = steadyNowMs();
  if(chatLastActivityMs==0)
    chatLastActivityMs = nowMs;
  float alpha = 1.f;
  if(!chatOpen && chatScrollOffset==0) {
    const float idleSec = float(nowMs > chatLastActivityMs ? (nowMs - chatLastActivityMs) : 0) * 0.001f;
    if(idleSec > 10.f) {
      const float t = std::clamp((idleSec - 10.f) / 12.f, 0.f, 1.f);
      alpha = 1.f - t * 0.72f;
      }
    }

  int chatSizePct = RatherBridge::getLiveChatSize();
  if(chatSizePct <= 0)
    chatSizePct = Gothic::settingsGetI("MOBILE", "chatsize");
  if(chatSizePct < 70 || chatSizePct > 150)
    chatSizePct = 100;
  const float fontScale = 0.84f * (float(chatSizePct) / 100.f);

  ImGui::SetNextWindowPos(ImVec2(x,y), ImGuiCond_Always);
  ImGui::SetNextWindowSize(ImVec2(bw,bh), ImGuiCond_Always);

  ImGuiWindowFlags flags = ImGuiWindowFlags_NoTitleBar | ImGuiWindowFlags_NoResize |
                           ImGuiWindowFlags_NoMove | ImGuiWindowFlags_NoCollapse |
                           ImGuiWindowFlags_NoSavedSettings | ImGuiWindowFlags_NoScrollbar;
  if(!chatOpen)
    flags |= ImGuiWindowFlags_NoInputs;

  const float bgAlpha     = chatOpen ? 0.88f : (0.52f * alpha);
  const float borderAlpha = chatOpen ? 0.85f : (0.34f * alpha);
  ImGui::PushStyleColor(ImGuiCol_WindowBg, ImVec4(0.035f, 0.043f, 0.047f, bgAlpha));
  ImGui::PushStyleColor(ImGuiCol_Border,   ImVec4(0.78f, 0.71f, 0.55f, borderAlpha));
  ImGui::PushStyleVar(ImGuiStyleVar_WindowBorderSize, chatOpen ? 1.2f : 0.85f);
  ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(12.f, 8.f));
  ImGui::PushStyleVar(ImGuiStyleVar_WindowRounding, 4.f);

  if(ImGui::Begin("##rather_samp_chat", nullptr, flags)) {
    ImGui::SetWindowFontScale(fontScale);
    const float inputH = chatOpen ? (ImGui::GetFrameHeightWithSpacing() + 8.f) : 0.f;
    if(ImGui::BeginChild("##chat_scroll", ImVec2(0, -inputH), false, ImGuiWindowFlags_NoBackground)) {
      const float availW = std::max(80.f, ImGui::GetContentRegionAvail().x - 6.f);
      if(chatLines.empty()) {
        ImGui::TextColored(ImVec4(0.62f, 0.60f, 0.57f, 0.90f * alpha), "Подключено — нажмите на чат, чтобы написать");
        } else {
        const int total = int(chatLines.size());
        const int endIdx = std::max(0, total - chatScrollOffset);
        const int startIdx = std::max(0, endIdx - 24);
        if(chatScrollOffset > 0) {
          ImGui::TextColored(ImVec4(0.78f, 0.71f, 0.55f, 0.95f), "▲ История чата (+%d ниже)", chatScrollOffset);
          }
        for(int i = startIdx; i < endIdx; ++i) {
          drawColoredChatLine(chatLines[size_t(i)], alpha, availW);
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
      ImGui::PushStyleColor(ImGuiCol_Button, ImVec4(0.27f, 0.42f, 0.39f, 0.95f));
      ImGui::PushStyleColor(ImGuiCol_Text,   ImVec4(0.94f, 0.96f, 0.95f, 1.f));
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
