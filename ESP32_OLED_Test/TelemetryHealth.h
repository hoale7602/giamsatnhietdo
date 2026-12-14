#pragma once
#include <stdint.h>

// Hardware-independent policy. Time is esp_timer's 64-bit monotonic milliseconds.
namespace TelemetryHealth {
constexpr uint64_t dateKey(int year, int month, int day, int hour, int minute, int second) {
  return ((((uint64_t(year)*100 + month)*100 + day)*100 + hour)*100 + minute)*100 + second;
}
constexpr bool validEpoch(int64_t ms) { return ms >= 1704067200000LL && ms < 4102444800000LL; }
constexpr uint64_t FAILURE_WINDOW_MS = 60000;
constexpr uint64_t RECONNECT_MIN_MS = 120000;
constexpr uint64_t RECONNECT_MAX_MS = 600000;
constexpr uint64_t WORKER_STALL_MS = 120000;
constexpr uint64_t MQTT_RECREATE_MS = 5000;
constexpr uint64_t MQTT_RECREATE_MAX_MS = 10000;
constexpr uint64_t HTTP_FALLBACK_MS = 4000;
constexpr uint64_t LINK_SILENCE_MS = 12000;
constexpr uint64_t MQTT_DISCOVERY_MS = 5000;
constexpr uint64_t STABLE_DELIVERY_MS = 30000;
constexpr uint64_t FRESH_SAMPLE_MS = 10000;
constexpr uint32_t MQTT_LIVE_ACK_MS = 4000;
// Crossing the latency target is not a failed delivery. Keep the same publish
// until its final deadline; a late application ACK still identifies this sample.
constexpr uint32_t MQTT_FINAL_ACK_MS = 10000;
constexpr uint64_t LIVE_RETRY_MAX_MS = 10000;
// The coordinator must retire a publish that exhausted its final ACK window,
// rather than continue using the same stalled TCP session for another 50 s.
constexpr uint64_t MQTT_PUBACK_STALE_MS = MQTT_FINAL_ACK_MS;
constexpr uint64_t LIVE_PENDING_HARD_LIMIT_MS = 25000;
constexpr bool supersedeLive(uint64_t sampleAge, bool newerAvailable) {
  return sampleAge >= LIVE_PENDING_HARD_LIMIT_MS ||
    (newerAvailable && sampleAge >= FRESH_SAMPLE_MS);
}
constexpr uint32_t liveRetryDelay(uint64_t sampleAge, uint32_t requested, bool newerAvailable) {
  if (!newerAvailable) return requested;
  if (sampleAge >= FRESH_SAMPLE_MS) return 0;
  const auto remaining = uint32_t(FRESH_SAMPLE_MS - sampleAge);
  return requested < remaining ? requested : remaining;
}
constexpr int httpReachability(int rawStatus, int deliveryCode) {
  const int status = rawStatus ? rawStatus : deliveryCode;
  return status >= 100 && status <= 599 ? status : 0;
}

struct LivePriority {
  uint64_t until = 0;
  constexpr uint64_t afterAck(uint64_t sentAt, uint64_t ackAt, uint64_t age, uint64_t interval) {
    // The old sample is committed. Take the queued newest measurement without
    // another report interval or a blocking MQTT cleanup in front of it.
    until = age >= FRESH_SAMPLE_MS ? ackAt + interval : 0;
    return until ? ackAt : sentAt + interval;
  }
  constexpr bool urgent(uint64_t now) const { return until && now < until; }
  constexpr void attemptingNew() { until = 0; }
};

enum class WifiAction { None, Reconnect, RestartDriver };
// A single worker executes these decisions. Link-up alone does not replenish
// the restart budget: require sustained, distinct and fresh application ACKs.
struct WifiRecovery {
  static constexpr uint64_t CONNECT_WAIT_MS = 8000, LINK_RETRY_MS = 2000;
  static constexpr uint64_t LINK_COOLDOWN_MS = 30000;
  bool outage = false, triedConnect = false;
  bool tested = false;
  uint8_t driverAttempts = 0, freshCount = 0;
  uint64_t nextConnect = 0, nextForcedReconnect = 0, lastTest = 0;
  uint64_t lastAutomaticAction = 0;
  uint64_t stableSince = 0, lastFresh = 0;
  uint32_t lastSequence = 0;

