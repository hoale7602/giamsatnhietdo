#include "TelemetryMqttAsync.h"
using namespace TelemetryMqtt;
uint64_t now() {return esp_timer_get_time()/1000;}
template<class F> void until(F fn,uint32_t timeout) {auto start=now();while(!fn()){assert(now()-start<timeout);vTaskDelay(5);}}
int main() {
  hostTestInit();
  auto *mqtt=new WorkerSession; // Production lifetime: permanent telemetry worker.
  Config config;strlcpy(config.host,"192.168.1.10",sizeof(config.host));
  assert(mqtt->idle());auto began=now();assert(mqtt->start(config,"existing-device"));assert(now()-began<100);
  until([&]{return mqtt->ready();},2000);
  JsonDocument reading;reading["sensorOk"]=true;reading["temperatureC"]=28.25;
  reading["sampledAt"]=int64_t(1795324143243);reading["bootId"]="test-boot";reading["sampleSequence"]=1;
  FakeSdk::sendDelay=400;
  String response;SendTiming timing;
  began=now();assert(mqtt->send("live","sample-1",&reading,response,40,&timing)==-6);
  assert(now()-began<150); // Caller isn't trapped by the 400 ms SDK operation.
  reading["temperatureC"]=29.0;
  assert(mqtt->send("live","sample-1",&reading,response,40,&timing)==-4);
  reading["temperatureC"]=28.25;
  int code=-6;until([&]{code=mqtt->send("live","sample-1",&reading,response,40,&timing);return code==200;},1500);
  assert(FakeSdk::sends==1);
  puts("PASS: SDK lock delay is bounded for caller; immutable retry identity and late ACK are preserved");
  // Begin another send, then replace its generation before its result arrives.
  reading["sampleSequence"]=2;
  assert(mqtt->send("live","sample-2",&reading,response,40,&timing)==-6);
  FakeSdk::stopDelay=8469;
  began=now();mqtt->stop();assert(now()-began<100 && !mqtt->ready());
  until([&]{return FakeSdk::inStop.load();},1500);
  // HTTP is represented by work on the calling thread, not by the MQTT SDK.
  unsigned httpTicks=0;began=now();
  while(now()-began<500) {
    assert(!mqtt->idle() && !mqtt->ready());
    assert(mqtt->send("live","sample-2",&reading,response,40,&timing)!=200);
    ++httpTicks;vTaskDelay(10);
  }
  assert(httpTicks>=20 && FakeSdk::inStop);
  puts("PASS: caller remains live during measured 8469 ms destroy; old-generation ACK is rejected");
  // A new desired start can be accepted while destruction is still in progress.
  FakeSdk::sendDelay=0;assert(mqtt->start(config,"existing-device"));
  until([&]{return mqtt->ready();},10000);
  reading["sampleSequence"]=3;assert(mqtt->send("live","sample-3",&reading,response,200,&timing)==200);
  assert(FakeSdk::ownershipErrors==0 && FakeSdk::owner!=std::this_thread::get_id());
  puts("PASS: restart generations coalesce and all SDK access stays on one owner thread");
}
