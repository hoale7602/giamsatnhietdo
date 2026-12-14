#pragma once
#include <esp_tls.h>
#include <mbedtls/ssl.h>
#include <mbedtls/x509_crt.h>
#include <time.h>
#include "TelemetryHealth.h"
#if __has_include("MqttCa.local.h")
#include "MqttCa.local.h"
#else
static constexpr char MQTT_CA_PEM[] = "";
#endif

namespace TelemetryTls {
// Shared, immutable trust anchor. The worker initializes it before starting either client.
static mbedtls_x509_crt ca;
static bool initialized = false;
inline bool init() {
  if (initialized) return true;
  if (!MQTT_CA_PEM[0]) return false;
  mbedtls_x509_crt_init(&ca);
  initialized = mbedtls_x509_crt_parse(&ca, reinterpret_cast<const unsigned char *>(MQTT_CA_PEM),
                                      strlen(MQTT_CA_PEM) + 1) == 0;
  if (!initialized) mbedtls_x509_crt_free(&ca);
  return initialized;
}
inline uint64_t dateKey(const mbedtls_x509_time &v) {
  return TelemetryHealth::dateKey(v.year, v.mon, v.day, v.hour, v.min, v.sec);
}
inline uint64_t utcKey(time_t now) {
  struct tm t{};
  if (!gmtime_r(&now, &t)) return 0;
  return TelemetryHealth::dateKey(t.tm_year + 1900, t.tm_mon + 1, t.tm_mday, t.tm_hour, t.tm_min, t.tm_sec);
}
inline int verifyDate(void *, mbedtls_x509_crt *crt, int, uint32_t *flags) {
  const auto now = utcKey(time(nullptr));
  if (now < dateKey(crt->valid_from)) *flags |= MBEDTLS_X509_BADCERT_FUTURE;
  if (now > dateKey(crt->valid_to)) *flags |= MBEDTLS_X509_BADCERT_EXPIRED;
  return 0; // Preserve all chain, host and other verification failures.
}
inline esp_err_t attach(void *conf) {
  if (!initialized || !conf) return ESP_FAIL;
  auto *ssl = static_cast<mbedtls_ssl_config *>(conf);
  mbedtls_ssl_conf_authmode(ssl, MBEDTLS_SSL_VERIFY_REQUIRED);
  mbedtls_ssl_conf_ca_chain(ssl, &ca, nullptr);
  mbedtls_ssl_conf_verify(ssl, verifyDate, nullptr);
  return ESP_OK;
}

// One nonblocking TLS connection per HTTP/1.0 transaction. No plaintext fallback.
class Connection {
  esp_tls_t *tls = nullptr;
  bool open = false;
  uint8_t rx[256];
  size_t pos = 0, end = 0;
public:
  int error = 0;
  uint32_t flags = 0;
  size_t sent = 0, received = 0;
  Connection() = default;
  Connection(const Connection &) = delete;
  ~Connection() { stop(); }
  void stop() {
    if (tls) esp_tls_conn_destroy(tls);
    tls = nullptr; open = false;
  }
  bool connect(const char *host, uint16_t port, unsigned long budget, bool clockOnly) {
    const auto start = millis();
    if (!init() || !(tls = esp_tls_init())) { error = ESP_ERR_NO_MEM; return false; }
    esp_tls_cfg_t cfg{};
    cfg.non_block = true;
    cfg.timeout_ms = budget;
    // Clock bootstrap uses the same private CA and hostname. Never send a
    // credential here. Validate the peer dates against the returned clock below.
    if (clockOnly) {
      cfg.cacert_buf = reinterpret_cast<const unsigned char *>(MQTT_CA_PEM);
      cfg.cacert_bytes = strlen(MQTT_CA_PEM) + 1;
    } else cfg.crt_bundle_attach = attach;
    while (millis() - start < budget) {
      int rc = esp_tls_conn_new_async(host, strlen(host), port, &cfg, tls);
      if (rc == 1) { open = true; return true; }
      if (rc < 0) {
        int stack = 0, verify = 0;
        esp_tls_error_handle_t handle = nullptr;
        error = errno;
        if (esp_tls_get_error_handle(tls, &handle) == ESP_OK) {
          int why = esp_tls_get_and_clear_last_error(handle, &stack, &verify);
          flags = uint32_t(verify);
          if (stack || why) error = stack ? stack : why;
        }
        return false;
      }
      vTaskDelay(pdMS_TO_TICKS(10));
    }
    error = ETIMEDOUT;
    return false;
  }
  bool validClock(time_t seconds) {
    auto *ssl = static_cast<mbedtls_ssl_context *>(esp_tls_get_ssl_context(tls));
    auto *peer = ssl ? mbedtls_ssl_get_peer_cert(ssl) : nullptr;
    auto now = utcKey(seconds);
    if (!peer || now < dateKey(ca.valid_from) || now > dateKey(ca.valid_to)) return false;
    for (; peer; peer = peer->next)
      if (now < dateKey(peer->valid_from) || now > dateKey(peer->valid_to)) return false;
    return true;
  }
  bool connected() const { return open; }
  int write(const char *data, size_t size) {
    int n = esp_tls_conn_write(tls, data, size);
    if (n == ESP_TLS_ERR_SSL_WANT_WRITE || n == ESP_TLS_ERR_SSL_WANT_READ) return 0;
    if (n <= 0) { error = n; open = false; return -1; }
    sent += n; return n;
  }
  bool available() {
    if (pos < end) return true;
    if (!open) return false;
    int n = esp_tls_conn_read(tls, rx, sizeof(rx));
    if (n == ESP_TLS_ERR_SSL_WANT_READ || n == ESP_TLS_ERR_SSL_WANT_WRITE) return false;
    if (n <= 0) {
      open = false;
      if (n != MBEDTLS_ERR_SSL_PEER_CLOSE_NOTIFY) error = n;
      return false;
    }
    pos = 0; end = n; received += n;
    return true;
  }
  char read() { return char(rx[pos++]); }
};
}
