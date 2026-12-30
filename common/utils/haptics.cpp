#include <sstream>
#include <locale>
#include "haptics.h"
#include "tts.h"

#include <mutex>

namespace {
std::mutex               bridgeMtx;
std::vector<std::string> pendingChat;
std::vector<std::string> pendingDialogs;
bool                     pendingReconnect = false;
int                      pendingChatScroll = 0;
int                      liveChatSize = 0;
std::vector<RatherBridge::SettingUpdate> pendingSettings;
}

std::vector<std::string> RatherBridge::drainChat() {
  std::lock_guard<std::mutex> lock(bridgeMtx);
  std::vector<std::string> out;
  out.swap(pendingChat);
  return out;
  }

int RatherBridge::consumeChatScroll() {
  std::lock_guard<std::mutex> lock(bridgeMtx);
  const int out = pendingChatScroll;
  pendingChatScroll = 0;
  return out;
  }

int RatherBridge::getLiveChatSize() {
  std::lock_guard<std::mutex> lock(bridgeMtx);
  return liveChatSize;
  }

std::vector<RatherBridge::SettingUpdate> RatherBridge::drainSettingUpdates() {
  std::lock_guard<std::mutex> lock(bridgeMtx);
  std::vector<RatherBridge::SettingUpdate> out;
  out.swap(pendingSettings);
  return out;
  }

bool RatherBridge::consumeReconnect() {
  std::lock_guard<std::mutex> lock(bridgeMtx);
  const bool out = pendingReconnect;
  pendingReconnect = false;
  return out;
  }

std::vector<std::string> RatherBridge::drainDialogResults() {
  std::lock_guard<std::mutex> lock(bridgeMtx);
  std::vector<std::string> out;
  out.swap(pendingDialogs);
  return out;
  }

#ifdef __ANDROID__
#include <jni.h>

