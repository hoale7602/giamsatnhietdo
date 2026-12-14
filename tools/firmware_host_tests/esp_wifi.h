#pragma once
#include "HostRuntime.h"
using esp_err_t=int;
constexpr int ESP_OK=0,ESP_ERR_WIFI_CONN=0x3007,ESP_ERR_TIMEOUT=0x107,ESP_ERR_NO_MEM=0x101,ESP_ERR_WIFI_NOT_CONNECT=0x300f;
constexpr int WIFI_IF_STA=0,WIFI_REASON_ASSOC_LEAVE=8;
struct wifi_config_t { uint8_t bytes[64]{}; };
inline bool fakeStarted=true,fakeConnected=true,sdkConnecting=false;
inline int fakeStatus=3,connectCalls=0,stopCalls=0;
inline uint64_t lastConnectAt=0;
inline const char *esp_err_to_name(int value) { return value==ESP_OK?"ESP_OK":"TEST_ERROR"; }
constexpr int WIFI_BW_HT20=1;
inline int bandwidthCalls=0;
inline int esp_wifi_set_bandwidth(int iface,int bw) {
  assert(iface==WIFI_IF_STA && bw==WIFI_BW_HT20);
  ++bandwidthCalls;return ESP_OK;
}
inline int esp_wifi_connect() {
  ++connectCalls;lastConnectAt=fakeMillis;
  if(sdkConnecting)return ESP_ERR_WIFI_CONN;
  sdkConnecting=true;return ESP_OK;
}
inline int esp_wifi_disconnect() { fakeConnected=false;fakeStatus=6;sdkConnecting=false;return ESP_OK; }
inline int esp_wifi_stop() { ++stopCalls;fakeStarted=false;fakeConnected=false;sdkConnecting=false;fakeStatus=254;return ESP_OK; }
inline int esp_wifi_start() { fakeStarted=true;fakeStatus=6;return ESP_OK; }
inline int esp_wifi_get_config(int,wifi_config_t *out) { *out=wifi_config_t{};return ESP_OK; }
inline int esp_wifi_set_config(int,const wifi_config_t *) { return ESP_OK; }
inline int esp_wifi_get_mac(int,uint8_t *out) { const uint8_t mac[6]={2,66,116,18,74,236};memcpy(out,mac,6);return ESP_OK; }
inline int esp_wifi_set_mac(int,const uint8_t *) { return ESP_OK; }
