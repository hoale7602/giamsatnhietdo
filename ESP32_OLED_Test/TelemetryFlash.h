#pragma once
#include <LittleFS.h>
#include <stddef.h>

namespace TelemetryFlash {
constexpr uint32_t MINUTES = 1440;
constexpr int64_t EARLIEST_EPOCH = 1704067200000LL;

struct Point {
  int64_t sampledAt;
  float temperatureC;
  uint32_t sequence;
  char boot[33];
  char device[37];
  uint32_t checksum;
};

class Buffer {
  bool mounted = false;
  // Numeric filenames and Point ABI are unchanged for existing devices.
  // A second bank holds collisions. Physical slots, not today's timestamps,
  // determine what is eligible for replay. One worker owns all operations.
  static constexpr uint32_t SLOTS = 2 * MINUTES;
  uint32_t cursor = 0, spare = MINUTES, offered = SLOTS;
  bool scanning = false;
  uint32_t firstMinute = SLOTS;
  uint8_t absent[(SLOTS + 7) / 8]{};
  void mark(uint32_t slot, bool empty) {
    if (empty) absent[slot / 8] |= uint8_t(1u << (slot % 8));
    else absent[slot / 8] &= uint8_t(~(1u << (slot % 8)));
  }

  static uint32_t checksum(const Point &point) {
    auto bytes = reinterpret_cast<const uint8_t *>(&point);
    uint32_t value = 2166136261u;
    for (size_t i = 0; i < offsetof(Point, checksum); ++i) value = (value ^ bytes[i]) * 16777619u;
    return value;
  }

  static void path(char *result, uint32_t slot, bool temporary = false) {
    snprintf(result, 24, "/thermo/%04u%s", unsigned(slot), temporary ? ".tmp" : "");
  }

  bool read(const char *name, Point &point) {
    File file = LittleFS.open(name, "r");
    return file && file.read(reinterpret_cast<uint8_t *>(&point), sizeof(point)) == sizeof(point)
      && point.sampledAt >= EARLIEST_EPOCH && point.boot[32] == 0 && point.device[36] == 0
      && point.checksum == checksum(point);
  }

  // A reset can interrupt either rename. Retry the verified temporary
  // point before reusing its name, even on a later day.
  bool commit(uint32_t slot, const char *name, const char *temporary) {
    if (LittleFS.exists(name)) {
      Point previous{};
      if (!read(name, previous)) return false;
      bool moved = false;
      for (int attempt = 0; attempt < 16; ++attempt) {
        const auto dest = spare;
        if (++spare == SLOTS) spare = MINUTES;
        char alternate[24]; path(alternate, dest);
        if (LittleFS.exists(alternate)) continue;
        if (!LittleFS.rename(name, alternate)) break;
        mark(dest, false); mark(slot, false);
        if (offered == slot) offered = dest;
        moved = true;
        DeviceLog::write("INFO", "BUFFER", "preserved slot=%u spare=%u seq=%lu",
          unsigned(slot), unsigned(dest), (unsigned long)previous.sequence);
        break;
      }
      if (!moved) {
        DeviceLog::write("WARN", "BUFFER", "no free spare in batch or move failed; retry, old point preserved");
        return false;
      }
    }
    if (LittleFS.exists(name) || !LittleFS.rename(temporary, name)) {
      DeviceLog::write("WARN", "BUFFER", "commit failed; staged point retained");
      return false;
    }
    mark(slot, false);
    return true;
  }

  bool recover(uint32_t slot, const char *name, const char *temporary) {
    if (!LittleFS.exists(temporary)) return true;
    Point staged{};
    if (!read(temporary, staged) || uint32_t((staged.sampledAt / 60000) % MINUTES) != slot) {
      DeviceLog::write("WARN","BUFFER","invalid staging file slot=%u; preserving for inspection", unsigned(slot));
      return false;
    }
    return commit(slot, name, temporary);
  }

public:
  bool begin() {
    Preferences config;
    if (!config.begin("thermo-history", false)) return false;
    bool initialized = config.getBool("initialized", false);
    mounted = LittleFS.begin(!initialized);
    if (mounted) {
      if (!initialized) config.putBool("initialized", true);
      if (!LittleFS.exists("/thermo")) mounted = LittleFS.mkdir("/thermo");
    }
    config.end();
    return mounted;
  }

