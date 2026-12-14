#pragma once
#include "DeviceLog.h"
#include <map>
#include <vector>
struct Preferences {
  bool begin(const char *, bool) { return true; }
  bool getBool(const char *, bool value) { return value; }
  void putBool(const char *, bool) {}
  void end() {}
};
using Bytes = std::vector<uint8_t>;
struct File {
  Bytes *bytes;
  explicit operator bool() const { return bytes != nullptr; }
  size_t read(uint8_t *out, size_t n) {
    n=std::min(n,bytes->size()); memcpy(out,bytes->data(),n); return n;
  }
  size_t write(const uint8_t *data, size_t n) { bytes->assign(data,data+n); return n; }
  void close() {}
};
struct RamFs {
  int failRename = 0;
  std::map<std::string,Bytes> files;
  bool begin(bool) { return true; }
  bool mkdir(const char *) { return true; }
  bool exists(const char *name) { return files.count(name)!=0; }
  File open(const char *name,const char *mode) {
    if (*mode=='r' && !exists(name)) return {nullptr};
    return {&files[name]};
  }
  bool remove(const char *name) { return files.erase(name)!=0; }
  bool rename(const char *a,const char *b) {
    if (failRename && --failRename == 0) return false;
    if (!exists(a)) return false;
    files[b]=files[a]; return remove(a);
  }
};
inline RamFs LittleFS;
