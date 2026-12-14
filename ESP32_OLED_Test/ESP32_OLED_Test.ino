#include <Arduino.h>
#include <Wire.h>
#include <Adafruit_GFX.h>
#include <Adafruit_SSD1306.h>
#include <WiFi.h>
#include <WiFiProv.h>
#include <esp_wifi.h>
#include <atomic>
#include <time.h>
#include <esp_mac.h>
#include <esp_err.h>
#include <esp_random.h>
#include <Preferences.h>
#include <OneWire.h>
#include <DallasTemperature.h>
#include "CloudTelemetry.h"
#include "BleConfiguration.h"

// Wi-Fi credentials are supplied by the ESP BLE Provisioning phone app.
// This sketch uses the network_provisioning API in ESP32 Arduino core 3.3.12.
#if !CONFIG_IDF_TARGET_ESP32
#error "This sketch targets the original ESP32 DevKit V1 (BOOT = GPIO0)."
#endif
#if !CONFIG_ESP_PROTOCOMM_SUPPORT_SECURITY_VERSION_1
#error "BLE provisioning requires protocomm Security 1 support."
#endif

constexpr uint8_t WIFI_SETUP_BUTTON_PIN = 0;
constexpr unsigned long BOOT_HOLD_MS = 5000;
constexpr unsigned long WIFI_HOLD_MS = 10000;
constexpr unsigned long RETRY_DELAY_MS = 4000;
constexpr unsigned long BLE_START_TIMEOUT_MS = 10000;
char provisioningName[20] = {};
char provisioningPop[9] = {};
bool provisioningActive = false;
bool provisioningStarted = false;
bool provisioningSucceeded = false;
bool retryPending = false;
bool bootHoldComplete = false;
bool bootWifiMode = false;
bool apiSetupMode = false;
unsigned long provisioningBegan = 0;
unsigned long failureAt = 0;
const char *provisioningStatus = "Mo app de cau hinh";
const char *networkError = nullptr;

enum ProvisionEvent : uint32_t {
  PROV_STARTED = 1 << 0,
  PROV_RECEIVED = 1 << 1,
  PROV_AUTH_FAILED = 1 << 2,
  PROV_AP_FAILED = 1 << 3,
  PROV_SUCCEEDED = 1 << 4,
  PROV_ENDED = 1 << 5
};
// Arduino delivers events from another FreeRTOS task. Only loop() changes
// display, NVS and application state; the callback posts atomic event bits.
std::atomic<uint32_t> pendingProvisionEvents{0};

// Assumes SSD1306 128x64. I2C address does not identify the controller.
Adafruit_SSD1306 display(128, 64, &Wire, -1);
bool displayReady = false;
bool wasConnected = false;
bool timeAvailable = false;
unsigned long lastReconnect = 0;
constexpr uint8_t TEMPERATURE_PIN = 4;
OneWire temperatureWire(TEMPERATURE_PIN);
DallasTemperature temperatureSensor(&temperatureWire);
DeviceAddress sensorAddress;
bool sensorFound = false;
bool temperatureValid = false;
bool conversionPending = false;
float temperatureC = 0;
unsigned long conversionStarted = 0;
unsigned long lastSensorSearch = 0;
int64_t temperatureSampledAt = 0;
uint32_t temperatureSampleSequence = 0;
void stampTemperatureRead() {
  struct timeval readAt;gettimeofday(&readAt,nullptr);
  temperatureSampledAt=(int64_t)readAt.tv_sec*1000+readAt.tv_usec/1000;
  ++temperatureSampleSequence;
}

void startTemperatureSensor() {
  temperatureSensor.begin();
  sensorFound = temperatureSensor.getAddress(sensorAddress, 0)
                && sensorAddress[0] == 0x28;
  lastSensorSearch = millis();
  if (!sensorFound) {
    temperatureValid=false;stampTemperatureRead();
    Serial.println("DS18B20 not found: check GPIO4, power and 4.7k pull-up.");
    return;
  }
  temperatureSensor.setResolution(sensorAddress, 12);
  temperatureSensor.setWaitForConversion(false);
  temperatureSensor.requestTemperatures();
  conversionStarted = millis();
  conversionPending = true;
  Serial.println("DS18B20 found on GPIO4. Reading temperature...");
}

