// Compile-time tests run against the same policy header as the ESP32 firmware.
// No Arduino mocks, copied policy, hardware or host C++ runtime required.
#include <initializer_list>
#include "../ESP32_OLED_Test/TelemetryHealth.h"
using namespace TelemetryHealth;

constexpr bool thresholdAndCooldown() {
  Recovery r;
  r.response(1000, -1, true);
  r.response(2000, -1, true);
  if (r.poll(61000, true, true)) return false; // two failures are insufficient
  r.response(61000, -1, true);
  if (!r.poll(61000, true, true)) return false;
  r.response(62000, -1, true); r.response(63000, -1, true); r.response(64000, -1, true);
  if (r.poll(180999, true, true) || !r.poll(181000, true, true)) return false;
  return r.cooldown == 240000 && r.failures == 0;
}
constexpr bool responsesAndSetup() {
  for (int code : {200, 400, 401, 403, 409, 500, 503}) {
    Recovery r;
    r.response(0, -1, true); r.response(1, -2, true); r.response(2, -3, true);
    r.response(60000, code, false);
    if (r.poll(60000, true, true) || r.failures) return false;
  }
  Recovery r;
  for (unsigned i = 0; i < 100; ++i) r.response(i * 1000, -5, false);
  if (r.poll(100000, true, true)) return false; // memory/ACK errors aren't network errors
  r.response(0, -1, true); r.response(1, -1, true); r.response(2, -1, true);
  if (r.poll(60000, false, true) || r.poll(60001, true, true)) return false;
  return r.failures == 0;
}
constexpr bool disconnectAndRecovery() {
  Recovery r;
  if (r.poll(1000, true, false) || r.poll(60999, true, false)) return false;
  if (!r.poll(61000, true, false)) return false;
  if (r.poll(180999, true, false) || !r.poll(181000, true, false)) return false;
  r.response(182000, 200, false);
  if (r.cooldown != RECONNECT_MIN_MS || r.poll(200000, true, true)) return false;
  return !r.poll(300000, false, false) && !r.poll(400000, true, false);
}
constexpr bool prolongedOutage() {
  Recovery r; uint64_t previous = 0; unsigned recoveries = 0;
  for (uint64_t t = 0; t < 7ULL * 86400000; t += 10000) {
    r.response(t, -1, true);
    if (r.poll(t, true, true)) {
      if (recoveries && t - previous < RECONNECT_MIN_MS) return false;
      previous = t; ++recoveries;
      if (r.cooldown > RECONNECT_MAX_MS) return false;
    }
  }
  return recoveries > 100 && recoveries < 1020 && r.cooldown == RECONNECT_MAX_MS;
}
constexpr bool longUptime() {
  constexpr uint64_t day = 86400000ULL;
  // Cross 32-bit millis wrap, then repeat at one year of continuous uptime.
  for (uint64_t base : {uint64_t(UINT32_MAX) - 30000, 365 * day}) {
    Recovery r;
    r.response(base, -1, true); r.response(base + 10000, -1, true); r.response(base + 20000, -1, true);
    if (r.poll(base + 59999, true, true) || !r.poll(base + 60000, true, true)) return false;
    if (workerStalled(base + 119999, base, true) || !workerStalled(base + 120000, base, true)) return false;
    if (display(base + 60000, true, true, true, true, true, base, 0) != Display::Offline) return false;
  }
  Recovery r; r.failures = UINT32_MAX;
  r.response(1, -1, true);
  return r.failures == UINT32_MAX;
}
constexpr bool displayStates() {
  return display(1, false, true, true, true, false, 0, 0) == Display::WorkerStopped
    && display(1, true, true, false, true, false, 0, 0) == Display::Setup
    && display(1, true, false, true, true, false, 0, 0) == Display::Unconfigured
    && display(1, true, true, true, false, false, 0, 100) == Display::Recovering
    && display(100, true, true, true, false, false, 0, 100) == Display::Offline
    && display(59999, true, true, true, true, false, 0, 0) == Display::Waiting
    && display(60000, true, true, true, true, false, 0, 0) == Display::Offline
    && display(109999, true, true, true, true, true, 100000, 0) == Display::Fresh
    && display(110000, true, true, true, true, true, 100000, 0) == Display::Delayed
    && display(160000, true, true, true, true, true, 100000, 0) == Display::Offline
    && !workerStalled(999999, 0, false);
}
static_assert(thresholdAndCooldown(), "Recovery threshold/cooldown");
static_assert(responsesAndSetup(), "HTTP errors and setup must not reset Wi-Fi");
static_assert(disconnectAndRecovery(), "Disconnected Wi-Fi and healthy response");
static_assert(prolongedOutage(), "Seven-day failure simulation must remain rate limited");
static_assert(longUptime(), "49.7-day rollover, one year uptime and counter saturation");
static_assert(displayStates(), "OLED reflects accepted telemetry, not Wi-Fi association");

