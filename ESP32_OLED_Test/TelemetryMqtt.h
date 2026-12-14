#pragma once
#include <mqtt_client.h>
#include <mbedtls/ssl.h>
#include <net/if.h>
#include <new>
#include <esp_transport.h>
#include <lwip/sockets.h>
#include <netinet/tcp.h>
#include "TelemetryHealth.h"
#include "TelemetryTls.h"

namespace TelemetryMqtt {
struct Config {
  char host[112]{};
  char password[80]{};
  uint16_t port = 8883;
  bool enabled = false;
  bool ethernet = false;
};

enum class SendStage { NotReady, Encode, Enqueue, Publish, TrackingFull, Pending, Timeout, Disconnected, ApplicationAck };

struct SendTiming {
  SendStage stage = SendStage::NotReady;
  int32_t brokerAckMs = -1;
  uint32_t elapsedMs = 0;
  uint32_t submissionMs = 0;
  bool immediate = false;
  bool reused = false;
  bool late = false;
  uint32_t sampleWaitMs = 0;
  uint32_t attempt = 0;
};

inline const char *sendStageLabel(const SendTiming &timing) {
  switch (timing.stage) {
    case SendStage::NotReady: return "session_not_ready";
    case SendStage::Encode: return "encoding_failed";
    case SendStage::Enqueue: return "outbox_rejected";
    case SendStage::Publish: return "publish_write_failed";
    case SendStage::TrackingFull: return "pending_slots_full";
    case SendStage::Pending: return timing.brokerAckMs >= 0 ? "application_ack_pending" : "broker_ack_pending";
    case SendStage::Timeout: return timing.brokerAckMs >= 0 ? "application_ack_timeout" : "broker_ack_timeout";
    case SendStage::Disconnected: return timing.brokerAckMs >= 0 ? "disconnected_after_puback" : "disconnected_before_puback";
    case SendStage::ApplicationAck: return "application_ack";
  }
  return "unknown";
}

class Session {
  esp_mqtt_client_handle_t client = nullptr;
  esp_transport_handle_t socketTransport = nullptr;
  std::atomic<bool> subscribed{false};
  std::atomic<bool> failed{false};
  std::atomic<uint32_t> generation{0};
  std::atomic<const char *> failure{"mqtt_timeout"};
  struct ifreq interface{};
  String host, username, password, inputTopic, outputTopic;
  struct Pending {
    TelemetryHealth::PendingPublish state;
    char requestId[65]{}, type[8]{}, response[768]{};
    uint64_t payloadHash = 0;
    int64_t sampledAt = 0;
    int packetId = -1;
  };
  static constexpr size_t PENDING_LIMIT = 4;
  Pending *pending = nullptr;
  char *incoming = nullptr;
  TelemetryHealth::MqttAckFragments fragments;
  struct PublishAck { int id = -1; uint64_t at = 0; };
  PublishAck publishAcks[16]{};
  size_t nextPublishAck = 0;
  uint32_t sendAttempt = 0;
  uint64_t lastBrokerProof = 0;
  portMUX_TYPE publishAckLock = portMUX_INITIALIZER_UNLOCKED;

  void rememberPublishAck(int id) {
    uint64_t at = uint64_t(esp_timer_get_time() / 1000);
    portENTER_CRITICAL(&publishAckLock);
    lastBrokerProof = at;
    publishAcks[nextPublishAck] = {id, at};
    nextPublishAck = (nextPublishAck + 1) % (sizeof(publishAcks) / sizeof(publishAcks[0]));
    if (pending) {
      for (size_t i = 0; i < PENDING_LIMIT; ++i)
        if (pending[i].state.queued && pending[i].packetId == id) pending[i].state.brokerAccepted(at);
    }
    portEXIT_CRITICAL(&publishAckLock);
  }

