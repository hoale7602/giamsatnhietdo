#pragma once
#include <Arduino.h>
#include <ArduinoJson.h>
#include <Preferences.h>
#include <WiFi.h>
#include <WiFiUdp.h>
#include <esp_random.h>
#include <esp_system.h>
#include <esp_wifi.h>
#include <errno.h>
#include <sys/time.h>
#include <atomic>
#include <esp_heap_caps.h>
#include <esp_task_wdt.h>
#include <lwip/sockets.h>
#include <nvs.h>
#include "DeviceLog.h"
#include "TelemetryHealth.h"
#include "TelemetryTls.h"
#include "TelemetryMqttAsync.h"
#include "TelemetryNetwork.h"
#include "TelemetryFlash.h"
#include "TelemetryWifi.h"

// Only the worker owns configuration, NVS, and HTTP. loop() never waits for HTTP.
namespace CloudTelemetry {
constexpr const char *FIRMWARE_VERSION = "1.6.3";
// ESP32 SDK's initial TCP retransmission timer is 3000 ms. Allow one retry.
constexpr uint64_t REPORT_INTERVAL_MS = 5000;
constexpr int32_t TCP_CONNECT_TIMEOUT_MS = 5000;
// Total budget for an authenticated API request, including TCP and TLS.
constexpr unsigned long HTTP_RESPONSE_TIMEOUT_MS = 8000;
constexpr int32_t FALLBACK_CONNECT_MS = 4600;
constexpr unsigned long FALLBACK_TOTAL_MS = 5800;
constexpr unsigned long FALLBACK_WRITE_MS = 600;
struct Config {
  uint32_t version = 1;
  char apiUrl[128] = {};
  char pairingCode[33] = {};
  char installationId[37] = {};
  char secret[65] = {};
  char deviceId[37] = {};
};
struct Sample {
  bool sensorOk;
  float temperatureC;
  int64_t sampledAt;
  uint32_t uptimeSeconds;
  int rssi;
  uint32_t sequence;
  uint64_t capturedAt;
};
static char bootIdentifier[33] = {};
struct Command { uint8_t action; bool resetIdentity; char apiUrl[128]; char pairingCode[33]; uint32_t requestId = 0; TelemetryMqtt::Config transport; };
struct Reply {
  int code; String body; const char *detail = nullptr; unsigned long elapsedMs = 0;
  String traceId; const char *phase = "UNKNOWN"; unsigned long connectMs = 0, firstByteMs = 0; int socketError = 0;
  TelemetryMqtt::SendTiming mqttTiming;
  int rawHttpStatus = 0;
  uint32_t tlsFlags = 0, sent = 0, received = 0;
};
static QueueHandle_t samples = nullptr;
static QueueHandle_t commands = nullptr;
static std::atomic<bool> networkPermitted{false};
struct Health {
  bool running = false, configured = false, hasAck = false;
  bool mqtt = false, ethernet = false, mqttReady = false;
  bool httpFallback = false;
  const char *deliveryError = nullptr;
  uint64_t heartbeat = 0, lastAck = 0, recoveringUntil = 0, configuredAt = 0;
  uint32_t failures = 0, reconnects = 0;
};
static Health health;
static portMUX_TYPE healthLock = portMUX_INITIALIZER_UNLOCKED;
inline uint64_t monotonicMs() { return (uint64_t)esp_timer_get_time() / 1000; }
inline Health healthSnapshot() { portENTER_CRITICAL(&healthLock); auto h = health; portEXIT_CRITICAL(&healthLock); return h; }
inline void heartbeat() { auto now = monotonicMs(); portENTER_CRITICAL(&healthLock); health.heartbeat = now; portEXIT_CRITICAL(&healthLock); }
inline void logMemory() {
  DeviceLog::write("INFO", "HEALTH", "heap=%u min=%u largest=%u stackFree=%u uptime=%llu",
    (unsigned)heap_caps_get_free_size(MALLOC_CAP_8BIT), (unsigned)heap_caps_get_minimum_free_size(MALLOC_CAP_8BIT),
    (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_8BIT), (unsigned)uxTaskGetStackHighWaterMark(nullptr),
    (unsigned long long)(monotonicMs() / 1000));
  wifi_ps_type_t sleepMode;
  if (WiFi.status() == WL_CONNECTED && esp_wifi_get_ps(&sleepMode) == ESP_OK)
    DeviceLog::write("INFO", "WIFI", "Actual modem sleep mode=%d (0=disabled)", (int)sleepMode);
  wifi_ap_record_t ap{};
  wifi_bandwidth_t bw{};
  if (WiFi.status() == WL_CONNECTED && esp_wifi_sta_get_ap_info(&ap) == ESP_OK &&
      esp_wifi_get_bandwidth(WIFI_IF_STA, &bw) == ESP_OK)
    DeviceLog::write("INFO", "WIFI", "channel=%u HT20=%d RSSI=%d dBm", unsigned(ap.primary), bw == WIFI_BW_HT20, int(ap.rssi));
  if (heap_caps_get_largest_free_block(MALLOC_CAP_8BIT) < 8192 || uxTaskGetStackHighWaterMark(nullptr) < 1024)
    DeviceLog::write("WARN", "HEALTH", "low memory headroom; inspect heap/largest/stack trend");
}
// Monitor loop() independently; its sensor/I2C calls are bounded. HTTP runs in
// the other task and is monitored separately with a 120-second heartbeat.
inline void beginLoopWatchdog() {
  esp_task_wdt_config_t config{};
  config.timeout_ms = 30000; config.trigger_panic = true;
#if CONFIG_ESP_TASK_WDT_CHECK_IDLE_TASK_CPU0
  config.idle_core_mask |= 1;
#endif
#if CONFIG_ESP_TASK_WDT_CHECK_IDLE_TASK_CPU1
  config.idle_core_mask |= 2;
#endif
  esp_err_t result = esp_task_wdt_init(&config);
  if (result == ESP_ERR_INVALID_STATE) result = esp_task_wdt_reconfigure(&config);
  if (result == ESP_OK) enableLoopWDT();
  DeviceLog::write(result == ESP_OK && esp_task_wdt_status(nullptr) == ESP_OK ? "INFO" : "ERROR",
    "WATCHDOG", "loop deadline=30 sec; telemetry heartbeat deadline=120 sec; setup result=%d", (int)result);
}
struct DisplayStatus {
  TelemetryHealth::Display delivery;
  bool mqtt, ethernet, connected, mqttReady, httpFallback;
  const char *deliveryError;
};
inline DisplayStatus displayStatus(bool wifiConnected) {
  auto h = healthSnapshot();
  auto now = monotonicMs();
  bool connected = h.ethernet ? TelemetryNetwork::ready() : wifiConnected;
  auto delivery = TelemetryHealth::workerStalled(now, h.heartbeat, h.running)
    ? TelemetryHealth::Display::WorkerStopped
    : TelemetryHealth::display(now, h.running, h.configured, networkPermitted.load(),
        connected, h.hasAck, h.lastAck, h.recoveringUntil, h.configuredAt);
  return {delivery, h.mqtt && !h.httpFallback, h.ethernet, connected, h.mqttReady, h.httpFallback, h.deliveryError};
}
struct BleStatus { bool ready = false; uint32_t requestId = 0; uint8_t state = 0; char apiUrl[128] = {}; char deviceId[37] = {}; bool mqtt = false; bool ethernet = false; bool transportPending = false; const char *transportError = nullptr; };
static BleStatus bleStatus;
static portMUX_TYPE bleLock = portMUX_INITIALIZER_UNLOCKED;
inline BleStatus bluetoothStatus() { BleStatus value; portENTER_CRITICAL(&bleLock); value = bleStatus; portEXIT_CRITICAL(&bleLock); return value; }
inline void publishBluetooth(const Config &config, uint32_t requestId = 0, uint8_t state = 0, const char *transportError = nullptr) {
  portENTER_CRITICAL(&bleLock);
  bleStatus.ready = true;
  strlcpy(bleStatus.apiUrl, config.apiUrl, sizeof(bleStatus.apiUrl));
  strlcpy(bleStatus.deviceId, config.deviceId, sizeof(bleStatus.deviceId));
  if (requestId) { bleStatus.requestId = requestId; bleStatus.state = state; bleStatus.transportError = transportError; }
  portEXIT_CRITICAL(&bleLock);
}

inline bool validApiUrl(const char *value) {
  String url(value);
  if ((!url.startsWith("https://") && !url.startsWith("http://")) || url.length() >= 128) return false;
  String authority = url.substring(url.startsWith("https://") ? 8 : 7);
  int colon = authority.indexOf(':');
  String host = colon < 0 ? authority : authority.substring(0, colon);
  IPAddress address;
  if (!address.fromString(host)) return false;
  if (!(address[0] == 10 || (address[0] == 192 && address[1] == 168)
      || (address[0] == 172 && address[1] >= 16 && address[1] <= 31))) return false;
  if (colon >= 0) {
    String port = authority.substring(colon + 1);
    if (port.isEmpty()) return false;
    for (size_t i = 0; i < port.length(); ++i) if (!isDigit(port[i])) return false;
    if (port.toInt() < 1 || port.toInt() > 65535) return false;
  }
  return true;
}
inline bool save(const Config &config) {
  Preferences p;
  if (!p.begin("cloud-telemetry", false)) return false;
  bool ok = p.putBytes("config", &config, sizeof(config)) == sizeof(config);
  p.end(); return ok;
}

inline bool apiAddress(const Config &config, IPAddress &address) {
  const bool secure = !strncmp(config.apiUrl, "https://", 8);
  if (!secure && strncmp(config.apiUrl, "http://", 7)) return false;
  const char *start = config.apiUrl + (secure ? 8 : 7);
  char host[16]{};
  const size_t length = strcspn(start, ":");
  if (!length || length >= sizeof(host)) return false;
  memcpy(host, start, length);
  return address.fromString(host);
}
inline bool localFallbackApi(const Config &config) {
  const uint32_t local = uint32_t(WiFi.localIP()), mask = uint32_t(WiFi.subnetMask());
  if (!local || !mask) return false;
  IPAddress address;
  if (!apiAddress(config, address)) return false;
  const uint32_t peer = uint32_t(address);
  return (peer & mask) == (local & mask) && (peer & ~mask) && (peer | mask) != UINT32_MAX;
}

// Only enqueue from the BLE callback. NVS and HTTP stay owned by the worker.
inline bool configureBluetooth(const char *url, const char *code, uint32_t requestId) {
  if (!commands || !requestId || !validApiUrl(url) || strlen(code) > 16) return false;
  if (code[0]) {
    if (strlen(code) != 16) return false;
    for (size_t i = 0; i < 16; ++i) if (!isxdigit((unsigned char)code[i])) return false;
  }
  auto previous = bluetoothStatus();
  if (!previous.ready) return false;
  if (previous.requestId == requestId) return true;
  if (previous.state == 1) return false;
  Command command{}; command.action = 1; command.requestId = requestId;
  strlcpy(command.apiUrl, url, sizeof(command.apiUrl)); strlcpy(command.pairingCode, code, sizeof(command.pairingCode));
  portENTER_CRITICAL(&bleLock); bleStatus.requestId = requestId; bleStatus.state = 1; bleStatus.transportError = nullptr; portEXIT_CRITICAL(&bleLock);
  if (xQueueSend(commands, &command, 0) == pdTRUE) return true;
  portENTER_CRITICAL(&bleLock); bleStatus = previous; portEXIT_CRITICAL(&bleLock); return false;
}
inline bool configureTransport(const JsonDocument &json, uint32_t requestId = 0) {
  if (!commands) return false;
  auto previous = bluetoothStatus();
  if (!previous.ready || previous.state == 1) return false;
  Command command{};
  command.action = 5;
  command.requestId = requestId;
  const char *transport = json["transport"] | "";
  const char *network = json["network"] | "wifi";
  if (strcmp(network, "wifi") && (strcmp(network, "ethernet") || !THERMOLINK_HAS_ETHERNET || strcmp(transport, "mqtt"))) return false;
  command.transport.ethernet = !strcmp(network, "ethernet");
  if (!strcmp(transport, "mqtt")) {
    const char *host = json["host"] | "";
    const char *password = json["password"] | "";
    unsigned port = json["port"] | 8883u;
    if (!host[0] || strlen(host) >= sizeof(command.transport.host) ||
        strlen(password) < 16 || strlen(password) >= sizeof(command.transport.password) ||
        !port || port > 65535) return false;
    for (const char *c = host; *c; ++c) if (!isalnum((unsigned char)*c) && *c != '.' && *c != '-') return false;
    strlcpy(command.transport.host, host, sizeof(command.transport.host));
    strlcpy(command.transport.password, password, sizeof(command.transport.password));
    command.transport.port = port;
    command.transport.enabled = true;
  } else if (strcmp(transport, "http")) return false;
  if (requestId) {
    portENTER_CRITICAL(&bleLock); bleStatus.requestId = requestId; bleStatus.state = 1; bleStatus.transportError = nullptr; portEXIT_CRITICAL(&bleLock);
  }
  if (xQueueSend(commands, &command, 0) == pdTRUE) return true;
  portENTER_CRITICAL(&bleLock); bleStatus = previous; portEXIT_CRITICAL(&bleLock);
  return false;
}

inline TelemetryMqtt::Config loadTransport() {
  TelemetryMqtt::Config result;
  Preferences store;
  if (store.begin("cloud-telemetry", true)) {
    if (store.getBytesLength("transport") == sizeof(result)) store.getBytes("transport", &result, sizeof(result));
    store.end();
  }
  result.host[sizeof(result.host)-1] = 0;
  result.password[sizeof(result.password)-1] = 0;
  return result;
}

inline bool saveTransport(const TelemetryMqtt::Config &value) {
  Preferences store;
  if (!store.begin("cloud-telemetry", false)) return false;
  bool saved = store.putBytes("transport", &value, sizeof(value)) == sizeof(value);
  store.end();
  return saved;
}

struct PendingTransport {
  TelemetryMqtt::Config config;
  char deviceId[37]{};
};

inline bool stageTransport(const TelemetryMqtt::Config &value, const char *deviceId) {
  PendingTransport pending{};
  pending.config = value;
  strlcpy(pending.deviceId, deviceId, sizeof(pending.deviceId));
  Preferences store;
  if (!store.begin("cloud-telemetry", false)) return false;
  bool saved = store.putBytes("pending-mqtt", &pending, sizeof(pending)) == sizeof(pending);
  store.end();
  return saved;
}

inline bool clearPendingTransport() {
  Preferences store;
  if (!store.begin("cloud-telemetry", false)) return false;
  bool ok = !store.isKey("pending-mqtt") || store.remove("pending-mqtt");
  store.end(); return ok;
}
inline bool readPendingTransport(PendingTransport &pending) {
  Preferences store;
  if (!store.begin("cloud-telemetry", false)) return false;
  bool loaded = store.getBytesLength("pending-mqtt") == sizeof(pending) &&
    store.getBytes("pending-mqtt", &pending, sizeof(pending)) == sizeof(pending);
  store.end();
  pending.deviceId[sizeof(pending.deviceId) - 1] = 0;
  pending.config.host[sizeof(pending.config.host) - 1] = 0;
  pending.config.password[sizeof(pending.config.password) - 1] = 0;
  return loaded && pending.config.enabled && pending.config.host[0] && pending.config.password[0];
}

inline void newIdentity(Config &config) {
  uint8_t id[16], secret[32];
  esp_fill_random(id, sizeof(id)); esp_fill_random(secret, sizeof(secret));
  id[6] = (id[6] & 0x0F) | 0x40; id[8] = (id[8] & 0x3F) | 0x80;
  snprintf(config.installationId, sizeof(config.installationId),
    "%02x%02x%02x%02x-%02x%02x-%02x%02x-%02x%02x-%02x%02x%02x%02x%02x%02x",
    id[0], id[1], id[2], id[3], id[4], id[5], id[6], id[7], id[8], id[9], id[10], id[11], id[12], id[13], id[14], id[15]);
  for (size_t i = 0; i < sizeof(secret); ++i) snprintf(config.secret + i * 2, 3, "%02x", secret[i]);
  config.deviceId[0] = 0;
}
inline bool encodeRequest(const JsonDocument &json, String &body) {
  size_t size = measureJson(json);
  if (json.overflowed() || size > 1024 || !body.reserve(size)) return false;
  return serializeJson(json, body) == size && body.length() == size;
}
inline Reply request(const Config &config, const char *path, const String *body = nullptr,
                     int32_t connectTimeout = TCP_CONNECT_TIMEOUT_MS,
                     unsigned long responseTimeout = HTTP_RESPONSE_TIMEOUT_MS,
                     unsigned long writeTimeout = 750, unsigned long totalTimeout = 8000) {
  // HTTP/1.0 over TLS for the LAN JSON API. HTTPClient's unused
  // cookie date parser pulls strptime/mktime into scarce ESP32 IRAM (~3 KB).
  // Keep OneWire timing routines in IRAM instead of relocating them unsafely.
  TelemetryTls::Connection network;
  const bool clockOnly = !strcmp(path, "/api/ingest/clock") && !body;
  unsigned long requestStarted = millis();
  static const uint32_t bootTrace = esp_random(); static uint32_t requestSequence = 0;
  char traceId[18]; snprintf(traceId, sizeof(traceId), "%08lx-%08lx", (unsigned long)bootTrace, (unsigned long)++requestSequence);
  const char *phase = "TCP_TLS"; unsigned long connectMs = 0, firstByteMs = 0; int rawHttpStatus = 0;
  auto result = [&](int code, const String &payload, const char *detail) -> Reply {
    Reply reply{code, payload, detail, millis() - requestStarted, String(traceId), phase, connectMs, firstByteMs, network.error};
    reply.tlsFlags = network.flags; reply.sent = network.sent; reply.received = network.received;
    reply.rawHttpStatus = rawHttpStatus;
    return reply;
  };
  auto failed = [&](int code, const char *detail) -> Reply { return result(code, "", detail); };
  const bool secure = !strncmp(config.apiUrl, "https://", 8);
  String authority = String(config.apiUrl).substring(secure ? 8 : 7);
  int colon = authority.indexOf(':');
  String host = colon < 0 ? authority : authority.substring(0, colon);
  uint16_t port = colon < 0 ? 443 : authority.substring(colon + 1).toInt();
  // Legacy BLE/NVS values name the dashboard. They never authorize plaintext.
  if (!secure && (colon < 0 || port == 80 || port == 8080)) port = 8443;
  authority = host + ":" + String(port);
  IPAddress address;
  if (!address.fromString(host)) return failed(-1, "invalid API IP address");
  if (!MQTT_CA_PEM[0]) return failed(-5, "missing API CA");
  if (!clockOnly && !TelemetryHealth::validEpoch(int64_t(time(nullptr)) * 1000)) return failed(-5, "clock not ready");
  errno = 0;
  bool connected = network.connect(host.c_str(), port, min((unsigned long)connectTimeout, totalTimeout), clockOnly);
  connectMs = millis() - requestStarted;
  if (!connected) return failed(network.flags ? -5 : -1, network.flags ? "TLS verification failed" : "TCP/TLS connect failed");
  phase = "WRITE";
  unsigned long started = millis();
  auto within = [&](unsigned long phaseTimeout) {
    const auto now = millis();
    return now - started < phaseTimeout && (!totalTimeout || now - requestStarted < totalTimeout);
  };
  // Serialize headers and body together, with a deadline for all partial writes.
  if (body && body->length() > 1024) { network.stop(); return failed(-5, "request body too large"); }
  String headers;
  if (!headers.reserve(768 + (body ? body->length() : 0))) { network.stop(); return failed(-5, "request allocation failed"); }
  headers = String(body ? "POST " : "GET ") + path + " HTTP/1.0\r\nHost: " + authority
      + "\r\nConnection: close\r\nAccept: application/json\r\nAccept-Encoding: identity\r\nX-Request-Id: " + traceId + "\r\n";
  if (!clockOnly && config.deviceId[0]) {
    headers += String("X-Device-Id: ") + config.deviceId + "\r\nAuthorization: Bearer " + config.secret + "\r\n";
  }
  if (body) headers += String("Content-Type: application/json\r\nContent-Length: ") + body->length() + "\r\n";
  headers += "\r\n";
  if (body && !headers.concat(*body)) { network.stop(); return failed(-5, "body allocation failed"); }
  size_t written = 0;
  while (written < headers.length() && within(writeTimeout)) {
    auto count = network.write(headers.c_str() + written, headers.length() - written);
    if (count > 0) written += count;
    else if (count < 0) break;
    else vTaskDelay(pdMS_TO_TICKS(10));
  }
  if (written != headers.length()) {
    network.stop(); return failed(-2, "request write failed");
  }
  const char *readFailure = nullptr;
  auto readLine = [&](String &line) -> bool {
    line = "";
    while (within(responseTimeout)) {
      if (network.available()) {
        if (!firstByteMs) firstByteMs = millis() - requestStarted;
        char c = network.read();
        if (c == '\n') return true;
        if (c != '\r') { if (line.length() >= 1024) { readFailure = "HTTP line exceeds 1024 bytes"; return false; } line += c; }
      } else if (!network.connected()) { readFailure = "peer closed before HTTP line complete"; return false; }
      else vTaskDelay(pdMS_TO_TICKS(2));
    }
    readFailure = "HTTP response deadline exceeded"; return false;
  };
  String line;
  if (!line.reserve(1024)) { network.stop(); return failed(-5, "header allocation failed"); }
  phase = "STATUS";
  if (!readLine(line)) { network.stop(); return failed(-3, readFailure); }
  if (!line.startsWith("HTTP/1.0 ") && !line.startsWith("HTTP/1.1 ")) { network.stop(); return failed(-3, "invalid HTTP status line"); }
  int code = line.substring(9, 12).toInt();
  if (code < 100 || code > 599) { network.stop(); return failed(-3, "invalid HTTP status code"); }
  rawHttpStatus = code;
  int contentLength = -1;
  size_t headerBytes = 0;
  phase = "HEADERS";
  while (true) {
    if (!readLine(line)) { network.stop(); return failed(-3, readFailure); }
    if ((headerBytes += line.length()) > 4096) { network.stop(); return failed(-3, "HTTP headers exceed 4096 bytes"); }
    if (line.isEmpty()) break;
    String lower = line; lower.toLowerCase();
    if (lower.startsWith("content-length:")) {
      contentLength = lower.substring(15).toInt();
      if (contentLength < 0 || contentLength > 4096) { network.stop(); return failed(-3, "invalid/oversized HTTP content length"); }
    }
    // HTTP/1.0 requests disable chunking on the Spring/Tomcat endpoint.
    if (lower.startsWith("transfer-encoding:") && lower.indexOf("chunked") >= 0) { network.stop(); return failed(-3, "chunked HTTP response is unsupported"); }
  }
  String response;
  if (!response.reserve(contentLength >= 0 ? contentLength : 4096)) { network.stop(); return failed(-5, "response allocation failed"); }
  phase = "BODY";
  while (within(responseTimeout) && (contentLength < 0 || (int)response.length() < contentLength)) {
    if (network.available()) {
      if (response.length() >= 4096) { network.stop(); return failed(-3, "HTTP body exceeds 4096 bytes"); }
      response += (char)network.read();
    } else if (!network.connected()) break;
    else vTaskDelay(pdMS_TO_TICKS(2));
  }
  bool complete = contentLength >= 0 ? (int)response.length() == contentLength : !network.connected() && !network.error;
  if (clockOnly && complete && code == 200) {
    JsonDocument clock;
    if (deserializeJson(clock, response) || !clock["epochMillis"].is<int64_t>()) return failed(-4, "invalid clock response");
    const int64_t ms = clock["epochMillis"];
    if (!TelemetryHealth::validEpoch(ms) || !network.validClock(ms / 1000))
      return failed(-4, "clock outside certificate validity");
  }
  network.stop(); if (!complete) return failed(-2, "HTTP body incomplete or response timeout");
  phase = "DONE"; return result(code, response, nullptr);
}
inline void traceRequest(const Reply &reply) {
  if (!strcmp(reply.phase, "MQTT")) {
    DeviceLog::write("INFO", "DIAG", "rid=%s stage=%s pubackMs=%ld ms=%lu reused=%d callMs=%lu",
      reply.traceId.c_str(), TelemetryMqtt::sendStageLabel(reply.mqttTiming),
      (long)reply.mqttTiming.brokerAckMs, reply.elapsedMs, reply.mqttTiming.reused,
      (unsigned long)reply.mqttTiming.submissionMs);
    if (reply.mqttTiming.late || reply.mqttTiming.submissionMs >= 1000)
      DeviceLog::write("INFO", "DIAG", "try=%lu waitMs=%lu late=%d SDKms=%lu; queued ACK is not proof of ESP receipt",
        (unsigned long)reply.mqttTiming.attempt, (unsigned long)reply.mqttTiming.sampleWaitMs,
        reply.mqttTiming.late, (unsigned long)reply.mqttTiming.submissionMs);
    return;
  }
  DeviceLog::write("INFO", "DIAG", "rid=%s phase=%s tcpTlsMs=%lu firstByteMs=%lu err=%d verify=%x raw=%d tx=%u rx=%u",
    reply.traceId.c_str(), reply.phase, reply.connectMs, reply.firstByteMs, reply.socketError, unsigned(reply.tlsFlags), reply.rawHttpStatus, unsigned(reply.sent), unsigned(reply.received));
}
inline const char *resetReason(esp_reset_reason_t reason) {
  switch (reason) {
    case ESP_RST_POWERON: return "POWER_ON"; case ESP_RST_SW: return "SOFTWARE";
    case ESP_RST_PANIC: return "PANIC"; case ESP_RST_BROWNOUT: return "BROWNOUT";
    case ESP_RST_TASK_WDT: return "TASK_WATCHDOG"; case ESP_RST_INT_WDT: return "INT_WATCHDOG";
    default: return "OTHER";
  }
}
inline bool matchesAck(const Reply &response, const Config &config, const char *boot, uint32_t sequence, int64_t sampledAt) {
  JsonDocument ack;
  return response.code == 200 && !deserializeJson(ack, response.body) &&
    ack["deviceId"].is<const char *>() && ack["bootId"].is<const char *>() &&
    ack["sampleSequence"].is<uint32_t>() && ack["sampledAt"].is<int64_t>() &&
    !strcmp(ack["deviceId"] | "", config.deviceId) && !strcmp(ack["bootId"] | "", boot) &&
    ack["sampleSequence"].as<uint32_t>() == sequence && ack["sampledAt"].as<int64_t>() == sampledAt;
}

inline const char *mqttConfigurationError(const char *failure) {
  if (!strcmp(failure, "mqtt_auth")) return "Loi mat khau";
  if (!strcmp(failure, "mqtt_certificate") || !strcmp(failure, "mqtt_ca_missing")) return "Loi chung chi";
  if (!strcmp(failure, "mqtt_subscription")) return "Loi quyen MQTT";
  return nullptr;
}

inline void worker(void *) {
  Config config;
  Preferences p;
  if (p.begin("cloud-telemetry", true)) {
    if (p.getBytesLength("config") == sizeof(config)) p.getBytes("config", &config, sizeof(config));
    p.end();
  }
  // Force termination before accepting persisted bytes as C strings.
  config.apiUrl[127] = 0; config.pairingCode[32] = 0; config.installationId[36] = 0; config.secret[64] = 0; config.deviceId[36] = 0;
  if (config.version != 1 || (config.apiUrl[0] && !validApiUrl(config.apiUrl))) config = Config{};
  auto transport = loadTransport();
  TelemetryTls::init();
  TelemetryMqtt::WorkerSession mqtt;
  TelemetryWifi::Session wifi;
  TelemetryHealth::MqttRecovery mqttRecovery;
  TelemetryHealth::MqttReturn mqttReturn;
  uint64_t nextMqttTest = 0;
  bool mqttDenied = false, httpDenied = false;
  bool previousWifiReady = false;
  uint32_t previousLinkLosses = TelemetryWifi::snapshot().linkLosses;
  TelemetryMqtt::Config discoveredTransport{};
  bool discovering = false;
  uint64_t discoveryDeadline = 0;
  uint32_t previousReadyGeneration = 0;
  WiFiUDP mqttBeacon;
  bool beaconListening = false;
  uint64_t mqttUnavailableSince = 0, nextDiscovery = 0;
  TelemetryFlash::Buffer archive;
  if (!archive.begin()) DeviceLog::write("WARN", "BUFFER", "LittleFS unavailable; live telemetry remains enabled");
  int64_t retainedMinute = -1;
  uint64_t nextArchiveAttempt = 0;
  uint64_t nextTrustRetry = 0, lastOwnerWarning = 0, pauseMqttUntil = 0;
  uint64_t mqttWindowEnd = 0, nextBootProbe = 0;
  uint32_t bootProbeDelay = 5000;
  uint32_t historyDelay = 2500;
  bool clockReady = false;
  uint64_t acceptSamplesFrom = 0, nextClockRepair = 0;
  bool persistDiscovered = false;
  const char *trustBlock = nullptr;
  uint64_t nextHistory = 0, nextMqttStart = 0, nextNetworkStart = 0, nextClockSync = 0;
  bleStatus.mqtt = transport.enabled;
  bleStatus.ethernet = transport.ethernet;
  publishBluetooth(config);
  auto startMqtt = [&](const TelemetryMqtt::Config &options) {
    char name[16]{};
    if (options.ethernet && !TelemetryNetwork::interfaceName(name)) return false;
    return TelemetryTls::init() && mqtt.start(options, config.deviceId, name);
  };
  auto fallbackRequest = [&](const char *path, const String *body = nullptr, bool history = false) -> Reply {
    if (WiFi.status() != WL_CONNECTED || !localFallbackApi(config) || !networkPermitted.load())
      return {-5, "", "HTTP fallback requires the configured API on the current Wi-Fi LAN"};
    return request(config, path, body, history ? 1500 : FALLBACK_CONNECT_MS,
      history ? 1900 : FALLBACK_TOTAL_MS, FALLBACK_WRITE_MS, history ? 1900 : FALLBACK_TOTAL_MS);
  };
  auto sendReading = [&](const JsonDocument &reading, bool history, const char *boot, uint32_t sequence,
                         bool viaMqtt) -> Reply {
    if (viaMqtt) {
      char id[48];
      snprintf(id, sizeof(id), "%s-%lu", boot, (unsigned long)sequence);
      Reply reply{0, "", nullptr};
      reply.code = mqtt.send(history ? "history" : "live", id, &reading, reply.body,
        history ? 1650 : TelemetryHealth::MQTT_LIVE_ACK_MS, &reply.mqttTiming);
      reply.phase = "MQTT";
      reply.traceId = id;
      reply.elapsedMs = reply.mqttTiming.elapsedMs;
      if (reply.code < 0) reply.detail = TelemetryMqtt::sendStageLabel(reply.mqttTiming);
      return reply;
    }
    String body;
    if (!encodeRequest(reading, body)) return {-2, "", "telemetry JSON allocation failed"};
    if (mqttRecovery.fallback)
      return fallbackRequest(history ? "/api/ingest/temperature/backfill" : "/api/ingest/temperature", &body, history);
    if (history) return request(config, "/api/ingest/temperature/backfill", &body, 1500, 1900, 350, 1900);
    return request(config, "/api/ingest/temperature", &body);
  };
  String status = "UNKNOWN";
  uint64_t nextAttempt = 0;
  unsigned long backoff = 2000;
  bool apiHealthy = false;
  uint64_t lastSuccess = 0, lastHealthLog = 0, lastMemoryLog = 0, lastBrokerProofLog = 0;
  uint32_t failedAttempts = 0;
  TelemetryHealth::Recovery recovery;
  TelemetryHealth::LivePriority livePriority;
  Preferences wifiRebootStore;
  bool wifiRebootStoreReady = wifiRebootStore.begin("tl-link-reboot", false);
  bool wifiRebootUsed = wifiRebootStoreReady && wifiRebootStore.getBool("used", false);
  if (wifiRebootStoreReady && wifiRebootStore.isKey("last-reset")) {
    auto reason = wifiRebootStore.getString("last-reset", "");
    DeviceLog::write("INFO", "RECOVERY", "Last policy reset: %s", reason.c_str());
  }
  auto configuredAt = monotonicMs();
  portENTER_CRITICAL(&healthLock);
  health.configured = config.apiUrl[0];
  health.configuredAt = configuredAt;
  health.mqtt = transport.enabled;
  health.ethernet = transport.ethernet;
  portEXIT_CRITICAL(&healthLock);
  Sample pending{}; bool hasPending = false, pendingArchived = false;
  auto checkpointPending = [&]() {
    if (pendingArchived || !hasPending || !pending.sensorOk || !config.deviceId[0] ||
        !clockReady || pending.capturedAt < acceptSamplesFrom ||
        !TelemetryHealth::validEpoch(pending.sampledAt)) return;
    TelemetryFlash::Point unsent{};
    unsent.sampledAt = pending.sampledAt; unsent.temperatureC = pending.temperatureC;
    unsent.sequence = pending.sequence;
    strlcpy(unsent.boot, bootIdentifier, sizeof(unsent.boot));
    strlcpy(unsent.device, config.deviceId, sizeof(unsent.device));
    pendingArchived = archive.retain(unsent, true);
    DeviceLog::write(pendingArchived ? "INFO" : "ERROR", "BUFFER",
      "live retry seq=%lu exactCheckpoint=%d", (unsigned long)pending.sequence, pendingArchived);
  };
  const char *previousWait = nullptr;
  auto setHttpFallback = [&](bool enabled, const char *reason) {
    if (mqttRecovery.fallback == enabled) return;
    mqttRecovery.fallback = enabled;
    mqttReturn = {};
    nextAttempt = monotonicMs();
    backoff = 2000;
    if (enabled) {
      apiHealthy = false;
      // Drain the SDK owner before allocating HTTPS, including discovery.
      mqtt.stop();
      pauseMqttUntil = discovering ? monotonicMs() : monotonicMs() + 15000;
      mqttWindowEnd = 0;
    }
    else pauseMqttUntil = 0;
    portENTER_CRITICAL(&healthLock);
    health.httpFallback = enabled;
    health.hasAck = false;
    portEXIT_CRITICAL(&healthLock);
    DeviceLog::write("INFO", "RECOVERY", "Transport=%s; %s", enabled ? "HTTPS fallback" : "MQTT", reason);
  };
  auto resetMqttRecovery = [&]() {
    setHttpFallback(false, "configuration changed");
    mqttRecovery = {};
    mqttReturn = {};
    mqttDenied = httpDenied = false;
    livePriority = {};
    discovering = false; discoveryDeadline = 0; persistDiscovered = false;
    nextTrustRetry = nextBootProbe = pauseMqttUntil = 0; bootProbeDelay = 5000; trustBlock = nullptr;
    portENTER_CRITICAL(&healthLock); health.deliveryError = nullptr; portEXIT_CRITICAL(&healthLock);
  };
  auto trackHttp = [&](const Reply &reply) {
    const int statusCode = TelemetryHealth::httpReachability(reply.rawHttpStatus, reply.code);
    const auto at = monotonicMs();
    if (mqttRecovery.active) {
      mqttRecovery.httpResult(at, reply.rawHttpStatus, reply.code);
      if (statusCode == 401 || statusCode == 403) httpDenied = true;
    }
    if (!transport.enabled) recovery.response(at, statusCode, !statusCode &&
        (reply.code == -1 || reply.code == -2 || reply.code == -3));
  };
  auto acceptDiscoveredBroker = [&]() {
    if (!discovering) return;
    String api = config.apiUrl;
    String scheme = api.startsWith("https://") ? "https://" : "http://";
    String previousApi = scheme + transport.host;
    if (api == previousApi || api.startsWith(previousApi + ":")) {
      String migratedApi = scheme + discoveredTransport.host + api.substring(previousApi.length());
      if (validApiUrl(migratedApi.c_str())) strlcpy(config.apiUrl, migratedApi.c_str(), sizeof(config.apiUrl));
    }
    transport = discoveredTransport; discovering = false; discoveryDeadline = 0; persistDiscovered = true;
    DeviceLog::write("INFO", "MQTT", "LAN broker %s:%u verified", transport.host, unsigned(transport.port));
    publishBluetooth(config);
  };
  auto probeMqtt = [&](uint32_t timeout) {
    char id[24];
    snprintf(id, sizeof(id), "%08lx%08lx", (unsigned long)esp_random(), (unsigned long)esp_random());
    String reply;
    TelemetryMqtt::SendTiming timing;
    const int code = mqtt.send("probe", id, nullptr, reply, timeout, &timing);
    if (code == 200) acceptDiscoveredBroker();
    if (mqttRecovery.active) mqttRecovery.mqttResult(monotonicMs(), code);
    if (code <= 0 && timing.brokerAckMs >= 0)
      DeviceLog::write("INFO", "DIAG", "stage=probe_broker_ack_pending pubackMs=%ld; broker reachable; API ACK not confirmed", (long)timing.brokerAckMs);
    if (code == 401 || code == 403) mqttDenied = true;
    else if (code == 200) mqttDenied = false;
    return code;
  };
  auto reportRequest = [&](const char *operation, const Reply &response) {
    int code = response.code;
    if (code == -6) {
      if (!response.mqttTiming.reused) {
        DeviceLog::write("INFO", "API", "%s awaiting ACK; outcome=unknown; same sample remains pending", operation);
        traceRequest(response);
      }
      return;
    }
    if (code == 200) {
      if (!apiHealthy) { DeviceLog::write("INFO", "API", "%s OK; connection established/restored (ACK 200)", operation); traceRequest(response); }
      else if (!strcmp(response.phase, "MQTT") && response.elapsedMs >= 1000) traceRequest(response);
      apiHealthy = true; failedAttempts = 0; previousWait = nullptr;
    } else {
      if (failedAttempts < UINT32_MAX) ++failedAttempts;
      const char *detail = response.detail ? response.detail : code == -1 ? "TCP connect failed: check server/IP/port/firewall" : code == -2 ? "send/read timeout or incomplete response"
        : code == -3 ? "invalid/unsupported HTTP response" : code == 401 || code == 403 ? "device credentials/approval rejected"
        : code == 400 ? "invalid reading or clock; check NTP" : code == 503 ? "backend/storage unavailable" : "API rejected request";
      DeviceLog::write("WARN", "API", "%s failed: code %d; %s; ms=%lu; RSSI=%d; attempt=%lu", operation, code, detail, response.elapsedMs, (int)WiFi.RSSI(), failedAttempts);
      traceRequest(response);
      apiHealthy = false;
    }
    portENTER_CRITICAL(&healthLock); health.failures = failedAttempts; portEXIT_CRITICAL(&healthLock);
  };
  // A Bluetooth edit is staged in NVS and tested on the next normal boot.
  bool checkPendingTransport = true;
  uint64_t nextStagedTest = 0;
  uint8_t stageAttempts = 0;
  auto applyTransport = [&](const TelemetryMqtt::Config &candidate, bool persist = true) -> const char * {
    const char *transportError = nullptr;
    mqtt.stop();
    if (candidate.enabled) {
      auto trialReady = [&]() {
        return candidate.ethernet ? TelemetryNetwork::ready() : WiFi.status() == WL_CONNECTED;
      };
      if (candidate.ethernet) TelemetryNetwork::start();
      uint64_t deadline = monotonicMs() + 8000;
      while (!trialReady() && monotonicMs() < deadline) { heartbeat(); vTaskDelay(pdMS_TO_TICKS(100)); }
      if (!trialReady()) {
        transportError = candidate.ethernet ? "ethernet_unavailable" : "wifi_unavailable";
      } else if (!config.deviceId[0]) transportError = "mqtt_device_missing";
      else {
        if (candidate.ethernet) TelemetryNetwork::select();
        else TelemetryNetwork::selectWifi();
        if (!startMqtt(candidate)) {
          transportError = candidate.ethernet && !mqtt.running() && !strcmp(mqtt.failureCode(), "mqtt_timeout")
            ? "ethernet_unavailable" : mqtt.failureCode();
        } else {
          deadline = monotonicMs() + 13000;
          while (!mqtt.ready() && monotonicMs() < deadline) {
            const char *failure = mqtt.failureCode();
            if (!strcmp(failure, "mqtt_auth") || !strcmp(failure, "mqtt_certificate") ||
                !strcmp(failure, "mqtt_memory") || !strcmp(failure, "mqtt_subscription") || !strcmp(failure, "mqtt_refused")) break;
            heartbeat(); vTaskDelay(pdMS_TO_TICKS(100));
          }
          if (!mqtt.ready()) transportError = mqtt.failureCode();
          else {
            char probe[24];
            snprintf(probe, sizeof(probe), "%08lx%08lx", (unsigned long)esp_random(), (unsigned long)esp_random());
            String reply;
            int code = mqtt.send("probe", probe, nullptr, reply, 5500);
            if (code != 200) transportError = code == 401 || code == 403 ? "mqtt_device_denied" : "mqtt_probe";
          }
        }
      }
    }
    if (!transportError && persist && !saveTransport(candidate)) transportError = "mqtt_save";
    bool accepted = !transportError;
    if (accepted) {
      transport = candidate;
      recovery = TelemetryHealth::Recovery{};
      nextAttempt = 0; nextHistory = 0; apiHealthy = false;
      const auto changedAt = monotonicMs();
      const bool brokerReady = mqtt.ready();
      portENTER_CRITICAL(&healthLock);
      health.mqtt = transport.enabled;
      health.ethernet = transport.ethernet;
      health.mqttReady = brokerReady;
      health.hasAck = false;
      health.configuredAt = changedAt;
      health.recoveringUntil = 0;
      portEXIT_CRITICAL(&healthLock);
      portENTER_CRITICAL(&bleLock); bleStatus.mqtt = transport.enabled; bleStatus.ethernet = transport.ethernet; portEXIT_CRITICAL(&bleLock);
      if (persist) Serial.println("CLOUD_TRANSPORT_SAVED");
    } else {
      mqtt.stop();
      if (persist) Serial.printf("CLOUD_TRANSPORT_ERROR: %s\n", transportError);
    }
    if (!transport.ethernet) { TelemetryNetwork::stop(); TelemetryNetwork::selectWifi(); }
    else if (TelemetryNetwork::ready()) TelemetryNetwork::select();
    return transportError;
  };
  DeviceLog::write("INFO", "BOOT", "Firmware %s; device=%s; log show / log clear / cloud status", FIRMWARE_VERSION, config.deviceId[0] ? config.deviceId : "not registered");
  DeviceLog::write("INFO", "BOOT", "reset=%d (%s); telemetry stack allocated=12288", (int)esp_reset_reason(), resetReason(esp_reset_reason()));
  while (true) {
    heartbeat();
    const bool ownerStalled = mqtt.stalled();
    if (ownerStalled && (!lastOwnerWarning || monotonicMs() - lastOwnerWarning >= 60000)) {
      lastOwnerWarning = monotonicMs();
      DeviceLog::write("ERROR", "WATCHDOG", "MQTT owner stalled >120s lifecyclePending=%d; preserving HTTPS", mqtt.lifecyclePending());
      mqtt.stop();
    }
    const bool brokerReady = mqtt.ready();
    portENTER_CRITICAL(&healthLock);
    health.mqttReady = brokerReady;
    portEXIT_CRITICAL(&healthLock);
    uint64_t tick = monotonicMs();
    if (!lastMemoryLog || tick - lastMemoryLog >= 60000) {
      logMemory(); lastMemoryLog = tick;
      if (mqtt.running()) DeviceLog::write(mqtt.stackFree() && mqtt.stackFree() < 1024 ? "WARN" : "INFO",
        "HEALTH", "MQTT owner stackFree=%u lifecyclePending=%d", unsigned(mqtt.stackFree()), mqtt.lifecyclePending());
    }
    Command command;
    if (xQueueReceive(commands, &command, 0) == pdTRUE) {
      if (command.action == 8) {
        // USB-only diagnostic. Drop just this client; the normal timer,
        // fallback and verification paths must recover without a config edit.
        if (tick >= nextMqttTest && mqtt.ready() && !mqttRecovery.fallback && !hasPending &&
            networkPermitted.load() && !transport.ethernet && localFallbackApi(config) &&
            status == "APPROVED" && lastSuccess && tick - lastSuccess < 10000) {
          nextMqttTest = tick + 60000;
          nextMqttStart = mqttRecovery.nextClientRestart = tick + 8000;
          mqtt.stop();
          DeviceLog::write("INFO","RECOVERY","USB diagnostic: MQTT session stopped for 8s");
        } else DeviceLog::write("WARN","RECOVERY","USB MQTT diagnostic not ready");
      } else if (command.action == 6 || command.action == 7) {
        const bool accepted = networkPermitted.load() && !transport.ethernet && wifi.requestTest(command.action == 7);
        Serial.println(accepted ? "WIFI_TEST_QUEUED" : "WIFI_TEST_REJECTED: setup, busy or rate limited");
      } else if (command.action == 5) {
        if (command.requestId && command.transport.enabled) {
          const char *error = !config.deviceId[0] ? "mqtt_device_missing" : !MQTT_CA_PEM[0] ? "mqtt_ca_missing" : nullptr;
          if (!error && !stageTransport(command.transport, config.deviceId)) error = "mqtt_save";
          if (!error) {
            checkPendingTransport = false;
            portENTER_CRITICAL(&bleLock); bleStatus.transportPending = true; portEXIT_CRITICAL(&bleLock);
            Serial.println("CLOUD_TRANSPORT_STAGED");
          }
          publishBluetooth(config, command.requestId, error ? 3 : 4, error);
        } else {
          clearPendingTransport();
          checkPendingTransport = false;
          portENTER_CRITICAL(&bleLock); bleStatus.transportPending = false; portEXIT_CRITICAL(&bleLock);
          const char *error = applyTransport(command.transport);
          if (!error) resetMqttRecovery();
          publishBluetooth(config, command.requestId, error ? 3 : 2, error);
        }
      } else if (command.action == 1) {
        Config updated = config;
        strlcpy(updated.apiUrl, command.apiUrl, sizeof(updated.apiUrl));
        strlcpy(updated.pairingCode, command.pairingCode, sizeof(updated.pairingCode));
        if (command.resetIdentity || strlen(updated.installationId) != 36 || strlen(updated.secret) != 64) newIdentity(updated);
        if (save(updated)) {
          if (strcmp(config.deviceId, updated.deviceId)) {
            mqtt.stop(); retainedMinute = -1;
            if (transport.enabled) {
              TelemetryMqtt::Config defaults;
              if (saveTransport(defaults)) {
                transport = defaults;
                TelemetryNetwork::stop();
                TelemetryNetwork::selectWifi();
                portENTER_CRITICAL(&bleLock); bleStatus.mqtt = false; bleStatus.ethernet = false; portEXIT_CRITICAL(&bleLock);
              }
            }
          }
          config = updated; status = "UNKNOWN"; nextAttempt = 0; apiHealthy = false; failedAttempts = 0; previousWait = nullptr; lastSuccess = 0; hasPending = false;
          recovery = TelemetryHealth::Recovery{};
          resetMqttRecovery();
          auto changedAt = monotonicMs();
          portENTER_CRITICAL(&healthLock);
          health.configured = config.apiUrl[0];
          health.configuredAt = changedAt;
          health.mqtt = transport.enabled;
          health.ethernet = transport.ethernet;
          health.hasAck = false;
          health.failures = 0;
          health.recoveringUntil = 0;
          portEXIT_CRITICAL(&healthLock);
          publishBluetooth(config, command.requestId, 2);
          Serial.println("CLOUD_CONFIG_SAVED");
          DeviceLog::write("INFO", "CONFIG", "API settings saved; device identity retained unless explicitly reset");
        } else { publishBluetooth(config, command.requestId, 3); Serial.println("CLOUD_CONFIG_ERROR: NVS write failed"); }
      } else if (command.action == 3) { DeviceLog::dump();
      } else if (command.action == 4) { DeviceLog::clear();
      } else {
        Serial.printf("Cloud API: %s | Device: %s | Status: %s\n", config.apiUrl[0] ? config.apiUrl : "not configured", config.deviceId[0] ? config.deviceId : "not registered", status.c_str());
        DeviceLog::write("INFO", "API", "last upload=%s, age=%llu sec, failed requests=%lu", lastSuccess ? "acknowledged" : "none since boot", (unsigned long long)(lastSuccess ? (monotonicMs() - lastSuccess) / 1000 : 0), (unsigned long)failedAttempts);
        Serial.printf("Transport: %s | Report interval: %llu ms\n", transport.enabled ? "MQTT" : "HTTP", (unsigned long long)REPORT_INTERVAL_MS);
        if (transport.enabled) Serial.printf("MQTT broker: %s:%u\n", transport.host, (unsigned)transport.port);
        if (mqttRecovery.active)
          Serial.printf("Active: %s | No fresh ACK: %llus\n",
            mqttRecovery.fallback ? "HTTPS fallback" : "MQTT",
            (unsigned long long)((monotonicMs() - mqttRecovery.lastDelivery) / 1000));
        logMemory();
      }
    }
    bool allowed = networkPermitted.load() && config.apiUrl[0];
    tick = monotonicMs();
    wifi.maintain(allowed && !transport.ethernet);
    const auto link = TelemetryWifi::snapshot();
    if (link.linkLosses != previousLinkLosses && !transport.ethernet) {
      if (mqtt.running()) mqtt.stop();
      mqttReturn = {};
      // Preserve a recent pending sample until the normal supersession policy runs.
      nextTrustRetry = pauseMqttUntil = 0;
      nextMqttStart = tick;
    }
    const bool recoveredLink = !previousWifiReady || link.linkLosses != previousLinkLosses;
    previousLinkLosses = link.linkLosses;
    const bool wifiReady = !link.ipLost && !wifi.transitioning() && WiFi.status() == WL_CONNECTED && uint32_t(WiFi.localIP()) != 0;
    const auto readyGeneration = mqtt.subscriptionGeneration();
    if ((wifiReady && recoveredLink) || (mqtt.ready() && readyGeneration != previousReadyGeneration)) {
      nextAttempt = tick;
      nextBootProbe = 0;
      backoff = 2000;
      DeviceLog::write("INFO", "RECOVERY", "network/session ready; waking live retry");
    }
    if (wifiReady && recoveredLink) {
      recovery.failures = 0; recovery.firstFailure = 0;
    }
    previousWifiReady = wifiReady;
    if (mqtt.ready()) previousReadyGeneration = readyGeneration;
    const bool autoMqtt = allowed && transport.enabled && !transport.ethernet && config.deviceId[0];
    const bool localApi = autoMqtt && wifiReady && localFallbackApi(config);
    const char *deliveryError = nullptr;
    if (autoMqtt) {
      mqttRecovery.begin(tick);
      if (wifiReady && recoveredLink) {
        mqttRecovery.linkReady(tick);
        nextMqttStart = 0;
      }
      const auto proofAt = mqtt.lastBrokerAckAt();
      if (proofAt > mqttRecovery.lastMqttResponse) {
        // A PUBACK may arrive after send/probe returned. Observe it independently
        // of that request's timeout; it proves the broker path, not fresh data.
        mqttRecovery.mqttResponded(proofAt);
        if (mqttRecovery.mqttInterrupted && tick - mqttRecovery.lastApiResponse >= 15000 &&
            (!lastBrokerProofLog || tick - lastBrokerProofLog >= 30000)) {
          DeviceLog::write("INFO", "DIAG", "stage=broker_puback_proof atMs=%llu; API ACK still awaited", (unsigned long long)proofAt);
          lastBrokerProofLog = tick;
        }
      }
      if (wifiReady && clockReady && (mqtt.running() || nextMqttStart || ownerStalled))
        mqttRecovery.observeClient(tick, !ownerStalled && mqtt.ready());
      if (mqtt.ready()) trustBlock = nullptr;
      if (const char *error = mqttConfigurationError(MQTT_CA_PEM[0] ? mqtt.failureCode() : "mqtt_ca_missing"))
        trustBlock = error;
      deliveryError = trustBlock;
      if (!deliveryError && (mqttDenied || (httpDenied && mqttRecovery.mqttInterrupted) ||
          status == "REVOKED" || status == "PENDING"))
        deliveryError = "Loi quyen gui";
      if (!deliveryError && wifiReady && !localApi && mqttRecovery.mqttInterrupted)
        deliveryError = "API ngoai LAN";
      const bool useFallback = wifiReady ? mqttRecovery.canUseFallback(tick, localApi, deliveryError || httpDenied)
        : mqttRecovery.fallback && !deliveryError && !httpDenied;
      setHttpFallback(useFallback, useFallback ? "MQTT ACK overdue; trying local HTTPS" : "fallback blocked");
      if (!mqttReturn.shouldTrial(mqtt.ready(), mqtt.subscriptionGeneration())) mqttReturn = {};
    } else if (mqttRecovery.active) resetMqttRecovery();
    if (ownerStalled && !mqttRecovery.fallback) deliveryError = "MQTT bi treo";
    portENTER_CRITICAL(&healthLock); health.deliveryError = deliveryError; portEXIT_CRITICAL(&healthLock);

    IPAddress savedBroker, configuredApi;
    const bool brokerIsIp = savedBroker.fromString(transport.host);
    const bool apiMatchesBroker = apiAddress(config, configuredApi) && configuredApi == savedBroker;
    bool discover = !discovering &&
      allowed && transport.enabled && !transport.ethernet && transport.port == 8883 &&
      config.deviceId[0] && wifiReady && brokerIsIp && mqttRecovery.canDiscoverBroker(tick, apiMatchesBroker);
    if (!discover || mqtt.ready()) {
      mqttUnavailableSince = 0;
      if (beaconListening) {
        mqttBeacon.stop();
        beaconListening = false;
      }
    } else {
      if (!mqttUnavailableSince) mqttUnavailableSince = tick;
      if (tick - mqttUnavailableSince >= TelemetryHealth::MQTT_DISCOVERY_MS && tick >= nextDiscovery) {
        if (!beaconListening) beaconListening = mqttBeacon.begin(41883);
        const char signature[] = "THERMOLINK-MQTT-1";
        if (!beaconListening) nextDiscovery = tick + 5000;
        else if (mqttBeacon.parsePacket()) {
          auto source = mqttBeacon.remoteIP();
          auto mask = uint32_t(WiFi.subnetMask());
          char message[sizeof(signature)]{};
          int size = mqttBeacon.read(message, sizeof(message));
          bool matches = size == sizeof(signature) - 1 && !memcmp(message, signature, size);
          if (matches && source != savedBroker && source != WiFi.localIP() &&
              (uint32_t(source) & mask) == (uint32_t(WiFi.localIP()) & mask)) {
            discoveredTransport = transport;
            strlcpy(discoveredTransport.host, source.toString().c_str(), sizeof(discoveredTransport.host));
            discovering = true; discoveryDeadline = 0;
            if (!clockReady) nextClockSync = 0;
            mqtt.stop();
            nextMqttStart = tick;
            if (mqttRecovery.fallback) pauseMqttUntil = tick;
            DeviceLog::write("INFO", "MQTT", "Testing LAN broker %s asynchronously", discoveredTransport.host);
            nextDiscovery = monotonicMs() + 30000;
          }
        }
      }
    }
    if (allowed && transport.ethernet && !TelemetryNetwork::ready() && tick >= nextNetworkStart) {
      TelemetryNetwork::start();
      nextNetworkStart = tick + 5000;
    }
    bool networkReady = transport.ethernet ? TelemetryNetwork::ready() : wifiReady;
    tick = monotonicMs();
    if (allowed && !transport.ethernet && !wifiReady && networkPermitted.load() &&
        wifi.policy.restartBoard(tick, wifiRebootStoreReady && !wifiRebootUsed, wifiReady, wifi.transitioning(),
          !WiFi.STA.started(), mqttRecovery.lastTransportProof())) {
      // Consume the allowance before resetting. LittleFS already retains one
      // sample per minute, and only a sustained live recovery rearms this key.
      wifiRebootUsed = true;
      if (wifiRebootStore.putBool("used", true) == sizeof(uint8_t)) {
        DeviceLog::write("WARN", "RECOVERY",
          "Rebooting ESP after failed Wi-Fi recovery; STA driver stopped; live gapMs=%llu",
          (unsigned long long)(tick - wifi.policy.lastFresh));
        char summary[128];
        snprintf(summary, sizeof(summary), "boot=%.8s driver_down gap=%llu linkLosses=%lu heap=%u",
          bootIdentifier, (unsigned long long)(tick-wifi.policy.lastFresh), (unsigned long)link.linkLosses,
          unsigned(ESP.getFreeHeap()));
        wifiRebootStore.putString("last-reset", summary);
        Serial.flush();
        ESP.restart();
      }
      wifiRebootStoreReady = false;
      DeviceLog::write("ERROR", "RECOVERY", "Wi-Fi reboot unavailable; could not persist reboot allowance");
    }
    // The driver can report connected throughout a prolonged LAN outage.
    const bool retryAssociated = wifiReady && autoMqtt && localApi && !deliveryError &&
      !httpDenied && !ownerStalled && !mqttReturn.trialReady && !mqtt.ready() &&
      mqttRecovery.retryAssociatedLink(tick);
    const bool linkInconsistent = wifiReady && !WiFi.STA.connected();
    const bool pathSilent = retryAssociated || (linkInconsistent && (autoMqtt
      ? !deliveryError && mqttRecovery.linkSilent(tick) && mqttRecovery.shouldReconnectWifi(tick)
      : recovery.poll(tick, allowed, true)));
    const auto wifiAction = wifi.nextAction(allowed && !transport.ethernet, wifiReady, pathSilent);
    if (wifiAction != TelemetryHealth::WifiAction::None && networkPermitted.load()) {
      if (retryAssociated && !wifi.actionWasTest()) {
        checkpointPending();
        DeviceLog::write("WARN", "RECOVERY", "STA associated but both LAN paths silent; single reconnect");
      }
      if (mqtt.running()) mqtt.stop();
      mqttReturn = {};
      if (beaconListening) { mqttBeacon.stop(); beaconListening = false; }
      if (autoMqtt) mqttRecovery.wifiReconnected(monotonicMs());
      wifi.execute(wifiAction);
      uint64_t at = monotonicMs();
      portENTER_CRITICAL(&healthLock); ++health.reconnects; health.recoveringUntil = at + 15000; portEXIT_CRITICAL(&healthLock);
      DeviceLog::write("WARN", "RECOVERY", "Wi-Fi action=%s driverAttempts=%u; awaiting link and fresh ACK",
        wifiAction == TelemetryHealth::WifiAction::RestartDriver ? "restart_driver" : "reconnect", unsigned(wifi.policy.driverAttempts));
      apiHealthy = false; nextAttempt = at; backoff = 1000;
      nextMqttStart = at;
      networkReady = false;
    }
    Sample newest{};
    if (clockReady && config.deviceId[0] && xQueuePeek(samples, &newest, 0) == pdTRUE && newest.capturedAt >= acceptSamplesFrom &&
        newest.sensorOk && newest.sampledAt >= TelemetryFlash::EARLIEST_EPOCH &&
        newest.sampledAt / 60000 != retainedMinute && monotonicMs() >= nextArchiveAttempt) {
      TelemetryFlash::Point point{};
      point.sampledAt = newest.sampledAt; point.temperatureC = newest.temperatureC; point.sequence = newest.sequence;
      strlcpy(point.boot, bootIdentifier, sizeof(point.boot));
      strlcpy(point.device, config.deviceId, sizeof(point.device));
      if (archive.retain(point)) retainedMinute = newest.sampledAt / 60000;
      else nextArchiveAttempt = monotonicMs() + 5000;
    }
    Sample sample{};
    bool hasSample = hasPending;
    if (hasPending) sample = pending;
    else hasSample = xQueuePeek(samples, &sample, 0) == pdTRUE;
    // An empty queue between two samples is normal, not a connection state change.
    // Keep previousWait so an NTP/setup warning is not repeated every sample.
    if (!hasSample && status != "APPROVED") { vTaskDelay(pdMS_TO_TICKS(100)); continue; }
    if (!allowed || !networkReady) {
      const char *waiting = !config.apiUrl[0] ? "API not configured" : !networkReady ? "network interface disconnected; upload paused"
        : "setup/network error; upload paused";
      if (waiting != previousWait) { DeviceLog::write("INFO", "API", "%s", waiting); previousWait = waiting; }
      if (!networkReady) apiHealthy = false;
      if (mqtt.running()) mqtt.stop();
      vTaskDelay(pdMS_TO_TICKS(100)); continue;
    }
    if (transport.ethernet) TelemetryNetwork::select();
    uint64_t now = monotonicMs();
    // PEAP can seed the RTC from old NVS. Treat it as provisional until
    // we see an SNTP event or an authenticated LAN clock response.
    if (NetworkConfiguration::receivedNtp.exchange(false) && TelemetryHealth::validEpoch(int64_t(time(nullptr))*1000)) {
      if (!clockReady) { acceptSamplesFrom = now; hasPending = false; }
      clockReady = true; nextClockSync = now + 3600000;
    }
    if (!TelemetryHealth::validEpoch(int64_t(time(nullptr))*1000)) clockReady = false;
    if (now >= nextClockSync && (!clockReady || mqtt.idle() || ownerStalled || (trustBlock && !mqtt.ready()))) {
      if (!ownerStalled && !mqtt.idle()) {
        mqtt.stop();
        vTaskDelay(pdMS_TO_TICKS(100)); continue;
      }
      nextClockSync = now + 15000;
      Config clockSource = config;
      if (discovering && apiMatchesBroker) {
        String url = config.apiUrl;
        url.replace(transport.host, discoveredTransport.host);
        if (validApiUrl(url.c_str())) strlcpy(clockSource.apiUrl, url.c_str(), sizeof(clockSource.apiUrl));
      }
      auto response = request(clockSource, "/api/ingest/clock", nullptr, 4600, 5800, 600, 5800);
      trackHttp(response);
      JsonDocument reply;
      if (response.code == 200 && !deserializeJson(reply, response.body)) {
        int64_t ms = reply["epochMillis"].as<int64_t>();
        struct timeval wall{time_t(ms / 1000), long((ms % 1000) * 1000)};
        if (TelemetryHealth::validEpoch(ms) && settimeofday(&wall, nullptr) == 0) {
          if (!clockReady) { acceptSamplesFrom = monotonicMs(); hasPending = false; }
          clockReady = true; nextClockSync = monotonicMs() + 3600000;
          DeviceLog::write("INFO", "CLOCK", "synchronized from verified LAN TLS clock");
          continue;
        }
      } else {
        DeviceLog::write("WARN","CLOCK","LAN time unavailable code=%d %s", response.code, response.detail ? response.detail : "check HTTPS API");
        traceRequest(response);
        if (!clockReady && discovering) { discovering = false; discoveryDeadline = 0; }
      }
    }
    if (!clockReady) {
      if (mqtt.running()) mqtt.stop();
      vTaskDelay(pdMS_TO_TICKS(100)); continue;
    }
    if (checkPendingTransport && now >= nextStagedTest) {
      PendingTransport staged{};
      if (!readPendingTransport(staged)) checkPendingTransport = false;
      else if (!config.deviceId[0] || strcmp(staged.deviceId, config.deviceId)) {
        clearPendingTransport(); checkPendingTransport = false;
      } else {
        const char *error = applyTransport(staged.config);
        if (!error) {
          clearPendingTransport(); resetMqttRecovery(); checkPendingTransport = false;
          portENTER_CRITICAL(&bleLock); bleStatus.transportPending = false; portEXIT_CRITICAL(&bleLock);
        } else {
          ++stageAttempts;
          DeviceLog::write("WARN", "MQTT", "staged attempt=%u failed (%s); keeping previous transport", unsigned(stageAttempts), error);
          if (stageAttempts >= 3) {
            clearPendingTransport(); checkPendingTransport = false;
            portENTER_CRITICAL(&bleLock); bleStatus.transportPending = false; bleStatus.transportError = error; portEXIT_CRITICAL(&bleLock);
          }
          else nextStagedTest = monotonicMs() + 60000;
        }
        publishBluetooth(config); continue;
      }
    }
    now = monotonicMs();
    if (transport.ethernet) {
      mqttRecovery.observeClient(now, mqtt.ready());
    }
    if (transport.enabled && mqtt.ready()) nextTrustRetry = 0;
    const bool trustFailure = transport.enabled && mqttConfigurationError(mqtt.failureCode());
    if (trustFailure && !nextTrustRetry) {
      nextTrustRetry = now + 30000;
      DeviceLog::write("WARN","MQTT","%s; rechecking TLS and subscription in 30s", mqtt.failureCode());
    }
    const bool trustDue = trustFailure && now >= nextTrustRetry;
    const bool stalePublish = transport.enabled && mqtt.hasStalePublish();
    const bool uncertainPublish = transport.enabled && mqtt.hasUncertainPublish();
    const bool deferMqttMaintenance = mqttRecovery.fallback && livePriority.urgent(now);
    if (!mqtt.lifecyclePending() &&
        !deferMqttMaintenance && transport.enabled && !ownerStalled && now >= pauseMqttUntil && (!trustFailure || trustDue) &&
        (trustDue || ((stalePublish || uncertainPublish) && now >= mqttRecovery.nextClientRestart) ||
          ((autoMqtt || transport.ethernet) && mqttRecovery.shouldRestartClient(now) &&
            (!mqtt.running() || mqtt.startFailed() || mqtt.connectionFailed() ||
             (mqttRecovery.clientUnavailable && now - mqttRecovery.clientUnavailableAt >= 15000))))) {
      if (trustDue) {
        nextTrustRetry = now + 30000;
        if (!strcmp(mqtt.failureCode(), "mqtt_certificate")) nextClockSync = 0;
      }
      const auto wait = mqttRecovery.clientDelay;
      mqtt.stop();
      mqttReturn = {};
      const auto stoppedAt = monotonicMs();
      mqttRecovery.clientRestarted(stoppedAt);
      nextMqttStart = stoppedAt;
      apiHealthy = mqttRecovery.fallback && apiHealthy;
      DeviceLog::write("WARN", "RECOVERY", "Recreating MQTT client (%s); next recreation in at least %llu sec",
        uncertainPublish ? "uncertain publish result" : stalePublish ? "final PUBACK deadline exceeded" : "stalled",
        (unsigned long long)(wait / 1000));
    }
    if (!deferMqttMaintenance &&
        transport.enabled && !ownerStalled && config.deviceId[0] && !mqtt.running() && now >= nextMqttStart && now >= pauseMqttUntil) {
      startMqtt(discovering ? discoveredTransport : transport);
      if (autoMqtt) mqttRecovery.observeClient(now, false);
      if (discovering) discoveryDeadline = now + 9000;
      mqttWindowEnd = now + 5700;
      nextMqttStart = autoMqtt ? now + TelemetryHealth::MQTT_RECREATE_MS : now + 5000;
    }
    if (discovering && mqtt.running() && !mqtt.lifecyclePending()) {
      if (!discoveryDeadline) discoveryDeadline = monotonicMs() + 13000;
      if (mqtt.connectionFailed() || monotonicMs() >= discoveryDeadline) {
        DeviceLog::write("WARN", "MQTT", "LAN broker %s not confirmed; retaining previous configuration", discoveredTransport.host);
        discovering = false; discoveryDeadline = 0; mqtt.stop(); nextMqttStart = monotonicMs();
      }
    }
    // Keep TLS ownership exclusive even when the old session is still
    // starting or being destroyed. Do not stall live HTTPS for two probes.
    if (mqttRecovery.fallback && mqtt.running() && !mqttReturn.trialReady) {
      const bool within = TelemetryHealth::retryWindow(now, mqttWindowEnd,
        mqtt.connectionFailed() || mqtt.startFailed(), ownerStalled);
      if (within && mqtt.ready()) {
        const auto gen = mqtt.subscriptionGeneration();
        const int rc = probeMqtt(2200);
        if (mqttReturn.probeResult(rc, mqtt.ready(), gen, mqtt.subscriptionGeneration())) {
          status = "APPROVED"; nextAttempt = monotonicMs();
          continue;
        }
      } else if (within) {
        vTaskDelay(pdMS_TO_TICKS(50)); continue;
      }
      if (discovering) { discovering = false; discoveryDeadline = 0; }
      mqtt.stop(); mqttReturn = {}; pauseMqttUntil = monotonicMs() + 15000;
      nextAttempt = monotonicMs();
      continue;
    }
    if (mqttRecovery.fallback && !mqttReturn.trialReady && !mqtt.idle() && !ownerStalled) {
      vTaskDelay(pdMS_TO_TICKS(50)); continue;
    }
    const bool activeMqtt = transport.enabled && !mqttRecovery.fallback;
    if (status == "APPROVED" && activeMqtt && !mqtt.ready()) { vTaskDelay(pdMS_TO_TICKS(100)); continue; }
    if (!deferMqttMaintenance && status == "APPROVED" && now >= nextHistory &&
        TelemetryHealth::allowHistory(now, nextAttempt, lastSuccess, hasPending,
          mqttReturn.trialReady, mqttRecovery.fallback && (mqttRecovery.freshAcks < 3 ||
            !mqtt.idle() || pauseMqttUntil < now + 3000), apiHealthy)) {
      nextHistory = now + historyDelay;
      TelemetryFlash::Point point{};
      struct timeval wall{}; gettimeofday(&wall, nullptr);
      if (archive.oldest(config.deviceId, (int64_t)wall.tv_sec * 1000, point)) {
        JsonDocument history;
        history["sensorOk"] = true; history["temperatureC"] = point.temperatureC;
        history["sampledAt"] = point.sampledAt; history["bootId"] = point.boot; history["sampleSequence"] = point.sequence;
        history["uptimeSeconds"] = 0; history["rssi"] = transport.ethernet ? 0 : (int)WiFi.RSSI();
        history["ipAddress"] = transport.ethernet ? TelemetryNetwork::ip() : WiFi.localIP().toString(); history["firmwareVersion"] = FIRMWARE_VERSION;
        history["reportIntervalSeconds"] = 5; history["network"] = transport.ethernet ? "ETHERNET" : "WIFI";
        Reply reply = sendReading(history, true, point.boot, point.sequence, activeMqtt);
        if (!activeMqtt) trackHttp(reply);
        else if (autoMqtt) mqttRecovery.mqttResult(monotonicMs(), reply.code);
        if (matchesAck(reply, config, point.boot, point.sequence, point.sampledAt)) {
          archive.acknowledge(config.deviceId, point.boot, point.sequence, point.sampledAt);
          historyDelay = 2500;
          DeviceLog::write("INFO","BUFFER","backfill ACK seq=%lu via=%s", (unsigned long)point.sequence, activeMqtt ? "MQTT" : "HTTPS");
        } else {
          historyDelay = min(uint32_t(30000), historyDelay * 2);
          nextHistory = monotonicMs() + historyDelay;
          archive.defer(point, reply.code);
          DeviceLog::write("WARN", "BUFFER", "history unconfirmed seq=%lu code=%d; retained", (unsigned long)point.sequence, reply.code);
        }
      } else nextHistory = monotonicMs() + 400;
    }
    if (now < nextAttempt) { vTaskDelay(pdMS_TO_TICKS(50)); continue; }
    if (!config.deviceId[0]) {
      if (!config.pairingCode[0]) { nextAttempt = now + 5000; vTaskDelay(pdMS_TO_TICKS(100)); continue; }
      JsonDocument json;
      json["pairingCode"] = config.pairingCode; json["installationId"] = config.installationId;
      json["deviceSecret"] = config.secret; json["mac"] = WiFi.macAddress();
      json["chip"] = ESP.getChipModel(); json["firmwareVersion"] = FIRMWARE_VERSION;
      String body;
      if (!encodeRequest(json, body)) {
        DeviceLog::write("ERROR", "HEALTH", "registration JSON allocation/size failure; retry in 5 sec");
        nextAttempt = monotonicMs() + 5000; continue;
      }
      Reply response = request(config, "/api/ingest/registrations", &body);
      trackHttp(response);
      reportRequest("registration", response);
      JsonDocument result;
      if (response.code == 200 && !deserializeJson(result, response.body)) {
        const char *id = result["deviceId"] | "";
        if (strlen(id) == 36) {
          strlcpy(config.deviceId, id, sizeof(config.deviceId)); config.pairingCode[0] = 0;
          if (!save(config)) Serial.println("Cloud: registration not saved; retry is safe after reboot.");
          else publishBluetooth(config);
          status = "PENDING"; backoff = 2000;
          Serial.printf("Cloud: registered %s. Waiting for admin approval.\n", config.deviceId);
        }
      } else {
        Serial.printf("Cloud registration HTTP %d. Check API/pairing code.\n", response.code);
      }
      nextAttempt = monotonicMs() + 5000; continue;
    }
    if (status != "APPROVED") {
      if (activeMqtt && mqtt.ready()) {
        if (now < nextBootProbe) { vTaskDelay(pdMS_TO_TICKS(100)); continue; }
        int code = probeMqtt(2400);
        nextBootProbe = code == 200 ? 0 : monotonicMs() + bootProbeDelay;
        bootProbeDelay = code == 200 ? 5000 : min(uint32_t(30000), bootProbeDelay * 2);
        if (autoMqtt && code != 200) mqttRecovery.interruptMqtt(monotonicMs());
        status = code == 200 ? "APPROVED" : "UNKNOWN";
        if (code == 200) httpDenied = false;
        nextAttempt = monotonicMs() + (code == 200 ? 0 : 5000);
        continue;
      }
      if (autoMqtt && !mqttRecovery.fallback &&
          !(mqtt.idle() && localApi && !mqttDenied && (httpDenied || status == "PENDING" || status == "REVOKED") &&
            !mqttConfigurationError(mqtt.failureCode()))) {
        nextAttempt = now + 100;
        vTaskDelay(pdMS_TO_TICKS(100));
        continue;
      }
      Reply response = autoMqtt ? fallbackRequest("/api/ingest/status") : request(config, "/api/ingest/status");
      trackHttp(response);
      reportRequest("device status", response);
      JsonDocument result;
      if (response.code == 200 && !deserializeJson(result, response.body)) {
        String next = result["status"] | "UNKNOWN";
        if (next != status) Serial.printf("Cloud: %s\n", next.c_str());
        status = next; backoff = 2000;
        if (status == "APPROVED") httpDenied = false;
      } else if (response.code == 401 || response.code == 403) {
        status = "REVOKED";
        Serial.println("Cloud: credentials rejected. Use a new pairing code with --reset-identity.");
      }
      nextAttempt = monotonicMs() + (status == "APPROVED" ? 0 : 5000); continue;
    }
    // Keep retries immutable, but a stale live sample must yield to the newer
    // real sensor reading in the queue. Flash history retains its own minute.
    if (hasPending) {
      const auto age = monotonicMs() - pending.capturedAt;
      Sample queued{};
      const bool newerAvailable = xQueuePeek(samples, &queued, 0) == pdTRUE &&
        queued.sequence && queued.sequence != pending.sequence && queued.sampledAt >= 1704067200000LL;
      if (TelemetryHealth::supersedeLive(age, newerAvailable)) {
        checkpointPending();
        DeviceLog::write("WARN", "SAMPLE", "live id=%s-%lu expired at ageMs=%lld; superseded; exactCheckpoint=%d",
          bootIdentifier, (unsigned long)pending.sequence, (long long)age, pendingArchived);
        hasPending = false;
      }
    }
    if (!hasPending) {
      if (xQueueReceive(samples, &sample, 0) != pdTRUE) { vTaskDelay(pdMS_TO_TICKS(50)); continue; }
      pending = sample; hasPending = true; pendingArchived = false;
      livePriority.attemptingNew();
    }
    if (!clockReady || sample.capturedAt < acceptSamplesFrom || !TelemetryHealth::validEpoch(sample.sampledAt)) {
      const char *waiting = "waiting for NTP; no timestamped upload yet";
      if (waiting != previousWait) { DeviceLog::write("WARN", "CLOCK", "%s", waiting); previousWait = waiting; }
      hasPending = false; nextAttempt = monotonicMs() + 2000; continue; // NTP not ready; await a new real sensor read.
    }
    JsonDocument json;
    json["sensorOk"] = sample.sensorOk;
    if (sample.sensorOk) json["temperatureC"] = sample.temperatureC;
    else json["temperatureC"] = nullptr;
    json["sampledAt"] = sample.sampledAt; json["uptimeSeconds"] = sample.uptimeSeconds;
    json["bootId"] = bootIdentifier; json["sampleSequence"] = sample.sequence;
    json["rssi"] = transport.ethernet ? 0 : sample.rssi; json["ipAddress"] = transport.ethernet ? TelemetryNetwork::ip() : WiFi.localIP().toString(); json["firmwareVersion"] = FIRMWARE_VERSION;
    json["reportIntervalSeconds"] = 5; json["network"] = transport.ethernet ? "ETHERNET" : "WIFI";
    uint64_t sentAt = monotonicMs();
    // With only enough heap for one TLS session, a failed HTTPS attempt
    // can leave a pending sample. Reuse its ID on the verified MQTT session.
    const bool trialMqtt = mqttRecovery.fallback && mqttReturn.shouldTrial(mqtt.ready(), mqtt.subscriptionGeneration());
    if (mqttRecovery.fallback && !trialMqtt && !mqtt.idle() && !ownerStalled) {
      mqttReturn = {};
      continue;
    }
    const bool viaMqtt = activeMqtt || trialMqtt;
    Reply response = sendReading(json, false, bootIdentifier, sample.sequence, viaMqtt);
    if (!transport.ethernet && TelemetryWifi::snapshot().linkLosses != link.linkLosses) {
      checkpointPending();
      nextAttempt = monotonicMs();
      continue;
    }
    // Classify only the validated application ACK as delivered, including in
    // diagnostic logs and recovery state. An HTTP 200 alone is insufficient.
    if (response.code == 200 && !matchesAck(response, config, bootIdentifier, sample.sequence, sample.sampledAt)) {
      response.code = -4; response.detail = "ACK identity mismatch";
      if (!viaMqtt) response.phase = "ACK";
    }
    const auto deliveredAge = monotonicMs() - sample.capturedAt;
    DeviceLog::write("INFO", "DELIVERY", "id=%s-%lu code=%d via=%s ageMs=%lld ms=%lu", bootIdentifier,
      (unsigned long)sample.sequence, response.code, viaMqtt ? "MQTT" : "HTTP", (long long)deliveredAge, response.elapsedMs);
    if (!viaMqtt) trackHttp(response);
    else if (autoMqtt) mqttRecovery.mqttResult(monotonicMs(), response.code);
    if (viaMqtt && response.code == 200) acceptDiscoveredBroker();
    reportRequest("temperature upload", response);
    if (response.code < 0 || response.code >= 500) checkpointPending();
    if (trialMqtt && response.code != 200) mqttWindowEnd = 0;
    if (response.code == -6) {
      if (autoMqtt) mqttRecovery.interruptMqtt(sentAt);
      if (trialMqtt) mqttReturn.trialFailed();
      nextAttempt = monotonicMs() + (trialMqtt ? 0 : 100);
      continue; // Poll the same SDK publish; do not create another QoS message.
    }
    if (autoMqtt && viaMqtt && response.code < 0) {
      mqttRecovery.mqttFailed(sentAt, response.mqttTiming.brokerAckMs < 0 && (response.code == -1 || response.code == -2));
    }
    if (autoMqtt && viaMqtt && (response.code == 401 || response.code == 403)) mqttDenied = true;
    if (response.code == 200) {
      hasPending = false;
      archive.acknowledge(config.deviceId, bootIdentifier, sample.sequence, sample.sampledAt);
      lastSuccess = monotonicMs();
      // An ACK for an old retry is not fresh sensor data. Show its actual sample age.
      const auto sampleAge = lastSuccess - sample.capturedAt;
      if (wifi.policy.liveAck(lastSuccess, sample.sequence, sampleAge) && wifiRebootStoreReady && wifiRebootUsed) {
        if (wifiRebootStore.putBool("used", false) == sizeof(uint8_t)) {
          wifiRebootUsed = false;
          DeviceLog::write("INFO", "RECOVERY", "Stable live ACKs restored Wi-Fi reboot allowance");
        } else {
          wifiRebootStoreReady = false;
          DeviceLog::write("ERROR", "RECOVERY", "Could not restore Wi-Fi reboot allowance");
        }
      }
      if (autoMqtt) {
        if (viaMqtt && persistDiscovered && sampleAge < TelemetryHealth::FRESH_SAMPLE_MS) {
          if (saveTransport(transport) && save(config)) persistDiscovered = false;
          else DeviceLog::write("WARN", "MQTT", "verified address not saved; retry after next live ACK");
        }
        if (viaMqtt) mqttDenied = false;
        else httpDenied = false;
        mqttRecovery.liveAck(lastSuccess, sample.sequence, sampleAge, viaMqtt);
        if (trialMqtt && sampleAge < TelemetryHealth::FRESH_SAMPLE_MS)
          setHttpFallback(false, "live MQTT sample acknowledged");
        else if (trialMqtt) mqttReturn = {};
      }
      portENTER_CRITICAL(&healthLock); health.hasAck = true; health.lastAck = lastSuccess - (sampleAge < lastSuccess ? sampleAge : lastSuccess); health.recoveringUntil = 0; portEXIT_CRITICAL(&healthLock);
      if (!lastHealthLog || lastSuccess - lastHealthLog >= 60000) {
        DeviceLog::write("INFO", "API", "upload acknowledged; sensor=%s; RSSI=%d dBm; free heap=%u", sample.sensorOk ? "OK" : "ERROR", sample.rssi, ESP.getFreeHeap()); lastHealthLog = lastSuccess;
        traceRequest(response);
        DeviceLog::write("INFO","SAMPLE","boot=%s seq=%lu sampledAt=%lld; acknowledged",bootIdentifier,(unsigned long)sample.sequence,(long long)sample.sampledAt);
      }
      backoff = 2000; nextAttempt = livePriority.afterAck(sentAt, lastSuccess, sampleAge, REPORT_INTERVAL_MS);
    }
    else {
      if (trialMqtt && !mqttDenied && !mqttConfigurationError(mqtt.failureCode())) {
        nextAttempt = monotonicMs();
        mqttReturn.trialFailed();
        continue; // Retry the same immutable sample over HTTP if MQTT accepted it but its ACK was lost.
      }
      if (response.code == 400 || response.code == 409) {
        if (response.code == 400 && monotonicMs() >= nextClockRepair) {
          JsonDocument rejection;
          deserializeJson(rejection, response.body);
          const char *reason = rejection["reason"] | "";
          if (!strcmp(reason, "CLOCK_AHEAD") || !strcmp(reason, "SAMPLE_TOO_OLD")) {
            clockReady = false; nextClockSync = 0; nextClockRepair = monotonicMs() + 30000;
            DeviceLog::write("WARN", "CLOCK", "checking clock after %s", reason);
          }
        }
        DeviceLog::write("WARN","SAMPLE","seq=%lu rejected HTTP %d; discard without changing timestamp; take newest next",(unsigned long)sample.sequence,response.code);
        hasPending=false;backoff=2000;nextAttempt=monotonicMs()+2000;continue;
      }
      if (response.code == 401 || response.code == 403) status = "UNKNOWN";
      const auto retryAge = monotonicMs() - sample.capturedAt;
      Sample queued{};
      const bool newerAvailable = xQueuePeek(samples, &queued, 0) == pdTRUE &&
        queued.sequence && queued.sequence != sample.sequence && queued.sampledAt >= 1704067200000LL;
      const auto retryDelay = TelemetryHealth::liveRetryDelay(
        retryAge, mqttRecovery.fallback ? min(backoff, 750UL) : backoff, newerAvailable);
      DeviceLog::write("INFO", "SAMPLE", "retry same sample seq=%lu sampledAt=%lld in %lu ms",
        (unsigned long)sample.sequence, (long long)sample.sampledAt, (unsigned long)retryDelay);
      nextAttempt = monotonicMs() + retryDelay;
      backoff = min(backoff * 2, autoMqtt ? (unsigned long)TelemetryHealth::LIVE_RETRY_MAX_MS : 60000UL);
    }
    vTaskDelay(pdMS_TO_TICKS(10));
  }
}
inline void begin() {
  if (samples || commands) return;
  uint8_t bootBytes[16];esp_fill_random(bootBytes,sizeof(bootBytes));
  for(size_t i=0;i<sizeof(bootBytes);++i) snprintf(bootIdentifier+i*2,3,"%02x",bootBytes[i]);
  samples = xQueueCreate(1, sizeof(Sample)); commands = xQueueCreate(2, sizeof(Command));
  auto startedAt = monotonicMs();
  portENTER_CRITICAL(&healthLock); health.running = true; health.heartbeat = startedAt; portEXIT_CRITICAL(&healthLock);
  if (!samples || !commands || xTaskCreate(worker, "telemetry", 12288, nullptr, 1, nullptr) != pdPASS) {
    Serial.println("Cloud: could not allocate worker; sensor/OLED continue.");
    if (samples) vQueueDelete(samples); if (commands) vQueueDelete(commands);
    samples = nullptr; commands = nullptr;
    portENTER_CRITICAL(&healthLock); health.running = false; portEXIT_CRITICAL(&healthLock); return;
  }
  Serial.println("Cloud: configure USB with tools/configure_esp.py. Command: cloud status");
}
inline void update(bool networkAllowed, bool sensorOk, float temperatureC, int64_t sampledAt, uint32_t sequence) {
  networkPermitted.store(networkAllowed);
  auto h = healthSnapshot();
  if (networkAllowed && TelemetryHealth::workerStalled(monotonicMs(), h.heartbeat, h.running)) {
    DeviceLog::write("ERROR", "WATCHDOG", "telemetry worker made no progress for 120 sec; restarting, settings retained");
    Preferences reason;
    if (reason.begin("tl-link-reboot", false)) {
      reason.putString("last-reset", "telemetry heartbeat stalled 120s");
      reason.end();
    }
    ESP.restart();
  }
  if (!samples || !commands) {
    static uint64_t retryAt = 0;
    if (monotonicMs() >= retryAt) {
      retryAt = monotonicMs() + 30000;
      begin();
    }
    return;
  }
  static uint32_t lastQueuedSequence = 0;
  if (sequence && sequence != lastQueuedSequence) {
    const auto capturedAt = monotonicMs();
    Sample sample{sensorOk, temperatureC, sampledAt, (uint32_t)(capturedAt / 1000), (int)WiFi.RSSI(), sequence, capturedAt};
    xQueueOverwrite(samples, &sample);
    lastQueuedSequence = sequence;
  }
  static char line[512]; static size_t length = 0; static bool overflow = false;
  while (Serial.available()) {
    char c = Serial.read();
    if (c == '\r') continue;
    if (c == '\n') {
      line[length] = 0;
      if (overflow) Serial.println("CLOUD_CONFIG_ERROR: command too long");
      else if (!strcmp(line, "log show") || !strcmp(line, "log clear")) {
        Command command{}; command.action = !strcmp(line, "log show") ? 3 : 4;
        if (xQueueSend(commands, &command, 0) != pdTRUE) Serial.println("LOG_ERROR: worker busy; retry");
      }
      else if (!strcmp(line, "cloud status")) { Command command{}; command.action = 2; xQueueSend(commands, &command, 0); }
      else if (!strcmp(line, "cloud mqtt-test fallback")) {
        Command command{}; command.action = 8;
        if (xQueueSend(commands, &command, 0) != pdTRUE) Serial.println("MQTT_TEST_REJECTED: worker busy");
      }
      else if (!strcmp(line, "cloud wifi-test disconnect") || !strcmp(line, "cloud wifi-test restart")) {
        Command command{}; command.action = !strcmp(line, "cloud wifi-test restart") ? 7 : 6;
        if (xQueueSend(commands, &command, 0) != pdTRUE) Serial.println("WIFI_TEST_REJECTED: worker busy");
      }
      else if (!strncmp(line, "cloud transport ", 16)) {
        JsonDocument json;
        if (deserializeJson(json, line + 16) || !configureTransport(json))
          Serial.println("CLOUD_TRANSPORT_ERROR: invalid settings or worker busy");
      }
      else if (!strncmp(line, "cloud configure ", 16)) {
        JsonDocument json;
        if (deserializeJson(json, line + 16)) Serial.println("CLOUD_CONFIG_ERROR: invalid JSON");
        else {
          const char *url = json["apiUrl"] | "";
          const char *code = json["pairingCode"] | "";
          if (!validApiUrl(url) || strlen(code) > 32) Serial.println("CLOUD_CONFIG_ERROR: use https://LAN-IP:8443 and a valid pairing code");
          else {
            Command command{}; command.action = 1; command.resetIdentity = json["resetIdentity"] | false;
            strlcpy(command.apiUrl, url, sizeof(command.apiUrl)); strlcpy(command.pairingCode, code, sizeof(command.pairingCode));
            if (xQueueSend(commands, &command, 0) != pdTRUE) Serial.println("CLOUD_CONFIG_ERROR: worker busy; retry");
          }
        }
      }
      length = 0; overflow = false;
    } else if (length < sizeof(line) - 1) line[length++] = c;
    else overflow = true;
  }
}
} // namespace CloudTelemetry
