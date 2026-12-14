#pragma once
#include <Arduino.h>
#include <ArduinoJson.h>
#include <Preferences.h>
#include <WiFi.h>
#include <esp_eap_client.h>
#include <esp_sntp.h>
#include <mbedtls/base64.h>
#include <atomic>
#include <sys/time.h>

// This namespace owns only Wi-Fi Enterprise settings. Cloud identity is kept separately.
namespace NetworkConfiguration {
struct Profile {
  uint32_t version = 1;
  uint32_t unixTime = 0;
  uint8_t kind = 0; // 0: personal (Wi-Fi driver's existing storage), 1: PEAP/MSCHAPv2.
  char ssid[33] = {}, username[128] = {}, password[128] = {}, identity[128] = {}, domain[254] = {};
};
struct Status { uint32_t requestId = 0; uint8_t state = 0; uint8_t kind = 0; uint8_t error = 0; };
static Profile profile, pending;
static Status status;
static portMUX_TYPE lock = portMUX_INITIALIZER_UNLOCKED;
static bool pendingWrite = false;
static std::atomic<uint32_t> syncedTime{0};
static std::atomic<bool> receivedNtp{false};
static uint32_t lastTimeSaved = 0;
static bool loaded = false;
static bool invalidStoredProfile = false;
inline Status snapshot() { portENTER_CRITICAL(&lock); auto result = status; portEXIT_CRITICAL(&lock); return result; }
inline bool isEnterprise() { return profile.kind == 1; }
inline bool needsSetup() { return invalidStoredProfile; }
inline bool validDomain(const char *value) {
  size_t length = strlen(value), label = 0;
  if (!length || length > 253 || value[0] == '-' || value[length - 1] == '-') return false;
  for (size_t i = 0; i < length; ++i) {
    char c = value[i];
    if (c == '.') { if (!label || label > 63 || value[i-1] == '-') return false; label = 0; }
    else {
      if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-') || (!label && c == '-')) return false;
      ++label;
    }
  }
  return label > 0 && label <= 63;
}
inline bool validProfile(const Profile &p) {
  return p.version == 1 && (p.kind == 0 || (p.kind == 1 && p.ssid[0] && p.username[0] && p.password[0]
    && validDomain(p.domain) && p.unixTime >= 1704067200UL && p.unixTime <= 4102444800UL));
}
inline bool copyText(JsonVariantConst object, const char *key, char *target, size_t capacity, bool required) {
  auto value = object[key];
  if (value.isNull()) { target[0] = 0; return !required; }
  if (!value.is<const char *>()) return false;
  JsonString text = value.as<JsonString>();
  size_t length = text.size();
  if (length >= capacity || (required && !length) || strlen(text.c_str()) != length) return false;
  memcpy(target, text.c_str(), length + 1); return true;
}
inline bool parseProfile(JsonVariantConst input, Profile &out) {
  if (strcmp(input["type"] | "", "peap") || strcmp(input["caMode"] | "", "system")
      || strcmp(input["phase2"] | "", "MSCHAPV2") || !input["unixTime"].is<uint32_t>()) return false;
  out = Profile{}; out.kind = 1; out.unixTime = input["unixTime"].as<uint32_t>();
  return copyText(input, "ssid", out.ssid, sizeof(out.ssid), true)
    && copyText(input, "username", out.username, sizeof(out.username), true)
    && copyText(input, "password", out.password, sizeof(out.password), true)
    && copyText(input, "identity", out.identity, sizeof(out.identity), false)
    && copyText(input, "domain", out.domain, sizeof(out.domain), true) && validProfile(out);
}
inline void load() {
  if (loaded) return; loaded = true;
  Preferences store;
  if (!store.begin("wifi-enterprise", false)) { invalidStoredProfile = true; return; }
  size_t length = store.getBytesLength("profile");
  if (length) {
    if (length == sizeof(profile)) store.getBytes("profile", &profile, sizeof(profile));
    else invalidStoredProfile = true;
  }
  profile.ssid[32] = profile.username[127] = profile.password[127] = profile.identity[127] = profile.domain[253] = 0;
  if (!validProfile(profile)) { invalidStoredProfile = true; profile = Profile{}; }
  lastTimeSaved = store.getUInt("last-time", 0); store.end();
  status.kind = profile.kind;
}
inline void disableRuntime() {
  esp_wifi_sta_enterprise_disable();
  esp_eap_client_clear_identity(); esp_eap_client_clear_username(); esp_eap_client_clear_password();
  esp_eap_client_clear_ca_cert(); esp_eap_client_set_domain_name(nullptr);
}
inline bool configureEnterpriseRuntime() {
  if (!isEnterprise() || invalidStoredProfile) return false;
  disableRuntime();
  uint32_t seed = max(profile.unixTime, lastTimeSaved);
  struct timeval current{}; gettimeofday(&current, nullptr);
  if (current.tv_sec < seed) { struct timeval time{(time_t)seed, 0}; settimeofday(&time, nullptr); }
  const char *identity = profile.identity[0] ? profile.identity : profile.username;
  bool ok = esp_eap_client_use_default_cert_bundle(true) == ESP_OK
    && esp_eap_client_set_domain_name(profile.domain) == ESP_OK
    && esp_eap_client_set_disable_time_check(false) == ESP_OK
    && esp_eap_client_set_eap_methods(ESP_EAP_TYPE_PEAP) == ESP_OK
    && esp_eap_client_set_identity((const uint8_t *)identity, strlen(identity)) == ESP_OK
    && esp_eap_client_set_username((const uint8_t *)profile.username, strlen(profile.username)) == ESP_OK
    && esp_eap_client_set_password((const uint8_t *)profile.password, strlen(profile.password)) == ESP_OK
    && esp_wifi_sta_enterprise_enable() == ESP_OK;
  if (!ok) { disableRuntime(); portENTER_CRITICAL(&lock); status.error = 2; portEXIT_CRITICAL(&lock); return false; }
  return true;
}
inline bool connectSaved() {
  if (!configureEnterpriseRuntime()) return false;
  WiFi.setAutoReconnect(true);
  auto result = WiFi.begin(profile.ssid);
  return result != WL_CONNECT_FAILED;
}
inline bool submit(const Profile &value, uint32_t requestId) {
  if (!requestId || !validProfile(value)) return false;
  portENTER_CRITICAL(&lock);
  if (status.requestId == requestId) { portEXIT_CRITICAL(&lock); return true; }
  if (pendingWrite) { portEXIT_CRITICAL(&lock); return false; }
  pending = value; pendingWrite = true;
  status.requestId = requestId; status.state = 1; status.error = 0;
  portEXIT_CRITICAL(&lock); return true;
}
inline bool writeProfile(const Profile &value) {
  // Clearing the setup flag first leaves the previous profile usable if the new blob write fails.
  if (value.kind == 1) {
    Preferences mode; if (!mode.begin("oled-clock", false)) return false;
    bool ok = mode.putBool("wifi-setup", false) == 1; mode.end(); if (!ok) return false;
  }
  Preferences store; if (!store.begin("wifi-enterprise", false)) return false;
  bool ok = store.putBytes("profile", &value, sizeof(value)) == sizeof(value);
  store.end(); return ok;
}
// Called only from loop(), after the standard provisioning manager accepts personal credentials.
inline bool acceptPersonal() {
  Profile personal;
  if (!writeProfile(personal)) return false;
  profile = personal; invalidStoredProfile = false; disableRuntime();
  portENTER_CRITICAL(&lock); status.kind = 0; status.error = 0; portEXIT_CRITICAL(&lock); return true;
}
inline void onTimeSync(struct timeval *time) {
  if (time->tv_sec >= 1704067200LL && time->tv_sec <= 4102444800LL) { syncedTime.store((uint32_t)time->tv_sec); receivedNtp.store(true); }
}
inline void poll() {
  Profile value; bool write = false; uint32_t id = 0;
  portENTER_CRITICAL(&lock);
  if (pendingWrite) { value = pending; memset(&pending, 0, sizeof(pending)); id = status.requestId; write = true; }
  portEXIT_CRITICAL(&lock);
  if (write) {
    bool ok = writeProfile(value);
    if (ok) { profile = value; invalidStoredProfile = false; if (value.kind == 0) disableRuntime(); }
    memset(&value, 0, sizeof(value));
    portENTER_CRITICAL(&lock);
    status.requestId = id; status.state = ok ? 2 : 3; status.error = ok ? 0 : 1; status.kind = profile.kind; pendingWrite = false;
    portEXIT_CRITICAL(&lock);
  }
  uint32_t now = syncedTime.exchange(0);
  if (isEnterprise() && now > lastTimeSaved && now - lastTimeSaved >= 600) {
    Preferences store;
    if (store.begin("wifi-enterprise", false)) { if (store.putUInt("last-time", now) == sizeof(uint32_t)) lastTimeSaved = now; store.end(); }
  }
}

// Chunking keeps each encrypted GATT request below 512 bytes, including long UTF-8 credentials.
static SemaphoreHandle_t transferLock = nullptr;
static uint8_t transfer[2048] = {};
static uint32_t transferId = 0, owner = 0;
static size_t expected = 0, received = 0;
static unsigned long touchedAt = 0;
inline void clearTransfer() { memset(transfer, 0, sizeof(transfer)); transferId = owner = expected = received = touchedAt = 0; }
inline void beginTransferService() { if (!transferLock) transferLock = xSemaphoreCreateMutex(); }
inline const char *handleTransfer(uint32_t session, const char *operation, JsonVariantConst request) {
  if (!transferLock || xSemaphoreTake(transferLock, pdMS_TO_TICKS(100)) != pdTRUE) return "network_busy";
  const char *error = nullptr;
  uint32_t id = request["requestId"] | 0UL;
  if (!strcmp(operation, "network-personal")) {
    Profile personal;
    if (!submit(personal, id)) error = "network_invalid_or_busy";
  } else if (!strcmp(operation, "network-begin")) {
    size_t size = request["length"] | 0U;
    if (!request["requestId"].is<uint32_t>() || !id || !request["length"].is<unsigned int>() || !size || size > sizeof(transfer) || snapshot().state == 1) error = "network_invalid_or_busy";
    else { clearTransfer(); transferId = id; owner = session; expected = size; touchedAt = millis(); }
  } else if (!transferId || owner != session || id != transferId) error = "network_transfer_missing";
  else if (!strcmp(operation, "network-chunk")) {
    uint8_t decoded[192] = {}; size_t size = 0;
    const char *data = request["data"] | ""; size_t offset = request["offset"] | 0xFFFFFFFFU;
    if (strlen(data) > 256 || mbedtls_base64_decode(decoded, sizeof(decoded), &size, (const uint8_t *)data, strlen(data)) != 0
        || !size || offset > received || offset + size > expected) error = "network_invalid_chunk";
    else if (offset < received) { if (offset + size > received || memcmp(transfer + offset, decoded, size)) error = "network_invalid_chunk"; }
    else { memcpy(transfer + received, decoded, size); received += size; touchedAt = millis(); }
    memset(decoded, 0, sizeof(decoded));
  } else if (!strcmp(operation, "network-commit")) {
    JsonDocument document; Profile value;
    if (received != expected || deserializeJson(document, transfer, received) || !parseProfile(document.as<JsonVariantConst>(), value)) error = "network_invalid_profile";
    else if (!submit(value, id)) error = "network_invalid_or_busy";
    memset(&value, 0, sizeof(value)); clearTransfer();
  } else error = "unknown_operation";
  xSemaphoreGive(transferLock); return error;
}
inline void expireTransfer() {
  if (transferLock && xSemaphoreTake(transferLock, 0) == pdTRUE) {
    if (transferId && millis() - touchedAt > 30000) clearTransfer();
    xSemaphoreGive(transferLock);
  }
}
}