constexpr bool mqttRecoveryThresholds() {
  MqttRecovery r;
  r.begin(0); r.observeClient(0, false);
  if (r.shouldRestartClient(4999) || !r.shouldRestartClient(5000)) return false;
  r.clientRestarted(5000);
  if (r.nextClientRestart != 10000 || r.clientDelay != 10000) return false;
  if (r.canUseFallback(3999, true, false) || !r.canUseFallback(4000, true, false) ||
      r.canUseFallback(10000, false, false) || r.canUseFallback(10000, true, true)) return false;
  for (uint64_t now : {10000ULL, 20000ULL, 30000ULL, 40000ULL}) {
    if (r.shouldRestartClient(now - 1) || !r.shouldRestartClient(now)) return false;
    r.clientRestarted(now);
  }
  if (r.nextClientRestart != 50000 || r.clientDelay != 10000) return false;
  r.liveAck(50000, 1, 50, true); r.observeClient(50000, true);
  r.mqttFailed(51000, true); r.mqttFailed(52000, true);
  if (r.shouldRestartClient(52000)) return false;
  r.mqttFailed(53000, true);
  return r.shouldRestartClient(53000);
}

constexpr bool freshAckAndTransportEvidenceAreDistinct() {
  MqttRecovery r;
  r.begin(0);
  r.httpWireFailed();
  if (r.linkSilent(12000)) return false;
  r.httpWireFailed();
  if (r.linkSilent(11999) || !r.linkSilent(12000)) return false;
  r.mqttResponded(12001); // Callback proof may be newer than the loop timestamp.
  if (r.linkSilent(12000) || r.linkSilent(24000)) return false;
  r.apiResponded(24001);
  if (r.linkSilent(36001)) return false;
  r.httpWireFailed(); r.httpWireFailed();
  r.linkReady(36001);
  if (r.linkSilent(48001)) return false;
  r.liveAck(50000, 1, FRESH_SAMPLE_MS, false);
  if (r.lastDelivery) return false;
  r.liveAck(55000, 2, 500, false);
  return r.lastDelivery == 55000;
}

constexpr bool mqttReturnAfterLostAck() {
  MqttReturn r;
  if (r.shouldTrial(true,5) || r.probeResult(503,true,5,5) ||
      r.probeResult(200,true,4,5) || r.probeResult(200,false,5,5)) return false;
  if (!r.probeResult(200,true,5,5) || !r.shouldTrial(true,5) ||
      r.shouldTrial(false,5) || r.shouldTrial(true,6)) return false;
  r.trialFailed();
  return !r.shouldTrial(true,5);
}

static_assert(mqttRecoveryThresholds(), "MQTT recreation and safe fallback thresholds");
static_assert(freshAckAndTransportEvidenceAreDistinct(), "Reconnect active STA only after two HTTP failures and both paths silent");
static_assert(mqttReturnAfterLostAck(), "Exclusive MQTT trial requires a probe on the current subscription");

constexpr bool fallbackStartsAtFirstMissedLiveDeadline() {
  MqttRecovery r;
  r.begin(0);
  r.observeClient(10, true);
  r.interruptMqtt(5000);
  r.interruptMqtt(8999);
  if (r.canUseFallback(8999, true, false) || !r.canUseFallback(9000, true, false)) return false;
  r.fallback = true;
  r.mqttApplicationResponded(9100);
  return r.canUseFallback(9100, true, false) && !r.canUseFallback(9100, false, false);
}
static_assert(fallbackStartsAtFirstMissedLiveDeadline(), "The first 4 s ACK deadline allows LAN HTTP, and a probe cannot switch it back");