  void receiveAck(esp_mqtt_event_handle_t value) {
    if (!value->data) { fragments.reset(); return; }
    const bool topicMatches = !value->retain && value->topic &&
      value->topic_len == inputTopic.length() &&
      !memcmp(value->topic, inputTopic.c_str(), value->topic_len);
    if (!incoming || !fragments.accept(value->current_data_offset, value->data_len,
        value->total_data_len, value->msg_id, topicMatches)) return;
    memcpy(incoming + value->current_data_offset, value->data, value->data_len);
    if (!fragments.complete()) return;
    incoming[fragments.received] = 0;
    JsonDocument result;
    const auto error = deserializeJson(result, incoming, fragments.received);
    fragments.reset();
    if (error || !result["requestId"].is<const char *>() || !result["code"].is<int>()) return;
    const char *id = result["requestId"];
    int code = result["code"];
    if (code < 100 || code > 599) return;
    const JsonVariantConst measurement = result["measurement"];
    const char *device = measurement["deviceId"] | "";
    const char *boot = measurement["bootId"] | "";
    const uint32_t sequence = measurement["sampleSequence"] | uint32_t(0);
    char identity[65];
    snprintf(identity, sizeof(identity), "%s-%lu", boot, (unsigned long)sequence);
    const bool validMeasurement = !strcmp(device, username.c_str()) && !strcmp(identity, id) &&
      measurement["sampleSequence"].is<uint32_t>() && measurement["sampledAt"].is<int64_t>();
    const int64_t sampledAt = measurement["sampledAt"] | int64_t(0);
    // Store only a typed measurement response that matches the queued request.
    portENTER_CRITICAL(&publishAckLock);
    for (size_t i = 0; pending && i < PENDING_LIMIT; ++i) {
      auto &entry = pending[i];
      if (!entry.state.queued || strcmp(entry.requestId, id)) continue;
      if (code == 200 && strcmp(entry.type, "probe")) {
        if (!validMeasurement || sampledAt != entry.sampledAt) continue;
      }
      // A late error from an earlier duplicate must not replace a committed success.
      if (!entry.state.applicationAccepted(code)) continue;
      strlcpy(entry.response, incoming, sizeof(entry.response));
    }
    portEXIT_CRITICAL(&publishAckLock);
  }

  static void event(void *context, esp_event_base_t, int32_t eventId, void *data) {
    auto &self = *static_cast<Session *>(context);
    auto value = static_cast<esp_mqtt_event_handle_t>(data);
    switch (eventId) {
      case MQTT_EVENT_BEFORE_CONNECT: {
        char scheme[] = "mqtts";
        self.socketTransport = esp_mqtt_client_get_transport(value->client, scheme);
        break;
      }
      case MQTT_EVENT_CONNECTED: {
        const int socket = self.socketTransport ? esp_transport_get_socket(self.socketTransport) : -1;
        const int enabled = 1;
        const int result = socket >= 0 ? setsockopt(socket, IPPROTO_TCP, TCP_NODELAY, &enabled, sizeof(enabled)) : -1;
        DeviceLog::write(result == 0 ? "INFO" : "WARN", "MQTT", "TCP_NODELAY=%s", result == 0 ? "enabled" : "unavailable");
        if (esp_mqtt_client_subscribe(value->client, self.inputTopic.c_str(), 1) < 0) {
          self.failure = "mqtt_subscription"; self.failed = true; self.subscribed = false;
        }
        break;
      }
      case MQTT_EVENT_SUBSCRIBED:
        ++self.generation;
        self.failure = "mqtt_timeout"; self.failed = false; self.subscribed = true; break;
      case MQTT_EVENT_DISCONNECTED:
        self.fragments.reset();
        self.subscribed = false; self.failed = true; break;
      case MQTT_EVENT_PUBLISHED:
        self.rememberPublishAck(value->msg_id);
        break;
      case MQTT_EVENT_ERROR: {
        self.subscribed = false; self.failed = true;
        const auto *error = value->error_handle;
        if (error) {
          if (error->error_type == MQTT_ERROR_TYPE_CONNECTION_REFUSED) {
            self.failure = (error->connect_return_code == 4 || error->connect_return_code == 5)
              ? "mqtt_auth" : "mqtt_refused";
          } else if (error->error_type == MQTT_ERROR_TYPE_SUBSCRIBE_FAILED) {
            self.failure = "mqtt_subscription";
          } else if (error->error_type == MQTT_ERROR_TYPE_TCP_TRANSPORT) {
            int stack = error->esp_tls_stack_err;
            if (stack == MBEDTLS_ERR_SSL_ALLOC_FAILED || stack == -MBEDTLS_ERR_SSL_ALLOC_FAILED)
              self.failure = "mqtt_memory";
            else self.failure = error->esp_tls_cert_verify_flags ? "mqtt_certificate" : stack ? "mqtt_tls" : "mqtt_network";
          }
          DeviceLog::write("WARN", "MQTT", "type=%d connack=%d tls=%d stack=%d verify=0x%x errno=%d heap=%u largest=%u",
            (int)error->error_type, (int)error->connect_return_code, (int)error->esp_tls_last_esp_err,
            error->esp_tls_stack_err, (unsigned)error->esp_tls_cert_verify_flags, error->esp_transport_sock_errno,
            (unsigned)ESP.getFreeHeap(), (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_8BIT));
        }
        break;
      }
      case MQTT_EVENT_DATA: self.receiveAck(value); break;
    }
  }

public:
  ~Session() { stop(); }