namespace {
JavaVM*   vm           = nullptr;
jclass    haptics      = nullptr;
jmethodID vibrateM     = nullptr;
jclass    bridgeCls    = nullptr;
jmethodID openChatM    = nullptr;
jmethodID showKickM    = nullptr;
jmethodID showDialogM  = nullptr;
jmethodID showPauseM   = nullptr;
jmethodID getNickM     = nullptr;
jmethodID getServerM   = nullptr;
jmethodID copyClipM    = nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_org_opengothic_app_RatherBridge_nativeOnChatSend(JNIEnv* env, jclass, jstring jtext) {
  if(jtext==nullptr)
    return;
  const char* utf = env->GetStringUTFChars(jtext, nullptr);
  if(utf!=nullptr) {
    std::lock_guard<std::mutex> lock(bridgeMtx);
    pendingChat.emplace_back(utf);
    env->ReleaseStringUTFChars(jtext, utf);
    }
  }

extern "C" JNIEXPORT void JNICALL
Java_org_opengothic_app_RatherBridge_nativeOnDialogResult(JNIEnv* env, jclass, jstring jjson) {
  if(jjson==nullptr)
    return;
  const char* utf = env->GetStringUTFChars(jjson, nullptr);
  if(utf!=nullptr) {
    std::lock_guard<std::mutex> lock(bridgeMtx);
    pendingDialogs.emplace_back(utf);
    env->ReleaseStringUTFChars(jjson, utf);
    }
  }

extern "C" JNIEXPORT void JNICALL
Java_org_opengothic_app_RatherBridge_nativeOnChatScroll(JNIEnv*, jclass, jint delta) {
  std::lock_guard<std::mutex> lock(bridgeMtx);
  pendingChatScroll += int(delta);
  }

extern "C" JNIEXPORT void JNICALL
Java_org_opengothic_app_RatherBridge_nativeOnChatSizeChanged(JNIEnv*, jclass, jint pct) {
  std::lock_guard<std::mutex> lock(bridgeMtx);
  liveChatSize = int(pct);
  }

extern "C" JNIEXPORT void JNICALL
Java_org_opengothic_app_RatherBridge_nativeSetMobileSetting(JNIEnv* env, jclass, jstring jkey, jint val) {
  if(jkey==nullptr)
    return;
  const char* utf = env->GetStringUTFChars(jkey, nullptr);
  if(utf!=nullptr) {
    std::lock_guard<std::mutex> lock(bridgeMtx);
    RatherBridge::SettingUpdate u;
    u.section = "MOBILE";
    u.key     = utf;
    u.intVal  = int(val);
    u.kind    = 0;
    pendingSettings.push_back(std::move(u));
    env->ReleaseStringUTFChars(jkey, utf);
    }
  }

extern "C" JNIEXPORT void JNICALL
Java_org_opengothic_app_RatherBridge_nativeSetSetting(JNIEnv* env, jclass, jstring jsec, jstring jkey, jstring jval, jint kind) {
  if(jsec==nullptr || jkey==nullptr || jval==nullptr)
    return;
  const char* s = env->GetStringUTFChars(jsec, nullptr);
  const char* k = env->GetStringUTFChars(jkey, nullptr);
  const char* v = env->GetStringUTFChars(jval, nullptr);
  if(s!=nullptr && k!=nullptr && v!=nullptr) {
    RatherBridge::SettingUpdate u;
    u.section = s;
    u.key     = k;
    u.strVal  = v;
    u.kind    = int(kind);
    try {
      if(u.kind==0) {
        u.intVal = std::stoi(u.strVal);
      } else if(u.kind==1) {
        std::istringstream iss(u.strVal);
        iss.imbue(std::locale::classic());
        float fv = 0.f;
        if(iss >> fv)
          u.floatVal = fv;
      }
    } catch(...) {}
    std::lock_guard<std::mutex> lock(bridgeMtx);
    pendingSettings.push_back(std::move(u));
    }
  if(s!=nullptr) env->ReleaseStringUTFChars(jsec, s);
  if(k!=nullptr) env->ReleaseStringUTFChars(jkey, k);
  if(v!=nullptr) env->ReleaseStringUTFChars(jval, v);
  }

extern "C" JNIEXPORT void JNICALL
Java_org_opengothic_app_RatherBridge_nativeOnReconnect(JNIEnv*, jclass) {
  std::lock_guard<std::mutex> lock(bridgeMtx);
  pendingReconnect = true;
  }

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* jvm, void*) {
  vm = jvm;
  JNIEnv* env = nullptr;
  if(vm->GetEnv(reinterpret_cast<void**>(&env),JNI_VERSION_1_6)!=JNI_OK || env==nullptr)
    return JNI_VERSION_1_6;

  jclass cls = env->FindClass("org/opengothic/app/Haptics");
  if(cls!=nullptr) {
    haptics  = static_cast<jclass>(env->NewGlobalRef(cls));
    vibrateM = env->GetStaticMethodID(haptics,"vibrate","(II)V");
    env->DeleteLocalRef(cls);
    }
  if(env->ExceptionCheck())
    env->ExceptionClear();

  jclass bcls = env->FindClass("org/opengothic/app/RatherBridge");
  if(bcls!=nullptr) {
    bridgeCls   = static_cast<jclass>(env->NewGlobalRef(bcls));
    openChatM   = env->GetStaticMethodID(bridgeCls,"openChatInput","()V");
    showKickM   = env->GetStaticMethodID(bridgeCls,"showKickDialog","(Ljava/lang/String;Ljava/lang/String;)V");
    showDialogM = env->GetStaticMethodID(bridgeCls,"showDialog","(Ljava/lang/String;)V");
    showPauseM  = env->GetStaticMethodID(bridgeCls,"showPauseMenu","()V");
    getNickM    = env->GetStaticMethodID(bridgeCls,"getSavedNick","()Ljava/lang/String;");
    getServerM  = env->GetStaticMethodID(bridgeCls,"getSavedServer","()Ljava/lang/String;");
    copyClipM   = env->GetStaticMethodID(bridgeCls,"copyToClipboard","(Ljava/lang/String;)V");
    env->DeleteLocalRef(bcls);
    }
  if(env->ExceptionCheck())
    env->ExceptionClear();

  Tts::onLoad(vm,env);
  return JNI_VERSION_1_6;
  }

void Haptics::vibrate(int ms, int strength) {
  if(vm==nullptr || haptics==nullptr || vibrateM==nullptr)
    return;
  JNIEnv* env = nullptr;
  bool attached = false;
  if(vm->GetEnv(reinterpret_cast<void**>(&env),JNI_VERSION_1_6)!=JNI_OK) {
    if(vm->AttachCurrentThread(&env,nullptr)!=JNI_OK)
      return;
    attached = true;
    }
  env->CallStaticVoidMethod(haptics,vibrateM,jint(ms),jint(strength));
  if(env->ExceptionCheck())
    env->ExceptionClear();
  if(attached)
    vm->DetachCurrentThread();
  }

void RatherBridge::openChat() {
  if(vm==nullptr || bridgeCls==nullptr || openChatM==nullptr)
    return;
  JNIEnv* env = nullptr;
  bool attached = false;
  if(vm->GetEnv(reinterpret_cast<void**>(&env),JNI_VERSION_1_6)!=JNI_OK) {
    if(vm->AttachCurrentThread(&env,nullptr)!=JNI_OK)
      return;
    attached = true;
    }
  env->CallStaticVoidMethod(bridgeCls,openChatM);
  if(env->ExceptionCheck())
    env->ExceptionClear();
  if(attached)
    vm->DetachCurrentThread();
  }

