#pragma once
#include <atomic>
#include "TelemetryMqtt.h"

namespace TelemetryMqtt {
// One task owns every SDK call, including enqueue and destroy. The telemetry
// worker only exchanges bounded POD messages; an SDK mutex cannot block HTTP.
class WorkerSession {
  enum class Mail : uint8_t { Idle, Preparing, Queued, Working, Done };
  struct Request {
    uint32_t epoch = 0, timeout = 0;
    uint64_t deadline = 0, queuedAt = 0, fingerprint = 0;
    char type[8]{}, id[65]{}, reading[1025]{}, response[768]{};
    bool hasReading = false;
    int code = -1;
    SendTiming timing{};
  };
  struct Desired {
    Config config{};
    char device[37]{}, interface[16]{};
    uint32_t epoch = 0;
    bool running = false;
  } desired;
  struct State {
    uint32_t epoch = 0, generation = 0, stackFree = 0;
    uint64_t brokerProof = 0, progressAt = 0;
    bool running = false, ready = false, failed = false, stale = false, uncertain = false;
    const char *failure = "mqtt_timeout";
  } state;
  portMUX_TYPE lock = portMUX_INITIALIZER_UNLOCKED;
  std::atomic<Mail> mail{Mail::Idle};
  Request *request = nullptr;
  TaskHandle_t task = nullptr;

  static uint64_t nowMs() { return uint64_t(esp_timer_get_time() / 1000); }
  static bool fingerprint(const JsonDocument *reading, uint64_t &hash) {
    JsonDocument identity;
    if (reading) {
      identity["sensorOk"] = (*reading)["sensorOk"]; identity["temperatureC"] = (*reading)["temperatureC"];
      identity["sampledAt"] = (*reading)["sampledAt"]; identity["bootId"] = (*reading)["bootId"];
      identity["sampleSequence"] = (*reading)["sampleSequence"];
    }
    String value;
    if (identity.overflowed() || serializeJson(identity, value) != measureJson(identity)) return false;
    hash = 14695981039346656037ULL;
    for (size_t i = 0; i < value.length(); ++i) hash = (hash ^ uint8_t(value[i])) * 1099511628211ULL;
    return true;
  }
  Desired wanted() { portENTER_CRITICAL(&lock); auto value = desired; portEXIT_CRITICAL(&lock); return value; }
  State observed() { portENTER_CRITICAL(&lock); auto value = state; portEXIT_CRITICAL(&lock); return value; }
  bool ensureTask() {
    if (task) return true;
    if (!request) request = new (std::nothrow) Request;
    portENTER_CRITICAL(&lock); state.progressAt = nowMs(); portEXIT_CRITICAL(&lock);
    if (!request || xTaskCreate(run, "mqtt-owner", 8192, this, 1, &task) != pdPASS) {
      task = nullptr;
      portENTER_CRITICAL(&lock); state.failed = true; state.failure = "mqtt_memory"; portEXIT_CRITICAL(&lock);
      return false;
    }
    return true;
  }
  void publish(Session &session, uint32_t epoch, bool running) {
    State next;
    next.epoch = epoch; next.running = running; next.progressAt = nowMs();
    next.stackFree = uxTaskGetStackHighWaterMark(nullptr);
    next.ready = running && session.ready(); next.failed = session.connectionFailed();
    next.failure = session.failureCode(); next.generation = session.subscriptionGeneration();
    next.brokerProof = session.lastBrokerAckAt();
    next.stale = session.hasStalePublish(); next.uncertain = session.hasUncertainPublish();
    portENTER_CRITICAL(&lock); state = next; portEXIT_CRITICAL(&lock);
  }
  static void run(void *context) { static_cast<WorkerSession *>(context)->work(); }
  void work() {
    Session session;
    uint32_t applied = 0;
    bool running = false;
    for (;;) {
      auto target = wanted();
      if (applied != target.epoch) {
        // Keep the retiring generation visible until destruction has completed.
        // ready() also compares desired epoch, suppressing late old callbacks.
        portENTER_CRITICAL(&lock); state.progressAt = nowMs(); portEXIT_CRITICAL(&lock);
        session.stop(); running = false;
        target = wanted(); // Coalesce edits received during a slow destroy.
        if (target.running)
          running = session.start(target.config, target.device, target.interface[0] ? target.interface : nullptr);
        applied = target.epoch;
      }
      publish(session, applied, running);
      if (mail.load(std::memory_order_acquire) == Mail::Queued) {
        mail.store(Mail::Working, std::memory_order_release);
        request->code = -1; request->timing = {}; request->response[0] = 0;
        target = wanted();
        if (request->epoch == applied && target.epoch == applied && running && target.running) {
          JsonDocument reading;
          const bool decoded = !request->hasReading || !deserializeJson(reading, request->reading);
          const auto requestAt = nowMs();
          if (decoded && requestAt < request->deadline) {
            const auto remaining = uint32_t(request->deadline - requestAt);
            String response;
            portENTER_CRITICAL(&lock); state.progressAt = nowMs(); portEXIT_CRITICAL(&lock);
            request->code = session.send(request->type, request->id, request->hasReading ? &reading : nullptr,
              response, remaining, &request->timing);
            if (response.length() < sizeof(request->response)) strlcpy(request->response, response.c_str(), sizeof(request->response));
            else { request->code = -4; request->timing.stage = SendStage::Encode; }
          } else if (!decoded) { request->code = -5; request->timing.stage = SendStage::Encode; }
          else { request->code = -6; request->timing.stage = SendStage::Pending; }
        }
        target = wanted();
        if (target.epoch != request->epoch) {
          request->code = -1; request->response[0] = 0; request->timing.stage = SendStage::NotReady;
        }
        publish(session, applied, running);
        mail.store(Mail::Done, std::memory_order_release);
      }
      vTaskDelay(pdMS_TO_TICKS(10) + 1);
    }
  }
public:
  WorkerSession() = default;
  WorkerSession(const WorkerSession &) = delete;
  WorkerSession &operator=(const WorkerSession &) = delete;
  // Lifetime is the permanent telemetry worker. Never delete a live owner task.
  bool start(const Config &config, const char *device, const char *interface = nullptr) {
    if (!ensureTask()) return false;
    portENTER_CRITICAL(&lock);
    desired.config = config; strlcpy(desired.device, device, sizeof(desired.device));
    strlcpy(desired.interface, interface ? interface : "", sizeof(desired.interface));
    desired.running = true; ++desired.epoch;
    portEXIT_CRITICAL(&lock);
    return true;
  }
  void stop() {
    portENTER_CRITICAL(&lock);
    if (desired.running) { desired.running = false; ++desired.epoch; }
    portEXIT_CRITICAL(&lock);
  }
  bool idle() { auto target = wanted(); auto current = observed(); return !target.running && !current.running && current.epoch == target.epoch; }
  bool running() { return wanted().running; }
  bool startFailed() {
    auto target = wanted(); auto current = observed();
    return target.running && current.epoch == target.epoch && !current.running;
  }
  uint32_t stackFree() { return observed().stackFree; }
  bool stalled() { return task && TelemetryHealth::workerStalled(nowMs(), observed().progressAt, true); }
  bool lifecyclePending() { return observed().epoch != wanted().epoch; }
  bool ready() { auto target = wanted(); auto current = observed(); return target.running && current.epoch == target.epoch && current.ready; }
  bool connectionFailed() { auto current = observed(); return current.epoch == wanted().epoch && current.failed; }
  const char *failureCode() { auto current = observed(); return current.epoch == wanted().epoch ? current.failure : "mqtt_timeout"; }
  uint32_t subscriptionGeneration() { return observed().generation; }
  uint64_t lastBrokerAckAt() { auto current = observed(); return current.epoch == wanted().epoch ? current.brokerProof : 0; }
  bool hasStalePublish() { auto current = observed(); return current.epoch == wanted().epoch && current.stale; }
  bool hasUncertainPublish() { auto current = observed(); return current.epoch == wanted().epoch && current.uncertain; }

