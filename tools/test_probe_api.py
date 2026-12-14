import contextlib
import socket
import socketserver
import threading
import time
import unittest
from probe_api import api_address, probe


@contextlib.contextmanager
def endpoint(handler):
    class Handler(socketserver.BaseRequestHandler):
        def handle(self):
            self.request.recv(4096)
            try:
                handler(self.request)
            except (BrokenPipeError, ConnectionResetError):
                pass
    class Server(socketserver.ThreadingTCPServer):
        daemon_threads = True
    with Server(('127.0.0.1', 0), Handler) as server:
        thread = threading.Thread(target=lambda: server.serve_forever(poll_interval=0.01), daemon=True)
        thread.start()
        try:
            yield server.server_address
        finally:
            server.shutdown(); thread.join(timeout=2)


class ProbeTest(unittest.TestCase):
    def test_unauthenticated_401_is_expected_and_http10_trace_header_is_safe(self):
        def reply(sock):
            sock.sendall(b'HTTP/1.0 401 Unauthorized\r\nX-Request-Id: probe-test-123\r\nContent-Length: 2\r\n\r\n{}')
        with endpoint(reply) as address:
            result = probe(*address, timeout=1)
        self.assertEqual('HTTP_401_EXPECTED', result['kind'])
        self.assertEqual('probe-test-123', result['serverRid'])
        self.assertIsNotNone(result['tcpMs'])

    def test_slow_headers_are_distinct_from_tcp_connect_failure(self):
        with endpoint(lambda sock: time.sleep(0.15)) as address:
            result = probe(*address, timeout=0.04)
        self.assertEqual('TIMEOUT', result['kind'])
        self.assertEqual('RESPONSE_HEADERS', result['phase'])
        self.assertIsNotNone(result['tcpMs'])

    def test_truncated_body_is_not_success(self):
        with endpoint(lambda sock: sock.sendall(b'HTTP/1.0 401 Unauthorized\r\nContent-Length: 20\r\n\r\n{}')) as address:
            result = probe(*address, timeout=1)
        self.assertEqual('INCOMPLETE_BODY', result['kind'])
        self.assertEqual('RESPONSE_BODY', result['phase'])

    def test_peer_closed_before_status(self):
        with endpoint(lambda sock: None) as address:
            result = probe(*address, timeout=1)
        self.assertEqual('PEER_CLOSED', result['kind'])

    def test_invalid_http(self):
        with endpoint(lambda sock: sock.sendall(b'Not HTTP\r\n')) as address:
            result = probe(*address, timeout=1)
        self.assertEqual('INVALID_HTTP', result['kind'])

    def test_connection_refused_is_connect_phase(self):
        with socket.socket() as reserved:
            reserved.bind(('127.0.0.1', 0)); port = reserved.getsockname()[1]
        result = probe('127.0.0.1', port, timeout=0.1)
        # Windows may time out before returning a refused-connection error.
        self.assertIn(result['kind'], ('SOCKET_ERROR', 'TIMEOUT'))
        self.assertEqual('CONNECT', result['phase'])

    def test_url_never_accepts_secrets_or_remote_targets(self):
        for url in ['http://user:secret@192.168.1.2:8080', 'http://192.168.1.2?token=secret', 'http://192.168.1.2/api', 'http://8.8.8.8', 'https://192.168.1.2']:
            with self.subTest(url=url), self.assertRaises(ValueError):
                api_address(url)
        self.assertEqual(('127.0.0.1', 8080), api_address('http://localhost:8080'))
        self.assertEqual(('192.168.1.2', 8080), api_address('http://192.168.1.2:8080/'))


if __name__ == '__main__':
    unittest.main()
