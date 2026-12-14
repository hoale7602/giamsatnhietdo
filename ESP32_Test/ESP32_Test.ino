#include <Arduino.h>

// Serial-only test: no external components or board-specific LED pin needed.
void printChipInfo() {
  Serial.println("\n========== ESP32 TEST ==========");
  Serial.printf("Chip: %s | Revision: %u\n", ESP.getChipModel(), ESP.getChipRevision());
  Serial.printf("CPU: %u MHz | Cores: %u\n", ESP.getCpuFreqMHz(), ESP.getChipCores());
  Serial.printf("Flash: %lu bytes\n", (unsigned long)ESP.getFlashChipSize());
  Serial.printf("Free heap: %lu bytes\n", (unsigned long)ESP.getFreeHeap());
  Serial.println("Commands: i = chip info, t = RAM test");
  Serial.println("Other characters are echoed back.");
}

void testRam() {
  const size_t size = 4096;
  uint8_t *buffer = (uint8_t *)malloc(size);
  if (buffer == nullptr) {
    Serial.println("RAM test: FAIL (allocation failed)");
    return;
  }
  for (size_t i = 0; i < size; ++i) buffer[i] = (uint8_t)(i ^ 0xA5);
  bool ok = true;
  for (size_t i = 0; i < size; ++i) {
    if (buffer[i] != (uint8_t)(i ^ 0xA5)) {
      ok = false;
      break;
    }
  }
  free(buffer);
  Serial.println(ok ? "RAM test (4096 bytes): PASS" : "RAM test: FAIL");
}

void setup() {
  Serial.begin(115200);
  // Bounded wait also works on boards using native USB Serial.
  const unsigned long start = millis();
  while (!Serial && millis() - start < 3000) delay(10);
  delay(500);
  printChipInfo();
  testRam();
}

void loop() {
  static unsigned long lastReport = 0;
  const unsigned long now = millis();
  if (now - lastReport >= 1000) {
    lastReport = now;
    Serial.printf("[OK] Uptime: %lu s | Free heap: %lu bytes\n",
                  now / 1000, (unsigned long)ESP.getFreeHeap());
  }
  while (Serial.available()) {
    const char command = (char)Serial.read();
    if (command == 'i' || command == 'I') printChipInfo();
    else if (command == 't' || command == 'T') testRam();
    else if (command != '\r' && command != '\n') Serial.printf("Echo: %c\n", command);
  }
  delay(10);
}