  constexpr void pause() { *this = {}; }
  constexpr void linkLost(uint64_t now) {
    if (!outage) nextConnect = now;
  }
  constexpr WifiAction poll(uint64_t now, bool allowed, bool ready, bool pathSilent) {
    if (!allowed) { pause(); return WifiAction::None; }
    if (ready && (!pathSilent || now < nextForcedReconnect)) return WifiAction::None;
    if (now < nextConnect) return WifiAction::None;
    if (!ready && triedConnect && !driverAttempts) return WifiAction::RestartDriver;
    return WifiAction::Reconnect;
  }
  // A decision may wait for MQTT to release the interface. Charge the budget
  // and start deadlines only after the driver operation has actually started.
  constexpr void actionStarted(uint64_t now, WifiAction action, bool diagnostic = false) {
    if (!outage) { outage = true; freshCount = 0; }
    // A USB test injects a fault; it must leave the automatic recovery budget intact.
    if (!diagnostic && action == WifiAction::RestartDriver) driverAttempts = 1;
    triedConnect = !diagnostic;
    nextConnect = now + CONNECT_WAIT_MS;
    if (!diagnostic) {
      lastAutomaticAction = now;
      nextForcedReconnect = now + LINK_COOLDOWN_MS;
    }
  }
  constexpr void connecting(uint64_t now) {
    if (nextConnect < now + CONNECT_WAIT_MS) nextConnect = now + CONNECT_WAIT_MS;
  }
  constexpr void actionFailed(uint64_t now) { nextConnect = now + LINK_RETRY_MS; }
  constexpr bool acceptTest(uint64_t now) {
    if (tested && now - lastTest < CONNECT_WAIT_MS) return false;
    tested = true; lastTest = now;
    if (!outage) { outage = true; freshCount = 0; }
    lastAutomaticAction = 0;
    triedConnect = false; nextConnect = now + CONNECT_WAIT_MS;
    return true;
  }
  constexpr void gotIp(uint64_t now) {
    // Give MQTT/HTTP time to prove delivery before another link intervention.
    triedConnect = false;
    nextConnect = now;
    if (nextForcedReconnect < now + LINK_SILENCE_MS) nextForcedReconnect = now + LINK_SILENCE_MS;
  }
  constexpr bool liveAck(uint64_t now, uint32_t sequence, uint64_t age) {
    if (age >= FRESH_SAMPLE_MS || (freshCount && sequence == lastSequence)) return false;
    if (!freshCount || now - lastFresh > FRESH_SAMPLE_MS) { stableSince = now; freshCount = 0; }
    lastFresh = now; lastSequence = sequence;
    if (freshCount < 3) ++freshCount;
    if (freshCount < 3 || now - stableSince < STABLE_DELIVERY_MS) return false;
    outage = triedConnect = false; driverAttempts = 0;
    lastAutomaticAction = 0;
    return true;
  }
  constexpr bool restartBoard(uint64_t now, bool available, bool ready, bool transitioning,
                              bool driverStopped, uint64_t lastProof) const {
    // Require a live ACK in this boot and a real Wi-Fi intervention after the
    // most recent response. With no IP, finish the bounded driver attempt first.
    return !ready && available && lastFresh && !transitioning && driverStopped &&
      now >= lastFresh + WORKER_STALL_MS && lastAutomaticAction > lastProof &&
      driverAttempts && now >= nextConnect;
  }
};

// A retry can reuse a queued publish until the broker has accepted it.
struct PendingPublish {
  bool queued = false, brokerAck = false, applicationAck = false, uncertainSubmission = false;
  int code = 0;
  uint64_t queuedAt = 0, brokerAckAt = 0;

