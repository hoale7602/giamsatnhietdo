#!/bin/sh
set -eu
mkdir -p /tmp/wifi /tmp/mqtt
# Copy production headers verbatim; only hardware/SDK boundaries are substituted.
cp /firmware/TelemetryWifi.h /firmware/TelemetryHealth.h /tmp/wifi/
cp /firmware/TelemetryMqttAsync.h /firmware/TelemetryHealth.h /tmp/mqtt/
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I/tmp/wifi -I/harness /harness/wifi_session.cpp -o /tmp/test-wifi
/tmp/test-wifi
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I/tmp/mqtt -I/harness -I/arduino-json /harness/mqtt_owner.cpp -o /tmp/test-mqtt
/tmp/test-mqtt
cp /firmware/TelemetryFlash.h /tmp/wifi/
g++ -std=c++17 -Wall -Wextra -Werror -I/tmp/wifi -I/harness /harness/flash_buffer.cpp -o /tmp/test-flash
/tmp/test-flash
