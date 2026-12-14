#pragma once
#include <Arduino.h>
#include <stdarg.h>
#include <esp_timer.h>

// RAM only: bounded history survives a closed Serial Monitor, not a reboot/power loss.
namespace DeviceLog {
constexpr size_t CAPACITY = 40, LINE_SIZE = 192;
static char lines[CAPACITY][LINE_SIZE] = {};
static size_t next = 0, count = 0;
static portMUX_TYPE lock = portMUX_INITIALIZER_UNLOCKED;
inline void write(const char *level, const char *component, const char *format, ...) {
  char message[144], line[LINE_SIZE];
  va_list args; va_start(args, format); vsnprintf(message, sizeof(message), format, args); va_end(args);
  snprintf(line, sizeof(line), "[+%llus][%s][%s] %s", (unsigned long long)(esp_timer_get_time() / 1000000), level, component, message);
  portENTER_CRITICAL(&lock);
  strlcpy(lines[next], line, LINE_SIZE); next = (next + 1) % CAPACITY; if (count < CAPACITY) ++count;
  portEXIT_CRITICAL(&lock);
  Serial.println(line);
}
inline void dump() {
  size_t total, start;
  portENTER_CRITICAL(&lock); total = count; start = (next + CAPACITY - count) % CAPACITY; portEXIT_CRITICAL(&lock);
  Serial.printf("LOG_BEGIN: %u recent entries, uptime seconds; RAM only\n", (unsigned)total);
  for (size_t i = 0; i < total; ++i) {
    char line[LINE_SIZE];
    portENTER_CRITICAL(&lock); strlcpy(line, lines[(start + i) % CAPACITY], sizeof(line)); portEXIT_CRITICAL(&lock);
    Serial.println(line);
  }
  Serial.println("LOG_END");
}
inline void clear() {
  portENTER_CRITICAL(&lock); memset(lines, 0, sizeof(lines)); next = count = 0; portEXIT_CRITICAL(&lock);
  Serial.println("LOG_CLEARED");
}
}
