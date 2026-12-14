#!/bin/sh
# Run only in a temporary helper sharing the broker's network namespace.
# No broker configuration or credential files are mounted into the helper.
set -eu
if ! command -v tcpdump >/dev/null 2>&1; then
    timeout 120 apk add --no-cache tcpdump > /capture/setup.log 2>&1
fi
exec timeout "${CAPTURE_SECONDS:-1800}" tcpdump -p -i any -s 128 -U -C 10 -W 6 -w /capture/broker.pcap 'tcp port 8883'
