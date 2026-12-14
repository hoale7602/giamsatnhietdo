#pragma once
#if __has_include("EthernetPins.local.h")
#include "EthernetPins.local.h"
#include <ETH.h>
#include <esp_netif.h>
#define THERMOLINK_HAS_ETHERNET 1
#else
#define THERMOLINK_HAS_ETHERNET 0
#endif

namespace TelemetryNetwork {
#if THERMOLINK_HAS_ETHERNET
static std::atomic<bool> started{false};
inline bool start() {
  if (started) return true;
  started = ETH.begin(ETH_PHY_LAN8720, THERMO_ETH_PHY_ADDR, THERMO_ETH_MDC, THERMO_ETH_MDIO, THERMO_ETH_POWER, THERMO_ETH_CLOCK);
  return started.load();
}
inline void stop() { if (started) { ETH.end(); started = false; } }
inline bool ready() { return started && ETH.linkUp() && ETH.hasIP(); }
inline bool select() { return ETH.setDefault(); }
inline String ip() { return ETH.localIP().toString(); }
inline bool interfaceName(char *name) { return esp_netif_get_netif_impl_name(ETH.netif(), name) == ESP_OK; }
#else
inline bool start() { return false; }
inline void stop() {}
inline bool ready() { return false; }
inline bool select() { return false; }
inline String ip() { return ""; }
inline bool interfaceName(char *) { return false; }
#endif
inline void selectWifi() { if (WiFi.status() == WL_CONNECTED) WiFi.STA.setDefault(); }
}