constexpr bool pendingPublishAndLateAcks() {
  PendingPublish p;
  if (!p.disposable()) return false;
  p.enqueued(100);
  if (p.retryable(4100) || p.disposable()) return false;
  // A timeout and a later call must leave the unacknowledged publish queued.
  if (p.retryable(1200000)) return false;
  p.brokerAccepted(4500);
  if (!p.retryable(10100) || p.disposable()) return false;
  // A late application ACK is reused, even after the original 4 s wait expired.
  p.applicationAccepted(200);
  if (p.retryable(10000) || !p.disposable()) return false;
  p.enqueued(20000);
  p.applicationAccepted(200); // Application response can arrive ahead of PUBACK.
  if (p.disposable() || p.retryable(25000)) return false;
  p.brokerAccepted(26000);
  if (!p.disposable() || p.retryable(26000)) return false;
  p.enqueued(30000);
  p.brokerAccepted(30100);
  p.applicationAccepted(503);
  if (p.retryable(31999) || !p.retryable(32000) || !p.retryable(40000)) return false;
  // Recreating the MQTT session discards its associated tracking state.
  p = {};
  return p.disposable() && !p.queued && MQTT_LIVE_ACK_MS < 5000;
}
static_assert(pendingPublishAndLateAcks(), "QoS retries and late ACKs do not duplicate queued publishes");

constexpr bool pubackRaceAndBoundedSlots() {
  PendingPublish p;
  p.enqueued(100);
  p.brokerAccepted(200);
  p.brokerAccepted(500);
  if (p.brokerAckAt != 200 || p.reclaimable(10099) || !p.reclaimable(10100)) return false;
  // Selection saw a retry, then a valid late ACK arrived before the slot reset.
  if (!p.retryable(10100) || !p.applicationAccepted(200) || p.retryable(10100)) return false;
  if (p.applicationAccepted(503) || p.code != 200 || !p.disposable()) return false;
  PendingPublish slots[4]{};
  for (auto &slot : slots) {
    slot.enqueued(100);
    slot.brokerAccepted(200);
    if (slot.reclaimable(10099) || !slot.reclaimable(10100)) return false;
  }
  p.enqueued(10000);
  if (p.reclaimable(1000000) || p.stale(19999) || !p.stale(20000)) return false;
  p.brokerAccepted(20000);
  return !p.stale(999999) && p.reclaimable(20000);
}

constexpr bool fragmentedMqttAck() {
  MqttAckFragments f;
  if (!f.accept(0, 100, 250, 1, true) || f.complete()) return false;
  if (!f.accept(100, 100, 250, 1, false) || f.complete()) return false;
  if (!f.accept(200, 50, 250, 1, false) || !f.complete()) return false;
  f.reset();
  if (f.accept(100, 150, 250, 1, false) || f.accept(0, 100, 768, 1, true) ||
      f.accept(0, 100, 250, 1, false)) return false;
  if (!f.accept(0, 100, 250, 1, true) || f.accept(101, 149, 250, 1, false)) return false;
  if (!f.accept(0, 100, 250, 1, true) || f.accept(100, 151, 250, 1, false)) return false;
  if (!f.accept(0, 100, 250, 1, true) || f.accept(100, 150, 250, 2, false)) return false;
  if (!f.accept(0, 100, 250, 1, true) || f.accept(100, 150, 251, 1, false)) return false;
  // A new first fragment replaces the old incomplete frame.
  if (!f.accept(0, 100, 250, 1, true) || !f.accept(0, 60, 60, 2, true) || !f.complete()) return false;
  f.reset();
  return !f.complete() && !f.accept(-1, -1, 60, 1, false);
}
static_assert(pubackRaceAndBoundedSlots(), "Late ACK wins at enqueue boundary and PUBACK slots remain reclaimable");
static_assert(fragmentedMqttAck(), "Fragmented ACKs are bounded, ordered and associated with the original frame");

