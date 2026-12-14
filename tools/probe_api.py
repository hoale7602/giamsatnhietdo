"""Read-only HTTP/1.0 probe. No device secret, login, Firebase write or telemetry upload."""
import argparse
from collections import Counter
from datetime import datetime, timezone
import http.client
import ipaddress
import json
import re
import socket
import time
from urllib.parse import urlsplit
import uuid


def api_address(value):
    parsed = urlsplit(value)
    if parsed.scheme != 'http' or parsed.username or parsed.password or parsed.query or parsed.fragment or parsed.path not in ('', '/'):
        raise ValueError('Use http://LAN_IP:8080 without credentials, path or query.')
    host = parsed.hostname
    if host == 'localhost':
        host = '127.0.0.1'
    address = ipaddress.IPv4Address(host)
    if not (address.is_loopback or address in ipaddress.IPv4Network('10.0.0.0/8') or address in ipaddress.IPv4Network('172.16.0.0/12') or address in ipaddress.IPv4Network('192.168.0.0/16')):
        raise ValueError('Use a loopback or private LAN IPv4 address.')
    port = parsed.port if parsed.port is not None else 80
    if not 1 <= port <= 65535:
        raise ValueError('Invalid port.')
    return str(address), port


def probe(host, port, timeout=5.0):
    started = time.monotonic()
    result = {'timeUtc': datetime.now(timezone.utc).isoformat(), 'rid': 'probe-' + uuid.uuid4().hex,
              'host': host, 'port': port, 'phase': 'CONNECT', 'kind': None,
              'tcpMs': None, 'headersMs': None, 'totalMs': None, 'httpStatus': None,
              'serverRid': None, 'errno': None}
    connection = None
    response = None
    try:
        connection = socket.create_connection((host, port), timeout=timeout)
        result['tcpMs'] = round((time.monotonic() - started) * 1000)
        result['phase'] = 'WRITE'
        request = (f'GET /api/ingest/status HTTP/1.0\r\nHost: {host}:{port}\r\n'
                   f'X-Request-Id: {result["rid"]}\r\nConnection: close\r\n\r\n')
        connection.sendall(request.encode('ascii'))
        result['phase'] = 'RESPONSE_HEADERS'
        response = http.client.HTTPResponse(connection)
        response.begin()
        result['headersMs'] = round((time.monotonic() - started) * 1000)
        result['httpStatus'] = response.status
        server_rid = response.getheader('X-Request-Id', '')
        result['serverRid'] = server_rid if re.fullmatch(r'[A-Za-z0-9-]{8,48}', server_rid) else None
        result['phase'] = 'RESPONSE_BODY'
        # Read fully when Content-Length is known, so truncated bodies are detected.
        if response.length is not None and response.length <= 4096:
            response.read()
        else:
            if len(response.read(4097)) > 4096:
                result['kind'] = 'OVERSIZED_RESPONSE'
                return result
        result['kind'] = 'HTTP_401_EXPECTED' if response.status == 401 else 'HTTP_UNEXPECTED_STATUS'
        result['phase'] = 'DONE'
    except (TimeoutError, socket.timeout):
        result['kind'] = 'TIMEOUT'
    except http.client.IncompleteRead:
        result['kind'] = 'INCOMPLETE_BODY'
    except http.client.RemoteDisconnected:
        result['kind'] = 'PEER_CLOSED'
    except http.client.BadStatusLine:
        result['kind'] = 'INVALID_HTTP'
    except http.client.HTTPException:
        result['kind'] = 'INVALID_HTTP'
    except OSError as error:
        result['kind'] = 'SOCKET_ERROR'
        result['errno'] = error.errno
    finally:
        if response is not None:
            response.close()
        if connection is not None:
            connection.close()
        result['totalMs'] = round((time.monotonic() - started) * 1000)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--api', required=True)
    parser.add_argument('--samples', type=int, default=30)
    parser.add_argument('--interval', type=float, default=2.0)
    parser.add_argument('--timeout', type=float, default=5.0)
    parser.add_argument('--output', help='Optional JSONL log path; does not contain device credentials.')
    args = parser.parse_args()
    try:
        host, port = api_address(args.api)
    except (ValueError, TypeError):
        parser.error('API must be http://LAN_IP:PORT with no credentials/path/query.')
    if not 1 <= args.samples <= 10000 or not 0 <= args.interval <= 3600 or not 0.01 <= args.timeout <= 120:
        parser.error('samples=1..10000, interval=0..3600 seconds, timeout=0.01..120 seconds.')
    counts = Counter()
    output = open(args.output, 'w', encoding='utf-8') if args.output else None
    try:
        for index in range(args.samples):
            item = probe(host, port, args.timeout)
            counts[item['kind']] += 1
            line = json.dumps(item)
            print(line, flush=True)
            if output:
                output.write(line + '\n'); output.flush()
            if index + 1 < args.samples:
                time.sleep(args.interval)
        print(json.dumps({'summary': dict(counts), 'note': '401 is expected without credentials. This checks HTTP reachability, not Firebase/SQL writes or the ESP-to-router radio path.'}), flush=True)
    finally:
        if output:
            output.close()
    return 0 if counts['HTTP_401_EXPECTED'] == args.samples else 1


if __name__ == '__main__':
    raise SystemExit(main())
