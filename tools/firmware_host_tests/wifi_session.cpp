#define HOST_FAKE_CLOCK
#include "TelemetryWifi.h"
using TelemetryHealth::WifiAction;
void event(int id,int reason=0) { arduino_event_t value{};value.event_id=id;value.event_info.wifi_sta_disconnected.reason=reason;TelemetryWifi::onEvent(&value); }
int main() {
  hostTestInit();
  TelemetryWifi::tuneRadio(); assert(bandwidthCalls==1);
  TelemetryWifi::Session wifi;
  fakeMillis=1000;wifi.maintain(true);assert(wifi.nextAction(true,true,false)==WifiAction::None);
  fakeMillis=60000;const auto action=wifi.nextAction(true,true,true);
  assert(action==WifiAction::Reconnect && !wifi.policy.triedConnect);
  fakeMillis=68469;wifi.execute(action);event(ARDUINO_EVENT_WIFI_STA_DISCONNECTED,8);wifi.maintain(true);
  assert(connectCalls==1 && wifi.transitioning() && lastConnectAt==68469);
  for(fakeMillis=68500;fakeMillis<76469;fakeMillis+=100) {
    wifi.maintain(true);assert(wifi.nextAction(true,false,true)==WifiAction::None);
  }
  assert(connectCalls==1 && stopCalls==0);
  // A new IP finishes Connecting promptly and gives application ACKs a grace period.
  fakeMillis=78000;fakeConnected=true;fakeStatus=WL_CONNECTED;sdkConnecting=false;
  event(ARDUINO_EVENT_WIFI_STA_GOT_IP);wifi.maintain(true);
  assert(!wifi.transitioning() && wifi.nextAction(true,true,true)==WifiAction::None);
  fakeMillis=95000;assert(wifi.nextAction(true,true,true)==WifiAction::None);
  // A core-owned connection is adopted without repeatedly calling connect.
  fakeMillis=100000;fakeConnected=false;fakeStatus=6;sdkConnecting=true;
  wifi.execute(WifiAction::Reconnect);const int before=connectCalls;
  for(fakeMillis=100001;fakeMillis<108000;fakeMillis+=100) {
    wifi.maintain(true);assert(wifi.nextAction(true,false,true)==WifiAction::None);
  }
  assert(connectCalls==before);
  puts("PASS: real Wi-Fi Session waits after execution, finishes at GOT_IP, and adopts a core-owned attempt");
}
