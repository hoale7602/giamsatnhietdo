"""Summarize per-sample ESP outcomes without counting log replay as new traffic."""
import argparse
import json
import math
import re
from pathlib import Path

DELIVERY = re.compile(r'\[DELIVERY\] id=([a-f0-9]{32}-\d+) code=(-?\d+) via=(MQTT|HTTP) ageMs=(-?\d+) ms=(\d+)')


def summarize(records):
    samples = {}
    replay = False
    observations = 0
    first_at = last_at = None
    for record in records:
        if record.get('category') != 'serial':
            continue
        line = record.get('text', '')
        if line.startswith('LOG_BEGIN'):
            replay = True
        elif line == 'LOG_END' or line.startswith(('rst:', 'ESP-ROM:', 'ets ')):
            replay = False
        if replay:
            continue
        match = DELIVERY.search(line)
        if not match:
            continue
        identity, code, via, age, elapsed = match.groups()
        code, age, elapsed = int(code), int(age), int(elapsed)
        observations += 1
        first_at = first_at or record.get('at')
        last_at = record.get('at')
        sample = samples.setdefault(identity, {'attempts': 0, 'acknowledged': False, 'pendingObserved': False, 'failureObserved': False})
        sample['attempts'] += 1
        sample['pendingObserved'] |= code == -6
        sample['failureObserved'] |= code != 200 and code != -6
        if code == 200 and not sample['acknowledged']:
            sample.update(acknowledged=True, ageMs=age, transport=via)
    ages = sorted(s['ageMs'] for s in samples.values() if s['acknowledged'] and s['ageMs'] >= 0)
    def percentile(p):
        return ages[max(0, math.ceil(len(ages) * p) - 1)] if ages else None
    return {'firstObservedAt': first_at, 'lastObservedAt': last_at, 'observations': observations,
            'uniqueSamplesAttempted': len(samples), 'acknowledged': sum(s['acknowledged'] for s in samples.values()),
            'pendingOrUnconfirmed': sum(not s['acknowledged'] for s in samples.values()),
            'acknowledgedAfterPendingOrFailure': sum(s['acknowledged'] and (s['pendingObserved'] or s['failureObserved']) for s in samples.values()),
            'ageMs': {'p50': percentile(.5), 'p95': percentile(.95), 'p99': percentile(.99)},
            'note': 'Unconfirmed does not prove data loss. Includes attempted live samples only, not all sensor reads or minutes without attempts. Check SQL for coverage and original receipt times.'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('recording', type=Path)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    def records():
        for line in args.recording.read_text(encoding='utf-8').splitlines():
            try:
                yield json.loads(line)
            except json.JSONDecodeError:
                continue
    result = json.dumps(summarize(records()), indent=2, ensure_ascii=False)
    if args.output:
        args.output.write_text(result + '\n', encoding='utf-8')
    print(result)


if __name__ == '__main__':
    main()
