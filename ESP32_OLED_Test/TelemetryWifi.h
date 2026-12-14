#pragma once
#include <WiFi.h>
#include <esp_wifi.h>
#include <esp_timer.h>
#include <new>
#include "DeviceLog.h"
#include "TelemetryHealth.h"
#include "NetworkConfiguration.h"

namespace TelemetryWifi {
inline uint64_t nowMs() { return uint64_t(esp_timer_get_time() / 1000); }
struct Events {
  uint32_t starts = 0, stops = 0, disconnects = 0, gotIp = 0;
  uint32_t linkLosses = 0;
  bool ipLost = false;
  uint32_t pendingDisconnects = 0, pendingLostIp = 0, expectedDisconnects = 0;
  uint16_t reason = 0;
  uint64_t intentionalUntil = 0;
};
static Events events;
static portMUX_TYPE eventLock = portMUX_INITIALIZER_UNLOCKED;
// Callback only records metadata. SDK/network operations and UART logging are
// executed by the telemetry worker, never by the Wi-Fi event task.
inline void onEvent(const arduino_event_t *event) {
  const auto now = nowMs();
  portENTER_CRITICAL(&eventLock);
  switch (event->event_id) {
    case ARDUINO_EVENT_WIFI_STA_START: ++events.starts; break;
    case ARDUINO_EVENT_WIFI_STA_STOP: ++events.stops; break;
    case ARDUINO_EVENT_WIFI_STA_GOT_IP: ++events.gotIp; events.ipLost = false; break;
    case ARDUINO_EVENT_WIFI_STA_DISCONNECTED:
      ++events.disconnects; ++events.pendingDisconnects;
      ++events.linkLosses; events.ipLost = true;
      events.reason = event->event_info.wifi_sta_disconnected.reason;
      if (now < events.intentionalUntil && events.reason == WIFI_REASON_ASSOC_LEAVE)
        ++events.expectedDisconnects;
      break;
    case ARDUINO_EVENT_WIFI_STA_LOST_IP: ++events.pendingLostIp; ++events.linkLosses; events.ipLost = true; break;
    default: break;
  }
  portEXIT_CRITICAL(&eventLock);
}
inline Events snapshot() { portENTER_CRITICAL(&eventLock); auto value = events; portEXIT_CRITICAL(&eventLock); return value; }
inline void expectDisconnect() { portENTER_CRITICAL(&eventLock); events.intentionalUntil = nowMs() + 5000; portEXIT_CRITICAL(&eventLock); }

// Apply only to STA and reapply after a driver restart. No SSID, channel
// or BSSID pinning. Avoid a 40 MHz secondary channel for small 2.4 GHz uploads.
inline void tuneRadio() {
  auto rc = esp_wifi_set_bandwidth(WIFI_IF_STA, WIFI_BW_HT20);
  DeviceLog::write(rc == ESP_OK ? "INFO" : "WARN", "WIFI", "STA HT20 sdk=%s", esp_err_to_name(rc));
}

class Session {
  enum class Stage { Idle, Disconnect, Stop, Start, Connecting } stage = Stage::Idle;
  struct Saved { wifi_config_t config{}; uint8_t mac[6]{}; };
  Saved *saved = nullptr;
  bool owned = false, previousAuto = true;
  uint64_t deadline = 0, lastLog = 0;
  uint32_t awaited = 0, lastIp = 0, lastLoss = 0, connectGotIp = 0;
  bool lastActionTest = false;
  TelemetryHealth::WifiAction test = TelemetryHealth::WifiAction::None;
  void clearSaved() { if (saved) { memset(saved, 0, sizeof(*saved)); delete saved; saved = nullptr; } }
  bool result(const char *operation, esp_err_t error) {
    DeviceLog::write(error == ESP_OK ? "INFO" : "WARN", "WIFI_RECOVERY", "step=%s sdk=%s(0x%x) status=%d",
      operation, esp_err_to_name(error), unsigned(error), int(WiFi.status()));
    return error == ESP_OK;
  }
  void connect() {
    const auto before = snapshot();
    const auto error = esp_wifi_connect();
    if (error == ESP_OK || error == ESP_ERR_WIFI_CONN) {
      // Arduino's first-connect retry can already own an in-flight attempt even
      // with autoReconnect=false. Adopt one bounded wait instead of piling on.
      if (error == ESP_OK) result("connect", error);
      else DeviceLog::write("INFO", "WIFI_RECOVERY", "connect sdk=%s(0x%x); awaiting event/deadline", esp_err_to_name(error), unsigned(error));
      stage = Stage::Connecting; connectGotIp = before.gotIp;
      deadline = nowMs() + TelemetryHealth::WifiRecovery::CONNECT_WAIT_MS;
      policy.connecting(nowMs());
    } else { result("connect", error); stage = Stage::Idle; policy.actionFailed(nowMs()); }
    clearSaved();
  }
  void startDriver() {
    if (!saved) { stage = Stage::Idle; return; }
    uint8_t mac[6]{};
    if (!result("read_mac_stopped", esp_wifi_get_mac(WIFI_IF_STA, mac))) { clearSaved(); stage = Stage::Idle; return; }
    if (memcmp(mac, saved->mac, sizeof(mac)) && !result("restore_mac", esp_wifi_set_mac(WIFI_IF_STA, saved->mac))) {
      clearSaved(); stage = Stage::Idle; return;
    }
    const auto before = snapshot();
    if (!result("start", esp_wifi_start())) { clearSaved(); stage = Stage::Idle; return; }
    stage = Stage::Start; awaited = before.starts; deadline = nowMs() + 3000;
  }
public:
  TelemetryHealth::WifiRecovery policy;
  ~Session() { clearSaved(); }
  bool transitioning() const { return stage != Stage::Idle; }
  bool actionWasTest() const { return lastActionTest; }
  bool requestTest(bool restart) {
    if (!owned || transitioning() || test != TelemetryHealth::WifiAction::None || !policy.acceptTest(nowMs())) return false;
    test = restart ? TelemetryHealth::WifiAction::RestartDriver : TelemetryHealth::WifiAction::Reconnect;
    return true;
  }
  void maintain(bool allowed) {
    if (!allowed) {
      if (owned) { WiFi.setAutoReconnect(previousAuto); owned = false; }
      stage = Stage::Idle; clearSaved(); test = TelemetryHealth::WifiAction::None; policy.pause();
      return;
    }
    if (!owned) {
      previousAuto = WiFi.getAutoReconnect(); WiFi.setAutoReconnect(false); owned = true;
      DeviceLog::write("INFO", "WIFI_RECOVERY", "worker owns recovery; automatic reconnect disabled");
      if (WiFi.status() != WL_CONNECTED) {
        const auto before = snapshot();
        stage = Stage::Connecting; connectGotIp = before.gotIp;
        deadline = nowMs() + TelemetryHealth::WifiRecovery::CONNECT_WAIT_MS;
        policy.connecting(nowMs());
      }
    }
    const auto at = nowMs(); auto state = snapshot();
    if (lastLoss != state.linkLosses) {
      lastLoss = state.linkLosses;
      if (!transitioning() && state.ipLost) policy.linkLost(at);
    }
    if ((state.pendingDisconnects || state.pendingLostIp) && (!lastLog || at - lastLog >= 30000)) {
      portENTER_CRITICAL(&eventLock);
      state = events; events.pendingDisconnects = events.pendingLostIp = events.expectedDisconnects = 0;
      portEXIT_CRITICAL(&eventLock);
      DeviceLog::write("WARN", "WIFI", "events disconnect=%lu lastReason=%u lostIp=%lu expected=%lu; worker will recover",
        (unsigned long)state.pendingDisconnects, unsigned(state.reason), (unsigned long)state.pendingLostIp,
        (unsigned long)state.expectedDisconnects);
      lastLog = at;
    }
    if (stage == Stage::Connecting && state.gotIp != connectGotIp &&
        WiFi.status() == WL_CONNECTED && uint32_t(WiFi.localIP())) stage = Stage::Idle;
    else if (stage == Stage::Disconnect && state.disconnects != awaited) connect();
    else if (stage == Stage::Stop && (state.stops != awaited || !WiFi.STA.started())) startDriver();
    else if (stage == Stage::Start && state.starts != awaited && WiFi.STA.started()) {
      tuneRadio();
      wifi_config_t current{}; uint8_t mac[6]{};
      bool verified = saved && result("read_config", esp_wifi_get_config(WIFI_IF_STA, &current));
      if (verified && memcmp(&current, &saved->config, sizeof(current)))
        verified = result("restore_config", esp_wifi_set_config(WIFI_IF_STA, &saved->config));
      memset(&current, 0, sizeof(current));
      verified = verified && result("read_mac", esp_wifi_get_mac(WIFI_IF_STA, mac)) && !memcmp(mac, saved->mac, sizeof(mac));
      if (verified && NetworkConfiguration::isEnterprise()) verified = NetworkConfiguration::configureEnterpriseRuntime();
      DeviceLog::write(verified ? "INFO" : "ERROR", "WIFI_RECOVERY", "configuration_verified=%d; credentials and identity retained", verified);
      if (verified) connect(); else { stage = Stage::Idle; clearSaved(); }
    }
    if (transitioning() && nowMs() >= deadline) {
      result("event_deadline", ESP_ERR_TIMEOUT); stage = Stage::Idle; clearSaved();
    }
    state = snapshot();
    if (!transitioning() && state.gotIp != lastIp && WiFi.status() == WL_CONNECTED && uint32_t(WiFi.localIP())) {
      lastIp = state.gotIp;
      policy.gotIp(at);
      DeviceLog::write("INFO", "WIFI_RECOVERY", "step=GOT_IP generation=%lu ip=%s", (unsigned long)lastIp, WiFi.localIP().toString().c_str());
    }
  }
  TelemetryHealth::WifiAction nextAction(bool allowed, bool ready, bool silent) {
    lastActionTest = false;
    if (!allowed || transitioning()) return TelemetryHealth::WifiAction::None;
    if (test != TelemetryHealth::WifiAction::None) {
      const auto action = test; test = TelemetryHealth::WifiAction::None;
      lastActionTest = true;
      DeviceLog::write("INFO", "WIFI_TEST", "begin mode=%s", action == TelemetryHealth::WifiAction::RestartDriver ? "restart" : "disconnect");
      return action;
    }
    return policy.poll(nowMs(), allowed, ready, silent);
  }
  void execute(TelemetryHealth::WifiAction action) {
    using TelemetryHealth::WifiAction;
    if (!owned || action == WifiAction::None) return;
    if (action == WifiAction::RestartDriver || !WiFi.STA.started()) {
      clearSaved(); saved = new (std::nothrow) Saved;
      if (!saved) { result("snapshot_allocation", ESP_ERR_NO_MEM); policy.actionFailed(nowMs()); return; }
      if (!result("save_config", esp_wifi_get_config(WIFI_IF_STA, &saved->config)) ||
          !result("save_mac", esp_wifi_get_mac(WIFI_IF_STA, saved->mac))) { clearSaved(); policy.actionFailed(nowMs()); return; }
      const auto before = snapshot(); const bool stopped = !WiFi.STA.started();
      expectDisconnect();
      if (!result("stop", esp_wifi_stop())) { clearSaved(); policy.actionFailed(nowMs()); return; }
      policy.actionStarted(nowMs(), WifiAction::RestartDriver, lastActionTest);
      stage = Stage::Stop; awaited = before.stops; deadline = nowMs() + 3000;
      if (stopped) startDriver();
    } else {
      if (!WiFi.STA.connected()) { policy.actionStarted(nowMs(), action, lastActionTest); connect(); return; }
      const auto before = snapshot(); expectDisconnect();
      const auto error = esp_wifi_disconnect();
      result("disconnect", error);
      if (error == ESP_OK) { policy.actionStarted(nowMs(), action, lastActionTest); stage = Stage::Disconnect; awaited = before.disconnects; deadline = nowMs() + 2000; }
      else if (error == ESP_ERR_WIFI_NOT_CONNECT) { policy.actionStarted(nowMs(), action, lastActionTest); connect(); }
      else policy.actionFailed(nowMs());
    }
  }
};
}