void RatherBridge::showKick(const std::string& title, const std::string& message) {
  if(vm==nullptr || bridgeCls==nullptr || showKickM==nullptr)
    return;
  JNIEnv* env = nullptr;
  bool attached = false;
  if(vm->GetEnv(reinterpret_cast<void**>(&env),JNI_VERSION_1_6)!=JNI_OK) {
    if(vm->AttachCurrentThread(&env,nullptr)!=JNI_OK)
      return;
    attached = true;
    }
  jstring jt = env->NewStringUTF(title.c_str());
  jstring jm = env->NewStringUTF(message.c_str());
  env->CallStaticVoidMethod(bridgeCls,showKickM,jt,jm);
  env->DeleteLocalRef(jt);
  env->DeleteLocalRef(jm);
  if(env->ExceptionCheck())
    env->ExceptionClear();
  if(attached)
    vm->DetachCurrentThread();
  }

void RatherBridge::showDialog(const std::string& json) {
  if(vm==nullptr || bridgeCls==nullptr || showDialogM==nullptr)
    return;
  JNIEnv* env = nullptr;
  bool attached = false;
  if(vm->GetEnv(reinterpret_cast<void**>(&env),JNI_VERSION_1_6)!=JNI_OK) {
    if(vm->AttachCurrentThread(&env,nullptr)!=JNI_OK)
      return;
    attached = true;
    }
  jstring jj = env->NewStringUTF(json.c_str());
  env->CallStaticVoidMethod(bridgeCls,showDialogM,jj);
  env->DeleteLocalRef(jj);
  if(env->ExceptionCheck())
    env->ExceptionClear();
  if(attached)
    vm->DetachCurrentThread();
  }

void RatherBridge::copyToClipboard(const std::string& text) {
  if(vm==nullptr || bridgeCls==nullptr || copyClipM==nullptr)
    return;
  JNIEnv* env = nullptr;
  bool attached = false;
  if(vm->GetEnv(reinterpret_cast<void**>(&env),JNI_VERSION_1_6)!=JNI_OK) {
    if(vm->AttachCurrentThread(&env,nullptr)!=JNI_OK)
      return;
    attached = true;
    }
  jstring jt = env->NewStringUTF(text.c_str());
  env->CallStaticVoidMethod(bridgeCls,copyClipM,jt);
  env->DeleteLocalRef(jt);
  if(env->ExceptionCheck())
    env->ExceptionClear();
  if(attached)
    vm->DetachCurrentThread();
  }

void RatherBridge::showPauseMenu() {
  if(vm==nullptr || bridgeCls==nullptr || showPauseM==nullptr)
    return;
  JNIEnv* env = nullptr;
  bool attached = false;
  if(vm->GetEnv(reinterpret_cast<void**>(&env),JNI_VERSION_1_6)!=JNI_OK) {
    if(vm->AttachCurrentThread(&env,nullptr)!=JNI_OK)
      return;
    attached = true;
    }
  env->CallStaticVoidMethod(bridgeCls,showPauseM);
  if(env->ExceptionCheck())
    env->ExceptionClear();
  if(attached)
    vm->DetachCurrentThread();
  }

static std::string callStaticString(jmethodID mid) {
  if(vm==nullptr || bridgeCls==nullptr || mid==nullptr)
    return "";
  JNIEnv* env = nullptr;
  bool attached = false;
  if(vm->GetEnv(reinterpret_cast<void**>(&env),JNI_VERSION_1_6)!=JNI_OK) {
    if(vm->AttachCurrentThread(&env,nullptr)!=JNI_OK)
      return "";
    attached = true;
    }
  std::string out;
  jstring jstr = static_cast<jstring>(env->CallStaticObjectMethod(bridgeCls,mid));
  if(env->ExceptionCheck()) {
    env->ExceptionClear();
    } else if(jstr!=nullptr) {
    const char* utf = env->GetStringUTFChars(jstr,nullptr);
    if(utf!=nullptr) {
      out.assign(utf);
      env->ReleaseStringUTFChars(jstr,utf);
      }
    env->DeleteLocalRef(jstr);
    }
  if(attached)
    vm->DetachCurrentThread();
  return out;
  }

std::string RatherBridge::getNick() {
  return callStaticString(getNickM);
  }

std::string RatherBridge::getServer() {
  return callStaticString(getServerM);
  }
#else
void Haptics::vibrate(int, int) {}
void RatherBridge::openChat() {}
void RatherBridge::showKick(const std::string&, const std::string&) {}
void RatherBridge::showDialog(const std::string&) {}
void RatherBridge::showPauseMenu() {}
void RatherBridge::copyToClipboard(const std::string&) {}
std::string RatherBridge::getNick() { return ""; }
std::string RatherBridge::getServer() { return ""; }
#endif
