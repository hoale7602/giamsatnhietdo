"""Exercise USB-only disconnect/STA restart diagnostics without changing credentials."""
import argparse
import json
import math
import re
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
import serial
from watch_esp_serial import write_status

ZONE = timezone(timedelta(hours=7))

def timestamp():
    return datetime.now(ZONE).isoformat(timespec='milliseconds')

class DirectEvents:
    def __init__(self):
        self.replay = False

    def accept(self, text):
        if text.startswith('LOG_BEGIN'):
            self.replay = True
            return None
        if text == 'LOG_END':
            self.replay = False
            return None
        if text.startswith(('rst:', 'ets ', 'ESP-ROM:')):
            self.replay = False
            return ('reset', {})
        if self.replay:
            return None
        match = re.search(r'\[WIFI_TEST\] begin mode=(disconnect|restart)\b', text)
        if match:
            return ('begin', {'mode': match[1]})
        if '[WIFI_RECOVERY] step=GOT_IP ' in text:
            return ('ready', {})
        if '[WIFI_RECOVERY] configuration_verified=1;' in text:
            return ('configuration', {})
        if 'WIFI_TEST_REJECTED' in text:
            return ('rejected', {})
        match = re.search(r'\[DELIVERY\] id=([a-f0-9]{32}-\d+) code=200 via=(MQTT|HTTP) ageMs=(\d+)', text)
        if match and int(match[3]) < 10000:
            return ('fresh_ack', {'sampleId': match[1], 'via': match[2], 'ageMs': int(match[3])})
        return None

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', default='COM5')
    parser.add_argument('--expected-device-id', required=True)
    parser.add_argument('--cycles', type=int, default=20)
    parser.add_argument('--modes', nargs='+', choices=['disconnect', 'restart'], default=['disconnect', 'restart'])
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    if not 1 <= args.cycles <= 20:
        parser.error('Use 1..20 cycles per mode')
    args.output.mkdir(parents=True, exist_ok=True)
    if (args.output / 'status.json').exists():
        parser.error('Choose a new recording directory')
    state = {'state': 'STARTING', 'startedAt': timestamp(), 'planned': args.cycles * len(args.modes),
             'completed': 0, 'unexpectedResets': 0, 'scope': 'USB diagnostics; not AP-off/authentication fault proof'}
    results = []
    protocol = DirectEvents()
    connection = serial.Serial(port=None, baudrate=115200, timeout=.2, write_timeout=2)
    connection.dtr = False
    connection.rts = False
    connection.port = args.port
    buffer = bytearray()
    next_status = 0
    device_confirmed = False
    baseline = False
    current = None
    latest_ack = None
    fresh_counter = 0
    last_request = -100
    with (args.output / 'serial.jsonl').open('a', encoding='utf-8', buffering=1) as records, \
            (args.output / 'serial.log').open('a', encoding='utf-8', buffering=1) as readable:
        def record(text, category='serial'):
            at = timestamp()
            records.write(json.dumps({'at': at, 'category': category, 'text': text}, ensure_ascii=False) + '\n')
            readable.write(f'{at} [{category}] {text}\n')

        def read_once():
            nonlocal next_status, buffer, device_confirmed, latest_ack, fresh_counter
            if (args.output / 'STOP').exists():
                raise RuntimeError('Stopped by STOP marker')
            now = time.monotonic()
            if now >= next_status:
                state['updatedAt'] = timestamp()
                write_status(args.output, state)
                next_status = now + 2
            buffer.extend(connection.read(max(1, min(connection.in_waiting, 4096))))
            while b'\n' in buffer:
                raw, _, rest = buffer.partition(b'\n')
                buffer = bytearray(rest)
                text = raw.decode('utf-8', errors='replace').rstrip('\r')
                if not text:
                    continue
                record(text)
                if text.startswith('Cloud API:'):
                    if f'Device: {args.expected_device_id} |' not in text:
                        raise RuntimeError('USB device identity does not match expected device')
                    device_confirmed = True
                event = protocol.accept(text)
                if event is None:
                    continue
                kind, values = event
                at = time.monotonic()
                if kind == 'reset' and baseline:
                    state['unexpectedResets'] += 1
                    raise RuntimeError('Unexpected MCU reset during Wi-Fi recovery tests')
                if kind == 'fresh_ack':
                    fresh_counter += 1
                    latest_ack = at
                if current is not None:
                    if kind == 'rejected':
                        raise RuntimeError('ESP rejected the diagnostic command')
                    if kind == 'begin' and values['mode'] == current['mode']:
                        current['began'] = at
                    elif kind == 'configuration' and 'began' in current:
                        current['configurationVerified'] = True
                    elif kind == 'ready' and 'began' in current and 'ready' not in current:
                        current['ready'] = at
                        current['gotIpAt'] = timestamp()
                    elif kind == 'fresh_ack' and 'ready' in current and 'sampleId' not in current:
                        current.update(values)
                        current['ackAt'] = timestamp()
                        current['fromRequestMs'] = round((at-current['sent'])*1000)
                        current['fromGotIpMs'] = round((at-current['ready'])*1000)
            if len(buffer) > 65536:
                raise RuntimeError('Unexpected unterminated serial output')

        try:
            connection.open()
            record(f'Opened {args.port}; DTR/RTS false; no MCU reset.', 'test')
            connection.write(b'log show\ncloud status\n')
            deadline = time.monotonic() + 75
            while not (device_confirmed and latest_ack is not None):
                if time.monotonic() > deadline:
                    raise RuntimeError('No valid identity and fresh baseline ACK within 75 seconds')
                read_once()
            baseline = True
            state['state'] = 'TESTING'
            for mode in args.modes:
                for cycle in range(1, args.cycles+1):
                    # Let two fresh samples through between faults; USB diagnostic
                    # commands are independently rate limited by the firmware.
                    wanted = fresh_counter + 2
                    deadline = time.monotonic() + 75
                    while fresh_counter < wanted or time.monotonic()-last_request < 10:
                        if time.monotonic() > deadline:
                            raise RuntimeError('Could not establish a fresh interval between faults')
                        read_once()
                    current = {'mode': mode, 'cycle': cycle, 'requestedAt': timestamp(), 'sent': time.monotonic()}
                    state['currentMode'] = mode
                    state['currentCycle'] = cycle
                    command = f'cloud wifi-test {mode}'
                    record(command, 'test')
                    connection.write((command+'\n').encode())
                    connection.flush()
                    last_request = current['sent']
                    deadline = last_request + 75
                    while 'sampleId' not in current:
                        if time.monotonic() > deadline:
                            raise RuntimeError(f'{mode} cycle {cycle}: no fresh ACK within 75 seconds of diagnostic request')
                        read_once()
                    if mode == 'restart' and not current.get('configurationVerified'):
                        raise RuntimeError('STA restart lacked configuration/MAC verification')
                    result = {k:v for k,v in current.items() if k not in ('sent','began','ready')}
                    results.append(result)
                    with (args.output / 'cycles.jsonl').open('a', encoding='utf-8') as output:
                        output.write(json.dumps(result)+'\n')
                    state['completed'] = len(results)
                    print(json.dumps(result), flush=True)
                    if result['fromGotIpMs'] > 30000:
                        raise RuntimeError(f'{mode} cycle {cycle}: fresh recovery exceeded 30 seconds after GOT_IP')
                    current = None
            state['state'] = 'COMPLETED'
        except Exception as error:
            state['state'] = 'FAILED'
            state['error'] = str(error)
            if current is not None and 'sampleId' not in current:
                # Preserve censored failures too: an absent ACK must not vanish
                # from the report just because latency could not be completed.
                failed_at = time.monotonic()
                state['incompleteCycle'] = {
                    k: v for k, v in current.items()
                    if k not in ('sent', 'began', 'ready')
                }
                state['incompleteCycle']['waitFromRequestMs'] = round((failed_at-current['sent'])*1000)
                if 'ready' in current:
                    state['incompleteCycle']['waitAfterGotIpMs'] = round((failed_at-current['ready'])*1000)
            record(str(error), 'test')
        finally:
            if connection.is_open:
                connection.close()
            state['finishedAt'] = timestamp()
            write_status(args.output, state)
    summary = {'state': state['state'], 'unexpectedResets': state['unexpectedResets'], 'modes': {}}
    for mode in args.modes:
        values = sorted(r['fromGotIpMs'] for r in results if r['mode'] == mode)
        p95 = values[math.ceil(len(values)*.95)-1] if values else None
        maximum = max(values) if values else None
        summary['modes'][mode] = {'count': len(values), 'p95Ms': p95, 'maxMs': maximum,
                                  'latencyGatePassed': len(values) == args.cycles and maximum <= 30000}
    if state['state'] == 'COMPLETED' and not all(m['latencyGatePassed'] for m in summary['modes'].values()):
        state['state'] = summary['state'] = 'FAILED'
        state['error'] = 'Fresh recovery exceeded 30 seconds after GOT_IP'
        write_status(args.output, state)
    summary['scope'] = state['scope']
    (args.output / 'summary.json').write_text(json.dumps(summary, indent=2)+'\n', encoding='utf-8')
    print(json.dumps(summary, indent=2))
    return 0 if state['state']=='COMPLETED' else 1

if __name__ == '__main__':
    raise SystemExit(main())
