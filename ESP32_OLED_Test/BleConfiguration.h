#pragma once
#include <atomic>
#include <protocomm.h>
#include <protocomm_ble.h>
#include <protocomm_security1.h>
#include <network_provisioning/manager.h>
#include "CloudTelemetry.h"
#include "NetworkConfiguration.h"

namespace BleConfiguration {
// Same service as Arduino WiFiProv, in ESP-IDF little-endian UUID order.
static uint8_t serviceUuid[16] = {0xb4,0xdf,0x5a,0x1c,0x3f,0x6b,0xf4,0xbf,0xea,0x4a,0x82,0x03,0x04,0x90,0x1a,0x02};
static protocomm_ble_name_uuid_t endpoints[] = {{"prov-session", 0xff51}, {"cloud-config", 0xff54}};
static protocomm_security1_params_t securityParams;
static protocomm_t *apiServer = nullptr;
static bool wifiMode = false;
static std::atomic<unsigned long> finishAt{0};

inline esp_err_t handle(uint32_t session, const uint8_t *input, ssize_t length, uint8_t **output, ssize_t *outputLength, void *) {
  JsonDocument request, response;
  if (length < 1 || length > 512 || deserializeJson(request, input, length)) response["error"] = "invalid_request";
  else {
    const char *operation = request["op"] | "status";
    if (!strcmp(operation, "set")) {
      const char *url = request["apiUrl"] | "";
      const char *code = request["pairingCode"] | "";
      if (!request["requestId"].is<uint32_t>() || !CloudTelemetry::configureBluetooth(url, code, request["requestId"].as<uint32_t>()))
        response["error"] = "invalid_or_busy";
    } else if (!strcmp(operation, "transport")) {
      if (!request["requestId"].is<uint32_t>() || !request["requestId"].as<uint32_t>() ||
          !CloudTelemetry::configureTransport(request, request["requestId"].as<uint32_t>()))
        response["error"] = "invalid_or_busy";
    } else if (!strncmp(operation, "network-", 8)) {
      if (!wifiMode) response["error"] = "network_wrong_mode";
      else { const char *error = NetworkConfiguration::handleTransfer(session, operation, request.as<JsonVariantConst>()); if (error) response["error"] = error; }
    } else if (!strcmp(operation, "finish")) {
      auto state = CloudTelemetry::bluetoothStatus();
      auto network = NetworkConfiguration::snapshot();
      bool enterpriseSaved = network.kind == 1 && network.state == 2;
      if (!state.ready || state.state == 1 || network.state == 1 || (wifiMode && WiFi.status() != WL_CONNECTED && !enterpriseSaved)) response["error"] = "not_ready";
      else { finishAt.store(millis() ? millis() : 1); response["finishing"] = true; }
    } else if (strcmp(operation, "status")) response["error"] = "unknown_operation";
  }
  auto state = CloudTelemetry::bluetoothStatus();
  response["version"] = 1; response["mode"] = wifiMode ? "wifi" : "api";
  response["ready"] = state.ready; response["requestId"] = state.requestId;
  response["status"] = state.state == 1 ? "saving" : state.state == 2 ? "saved" : state.state == 3 ? "error" : state.state == 4 ? "staged" : "idle";
  response["transport"] = state.mqtt ? "mqtt" : "http"; response["transportSupported"] = true;
  if (state.transportPending) response["transportPending"] = true;
  response["network"] = state.ethernet ? "ethernet" : "wifi";
  response["ethernetSupported"] = bool(THERMOLINK_HAS_ETHERNET);
  response["apiUrl"] = state.apiUrl; response["deviceId"] = state.deviceId;
  response["wifiConnected"] = WiFi.status() == WL_CONNECTED;
  auto network = NetworkConfiguration::snapshot();
  response["enterpriseSupported"] = true; response["wifiType"] = network.kind == 1 ? "peap" : "personal";
  response["networkRequestId"] = network.requestId;
  response["networkStatus"] = network.state == 1 ? "saving" : network.state == 2 ? "saved" : network.state == 3 ? "error" : "idle";
  response["networkError"] = network.error;
  if (state.transportError) response["transportError"] = state.transportError;
  String json; serializeJson(response, json);
  *outputLength = json.length(); *output = (uint8_t *)malloc(*outputLength);
  if (!*output) return ESP_ERR_NO_MEM;
  memcpy(*output, json.c_str(), *outputLength); return ESP_OK;
}
inline bool startApi(const char *name, const char *pop) {
  if (apiServer) return true;
  NetworkConfiguration::beginTransferService();
  wifiMode = false;
  apiServer = protocomm_new(); if (!apiServer) return false;
  protocomm_ble_config_t config{};
  strlcpy(config.device_name, name, sizeof(config.device_name));
  memcpy(config.service_uuid, serviceUuid, sizeof(serviceUuid));
  config.nu_lookup_count = 2; config.nu_lookup = endpoints;
  securityParams.data = (const uint8_t *)pop; securityParams.len = strlen(pop);
  // No Wi-Fi provisioning manager here: saved SSID/password are never cleared.
  if (protocomm_ble_start(apiServer, &config) != ESP_OK) {
    protocomm_delete(apiServer); apiServer = nullptr; return false;
  }
  if (protocomm_set_security(apiServer, "prov-session", &protocomm_security1, &securityParams) != ESP_OK
      || protocomm_add_endpoint(apiServer, "cloud-config", handle, nullptr) != ESP_OK) {
    protocomm_ble_stop(apiServer); protocomm_delete(apiServer); apiServer = nullptr; return false;
  }
  return true;
}
inline bool createWifiEndpoint() { NetworkConfiguration::beginTransferService(); wifiMode = true; return network_prov_mgr_endpoint_create("cloud-config") == ESP_OK; }
inline bool registerWifiEndpoint() { return network_prov_mgr_endpoint_register("cloud-config", handle, nullptr) == ESP_OK; }
inline bool shouldRestart() { auto at = finishAt.load(); return at && millis() - at >= 1000; }
}