  constexpr void enqueued(uint64_t now) {
    queued = true; brokerAck = applicationAck = uncertainSubmission = false;
    code = 0; queuedAt = now; brokerAckAt = 0;
  }
  constexpr void brokerAccepted(uint64_t now) {
    if (brokerAck) return;
    brokerAck = true; brokerAckAt = now;
  }
  constexpr bool applicationAccepted(int result) {
    if (applicationAck && code == 200) return false;
    applicationAck = true; code = result;
    return true;
  }
  constexpr void submissionResult(int packetId, bool immediate) {
    // publish() may retain QoS 1 in the SDK outbox even when the socket write fails.
    if (immediate && packetId == -1) uncertainSubmission = true;
    else if (packetId < 0) *this = {};
  }
  constexpr bool retryable(uint64_t now) const {
    if (!queued || !brokerAck || now < queuedAt) return false;
    // A definite transient refusal is safe to retry with the same sample ID.
    if (applicationAck) return code >= 500 && now - queuedAt >= 2000;
    return now - queuedAt >= MQTT_FINAL_ACK_MS;
  }
  constexpr bool disposable() const { return !queued || (brokerAck && applicationAck); }
  constexpr bool reclaimable(uint64_t now) const {
    return disposable() || (queued && brokerAck && now - queuedAt >= MQTT_FINAL_ACK_MS);
  }
  constexpr bool stale(uint64_t now) const {
    return queued && !brokerAck && now >= queuedAt &&
      now - queuedAt >= MQTT_PUBACK_STALE_MS;
  }
};

struct MqttAckFragments {
  uint16_t received = 0, expected = 0;
  int messageId = 0;
  constexpr void reset() { received = expected = 0; messageId = 0; }
  constexpr bool accept(int offset, int size, int total, int id, bool allowedTopic) {
    if (offset == 0) {
      reset();
      if (!allowedTopic || total <= 0 || total >= 768) return false;
      expected = total;
      messageId = id;
    }
    if (!expected || offset != received || id != messageId || total != expected ||
        size <= 0 || size > expected - received) {
      reset();
      return false;
    }
    received += size;
    return true;
  }
  constexpr bool complete() const { return expected && received == expected; }
};

struct Recovery {
  uint32_t failures = 0;
  uint64_t firstFailure = 0, lastRecovery = 0, cooldown = RECONNECT_MIN_MS;
  uint64_t disconnectedSince = 0;
  bool disconnected = false, recoveredBefore = false;

  constexpr void response(uint64_t now, int code, bool transportFailure) {
    if (code > 0) { // Even 400/403/500 proves the host is reachable.
      failures = 0;
      firstFailure = 0;
      if (code == 200) cooldown = RECONNECT_MIN_MS;
    } else if (transportFailure) {
      if (!failures) firstFailure = now;
      if (failures < UINT32_MAX) ++failures;
    }
  }
  constexpr bool poll(uint64_t now, bool allowed, bool connected) {
    if (!allowed) {
      failures = 0; firstFailure = 0; disconnected = false;
      return false;
    }
    if (connected) disconnected = false;
    else if (!disconnected) { disconnected = true; disconnectedSince = now; }
    bool stalled = connected
      ? failures >= 3 && now - firstFailure >= FAILURE_WINDOW_MS
      : now - disconnectedSince >= FAILURE_WINDOW_MS;
    if (!stalled || (recoveredBefore && now - lastRecovery < cooldown)) return false;
    if (recoveredBefore && cooldown < RECONNECT_MAX_MS) {
      cooldown *= 2;
      if (cooldown > RECONNECT_MAX_MS) cooldown = RECONNECT_MAX_MS;
    }
    recoveredBefore = true; lastRecovery = now;
    failures = 0; firstFailure = 0;
    if (!connected) disconnectedSince = now;
    return true;
  }
};

struct MqttRecovery {
  bool active = false, mqttInterrupted = false, clientUnavailable = false;
  bool fallback = false, wifiRetried = false;
  uint64_t lastDelivery = 0, lastApiResponse = 0, lastMqttResponse = 0;
  uint64_t mqttInterruptedAt = 0, clientUnavailableAt = 0;
  uint64_t nextClientRestart = 0, clientDelay = MQTT_RECREATE_MS;
  uint64_t lastWifiRetry = 0, wifiDelay = RECONNECT_MIN_MS;
  uint64_t stableSince = 0, lastSampleSequence = 0;
  uint64_t linkReadyAt = 0;
  uint8_t httpWireFailures = 0;
  uint8_t missedAcks = 0, freshAcks = 0;