  // The minute checkpoint can reuse any sample in its minute. A failed live
  // request needs the exact immutable identity, even if that minute is covered.
  bool retain(Point &point, bool exact = false) {
    if (!mounted || point.sampledAt < EARLIEST_EPOCH) return false;
    const int64_t minute = point.sampledAt / 60000;
    const uint32_t slot = uint32_t(minute % MINUTES);
    char name[24], temporary[24];
    path(name, slot); path(temporary, slot, true);
    if (!recover(slot, name, temporary)) return false;
    Point previous{};
    const bool occupied = LittleFS.exists(name);
    if (occupied) {
      if (!read(name, previous)) {
        DeviceLog::write("ERROR", "BUFFER", "slot=%u unreadable; preserved", unsigned(slot));
        return false;
      }
      if (!strcmp(previous.device, point.device) && previous.sampledAt / 60000 == minute) {
        if (!exact) return true;
        if (previous.sequence == point.sequence && !strcmp(previous.boot, point.boot))
          return previous.sampledAt == point.sampledAt && previous.temperatureC == point.temperatureC;
      }
    }
    // Stage before any move. A failed write cannot displace an unconfirmed point.
    point.checksum = checksum(point);
    File file = LittleFS.open(temporary, "w");
    const bool written = file && file.write(reinterpret_cast<const uint8_t *>(&point), sizeof(point)) == sizeof(point);
    file.close();
    Point check{};
    if (!written || !read(temporary, check) || check.checksum != point.checksum) {
      LittleFS.remove(temporary);
      DeviceLog::write("WARN", "BUFFER", "write/verify failed; existing data preserved");
      return false;
    }
    mark(slot, false);
    return commit(slot, name, temporary);
  }

  void acknowledge(const char *device, const char *boot, uint32_t sequence, int64_t sampledAt) {
    if (!mounted || sampledAt < EARLIEST_EPOCH) return;
    const uint32_t home = uint32_t((sampledAt / 60000) % MINUTES);
    for (int i = 0; i < 2; ++i) {
      const auto slot = i == 0 ? home : offered;
      if (slot >= SLOTS || (i && slot == home)) break;
      if (absent[slot / 8] & (1u << (slot % 8))) continue;
      char name[24]; path(name, slot);
      Point point{};
      if (!read(name, point) || strcmp(point.device, device) || strcmp(point.boot, boot) ||
          point.sequence != sequence || point.sampledAt != sampledAt) continue;
      if (LittleFS.remove(name)) {
        char temporary[24]; path(temporary, slot, true);
        mark(slot, slot >= MINUTES || !LittleFS.exists(temporary));
      }
      else DeviceLog::write("WARN", "BUFFER", "committed point not removed; retry is idempotent");
      if (slot == offered) offered = SLOTS;
      return;
    }
  }

  void defer(const Point &point, int code) {
    if (offered >= SLOTS) return;
    const auto slot = offered; offered = SLOTS;
    if (code == 400 || code == 409) {
      char name[24], rejected[24];
      path(name, slot);
      snprintf(rejected, sizeof(rejected), "/thermo/reject%u", unsigned((point.sampledAt / 60000) % 8));
      Point stored{};
      if (read(name, stored) && stored.checksum == point.checksum &&
          !LittleFS.exists(rejected) && LittleFS.rename(name, rejected)) {
        mark(slot, false);
        DeviceLog::write("WARN", "BUFFER", "quarantine=%s seq=%lu code=%d", rejected, (unsigned long)point.sequence, code);
      }
    }
    cursor = (slot + 1) % SLOTS;
  }

  bool oldest(const char *device, int64_t now, Point &point) {
    if (!mounted || now < EARLIEST_EPOCH) return false;
    const int64_t current = now / 60000;
    if (!scanning) {
      // After a reboot drain the last 20 completed minutes and the spill bank
      // before the long cold scan. Still visit every slot on later rotations.
      firstMinute = uint32_t(current % MINUTES);
      cursor = (firstMinute + MINUTES - 20) % MINUTES;
      scanning = true;
    }
    // Rotate fairly, including files older than one day. Never send another
    // device's data. Cache empty paths only, and invalidate them on all writes.
    unsigned reads = 0;
    for (uint32_t i = 0; i < SLOTS && reads < 16; ++i) {
      if (firstMinute != SLOTS) {
        if (cursor == MINUTES) cursor = 0;
        if (cursor == firstMinute) { cursor = MINUTES; firstMinute = SLOTS; }
      }
      auto slot = cursor;
      cursor = (cursor + 1) % SLOTS;
      if (absent[slot / 8] & (1u << (slot % 8))) continue;
      ++reads;
      char name[24]; path(name, slot);
      if (slot < MINUTES) {
        char temporary[24]; path(temporary, slot, true);
        // A full spare bank must not prevent the older home point draining.
        if (!recover(slot, name, temporary) && !LittleFS.exists(name)) continue;
      }
      if (!LittleFS.exists(name)) { mark(slot, true); continue; }
      if (read(name, point) && !strcmp(device, point.device) && point.sampledAt / 60000 < current) {
        offered = cursor = slot;
        return true;
      }
    }
    return false;
  }
};
}