void updateTemperature() {
  const unsigned long now = millis();
  if (!sensorFound) {
    if (now - lastSensorSearch >= 5000) startTemperatureSensor();
    return;
  }
  // 12-bit conversion needs up to 750 ms. Keep the clock responsive.
  if (conversionPending && now - conversionStarted >= 800) {
    const float reading = temperatureSensor.getTempC(sensorAddress);
    temperatureValid = !isnan(reading) && reading >= -55 && reading <= 125
                       && reading != DEVICE_DISCONNECTED_C;
    stampTemperatureRead();
    conversionPending = false;
    if (temperatureValid) {
      temperatureC = reading;
      Serial.printf("Temperature: %.2f C\n", temperatureC);
    } else {
      Serial.println("DS18B20 read failed. Check wiring and pull-up.");
      sensorFound = false;
      lastSensorSearch = now;
    }
  }
  if (sensorFound && !conversionPending && now - conversionStarted >= 2000) {
    temperatureSensor.requestTemperatures();
    conversionStarted = millis();
    conversionPending = true;
  }
}

bool validMac(const uint8_t *mac) {
  bool nonzero = false;
  for (int i = 0; i < 6; ++i) nonzero |= mac[i] != 0;
  return nonzero && (mac[0] & 1) == 0; // Nonzero, unicast address.
}

