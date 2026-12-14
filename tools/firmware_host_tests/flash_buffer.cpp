#include "TelemetryFlash.h"
using namespace TelemetryFlash;
int main() {
  hostTestInit();
  Buffer buffer;
  assert(buffer.begin());
  const int64_t now=EARLIEST_EPOCH + 2LL*86400000;
  auto retain=[&](int ago) {
    Point p{};
    p.sampledAt=now-ago*60000;
    p.sequence=uint32_t(ago);
    strcpy(p.boot,"test");
    strcpy(p.device,"device");
    assert(buffer.retain(p));
  };
  retain(11); retain(9); retain(3); retain(1);
  Point p{};
  auto next=[&]() {
    for (int i=0; i<200; ++i) if (buffer.oldest("device",now,p)) return p.sequence;
    return uint32_t(0);
  };
  assert(next()==11);
  buffer.defer(p,400);
  assert(next()==9);
  buffer.defer(p,503);
  assert(next()==3);
  buffer.defer(p,409); // Same quarantine slot as minute 11, retain both.
  assert(next()==1);
  buffer.acknowledge("device","wrong-boot",1,p.sampledAt);
  assert(next()==1);
  buffer.acknowledge("device","test",1,p.sampledAt);
  assert(next()==9);
  assert(LittleFS.files.size()==3);
  buffer.acknowledge("device","test",9,p.sampledAt);
  assert(next()==3);
  LittleFS.files.clear();
  auto point=[&](int day, uint32_t seq) {
    Point v{}; v.sampledAt = now + day*86400000LL; v.sequence=seq;
    strcpy(v.boot,"same"); strcpy(v.device,"device"); return v;
  };
  auto first=[&](Buffer &store, const char *device, Point &found) {
    for (int n=0; n<200; ++n)
      if (store.oldest(device,now+60000,found)) return true;
    return false;
  };
  for(int fault : {0,1,2}) {
    LittleFS.files.clear();
    Buffer before; assert(before.begin());
    auto old=point(-2,41), fresh=point(0,42);
    assert(before.retain(old));
    LittleFS.failRename=fault;
    assert(before.retain(fresh)==(fault==0));
    assert(LittleFS.files.size()==2);
    Buffer after; assert(after.begin());
    assert(!first(after,"foreign",p));
    assert(first(after,"device",p));
    auto seq=p.sequence;
    assert(seq==41 || seq==42);
    after.acknowledge("device","wrong",seq,p.sampledAt);
    assert(LittleFS.files.size()==2);
    after.acknowledge("device","same",seq,p.sampledAt);
    assert(first(after,"device",p));
    assert(seq+p.sequence==83);
    after.acknowledge("device","same",p.sequence,p.sampledAt);
    assert(LittleFS.files.empty());
  }
  // The minute already holds a different point when a failed live expires.
  Buffer lost; assert(lost.begin());
  auto minute=point(0,60), missed=point(0,65);
  missed.sampledAt+=10000;
  assert(lost.retain(minute));
  assert(lost.retain(missed,true));
  assert(lost.retain(missed,true) && LittleFS.files.size()==2);
  auto changed=missed; changed.temperatureC=35.0f;
  assert(!lost.retain(changed,true));
  Buffer reboot; assert(reboot.begin());
  // Physical rotation may start in either bank after a restart.
  bool seenMinute=false, seenMissed=false;
  for(int i=0;i<2;++i) {
    // Across midnight the recent home and its spill must be found without
    // waiting for a complete 2880-slot scan.
    bool found=false;
    for(int sweep=0;sweep<3 && !found;++sweep)
      found=reboot.oldest("device",now+60000,p);
    assert(found);
    if (p.sequence==65 && p.sampledAt==missed.sampledAt) seenMissed=true;
    if (p.sequence==60 && p.sampledAt==minute.sampledAt) seenMinute=true;
    reboot.acknowledge("device","same",p.sequence,p.sampledAt+1);
    assert(LittleFS.files.size()==size_t(2-i));
    reboot.acknowledge("device","same",p.sequence,p.sampledAt);
  }
  assert(seenMinute && seenMissed && LittleFS.files.empty());
  assert(reboot.retain(missed,true));
  reboot.acknowledge("device","same",65,missed.sampledAt);
  assert(LittleFS.files.empty());
  puts("PASS: unacknowledged live 65 survives a minute collision and reset; only matching ACK releases it");
  Buffer full; assert(full.begin());
  auto old=point(-1,100), fresh=point(0,101);
  assert(full.retain(old));
  auto name=LittleFS.files.begin()->first;
  const auto data=LittleFS.files.at(name);
  for (unsigned n=MINUTES; n<MINUTES*2; ++n)
    LittleFS.files["/thermo/"+std::to_string(n)]=data;
  assert(!full.retain(fresh));
  assert(LittleFS.files.at(name)==data && LittleFS.files.at(name+".tmp")!=data);
  LittleFS.files.erase("/thermo/1460");
  assert(full.retain(fresh));
  assert(LittleFS.files.at("/thermo/1460")==data && LittleFS.files.at(name)!=data);
  LittleFS.files[name]={0xFF};
  assert(!full.retain(old));
  assert(LittleFS.files.at(name)==Bytes{0xFF});
  puts("PASS: collision, full spares, damaged slot, cross-device replay, retry and both interrupted renames");
}
