"""Record ESP serial diagnostics continuously without changing device settings."""
import argparse
import json
import os
import re
import signal
import sys
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

import serial

ZONE = timezone(timedelta(hours=7))


def timestamp():
    return datetime.now(ZONE).isoformat(timespec='milliseconds')


def write_status(directory, state):
    temporary = directory / 'status.tmp'
    temporary.write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding='utf-8')
    # Windows readers/AV can briefly open the destination without delete sharing.
    # A status display collision must not stop the independent serial recording.
    for attempt in range(4):
        try:
            temporary.replace(directory / 'status.json')
            return True
        except PermissionError:
            if attempt < 3:
                time.sleep(0.05)
    print('Status replacement is temporarily blocked; recording continues.', file=sys.stderr, flush=True)
    return False


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', default='COM5')
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--duration-seconds', type=float, default=0,
                        help='0 records until Ctrl+C or a STOP file in the output directory.')
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    started = time.monotonic()
    state = dict(pid=os.getpid(), port=args.port, startedAt=timestamp(), state='STARTING',
                 lines=0, warnings=0, bootMessages=0, lastLineAt=None, lastDiagnostic=None)
    stopping = False

    def stop(*_):
        nonlocal stopping
        stopping = True

    signal.signal(signal.SIGINT, stop)
    signal.signal(signal.SIGTERM, stop)

    def save_state():
        state['updatedAt'] = timestamp()
        write_status(args.output, state)

    with (args.output / 'serial.jsonl').open('a', encoding='utf-8', buffering=1) as records, \
            (args.output / 'serial.log').open('a', encoding='utf-8', buffering=1) as readable:
        def record(text, category='serial'):
            at = timestamp()
            records.write(json.dumps(dict(at=at, category=category, text=text), ensure_ascii=False) + '\n')
            readable.write(f'{at} [{category}] {text}\n')

        port = None
        last_wait_notice = 0
        last_snapshot = 0
        next_status = 0
        opened_at = 0
        initial_snapshot = False
        buffer = bytearray()
        try:
            while not stopping and not (args.output / 'STOP').exists():
                now = time.monotonic()
                if args.duration_seconds and now - started >= args.duration_seconds:
                    break
                if now >= next_status:
                    save_state()
                    next_status = now + 2
                if port is None:
                    candidate = serial.Serial(port=None, baudrate=115200, timeout=0.25, write_timeout=2)
                    candidate.dtr = False
                    candidate.rts = False
                    candidate.port = args.port
                    try:
                        candidate.open()
                    except (serial.SerialException, OSError) as error:
                        candidate.close()
                        state['state'] = 'WAITING_FOR_PORT'
                        state['portError'] = str(error)
                        if now - last_wait_notice >= 30:
                            notice = f'Waiting for {args.port}: {error}'
                            record(notice, 'collector')
                            print(notice, flush=True)
                            last_wait_notice = now
                        time.sleep(1)
                        continue
                    port = candidate
                    state['state'] = 'RECORDING'
                    state.pop('portError', None)
                    opened_at = now
                    initial_snapshot = False
                    buffer.clear()
                    record(f'Opened {args.port}; 115200 baud; DTR/RTS false; no reset/configuration commands.', 'collector')
                    print(f'RECORDING {args.port} -> {args.output.resolve()}', flush=True)
                    save_state()
                try:
                    if not initial_snapshot and now - opened_at >= 1:
                        port.write(b'log show\ncloud status\n')
                        port.flush()
                        record('Requested log show and cloud status.', 'collector')
                        initial_snapshot = True
                        last_snapshot = now
                    chunk = port.read(max(1, min(port.in_waiting, 4096)))
                    if chunk:
                        buffer.extend(chunk)
                    while b'\n' in buffer:
                        raw, _, rest = buffer.partition(b'\n')
                        buffer[:] = rest
                        line = raw.decode('utf-8', errors='replace').rstrip('\r')
                        if not line:
                            continue
                        record(line)
                        state['lines'] += 1
                        state['lastLineAt'] = timestamp()
                        if '[BOOT]' in line:
                            state['bootMessages'] += 1
                        warning = bool(re.search(r'\[(WARN|ERROR)\]|panic|Guru Meditation|watchdog', line, re.I))
                        if warning:
                            state['warnings'] += 1
                        if line.startswith(('[+', 'Cloud API:', 'LOG_')):
                            state['lastDiagnostic'] = line
                            print(line, flush=True)
                        if warning and now - last_snapshot >= 90:
                            port.write(b'log show\ncloud status\n')
                            port.flush()
                            record('Requested diagnostics after warning.', 'collector')
                            last_snapshot = now
                    if len(buffer) > 65536:
                        record(buffer.decode('utf-8', errors='replace'), 'unterminated')
                        buffer.clear()
                except (serial.SerialException, OSError) as error:
                    record(f'Serial I/O interrupted: {error}', 'collector')
                    print(f'Serial I/O interrupted: {error}', flush=True)
                    port.close()
                    port = None
                    state['state'] = 'RECONNECTING'
                    time.sleep(1)
        finally:
            if port is not None:
                port.close()
            state['state'] = 'STOPPED'
            state['stoppedAt'] = timestamp()
            record('Collector stopped; serial port released.', 'collector')
            save_state()
    return 0


if __name__ == '__main__':
    sys.exit(main())