  constexpr void begin(uint64_t now) {
    if (active) return;
    active = true;
    lastDelivery = lastApiResponse = lastMqttResponse = now;
  }
  constexpr void interruptMqtt(uint64_t now) {
    if (mqttInterrupted) return;
    mqttInterrupted = true;
    mqttInterruptedAt = now;
  }
  constexpr void observeClient(uint64_t now, bool ready) {
    if (ready) clientUnavailable = false;
    else if (!clientUnavailable) {
      clientUnavailable = true;
      clientUnavailableAt = now;
      interruptMqtt(now);
    }
  }
  constexpr void mqttFailed(uint64_t now, bool ackMissing) {
    interruptMqtt(now);
    if (ackMissing && missedAcks < 3) ++missedAcks;
    if (!ackMissing) missedAcks = 0;
  }
  constexpr bool shouldRestartClient(uint64_t now) const {
    return now >= nextClientRestart &&
      (missedAcks >= 3 || (clientUnavailable && now - clientUnavailableAt >= MQTT_RECREATE_MS));
  }
  constexpr void clientRestarted(uint64_t now) {
    clientUnavailable = true;
    clientUnavailableAt = now;
    missedAcks = 0;
    nextClientRestart = now + clientDelay;
    clientDelay = clientDelay < MQTT_RECREATE_MAX_MS ? clientDelay * 2 : MQTT_RECREATE_MAX_MS;
  }
  constexpr bool canUseFallback(uint64_t now, bool localApi, bool configurationError) const {
    return localApi && !configurationError && (fallback ||
      (mqttInterrupted && now - mqttInterruptedAt >= HTTP_FALLBACK_MS));
  }
  constexpr void apiResponded(uint64_t now) { lastApiResponse = now; httpWireFailures = 0; }
  constexpr void httpWireFailed() { if (httpWireFailures < 2) ++httpWireFailures; }
  constexpr void linkReady(uint64_t now) {
    linkReadyAt = now;
    httpWireFailures = 0;
    clientUnavailable = mqttInterrupted = false;
    missedAcks = 0;
  }
  constexpr void httpResult(uint64_t now, int raw, int code) {
    if (httpReachability(raw, code)) apiResponded(now);
    else if (code == -1 || code == -2 || code == -3) httpWireFailed();
  }
  constexpr uint64_t lastTransportProof() const {
    const auto lastResponse = lastApiResponse > lastMqttResponse ? lastApiResponse : lastMqttResponse;
    return lastDelivery > lastResponse ? lastDelivery : lastResponse;
  }
  constexpr bool transportSilent(uint64_t now) const {
    return httpWireFailures >= 2 && now >= LINK_SILENCE_MS &&
      lastTransportProof() <= now - LINK_SILENCE_MS;
  }
  constexpr bool linkSilent(uint64_t now) const {
    return transportSilent(now) && linkReadyAt <= now - LINK_SILENCE_MS;
  }
  constexpr bool canDiscoverBroker(uint64_t now, bool apiMatchesBroker) const {
    // A successful HTTP fallback on the same host means its IP is still valid.
    // An unreachable/moved API must not postpone discovery for a full outage window.
    return !fallback || !apiMatchesBroker || now - lastApiResponse >= HTTP_FALLBACK_MS;
  }
  constexpr void mqttResponded(uint64_t now) { lastMqttResponse = now; }
  constexpr void mqttApplicationResponded(uint64_t now) {
    mqttResponded(now); mqttInterrupted = false; missedAcks = 0;
  }
  constexpr void mqttResult(uint64_t now, int code) {
    if (code >= 500) {
      mqttResponded(now);
      interruptMqtt(now);
    } else if (code > 0) mqttApplicationResponded(now);
  }
  constexpr bool shouldReconnectWifi(uint64_t now) const {
    return pathSilent(now) &&
      (!wifiRetried || now - lastWifiRetry >= wifiDelay);
  }
  // A station can keep its IP and association while both TCP paths are blackholed.
  // Spend at most one reassociation per sustained outage. Any server response
  // (even an HTTP error or late PUBACK) postpones this intervention.
  constexpr bool retryAssociatedLink(uint64_t now) const {
    return fallback && freshAcks && lastDelivery > lastWifiRetry &&
      linkSilent(now) && shouldReconnectWifi(now);
  }
  constexpr bool pathSilent(uint64_t now) const {
    return now >= lastDelivery && now >= lastApiResponse && now >= lastMqttResponse &&
      now - lastDelivery >= FAILURE_WINDOW_MS && now - lastApiResponse >= FAILURE_WINDOW_MS &&
      now - lastMqttResponse >= FAILURE_WINDOW_MS;
  }
  constexpr void wifiReconnected(uint64_t now) {
    if (wifiRetried)
      wifiDelay = wifiDelay < RECONNECT_MAX_MS / 2 ? wifiDelay * 2 : RECONNECT_MAX_MS;
    wifiRetried = true;
    lastWifiRetry = now;
    clientUnavailable = false;
    missedAcks = 0;
  }
  constexpr bool liveAck(uint64_t now, uint32_t sequence, uint64_t sampleAge, bool viaMqtt) {
    if (viaMqtt) {
      mqttInterrupted = false;
      missedAcks = 0;
      clientDelay = MQTT_RECREATE_MS;
      nextClientRestart = 0;
    }
    if (sampleAge >= FRESH_SAMPLE_MS || (freshAcks && sequence == lastSampleSequence)) return false;
    if (!freshAcks || now - lastDelivery > FRESH_SAMPLE_MS) {
      stableSince = now;
      freshAcks = 0;
    }
    lastDelivery = now;
    lastSampleSequence = sequence;
    if (freshAcks < 3) ++freshAcks;
    if (freshAcks < 3 || now - stableSince < STABLE_DELIVERY_MS) return false;
    // Preserve the minimum interval from the most recent Wi-Fi intervention.
    wifiDelay = RECONNECT_MIN_MS;
    return true;
  }
};

// Only one TLS handshake fits reliably on this board. A successful probe on
// the same subscription permits one real trial. Only a fresh live ACK commits it.
constexpr bool allowExclusiveTrial(int code, bool ready, uint32_t before, uint32_t after) {
  return code == 200 && ready && before == after;
}
constexpr bool retryWindow(uint64_t now, uint64_t deadline, bool failed, bool stalled) {
  return deadline && now < deadline && !failed && !stalled;
}
constexpr bool allowHistory(uint64_t now, uint64_t nextLive, uint64_t lastSuccess, bool pending,
                            bool inTrial, bool switching, bool healthy) {
  return healthy && !pending && !inTrial && !switching && lastSuccess && now >= lastSuccess &&
         now - lastSuccess < 5000 && nextLive > now + 2500;
}
struct MqttReturn {
  bool trialReady = false;
  uint32_t generation = 0;
  constexpr bool shouldTrial(bool ready, uint32_t current) const {
    return trialReady && ready && generation == current;
  }
  constexpr bool probeResult(int code, bool ready, uint32_t before, uint32_t after) {
    generation = after;
    trialReady = allowExclusiveTrial(code, ready, before, after);
    return trialReady;
  }
  constexpr void trialFailed() { trialReady = false; }
};

constexpr bool workerStalled(uint64_t now, uint64_t heartbeat, bool running) {
  return running && now >= heartbeat && now - heartbeat >= WORKER_STALL_MS;
}
enum class Display { Unconfigured, Setup, Waiting, Fresh, Delayed, Offline, WorkerStopped, Recovering };
constexpr Display display(uint64_t now, bool running, bool configured, bool allowed,
                          bool connected, bool hasAck, uint64_t lastAck, uint64_t recoveringUntil,
                          uint64_t configuredAt = 0) {
  if (!running) return Display::WorkerStopped;
  if (!allowed) return Display::Setup;
  if (!configured) return Display::Unconfigured;
  if (now < recoveringUntil) return Display::Recovering;
  if (!connected) return Display::Offline;
  if (!hasAck) return now - configuredAt < FAILURE_WINDOW_MS ? Display::Waiting : Display::Offline;
  return now - lastAck < FRESH_SAMPLE_MS ? Display::Fresh : now - lastAck < 60000 ? Display::Delayed : Display::Offline;
}
}
