#pragma once
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <cassert>
#include <cstdio>
#include <cstdarg>
#include <algorithm>
#include <cstdlib>
inline void hostTestInit() {
#ifdef _WIN32
  _set_error_mode(_OUT_TO_STDERR);
  _set_abort_behavior(0, _WRITE_ABORT_MSG | _CALL_REPORTFAULT);
#endif
}
using portMUX_TYPE = std::mutex;
#define portMUX_INITIALIZER_UNLOCKED {}
#define portENTER_CRITICAL(value) (value)->lock()
#define portEXIT_CRITICAL(value) (value)->unlock()
inline size_t strlcpy(char *out, const char *in, size_t capacity) {
  size_t length = strlen(in);
  if (capacity) { memcpy(out,in,std::min(length,capacity-1));out[std::min(length,capacity-1)]=0; }
  return length;
}
class String : public std::string {
public:
  using std::string::string;
  using std::string::operator=;
  size_t write(uint8_t value) { push_back(char(value)); return 1; }
  size_t write(const uint8_t *value,size_t length) { append(reinterpret_cast<const char *>(value),length);return length; }
};
#ifdef HOST_FAKE_CLOCK
inline uint64_t fakeMillis = 0;
inline int64_t esp_timer_get_time() { return fakeMillis*1000; }
#else
inline int64_t esp_timer_get_time() {
  static const auto began=std::chrono::steady_clock::now();
  return std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now()-began).count();
}
#endif
using TaskHandle_t = std::thread *;
constexpr int pdPASS=1;
inline int pdMS_TO_TICKS(int value) { return value; }
inline uint32_t uxTaskGetStackHighWaterMark(void *) { return 4096; }
inline void vTaskDelay(int value) { std::this_thread::sleep_for(std::chrono::milliseconds(value)); }
inline int xTaskCreate(void (*fn)(void *),const char *,int,void *context,int,TaskHandle_t *task) {
  *task=new std::thread(fn,context);(*task)->detach();return pdPASS;
}