constexpr bool directPublishFailureSafety() {
  PendingPublish p;
  p.enqueued(100);
  p.submissionResult(-1, true);
  if (!p.queued || !p.uncertainSubmission || p.reclaimable(100000) || p.retryable(100000)) return false;
  p.applicationAccepted(200); // Even an ACK arriving during publish cannot reveal the missing packet ID.
  if (!p.uncertainSubmission || p.reclaimable(100000)) return false;
  p = {}; // The worker recreates the SDK client before reusing the sample.
  p.enqueued(200);
  p.submissionResult(-2, true); // Outbox-full rejects the packet before a write.
  if (p.queued || p.uncertainSubmission || !p.disposable()) return false;
  p.enqueued(300);
  p.submissionResult(-1, false); // enqueue failure never attempts the socket write.
  if (p.queued || p.uncertainSubmission) return false;
  p.enqueued(400);
  p.submissionResult(42, true);
  p.brokerAccepted(410);
  p.applicationAccepted(200);
  return !p.uncertainSubmission && p.disposable() && !p.retryable(50000);
}
static_assert(directPublishFailureSafety(), "Ambiguous direct publish must reset the SDK outbox before retry");

constexpr bool lateAckAndReachableBroker() {
  PendingPublish p; p.enqueued(100);
  if (p.retryable(4100) || p.reclaimable(4100)) return false;
  p.brokerAccepted(4296); p.applicationAccepted(200);
  if (!p.disposable() || p.retryable(10100)) return false;
  MqttRecovery r; r.begin(0); r.mqttFailed(1000, false);
  if (r.shouldRestartClient(2000)) return false;
  // Broker PUBACK is enough to suppress a Wi-Fi reset while the API is down.
  r.mqttResponded(59000);
  if (r.shouldReconnectWifi(60000)) return false;
  r.mqttApplicationResponded(60000);
  return !r.mqttInterrupted && !r.missedAcks && MQTT_FINAL_ACK_MS > MQTT_LIVE_ACK_MS;
}
static_assert(lateAckAndReachableBroker(), "Late ACKs keep identity; a reachable broker must not trigger Wi-Fi recovery");

constexpr bool fallbackMustNotStarveBrokerDiscovery() {
  MqttRecovery r; r.begin(0); r.observeClient(0, false);
  if (!r.canDiscoverBroker(5000, true)) return false;
  r.fallback = true;
  if (!r.canDiscoverBroker(10000, true)) return false; // The old 60 s delivery gate lost this window.
  r.apiResponded(11000);
  if (r.canDiscoverBroker(11001, true)) return false; // Same IP is reachable: no need to scan.
  if (!r.canDiscoverBroker(11001, false)) return false; // API moved while HTTP remains healthy.
  return r.canDiscoverBroker(21000, true);
}
static_assert(fallbackMustNotStarveBrokerDiscovery(), "Fast fallback must preserve discovery when API or broker addresses move");

constexpr bool lateAckMustNotDelayNewestLive() {
  LivePriority p;
  // Regression: an 18-second-old HTTP ACK was followed by a five-second
  // report wait and a five-second MQTT destroy before the next fresh live.
  if (p.afterAck(10080,10285,18389,5000)!=10285 || !p.urgent(10286)) return false;
  p.attemptingNew();
  if (p.urgent(10287)) return false;
  if (p.afterAck(20000,20500,500,5000)!=25000 || p.urgent(20500)) return false;
  p.afterAck(30000,31000,10000,5000);
  return p.urgent(35999) && !p.urgent(36000); // A stalled sensor cannot starve maintenance forever.
}
static_assert(lateAckMustNotDelayNewestLive(), "A committed old sample must make room for fresh live immediately");

static_assert(!retryWindow(9999,9999,false,false) && !retryWindow(50,0,false,false),
              "An expired exclusive probe window must return to HTTPS");
constexpr bool invalidApplicationAckStillProvesHttpPath() {
  MqttRecovery r;r.begin(0);
  const int evidence=httpReachability(200,-4);
  if(evidence>0)r.apiResponded(60000);
  return evidence==200 && !r.pathSilent(60000) && r.lastDelivery==0 &&
    httpReachability(403,403)==403 && httpReachability(0,-1)==0 &&
    httpReachability(0,200)==200 && httpReachability(0,-4)==0;
}
static_assert(invalidApplicationAckStillProvesHttpPath(),"Keep HTTP status independent of delivery validation without marking a bad ACK delivered");
