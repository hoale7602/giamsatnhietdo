// Characterization checks for 1.5.10. No SDK, sockets, real clock or live device.
// From the project root: cl /EHsc /std:c++17 docs/esp-audit-2026-12-13/policy.cpp
#include "../../ESP32_OLED_Test/TelemetryHealth.h"
#include <cstdio>
#include <initializer_list>
using namespace TelemetryHealth;

#define OBSERVE(expr, label) do { if (!(expr)) { std::printf("Changed: %s\n", label); return 1; } std::printf("Observed: %s\n", label); } while (0)

int main() {
  // AP association takes 4.5 seconds, broker has not had a chance to connect.
  MqttRecovery startup;
  startup.begin(1000);
  startup.observeClient(1000, false);
  startup.linkReady(5500);
  startup.observeClient(5500, false);
  OBSERVE(startup.canUseFallback(5500,true,false), "HTTP eligible on first IP, before first MQTT attempt");
  OBSERVE(!startup.canUseFallback(60000,true,true), "configuration error blocks HTTP");

  // Co-located broker and API are both offline, but the AP and DHCP stay healthy.
  WifiRecovery wifi;
  MqttRecovery path;
  path.begin(1000);
  path.linkReady(1000);
  wifi.gotIp(1000);
  wifi.liveAck(1000, 1, 250);
  path.liveAck(1000, 1, 250, true);
  path.observeClient(2000,false);
  path.httpWireFailed(); path.httpWireFailed();
  auto action=wifi.poll(13000,true,true,path.linkSilent(13000));
  OBSERVE(action==WifiAction::Reconnect,"reconnect allowed with valid IP and silent server after 12 s");
  wifi.actionStarted(13000,action);
  path.wifiReconnected(13000);
  wifi.gotIp(17000); path.linkReady(17000);
  path.httpWireFailed(); path.httpWireFailed();
  OBSERVE(!path.linkSilent(23000) && wifi.restartBoard(23000,true,true,false,path.transportSilent(23000),path.lastTransportProof()),
          "board reboot eligible 6 s after GOT_IP while linkSilent is false");
  path.mqttResponded(23001);
  OBSERVE(!wifi.restartBoard(23002,true,true,false,path.transportSilent(23002),path.lastTransportProof()),
          "broker proof suppresses reboot");

  MqttRecovery service;
  service.begin(1000);
  service.observeClient(1000,true);
  for (uint64_t t=2000;t<=62000;t+=5000) service.mqttResult(t,503);
  OBSERVE(!service.canUseFallback(62001,true,false),"repeated live 503 alone never enables HTTP");
  PendingPublish p;
  p.enqueued(1000); p.brokerAccepted(1100); p.applicationAccepted(503);
  OBSERVE(!p.retryable(3000) && !p.retryable(7000) && p.retryable(11000) && supersedeLive(10000,true),
          "cached 503 lasts until live supersession boundary");

  MqttRecovery noProof;
  noProof.begin(1000); noProof.linkReady(1000);
  noProof.observeClient(1000,false);
  OBSERVE(!noProof.linkSilent(301000), "no HTTP wire failure counted means no forced link action at 5 min");
  WifiRecovery direct;
  Recovery http;
  for (auto t : {1000,11000,31000}) http.response(t,-1,true);
  auto silent=[&](uint64_t t){return http.failures>=3 && t-http.firstFailure>=FAILURE_WINDOW_MS;};
  auto first=direct.poll(61000,true,true,silent(61000));
  direct.actionStarted(61000,first); direct.gotIp(65000);
  OBSERVE(first==WifiAction::Reconnect && direct.poll(91000,true,true,silent(91000))==WifiAction::Reconnect,
          "direct HTTP can repeat Wi-Fi action after 30 s with old failure count");
  return 0;
}
