#pragma once
#include "esp_wifi.h"
enum {ARDUINO_EVENT_WIFI_STA_START,ARDUINO_EVENT_WIFI_STA_STOP,ARDUINO_EVENT_WIFI_STA_GOT_IP,ARDUINO_EVENT_WIFI_STA_DISCONNECTED,ARDUINO_EVENT_WIFI_STA_LOST_IP};
struct arduino_event_t { int event_id;struct { struct { uint16_t reason; } wifi_sta_disconnected; } event_info{}; };
constexpr int WL_CONNECTED=3;
struct HostIp { operator uint32_t() const { return fakeConnected?0x1001a8c0u:0; }String toString() const {return "192.168.1.16";} };
struct HostWifi {
  bool automatic=true;
  struct { bool started() const {return fakeStarted;}bool connected() const {return fakeConnected;} } STA;
  int status() const {return fakeStatus;}
  HostIp localIP() const {return {};}
  bool getAutoReconnect() const {return automatic;}
  void setAutoReconnect(bool value) {automatic=value;}
};
inline HostWifi WiFi;