  int send(const char *type, const char *id, const JsonDocument *reading, String &response,
           uint32_t timeout = TelemetryHealth::MQTT_LIVE_ACK_MS, SendTiming *timing = nullptr) {
    const auto started = nowMs();
    auto pendingResult = [&](bool reused) {
      if (timing) { *timing = {}; timing->stage = SendStage::Pending; timing->reused = reused;
        timing->elapsedMs = nowMs() - started; timing->sampleWaitMs = request ? nowMs() - request->queuedAt : 0; }
      return -6;
    };
    auto encodeFailure = [&]() { if (timing) { *timing = {}; timing->stage = SendStage::Encode; } return -5; };
    if (!request || !type || !id || strlen(type) >= sizeof(request->type) || strlen(id) >= sizeof(request->id)) return encodeFailure();
    uint64_t identity = 0;
    if (!fingerprint(reading, identity)) return encodeFailure();
    auto status = mail.load(std::memory_order_acquire);
    if (status != Mail::Idle && !strcmp(request->id, id) && !strcmp(request->type, type) && request->fingerprint != identity) {
      if (timing) { *timing = {}; timing->stage = SendStage::Encode; }
      return -4;
    }
    if (status == Mail::Done) {
      const bool matching = request->epoch == wanted().epoch && !strcmp(request->id, id) && !strcmp(request->type, type);
      if (matching) {
        const int code = request->code;
        response = request->response; if (timing) *timing = request->timing;
        mail.store(Mail::Idle, std::memory_order_release);
        return code;
      }
      mail.store(Mail::Idle, std::memory_order_release); status = Mail::Idle;
    }
    if (status != Mail::Idle) return pendingResult(true);
    if (!ready()) { if (timing) { *timing = {}; timing->stage = SendStage::NotReady; } return -1; }
    mail.store(Mail::Preparing, std::memory_order_release);
    request->epoch = wanted().epoch; request->timeout = timeout; request->deadline = started + timeout;
    request->queuedAt = started; request->hasReading = reading != nullptr;
    request->fingerprint = identity;
    strlcpy(request->type, type, sizeof(request->type)); strlcpy(request->id, id, sizeof(request->id));
    if (reading && (reading->overflowed() || measureJson(*reading) >= sizeof(request->reading) ||
        serializeJson(*reading, request->reading, sizeof(request->reading)) != measureJson(*reading))) {
      mail.store(Mail::Idle, std::memory_order_release); return encodeFailure();
    }
    mail.store(Mail::Queued, std::memory_order_release);
    while (nowMs() - started < timeout) {
      if (mail.load(std::memory_order_acquire) == Mail::Done) {
        const int code = request->code;
        response = request->response; if (timing) *timing = request->timing;
        mail.store(Mail::Idle, std::memory_order_release);
        return code;
      }
      vTaskDelay(pdMS_TO_TICKS(10) + 1);
    }
    return pendingResult(false);
  }
};
}
