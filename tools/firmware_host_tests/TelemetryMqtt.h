#pragma once
#include "HostRuntime.h"
#include <ArduinoJson.h>
#include "TelemetryHealth.h"
namespace FakeSdk {
inline std::atomic<int> sendDelay{0},stopDelay{0},sends{0},stops{0},ownershipErrors{0};
inline std::atomic<bool> inStop{false};
inline std::thread::id owner;
inline void note() { auto id=std::this_thread::get_id();if(owner==std::thread::id{})owner=id;else if(owner!=id)++ownershipErrors; }
}
namespace TelemetryMqtt {
struct Config { char host[112]{},password[80]{};uint16_t port=8883;bool enabled=false,ethernet=false; };
enum class SendStage {NotReady,Encode,Enqueue,Publish,TrackingFull,Pending,Timeout,Disconnected,ApplicationAck};
struct SendTiming {
  SendStage stage=SendStage::NotReady;int32_t brokerAckMs=-1;uint32_t elapsedMs=0,submissionMs=0;
  bool immediate=false,reused=false,late=false;uint32_t sampleWaitMs=0,attempt=0;
};
class Session {
  bool active=false;
  uint32_t generation=0;
public:
  bool start(const Config &,const char *,const char *) { FakeSdk::note();active=true;++generation;return true; }
  void stop() {
    FakeSdk::note();if(!active)return;
    FakeSdk::inStop=true;++FakeSdk::stops;
    vTaskDelay(FakeSdk::stopDelay.load());active=false;FakeSdk::inStop=false;
  }
  bool ready() {FakeSdk::note();return active;}
  bool connectionFailed() {FakeSdk::note();return false;}
  const char *failureCode() {FakeSdk::note();return "mqtt_timeout";}
  uint32_t subscriptionGeneration() {FakeSdk::note();return generation;}
  uint64_t lastBrokerAckAt() {FakeSdk::note();return 0;}
  bool hasStalePublish() {FakeSdk::note();return false;}
  bool hasUncertainPublish() {FakeSdk::note();return false;}
  int send(const char *,const char *,const JsonDocument *reading,String &response,uint32_t,SendTiming *timing) {
    FakeSdk::note();++FakeSdk::sends;
    // Simulate an SDK call ignoring its caller's budget while waiting for a lock.
    vTaskDelay(FakeSdk::sendDelay.load());
    if(reading)serializeJson(*reading,response);else response="null";
    if(timing){*timing={};timing->stage=SendStage::ApplicationAck;timing->brokerAckMs=1;}
    return 200;
  }
};
}
