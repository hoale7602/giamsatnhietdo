#include "../ESP32_OLED_Test/TelemetryHealth.h"
using namespace TelemetryHealth;

constexpr WifiAction step(WifiRecovery &policy, uint64_t at, bool ready, bool silent = false) {
  const auto action = policy.poll(at, true, ready, silent);
  if (action != WifiAction::None) policy.actionStarted(at, action);
  return action;
}

constexpr bool linkRecoveryIsImmediateAndBounded() {
  WifiRecovery r;
  if (step(r, 1000, true) != WifiAction::None) return false;
  r.linkLost(2000);
  if (step(r, 2000, false) != WifiAction::Reconnect) return false;
  if (step(r, 9999, false) != WifiAction::None) return false;
  if (step(r, 10000, false) != WifiAction::RestartDriver) return false;
  for (uint64_t now = 18000; now < 7 * 86400000ULL; now += 8000)
    if (step(r, now, false) != WifiAction::Reconnect) return false;
  return r.driverAttempts == 1;
}
static_assert(linkRecoveryIsImmediateAndBounded(), "Reconnect starts immediately, with one driver restart after 8 s without IP");

constexpr bool linkAndBackendHealthStaySeparate() {
  WifiRecovery r;
  if (step(r, 20000, true) != WifiAction::None) return false;
  if (step(r, 21000, true, true) != WifiAction::Reconnect) return false;
  r.gotIp(25000);
  if (step(r, 30000, true, true) != WifiAction::None) return false;
  if (step(r, 50999, true, true) != WifiAction::None) return false;
  return step(r, 51000, true, true) == WifiAction::Reconnect && !r.driverAttempts;
}
static_assert(linkAndBackendHealthStaySeparate(), "Avoid resetting an active STA for a backend error and rate limit forced reconnects");

constexpr bool stabilityRearmsDriverBudget() {
  constexpr uint64_t base = uint64_t(UINT32_MAX) + 100000;
  WifiRecovery r;
  step(r, base, false);
  step(r, base + 8000, false);
  r.gotIp(base + 9000);
  if (r.driverAttempts != 1 || r.liveAck(base + 9000, 1, 10000)) return false;
  for (uint32_t i = 1; i <= 7; ++i)
    if (r.liveAck(base + 10000 + 5000 * i, i, 500) != (i == 7)) return false;
  return r.driverAttempts == 0 && !r.outage && r.acceptTest(base + 45000) && !r.acceptTest(base + 52999);
}
static_assert(stabilityRearmsDriverBudget(), "Only sustained fresh ACKs rearm driver recovery across millis rollover");

constexpr bool diagnosticRestartPreservesRecoveryBudget() {
  WifiRecovery r;
  if (!r.acceptTest(1000)) return false;
  r.actionStarted(1000, WifiAction::RestartDriver, true);
  r.gotIp(5500);
  if (r.driverAttempts || step(r, 17499, true, true) != WifiAction::None) return false;
  if (step(r, 17500, true, true) != WifiAction::Reconnect) return false;
  return step(r, 25500, false) == WifiAction::RestartDriver && r.driverAttempts == 1;
}
static_assert(diagnosticRestartPreservesRecoveryBudget(), "A USB diagnostic restart cannot delay or consume the subsequent automatic recovery");

constexpr bool boardRestartRequiresFailedRecoveryAndBothTransports() {
  WifiRecovery wifi;
  MqttRecovery delivery;
  delivery.begin(1000);
  wifi.liveAck(1000, 1, 500);
  delivery.liveAck(1000, 1, 500, true);
  delivery.httpWireFailed();
  delivery.httpWireFailed();
  auto restart = [&](uint64_t now, bool available = true, bool transitioning = false) {
    return wifi.restartBoard(now, available, true, transitioning, delivery.transportSilent(now),
      delivery.lastTransportProof());
  };
  if (restart(13000) || step(wifi, 13000, true, delivery.linkSilent(13000)) != WifiAction::Reconnect)
    return false;
  wifi.gotIp(14000);
  delivery.linkReady(14000);
  delivery.httpWireFailed();
  if (restart(16000)) return false;
  delivery.httpWireFailed();
  if (restart(18000) || restart(18000, false) || restart(18000, true, true) || restart(180000)) return false;
  delivery.mqttResponded(18000);
  if (restart(31000)) return false; // Even a late PUBACK invalidates this intervention.

  wifi.actionStarted(32000, WifiAction::Reconnect);
  delivery.apiResponded(33000); // HTTP error responses also prove reachability.
  delivery.httpWireFailed();
  delivery.httpWireFailed();
  return !restart(46000);
}
static_assert(boardRestartRequiresFailedRecoveryAndBothTransports(),
  "Require fresh HTTP failure evidence after GOT_IP and veto reboot after transport proof");

constexpr bool boardRestartWaitsForDriverDeadlineWithNoIp() {
  WifiRecovery wifi;
  WifiRecovery coldBoot;
  if (step(coldBoot, 1000, false) != WifiAction::Reconnect ||
      step(coldBoot, 9000, false) != WifiAction::RestartDriver ||
      coldBoot.restartBoard(17000, true, false, false, true, 0)) return false;

  wifi.liveAck(1000, 1, 500);
  if (step(wifi, 13000, false) != WifiAction::Reconnect ||
      wifi.restartBoard(20999, true, false, false, true, 1000)) return false;
  if (step(wifi, 21000, false) != WifiAction::RestartDriver ||
      wifi.restartBoard(28999, true, false, false, true, 1000)) return false;
  return !wifi.restartBoard(29000, true, false, false, true, 1000) &&
    wifi.restartBoard(121000, true, false, false, true, 1000) &&
    !wifi.restartBoard(121000, true, false, false, false, 1000) &&
    !wifi.restartBoard(121000, false, false, false, true, 1000);
}
static_assert(boardRestartWaitsForDriverDeadlineWithNoIp(),
  "No board restart at cold boot, without an allowance, or during a driver attempt");
