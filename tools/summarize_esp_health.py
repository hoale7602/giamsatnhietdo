"""Summarize live ESP memory samples per boot; exclude replayed log show entries."""
import argparse
import json
import re
from pathlib import Path


def summarize(records):
    sessions = []
    current = None
    in_dump = False
    previous_uptime = None
    reset_pending = False
    for record in records:
        if record.get('category') != 'serial':
            continue
        line = record['text']
        if line.startswith('LOG_BEGIN'):
            in_dump = True
            continue
        if line == 'LOG_END':
            in_dump = False
            continue
        # A real reset can interrupt a dump before LOG_END.
        if line.startswith(('rst:', 'ESP-ROM:', 'ets ')):
            in_dump = False
            reset_pending = True
            continue
        if in_dump:
            continue
        match = re.search(r'\[\+(\d+)s\]', line)
        if not match:
            continue
        uptime = int(match[1])
        # Task output may interleave by one second. Larger drops or a ROM
        # reset marker identify a new observed boot, not a gradual heap decline.
        if current is None or reset_pending or (previous_uptime is not None and uptime + 2 < previous_uptime):
            current = dict(firstObservedAt=record['at'], firstUptime=uptime,
                           lastUptime=uptime, memory={}, recoveryRequests=0)
            sessions.append(current)
            reset_pending = False
        previous_uptime = uptime
        current['lastUptime'] = max(current['lastUptime'], uptime)
        if '[RECOVERY]' in line:
            current['recoveryRequests'] += 1
        if '[BOOT]' in line and 'Firmware ' in line:
            current['firmware'] = line.split('Firmware ', 1)[1].split(';', 1)[0]
        fields = {}
        if '[HEALTH]' in line:
            fields = {key: int(value) for key, value in re.findall(r'\b(heap|min|largest|stackFree)=(\d+)', line)}
        else:
            match = re.search(r'free heap=(\d+)', line)
            if match:
                # ACK and HEALTH are sampled at different points in request
                # allocation; do not combine their baselines.
                fields['ackHeap'] = int(match[1])
        for key, value in fields.items():
            metric = current['memory'].setdefault(key, dict(count=0, first=value, last=value, minimum=value, maximum=value))
            metric.update(count=metric['count'] + 1, last=value,
                          minimum=min(metric['minimum'], value), maximum=max(metric['maximum'], value))
            metric['delta'] = value - metric['first']
    return dict(observedSessions=sessions,
                note='Only live entries; log show replay excluded. Heap deltas alone do not prove or exclude a leak. '
                     'Compare same workload over hours/days; min is the lifetime low-water mark, not current free heap.')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('recording', type=Path, help='serial.jsonl file')
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()

    def records():
        with args.recording.open(encoding='utf-8') as source:
            for line in source:
                try:
                    yield json.loads(line)
                except json.JSONDecodeError:
                    continue  # Collector may still be writing the final line.

    result = json.dumps(summarize(records()), ensure_ascii=False, indent=2)
    if args.output:
        args.output.write_text(result + '\n', encoding='utf-8')
    print(result)


if __name__ == '__main__':
    main()
