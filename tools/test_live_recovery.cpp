#include "../ESP32_OLED_Test/TelemetryHealth.h"
using namespace TelemetryHealth;

constexpr bool associatedOutageBudget() {
  MqttRecovery r;
  r.begin(1); r.linkReady(1); r.fallback = true;
  r.httpWireFailed(); r.httpWireFailed();
  if (r.retryAssociatedLink(90000)) return false; // no prior successful sample
  r.liveAck(91000,1,400,true);
  if (r.retryAssociatedLink(150999) || !r.retryAssociatedLink(151000)) return false;
  r.apiResponded(151000); // even an HTTP error proves reachability
  r.httpWireFailed();
  if (r.retryAssociatedLink(211000)) return false;
  r.httpWireFailed(); r.mqttResponded(211000);
  if (r.retryAssociatedLink(270999) || !r.retryAssociatedLink(271000)) return false;
  r.wifiReconnected(271000); r.linkReady(273000);
  r.httpWireFailed(); r.httpWireFailed();
  if (r.retryAssociatedLink(900000)) return false;
  r.liveAck(901000,2,300,true);
  return r.retryAssociatedLink(961000);
}
static_assert(associatedOutageBudget(), "Stale STA needs two wire failures, 60s silence and one attempt per outage");

constexpr bool finalPubackDeadlineRetiresStalledSession() {
  PendingPublish pending;
  pending.enqueued(100);
  return !pending.stale(100 + MQTT_FINAL_ACK_MS - 1) &&
    pending.stale(100 + MQTT_FINAL_ACK_MS);
}
static_assert(finalPubackDeadlineRetiresStalledSession(),
  "A publish past its final PUBACK deadline must not occupy the session for another 50 seconds");

constexpr bool applicationResponseCannotLeakProtocolOutbox() {
  PendingPublish pending;
  pending.enqueued(100);
  pending.applicationAccepted(200);
  if (!pending.applicationAck || pending.code != 200 || pending.disposable() ||
      pending.reclaimable(60100) || !pending.stale(10100)) return false;
  pending.brokerAccepted(10101);
  return !pending.stale(60100) && pending.disposable();
}
static_assert(applicationResponseCannotLeakProtocolOutbox(),
  "Preserve application success but retain SDK tracking until PUBACK or session recreation");

constexpr bool capturedStaleSampleDoesNotBlockNewestReading() {
  // Seq1074 waited 11.134 s for MQTT, then occupied HTTP retries until age
  // 27.587 s. A newer real sensor reading was already waiting in the queue.
  return !supersedeLive(5118, true) && supersedeLive(11134, true) &&
    liveRetryDelay(9421, 4000, true) == 579 &&
    liveRetryDelay(11134, 2000, true) == 0 &&
    supersedeLive(27587, true);
}
static_assert(capturedStaleSampleDoesNotBlockNewestReading(),
  "A stale pending sample must yield to a newer real reading before another HTTP retry");

constexpr bool sensorPauseDoesNotCauseRetrySpinOrInventMeasurements() {
  return !supersedeLive(11134, false) && !supersedeLive(24999, false) &&
    supersedeLive(25000, false) && liveRetryDelay(11134, 8000, false) == 8000 &&
    liveRetryDelay(9000, 500, true) == 500;
}
static_assert(sensorPauseDoesNotCauseRetrySpinOrInventMeasurements(),
  "Without a newer sensor reading retain the hard deadline and backoff; never busy-loop");

constexpr bool pubackRecreationIsRateLimitedAndApplicationFailuresRemainReachable() {
  MqttRecovery recovery;
  recovery.begin(0);
  recovery.clientRestarted(10000);
  PendingPublish pending;
  pending.enqueued(100);
  if (!pending.stale(10100) || recovery.nextClientRestart != 15000) return false;
  pending.brokerAccepted(10200);
  pending.applicationAccepted(503);
  return !pending.stale(60100) && !PendingPublish{}.stale(1);
}
static_assert(pubackRecreationIsRateLimitedAndApplicationFailuresRemainReachable(),
  "Respect recreation cooldown and distinguish a backend error response from an absent broker ACK");

constexpr bool bootRecoveryAndTrust() {
  MqttRecovery r;
  r.begin(1000); r.observeClient(1000, false);
  r.linkReady(5500); r.observeClient(5500, false);
  if (r.canUseFallback(5500, true, false) || r.canUseFallback(9499, true, false)) return false;
  if (!r.canUseFallback(9500, true, false) || r.canUseFallback(9500, true, true)) return false;
  r.httpResult(20000, 0, -1); r.httpResult(21000, 0, -2);
  if (!r.linkSilent(21000)) return false;
  r.httpResult(22000, 200, -2);
  if (r.httpWireFailures || r.linkSilent(50000)) return false;
  r.mqttResult(30000, 200);
  r.mqttResult(31000, 503); r.mqttResult(34000, 503);
  return r.canUseFallback(35000, true, false) && r.lastMqttResponse == 34000;
}
static_assert(bootRecoveryAndTrust(), "Start fallback clock after IP, separate 503 and raw HTTPS evidence");
static_assert(validEpoch(1704067200000LL) && !validEpoch(4102444800000LL) && !validEpoch(-1), "Clock bounds");
static_assert(dateKey(2026,12,31,23,59,59)<dateKey(2027,1,1,0,0,0), "Certificate date ordering");

static_assert(allowExclusiveTrial(200,true,3,3) && !allowExclusiveTrial(200,true,3,4)
  && !allowExclusiveTrial(200,false,3,3) && !allowExclusiveTrial(503,true,3,3));
static_assert(retryWindow(99,100,false,false) && !retryWindow(100,100,false,false)
  && !retryWindow(99,100,true,false) && !retryWindow(99,100,false,true));
static_assert(allowHistory(1000,4000,800,false,false,false,true)
  && !allowHistory(1000,3500,800,false,false,false,true)
  && !allowHistory(1000,4000,800,false,true,false,true)
  && !allowHistory(1000,4000,800,true,false,false,true)
  && !allowHistory(1000,4000,800,false,false,true,true)
  && !allowHistory(6000,9000,800,false,false,false,true));