void printMac(const char *label, const uint8_t *mac) {
  Serial.printf("%s%02X:%02X:%02X:%02X:%02X:%02X\n", label,
                mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
}

bool prepareMac() {
  uint8_t factoryMac[6] = {};
  const esp_err_t readResult = esp_efuse_mac_get_default(factoryMac);
  Serial.printf("Factory MAC read: %s\n", esp_err_to_name(readResult));
  printMac("Factory MAC: ", factoryMac);
  if (readResult == ESP_OK && validMac(factoryMac)) return true;

  // Software workaround only: never burn or modify eFuse.
  // Keep a separate random local address on each board across power cycles.
  Preferences settings;
  const bool storageOpen = settings.begin("oled-clock", false);
  uint8_t localMac[6] = {};
  const size_t loaded = storageOpen ? settings.getBytes("local-mac", localMac, 6) : 0;
  if (loaded != 6 || !validMac(localMac) || (localMac[0] & 2) == 0) {
    esp_fill_random(localMac, sizeof(localMac));
    localMac[0] = 0x02; // Locally administered, unicast.
    localMac[5] &= 0xFC; // Leave room for derived interface addresses.
    if (!storageOpen || settings.putBytes("local-mac", localMac, 6) != 6) {
      Serial.println("WARNING: MAC not saved; it may change on next reboot.");
    }
  }
  if (storageOpen) settings.end();

  // Must run BEFORE WiFi.mode(), WiFi.begin(), or reading interface MACs.
  const esp_err_t result = esp_base_mac_addr_set(localMac);
  Serial.printf("Software MAC override: %s\n", esp_err_to_name(result));
  printMac("Replacement base MAC: ", localMac);
  return result == ESP_OK;
}

bool saveSetupRequested(bool requested) {
  Preferences settings;
  if (!settings.begin("oled-clock", false)) return false;
  const bool saved = settings.putBool("wifi-setup", requested) == 1;
  settings.end();
  return saved;
}

void onNetworkEvent(arduino_event_t *event) {
  TelemetryWifi::onEvent(event);
  uint32_t bits = 0;
  switch (event->event_id) {
    case ARDUINO_EVENT_PROV_START: bits = PROV_STARTED; break;
    case ARDUINO_EVENT_PROV_CRED_RECV: bits = PROV_RECEIVED; break;
    case ARDUINO_EVENT_PROV_CRED_FAIL:
      bits = event->event_info.prov_fail_reason == NETWORK_PROV_WIFI_STA_AUTH_ERROR
             ? PROV_AUTH_FAILED : PROV_AP_FAILED;
      break;
    case ARDUINO_EVENT_PROV_CRED_SUCCESS: bits = PROV_SUCCEEDED; break;
    case ARDUINO_EVENT_PROV_END: bits = PROV_ENDED; break;
    default: break;
  }
  if (bits) pendingProvisionEvents.fetch_or(bits);
}

void startWiFi() {
  // Must precede BOTH Wi-Fi and Bluetooth initialization on this board.
  if (!prepareMac()) {
    networkError = "Loi dia chi MAC";
    return;
  }
  WiFi.persistent(true);
  WiFi.onEvent(onNetworkEvent);
  if (!WiFi.mode(WIFI_STA)) {
    networkError = "Loi khoi tao Wi-Fi";
    return;
  }
  TelemetryWifi::tuneRadio();
  uint8_t activeMac[6] = {};
  const esp_err_t activeResult = esp_read_mac(activeMac, ESP_MAC_WIFI_STA);
  printMac("Active STA MAC: ", activeMac);
  if (activeResult != ESP_OK || !validMac(activeMac)) {
    networkError = "Loi dia chi MAC";
    return;
  }
  if (esp_wifi_set_storage(WIFI_STORAGE_FLASH) != ESP_OK) {
    networkError = "Loi luu Wi-Fi";
    return;
  }

  Preferences settings;
  if (!settings.begin("oled-clock", false)) {
    networkError = "Loi mo bo nho NVS";
    return;
  }
  const bool setupRequested = settings.getBool("wifi-setup", false);
  const bool apiRequested = settings.getBool("api-setup", false);
  if (apiRequested && settings.putBool("api-setup", false) != 1) { settings.end(); networkError = "Loi luu che do API"; return; }
  settings.end();
  NetworkConfiguration::load();
  esp_sntp_set_time_sync_notification_cb(NetworkConfiguration::onTimeSync);
  wifi_config_t saved = {};
  if (esp_wifi_get_config(WIFI_IF_STA, &saved) != ESP_OK) {
    networkError = "Loi doc Wi-Fi";
    return;
  }
  if (!setupRequested && !NetworkConfiguration::needsSetup() && (saved.sta.ssid[0] != 0 || NetworkConfiguration::isEnterprise())) {
    WiFi.setAutoReconnect(true);
    if (NetworkConfiguration::isEnterprise()) {
      if (!NetworkConfiguration::connectSaved()) { networkError = "Loi cau hinh PEAP"; }
      Serial.println("Connecting to saved PEAP/MSCHAPV2 network; CA and domain validation enabled.");
    } else { NetworkConfiguration::disableRuntime(); WiFi.begin(); }
    lastReconnect = millis();
    Serial.println("Saved Wi-Fi: BOOT 5s for API, 10s for Wi-Fi setup.");
    if (!apiRequested) return;
    uint8_t mac[6] = {}; esp_read_mac(mac, ESP_MAC_WIFI_STA);
    snprintf(provisioningName, sizeof(provisioningName), "PROV_NHIETDO_%02X%02X%02X", mac[3], mac[4], mac[5]);
    snprintf(provisioningPop, sizeof(provisioningPop), "%08lX", (unsigned long)esp_random());
    apiSetupMode = true; provisioningActive = true; provisioningStarted = true; provisioningBegan = millis();
    provisioningStatus = "Mo web de doi API";
    if (!BleConfiguration::startApi(provisioningName, provisioningPop)) networkError = "Loi Bluetooth API";
    return;
  }

  // Keep this flag until provisioning succeeds, including across power loss.
  // A wrong password must never trap the next boot in an invalid saved network.
  if (!saveSetupRequested(true)) {
    networkError = "Loi luu che do BLE";
    return;
  }
  WiFi.setAutoReconnect(false); // Provisioning manager owns connection attempts.
  NetworkConfiguration::disableRuntime();
  snprintf(provisioningName, sizeof(provisioningName), "PROV_NHIETDO_%02X%02X%02X",
           activeMac[3], activeMac[4], activeMac[5]);
  // Wi-Fi is now enabled, providing entropy for a fresh PoP each setup session.
  snprintf(provisioningPop, sizeof(provisioningPop), "%08lX", (unsigned long)esp_random());

  // Only reset Wi-Fi settings. Never erase all NVS: it also holds local-mac.
  WiFiProv.initProvision(NETWORK_PROV_SCHEME_BLE,
                         NETWORK_PROV_SCHEME_HANDLER_FREE_BTDM, true);
  bool stillProvisioned = true;
  if (network_prov_mgr_is_wifi_provisioned(&stillProvisioned) != ESP_OK || stillProvisioned) {
    networkError = "Loi dat lai Wi-Fi";
    return;
  }
  if (!BleConfiguration::createWifiEndpoint()) { networkError = "Loi tao kenh API"; return; }
  provisioningActive = true;
  provisioningBegan = millis();
  WiFiProv.beginProvision(NETWORK_PROV_SCHEME_BLE,
                          NETWORK_PROV_SCHEME_HANDLER_FREE_BTDM,
                          NETWORK_PROV_SECURITY_1, provisioningPop, provisioningName);
  if (!BleConfiguration::registerWifiEndpoint()) { networkError = "Loi dang ky API BLE"; return; }
  Serial.printf("BLE device: %s | Proof of possession: %s\n", provisioningName, provisioningPop);
  Serial.println("Open ESP BLE Provisioning, choose 'I don't have a QR code'.");
}

void updateProvisioning() {
  const uint32_t events = pendingProvisionEvents.exchange(0);
  const unsigned long now = millis();
  if (BleConfiguration::shouldRestart() || (apiSetupMode && now - provisioningBegan >= 180000)) { ESP.restart(); return; }
  if (events & PROV_STARTED) {
    provisioningStarted = true;
    Serial.println("BLE provisioning started (Security 1).");
  }
  if (events & PROV_RECEIVED) {
    if (!NetworkConfiguration::acceptPersonal()) { networkError = "Loi luu loai Wi-Fi"; }
    retryPending = false;
    provisioningStatus = "Dang ket noi Wi-Fi...";
    Serial.println("Wi-Fi credentials received (password not logged).");
  }
  if (events & (PROV_AUTH_FAILED | PROV_AP_FAILED)) {
    provisioningStatus = events & PROV_AUTH_FAILED ? "Sai mat khau Wi-Fi" : "Khong tim thay Wi-Fi";
    Serial.println(provisioningStatus);
    failureAt = now;
    retryPending = true;
  }
  if (events & PROV_SUCCEEDED) {
    provisioningSucceeded = true;
    retryPending = false;
    WiFi.setAutoReconnect(true);
    if (!saveSetupRequested(false)) {
      networkError = "Loi luu che do Wi-Fi";
      Serial.println("Could not save setup completion; next boot will reopen BLE.");
    }
    Serial.println("Provisioning successful. Wi-Fi saved in NVS.");
  }
  if (events & PROV_ENDED) {
    provisioningActive = false;
    retryPending = false;
    // ESP32 core 3.3.12 already deinitializes the manager on PROV_END.
    // FREE_BTDM releases Bluetooth memory; do not deinitialize a second time.
    if (!provisioningSucceeded) networkError = "BLE dung. BOOT 10s";
    Serial.println("BLE provisioning ended; Bluetooth resources released.");
  }
  if (provisioningActive && !provisioningStarted && now - provisioningBegan >= BLE_START_TIMEOUT_MS) {
    provisioningActive = false;
    retryPending = false;
    networkError = "Loi khoi dong BLE";
    Serial.println("BLE did not start. Hold BOOT 10s and release to retry Wi-Fi setup.");
  }
  if (provisioningActive && retryPending && now - failureAt >= RETRY_DELAY_MS) {
    // Allow the app time to fetch the failure before resetting the state machine.
    const esp_err_t result = network_prov_mgr_reset_wifi_sm_state_on_failure();
    retryPending = false;
    if (result == ESP_OK) {
      provisioningStatus = "Chon lai Wi-Fi o app";
      Serial.println("Ready for new credentials. Retry/reconnect in the phone app.");
    } else {
      provisioningStatus = "Giu BOOT 10s thu lai";
      Serial.printf("Provisioning retry failed: %s\n", esp_err_to_name(result));
    }
  }
}

void updateBootButton() {
  static int previousRaw = HIGH;
  static int stableState = HIGH;
  static bool armed = false;
  static unsigned long changedAt = 0;
  static unsigned long pressedAt = 0;
  const unsigned long now = millis();
  const int raw = digitalRead(WIFI_SETUP_BUTTON_PIN);
  if (raw != previousRaw) {
    previousRaw = raw;
    changedAt = now;
  }
  if (now - changedAt < 40) return;
  // Require BOOT to be released once after uploading/booting.
  if (raw == HIGH) armed = true;
  if (raw != stableState) {
    stableState = raw;
    if (raw == LOW) pressedAt = now;
    else if (bootHoldComplete) {
      bootHoldComplete = false;
      Preferences setting;
      bool saved = setting.begin("oled-clock", false);
      // Clear the Wi-Fi reset flag first: losing power in API-only setup must not erase Wi-Fi.
      if (saved) { saved = setting.putBool("wifi-setup", bootWifiMode) == 1 && setting.putBool("api-setup", !bootWifiMode) == 1; setting.end(); }
      if (!saved) {
        networkError = "Loi luu che do BLE";
        return;
      }
      Serial.println("Restarting into BLE setup. Saved replacement MAC is retained.");
      if (displayReady) {
        display.clearDisplay();
        display.setTextSize(1);
        display.setCursor(0, 20);
        display.print("Dang mo cau hinh BLE");
        display.display();
      }
      delay(200);
      // GPIO0 must be HIGH before restart, otherwise the ROM enters download mode.
      ESP.restart();
    }
  }
  if (armed && stableState == LOW && !bootHoldComplete && now - pressedAt >= BOOT_HOLD_MS) {
    bootHoldComplete = true;
    bootWifiMode = false;
    Serial.println("Release BOOT to restart into BLE setup.");
  }
  if (bootHoldComplete && stableState == LOW && now - pressedAt >= WIFI_HOLD_MS) bootWifiMode = true;
}

void drawSetupScreen() {
  display.setTextSize(1);
  display.setCursor(0, 0);
  display.print(apiSetupMode ? "CAU HINH API / BLE" : "CAU HINH WI-FI / BLE");
  display.setCursor(0, 12);
  display.print(provisioningName);
  display.setCursor(0, 24);
  display.printf("Ma: %s", provisioningPop);
  display.setCursor(0, 36);
  display.print(provisioningStatus);
  display.setCursor(0, 48);
  if (temperatureValid) display.printf("T: %.1f C", temperatureC);
  else display.print("T: -- C");
  display.setCursor(0, 56);
  display.print("ESP BLE Provisioning");
}

const char *deliveryLabel(const CloudTelemetry::DisplayStatus &status) {
  using TelemetryHealth::Display;
  if (status.delivery == Display::WorkerStopped) return "Loi tac vu";
  if (status.delivery == Display::Unconfigured) return "Chua cau hinh";
  if (status.delivery == Display::Setup) return "Dang cai dat";
  if (status.deliveryError) return status.deliveryError;
  if (!status.connected) return status.ethernet ? "Mat Ethernet" : "Mat Wi-Fi";
  if (status.delivery == Display::Recovering || (status.mqtt && !status.mqttReady))
    return status.delivery == Display::Waiting ? "Dang ket noi" : "Dang noi lai";
  switch (status.delivery) {
    case Display::Fresh: return "OK";
    case Display::Delayed: return "Gui cham";
    case Display::Offline: return "Mat lien lac";
    default: return "Cho may chu";
  }
}

void drawDashboard(const char *clock, const CloudTelemetry::DisplayStatus &status) {
  constexpr int width = 128;
  constexpr int margin = 4;
  constexpr int fontWidth = 6;
  display.setTextSize(1);
  display.setCursor(margin, 4);
  display.print(clock);
  display.setCursor(79, 4);
  display.print(status.ethernet ? "LAN" : "Wi-Fi");
  if (!status.connected) {
    display.drawLine(116, 4, 123, 11, SSD1306_WHITE);
    display.drawLine(123, 4, 116, 11, SSD1306_WHITE);
  } else if (status.ethernet) {
    display.drawRect(115, 3, 9, 7, SSD1306_WHITE);
    display.drawFastVLine(119, 10, 2, SSD1306_WHITE);
  } else {
    const int rssi = WiFi.RSSI();
    const int bars = rssi >= -55 ? 4 : rssi >= -67 ? 3 : rssi >= -78 ? 2 : 1;
    for (int bar = 0; bar < 4; ++bar) {
      const int height = bar < bars ? 2 + 2 * bar : 1;
      display.fillRect(113 + 3 * bar, 12 - height, 2, height, SSD1306_WHITE);
    }
  }
  display.drawFastHLine(margin, 14, width - 2 * margin, SSD1306_WHITE);

  if (temperatureValid) {
    char reading[12];
    snprintf(reading, sizeof(reading), "%.1f", temperatureC);
    const int digits = strlen(reading);
    const int scale = digits <= 4 ? 4 : 3;
    const int numberWidth = digits * fontWidth * scale;
    const int left = (width - numberWidth - 21) / 2;
    display.setTextSize(scale);
    display.setCursor(left, scale == 4 ? 18 : 21);
    display.print(reading);
    display.drawCircle(left + numberWidth + 3, 23, 2, SSD1306_WHITE);
    display.setTextSize(2);
    display.setCursor(left + numberWidth + 9, 27);
    display.print('C');
  } else {
    const char *sensorLabel = sensorFound ? "Dang do nhiet do" : "Loi cam bien";
    display.setCursor((width - strlen(sensorLabel) * fontWidth) / 2, 29);
    display.print(sensorLabel);
  }

  display.drawFastHLine(margin, 51, width - 2 * margin, SSD1306_WHITE);
  display.setTextSize(1);
  display.setCursor(margin, 55);
  display.print(status.httpFallback ? "TLS DP" : status.mqtt ? "MQTT" : "HTTPS");
  const char *label = deliveryLabel(status);
  const int labelWidth = strlen(label) * fontWidth;
  const bool acknowledged = strcmp(label, "OK") == 0;
  const int labelX = width - margin - labelWidth - (acknowledged ? 4 : 0);
  if (acknowledged) {
    display.fillRoundRect(labelX - 4, 53, labelWidth + 8, 10, 2, SSD1306_WHITE);
    display.setTextColor(SSD1306_BLACK);
  }
  display.setCursor(labelX, 55);
  display.print(label);
  display.setTextColor(SSD1306_WHITE);
}

void setup() {
  Serial.begin(115200);
  delay(1000);
  pinMode(WIFI_SETUP_BUTTON_PIN, INPUT_PULLUP);
#if THERMOLINK_HAS_ETHERNET
  Wire.begin(THERMO_OLED_SDA, THERMO_OLED_SCL);
#else
  Wire.begin(21, 22);
#endif
  Wire.setClock(100000);
  Wire.setTimeOut(100);
  Serial.println("\nOLED test: SDA=21, SCL=22");
  uint8_t oledAddress = 0;
  for (uint8_t address = 1; address < 127; ++address) {
    Wire.beginTransmission(address);
    if (Wire.endTransmission() == 0) {
      Serial.printf("I2C device: 0x%02X\n", address);
      if (oledAddress == 0 && (address == 0x3C || address == 0x3D)) {
        oledAddress = address;
      }
    }
  }
  displayReady = oledAddress && display.begin(SSD1306_SWITCHCAPVCC, oledAddress, false, false);
  if (displayReady) {
    display.clearDisplay();
    display.setTextColor(SSD1306_WHITE);
    display.setTextWrap(false);
  } else Serial.println("OLED unavailable; continuing sensor, network and USB without display.");
  startTemperatureSensor();
  startWiFi();
  if (networkError) Serial.println(networkError);
  CloudTelemetry::begin();
  CloudTelemetry::beginLoopWatchdog();
}

void loop() {
  updateTemperature();
  NetworkConfiguration::poll();
  NetworkConfiguration::expireTransfer();
  updateProvisioning();
  updateBootButton();
  CloudTelemetry::update(!networkError && !provisioningActive && !bootHoldComplete, temperatureValid, temperatureC, temperatureSampledAt, temperatureSampleSequence);
  const bool connected = WiFi.status() == WL_CONNECTED;
  static bool wifiSleepDisabled = false, attemptedSleepChange = false;
  static unsigned long sleepChangeAt = 0;
  if (!connected || provisioningActive || bootHoldComplete) {
    wifiSleepDisabled = false;
    attemptedSleepChange = false;
  } else if (!wifiSleepDisabled && (!attemptedSleepChange || millis() - sleepChangeAt >= 5000)) {
    attemptedSleepChange = true;
    sleepChangeAt = millis();
    wifiSleepDisabled = WiFi.setSleep(false);
    DeviceLog::write(wifiSleepDisabled ? "INFO" : "WARN", "WIFI",
      "Disable modem sleep for telemetry: %s", wifiSleepDisabled ? "OK" : "retry in 5 sec");
  }
  if (connected && !wasConnected) {
    DeviceLog::write("INFO", "WIFI", "connected/restored; IP=%s; RSSI=%d dBm; type=%s", WiFi.localIP().toString().c_str(), (int)WiFi.RSSI(), NetworkConfiguration::isEnterprise() ? "PEAP/MSCHAPV2" : "personal");
    // Vietnam: UTC+7, no daylight saving time. SNTP resyncs automatically.
    configTime(7 * 3600, 0, "pool.ntp.org", "time.google.com", "time.nist.gov");
    DeviceLog::write("INFO", "CLOCK", "waiting for Internet time (NTP)");
  }
  wasConnected = connected;
  if (!connected && !provisioningActive && !networkError && millis() - lastReconnect >= 30000) {
    lastReconnect = millis();
    // Do not interrupt an in-progress connection with a forced reconnect.
    // The driver handles auto-reconnect; this timer only reports status.
    DeviceLog::write("WARN", "WIFI", "waiting for connection; status=%d; see disconnect reason; BOOT 10s to configure", (int)WiFi.status());
  }
  if (!displayReady) { delay(10); return; }
  static unsigned long lastDisplay = 0;
  if (millis() - lastDisplay < 200) {
    delay(10);
    return;
  }
  lastDisplay = millis();
  struct tm localTime = {};
  const bool validTime = getLocalTime(&localTime, 10);
  if (validTime && !timeAvailable) {
    DeviceLog::write("INFO", "CLOCK", "clock ready: Vietnam UTC+7");
    timeAvailable = true;
  }
  display.clearDisplay();
  if (bootHoldComplete || networkError || (provisioningActive && !provisioningSucceeded)) {
    display.setTextSize(1);
    display.setCursor(0, 0);
    if (bootHoldComplete) {
      display.print("THA NUT BOOT");
      display.setCursor(0, 16);
      display.print(bootWifiMode ? "Doi Wi-Fi + API" : "Doi API, giu Wi-Fi");
      display.setCursor(0, 32); display.print(bootWifiMode ? "Tha nut de tiep tuc" : "Giu 10s: doi Wi-Fi");
    } else if (networkError) {
      display.print(networkError);
      display.setCursor(0, 16);
      display.print("BOOT5s:API 10s:WiFi");
      display.setCursor(0, 32);
      if (temperatureValid) display.printf("T: %.1f C", temperatureC);
    } else {
      drawSetupScreen();
    }
    display.display();
    delay(10);
    return;
  }
  char clockText[6] = "--:--";
  if (validTime) strftime(clockText, sizeof(clockText), "%H:%M", &localTime);
  drawDashboard(clockText, CloudTelemetry::displayStatus(connected));
  display.display();
  delay(10);
}
