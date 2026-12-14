Firmware coordination regressions

From the project root on Windows with MSVC and ArduinoJson installed:
  powershell/pwsh -File tools/test_firmware_host.ps1
Override -ArduinoJsonInclude if Arduino libraries are stored elsewhere.

The runner copies production TelemetryWifi.h, TelemetryMqttAsync.h and
TelemetryHealth.h verbatim into isolated build directories. Only the Wi-Fi,
RTOS/clock and inner MQTT SDK Session boundaries are substituted. ArduinoJson
is the actual installed library. These are host tests, not AP/TLS hardware tests.

wifi_session.cpp injects an 8469 ms delay before executing Wi-Fi recovery,
checks that Connecting suppresses overlapping operations, handles GOT_IP,
and adopts an SDK/core-owned attempt for a bounded interval.

mqtt_owner.cpp uses real concurrent threads and a delayed fake SDK. It checks
bounded caller wait, immutable sample identity, late ACK reuse, responsiveness
during an 8469 ms destroy, generation isolation and single-thread SDK ownership.

flash_buffer.cpp runs production TelemetryFlash.h against an in-memory filesystem.
It covers quarantine collisions, retry rotation and matching acknowledgements.

run.sh supports the same tests on Linux with g++, headers mounted at /firmware,
this directory at /harness and ArduinoJson/src at /arduino-json. No broker,
production credentials or device access is needed.
