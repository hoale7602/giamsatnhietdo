"""Correlate recorded ESP request failures with backend logs and optional JVM snapshots."""
import argparse
import json
import re
import subprocess
import time
from datetime import datetime, timezone
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--recording', type=Path, required=True)
    parser.add_argument('--backend-log', type=Path, required=True)
    parser.add_argument('--follow', action='store_true')
    parser.add_argument('--backend-pid', type=int)
    parser.add_argument('--jcmd', type=Path)
    args = parser.parse_args()
    events = {}
    pending = None
    in_dump = False
    captures = 0
    offset = 0
    output = args.recording / 'analysis.json'
    last_backend = ''
    while True:
        with (args.recording / 'serial.jsonl').open(encoding='utf-8') as source:
            source.seek(offset)
            while True:
                position = source.tell()
                raw = source.readline()
                if not raw:
                    offset = source.tell()
                    break
                try:
                    record = json.loads(raw)
                except json.JSONDecodeError:
                    offset = position
                    break
                if record['category'] != 'serial':
                    continue
                line = record['text']
                if line.startswith('LOG_BEGIN'):
                    in_dump = True
                elif line == 'LOG_END':
                    in_dump = False
                if '[WARN][API]' in line and 'failed: HTTP' in line:
                    pending = dict(observedAt=record['at'], warning=line, historical=in_dump)
                elif '[DIAG]' in line and pending is not None:
                    match = re.search(r'rid=([a-f0-9-]+)', line)
                    if match:
                        rid = match[1]
                        if rid not in events:
                            fields = dict(re.findall(r'(phase|tcpMs|firstByteMs|errno|stackMin)=([^ ]+)', line))
                            events[rid] = dict(rid=rid, **pending, diagnostics=fields, snapshots=[])
                            print(json.dumps(dict(event='ESP_FAILURE', **events[rid]), ensure_ascii=False), flush=True)
                        pending = None
        backend = args.backend_log.read_text(encoding='utf-8', errors='replace')
        if backend != last_backend:
            for line in backend.splitlines():
                match = re.search(r'ingest end rid=([a-f0-9-]+) ', line)
                if match and match[1] in events:
                    event = events[match[1]]
                    if 'backend' not in event:
                        fields = dict(re.findall(r'(status|totalMs|lastPhase|failure)=([^ ]+)', line))
                        thread = re.search(r'\[(http-nio[^\]]+)\]', line)
                        event['backend'] = dict(at=line.split(' ')[0], thread=thread[1] if thread else None,
                                                **fields, log=line)
                        print(json.dumps(dict(event='BACKEND_MATCH', rid=match[1], **event['backend']), ensure_ascii=False), flush=True)
            last_backend = backend
        if args.follow and args.backend_pid and args.jcmd and captures < 80:
            for rid, event in events.items():
                age = (datetime.now(timezone.utc) - datetime.fromisoformat(event['observedAt'])).total_seconds()
                number = len(event['snapshots'])
                due = (number == 0 and 0 <= age <= 5) or (number == 1 and 7 <= age <= 13)
                if event['historical'] or 'backend' in event or not due:
                    continue
                at = datetime.now().astimezone().isoformat(timespec='milliseconds')
                path = args.recording / f'thread-{rid}-{number + 1}.txt'
                try:
                    result = subprocess.run([str(args.jcmd), str(args.backend_pid), 'Thread.print', '-l'],
                                            capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=8)
                    path.write_text(result.stdout + result.stderr, encoding='utf-8')
                    busy = []
                    for block in re.split(r'\n(?=")', result.stdout):
                        if block.startswith('"http-nio') and re.search(r'Http11InputBuffer|ServletInputStream|InputBuffer.realReadBytes|FirebaseTemperatureStore', block):
                            busy.append(block)
                    event['snapshots'].append(dict(at=at, path=str(path.resolve()), exitCode=result.returncode,
                                                    busyHttpThreads=busy))
                    captures += 1
                    print(json.dumps(dict(event='JVM_SNAPSHOT', rid=rid, path=str(path), busyThreads=len(busy))), flush=True)
                except (OSError, subprocess.TimeoutExpired) as error:
                    event['snapshots'].append(dict(at=at, error=str(error)))
        summary = dict(updatedAt=datetime.now().astimezone().isoformat(timespec='milliseconds'),
                       uniqueFailedRequests=len(events), backendMatches=sum('backend' in e for e in events.values()),
                       jvmSnapshots=captures, events=list(events.values()))
        temporary = output.with_suffix('.tmp')
        temporary.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding='utf-8')
        temporary.replace(output)
        if not args.follow or (args.recording / 'STOP').exists():
            break
        time.sleep(0.5)


if __name__ == '__main__':
    main()