  bool start(const Config &config, const char *deviceId, const char *networkInterface = nullptr) {
    stop();
    failure = "mqtt_timeout";
    if (!TelemetryTls::initialized) { failure = "mqtt_ca_missing"; return false; }
    host = config.host; username = deviceId; password = config.password;
    outputTopic = String("thermolink/v1/devices/") + deviceId + "/telemetry";
    inputTopic = String("thermolink/v1/devices/") + deviceId + "/ack";
    pending = new (std::nothrow) Pending[PENDING_LIMIT];
    incoming = new (std::nothrow) char[768];
    if (!pending || !incoming) { failure = "mqtt_start"; stop(); return false; }
    esp_mqtt_client_config_t options{};
    options.broker.address.hostname = host.c_str();
    options.broker.address.transport = MQTT_TRANSPORT_OVER_SSL;
    options.broker.address.port = config.port;
    options.broker.verification.crt_bundle_attach = TelemetryTls::attach;
    options.credentials.username = username.c_str();
    options.credentials.client_id = username.c_str();
    options.credentials.authentication.password = password.c_str();
    options.session.keepalive = 15;
    options.network.timeout_ms = 4200;
    // This worker owns reconnect/recreation; the SDK must not start another
    // handshake while the recovery coordinator is switching transport.
    options.network.disable_auto_reconnect = true;
    options.outbox.limit = 8192;
    if (networkInterface && *networkInterface) {
      strlcpy(interface.ifr_name, networkInterface, sizeof(interface.ifr_name));
      options.network.if_name = &interface;
    }
    client = esp_mqtt_client_init(&options);
    if (!client) { failure = "mqtt_start"; stop(); return false; }
    if (esp_mqtt_client_register_event(client, MQTT_EVENT_ANY, event, this) != ESP_OK ||
        esp_mqtt_client_start(client) != ESP_OK) { failure = "mqtt_start"; stop(); return false; }
    return true;
  }

  void stop() {
    const auto started = esp_timer_get_time();
    const bool existed = client != nullptr;
    if (client) { esp_mqtt_client_destroy(client); client = nullptr; }
    socketTransport = nullptr;
    delete[] pending; pending = nullptr;
    delete[] incoming; incoming = nullptr;
    fragments.reset();
    for (auto &entry : publishAcks) entry = {};
    nextPublishAck = 0;
    subscribed = false;
    failed = false;
    if (existed) DeviceLog::write("INFO", "MQTT", "client stopped; stopMs=%llu", (unsigned long long)((esp_timer_get_time() - started) / 1000));
  }

  bool running() const { return client != nullptr; }
  uint64_t lastBrokerAckAt() {
    portENTER_CRITICAL(&publishAckLock);
    const auto value = lastBrokerProof;
    portEXIT_CRITICAL(&publishAckLock);
    return value;
  }
  bool connectionFailed() const { return failed.load(); }
  bool ready() const { return subscribed.load(); }
  uint32_t subscriptionGeneration() const { return generation.load(); }
  const char *failureCode() const { return failure.load(); }
  bool hasStalePublish() {
    const uint64_t now = uint64_t(esp_timer_get_time() / 1000);
    bool stale = false;
    portENTER_CRITICAL(&publishAckLock);
    for (size_t i = 0; pending && i < PENDING_LIMIT; ++i) stale = stale || pending[i].state.stale(now);
    portEXIT_CRITICAL(&publishAckLock);
    return stale;
  }
  bool hasUncertainPublish() {
    bool uncertain = false;
    portENTER_CRITICAL(&publishAckLock);
    for (size_t i = 0; pending && i < PENDING_LIMIT; ++i)
      uncertain = uncertain || pending[i].state.uncertainSubmission;
    portEXIT_CRITICAL(&publishAckLock);
    return uncertain;
  }

  int send(const char *type, const char *requestId, const JsonDocument *reading, String &ack,
           uint32_t timeoutMs = TelemetryHealth::MQTT_LIVE_ACK_MS, SendTiming *timing = nullptr) {
    uint64_t started = uint64_t(esp_timer_get_time() / 1000);
    const uint32_t attempt = ++sendAttempt;
    Pending *entry = nullptr;
    bool reused = false;
    uint32_t submissionMs = 0;
    bool immediate = false;
    auto finish = [&](int code, SendStage stage) {
      if (timing) {
        timing->stage = stage;
        timing->elapsedMs = uint64_t(esp_timer_get_time() / 1000) - started;
        timing->reused = reused;
        timing->submissionMs = submissionMs;
        timing->immediate = immediate;
        timing->attempt = attempt;
        portENTER_CRITICAL(&publishAckLock);
        timing->sampleWaitMs = entry && entry->state.queued ? uint64_t(esp_timer_get_time() / 1000) - entry->state.queuedAt : 0;
        timing->late = timing->sampleWaitMs >= TelemetryHealth::MQTT_LIVE_ACK_MS;
        timing->brokerAckMs = entry && entry->state.brokerAck
          ? int32_t(entry->state.brokerAckAt - entry->state.queuedAt) : -1;
        portEXIT_CRITICAL(&publishAckLock);
      }
      return code;
    };
    if (!pending || !requestId || !type || strlen(requestId) > 64 || strlen(type) >= 8)
      return finish(-5, SendStage::Encode);
    JsonDocument message;
    message["type"] = type;
    message["requestId"] = requestId;
    if (reading) message["reading"] = reading->as<JsonVariantConst>();
    String payload;
    size_t size = measureJson(message);
    if (message.overflowed() || size > 2048 || serializeJson(message, payload) != size)
      return finish(-5, SendStage::Encode);
    // Link metadata (IP/RSSI/uptime) may change on a retry of the same measurement.
    JsonDocument identity;
    if (reading) {
      identity["sensorOk"] = (*reading)["sensorOk"];
      identity["temperatureC"] = (*reading)["temperatureC"];
      identity["sampledAt"] = (*reading)["sampledAt"];
      identity["bootId"] = (*reading)["bootId"];
      identity["sampleSequence"] = (*reading)["sampleSequence"];
    }
    String immutable;
    const size_t identitySize = measureJson(identity);
    if (identity.overflowed() || serializeJson(identity, immutable) != identitySize)
      return finish(-5, SendStage::Encode);
    uint64_t hash = 14695981039346656037ULL;
    for (size_t i = 0; i < immutable.length(); ++i) hash = (hash ^ uint8_t(immutable[i])) * 1099511628211ULL;
    const int64_t sampledAt = reading ? (*reading)["sampledAt"].as<int64_t>() : 0;
    bool shouldEnqueue = false, mismatch = false, matching = false;
    portENTER_CRITICAL(&publishAckLock);
    for (size_t i = 0; i < PENDING_LIMIT; ++i) {
      if (pending[i].state.queued && !strcmp(pending[i].requestId, requestId) && !strcmp(pending[i].type, type)) {
        entry = &pending[i];
        break;
      }
    }
    if (entry) {
      matching = true;
      mismatch = entry->payloadHash != hash;
      shouldEnqueue = !mismatch && entry->state.retryable(started);
      reused = !shouldEnqueue;
    } else {
      for (size_t i = 0; i < PENDING_LIMIT; ++i) {
        if (pending[i].state.reclaimable(started) && (!entry || !pending[i].state.queued ||
            pending[i].state.queuedAt < entry->state.queuedAt)) entry = &pending[i];
        if (entry && !entry->state.queued) break;
      }
      shouldEnqueue = entry != nullptr;
    }
    portEXIT_CRITICAL(&publishAckLock);
    if (mismatch) return finish(-4, SendStage::Encode);
    if (!entry) return finish(-2, SendStage::TrackingFull);
    if (shouldEnqueue) {
      portENTER_CRITICAL(&publishAckLock);
      // Recheck under the same lock as the reset: a late ACK may have arrived
      // since selecting this slot. Reuse it instead of erasing it.
      if (matching && !entry->state.retryable(uint64_t(esp_timer_get_time() / 1000))) {
        shouldEnqueue = false;
        reused = true;
      }
      const bool canEnqueue = ready();
      if (shouldEnqueue && canEnqueue) {
        entry->packetId = -1;
        entry->response[0] = 0;
        strlcpy(entry->requestId, requestId, sizeof(entry->requestId));
        strlcpy(entry->type, type, sizeof(entry->type));
        entry->payloadHash = hash;
        entry->sampledAt = sampledAt;
        entry->state.enqueued(uint64_t(esp_timer_get_time() / 1000));
        for (auto &ack : publishAcks) ack.id = -1;
      }
      portEXIT_CRITICAL(&publishAckLock);
      if (shouldEnqueue && !canEnqueue) return finish(-1, SendStage::NotReady);
    }
    if (shouldEnqueue) {
      // The dedicated owner may block on the SDK mutex; the telemetry loop
      // has a separate deadline. Send latency-sensitive requests now instead
      // of waiting for the SDK outbox poll. Preserve ambiguous QoS1 submissions.
      immediate = strcmp(type, "history") != 0;
      const uint64_t submitAt = uint64_t(esp_timer_get_time() / 1000);
      int packetId = immediate
        ? esp_mqtt_client_publish(client, outputTopic.c_str(), payload.c_str(), payload.length(), 1, 0)
        : esp_mqtt_client_enqueue(client, outputTopic.c_str(), payload.c_str(), payload.length(), 1, 0, true);
      submissionMs = uint64_t(esp_timer_get_time() / 1000) - submitAt;
      portENTER_CRITICAL(&publishAckLock);
      entry->packetId = packetId;
      entry->state.submissionResult(packetId, immediate);
      if (packetId >= 0) {
        for (auto &ack : publishAcks)
          if (ack.id == packetId && ack.at >= entry->state.queuedAt) entry->state.brokerAccepted(ack.at);
      }
      portEXIT_CRITICAL(&publishAckLock);
      if (packetId < 0) return finish(-2, immediate && packetId == -1 ? SendStage::Publish : SendStage::Enqueue);
    }
    const bool live = !strcmp(type, "live");
    uint64_t queuedAt;
    portENTER_CRITICAL(&publishAckLock); queuedAt = entry->state.queuedAt; portEXIT_CRITICAL(&publishAckLock);
    const uint64_t hardDeadline = queuedAt + TelemetryHealth::MQTT_FINAL_ACK_MS;
    const uint64_t until = live && hardDeadline < started + timeoutMs ? hardDeadline : started + timeoutMs;
    while (true) {
      char response[768]{};
      portENTER_CRITICAL(&publishAckLock);
      if (entry->state.applicationAck) memcpy(response, entry->response, sizeof(response));
      portEXIT_CRITICAL(&publishAckLock);
      if (!response[0]) {
        const uint64_t now = uint64_t(esp_timer_get_time() / 1000);
        if (now >= until || failed.load()) break;
        const uint64_t remaining = until - now;
        vTaskDelay(pdMS_TO_TICKS(remaining < 20 ? remaining : 20) + 1);
        continue;
      }
      JsonDocument result;
      if (deserializeJson(result, response) || strcmp(result["requestId"] | "", requestId))
        return finish(-4, SendStage::ApplicationAck);
      ack = "";
      if (result["code"] == 400) serializeJson(result, ack);
      else serializeJson(result["measurement"], ack);
      return finish(result["code"] | -4, SendStage::ApplicationAck);
    }
    if (live && !failed.load() && uint64_t(esp_timer_get_time() / 1000) < hardDeadline)
      return finish(-6, SendStage::Pending);
    return finish(-2, failed.load() ? SendStage::Disconnected : SendStage::Timeout);
  }
};
}
