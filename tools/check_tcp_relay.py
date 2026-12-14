"""Check opaque binary transfer and shutdown of the temporary Java TCP relay."""
from pathlib import Path
import os
import socket
import subprocess
import tempfile
import threading
import time


def main():
    root = Path(__file__).resolve().parents[1]
    classes = root / '.build/fix-2026-11-21/relay'
    java = Path(os.environ.get('JAVA_HOME', r'C:\Program Files\Java\jdk-21.0.12.1')) / 'bin/java.exe'
    with tempfile.TemporaryDirectory(dir=classes, prefix='smoke-') as temporary:
        working = Path(temporary).resolve()
        assert working.is_relative_to(classes.resolve())
        stop = working / 'STOP'
        finished = threading.Event()
        server = socket.socket()
        server.bind(('127.0.0.1', 0)); server.listen(); server.settimeout(.2)
        def echo():
            while not finished.is_set():
                try:
                    peer, _ = server.accept()
                except socket.timeout:
                    continue
                except OSError:
                    if finished.is_set():
                        return
                    raise
                with peer:
                    while True:
                        data = peer.recv(8192)
                        if not data:
                            break
                        peer.sendall(data)
        thread = threading.Thread(target=echo)
        thread.start()
        probe = socket.socket(); probe.bind(('127.0.0.1', 0))
        port = probe.getsockname()[1]; probe.close()
        with (working / 'relay.log').open('w') as log:
            process = subprocess.Popen([str(java), '-cp', str(classes), 'TcpRelay', '127.0.0.1', str(port),
                '127.0.0.1', str(server.getsockname()[1]), str(stop)], stdout=log,
                stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
            try:
                for _ in range(2):
                    deadline = time.monotonic() + 5
                    while True:
                        try:
                            client = socket.create_connection(('127.0.0.1', port), timeout=1)
                            break
                        except OSError:
                            if time.monotonic() > deadline:
                                raise
                            time.sleep(.1)
                    with client:
                        payload = os.urandom(50000); client.sendall(payload); received = b''
                        while len(received) < len(payload):
                            chunk = client.recv(8192)
                            if not chunk:
                                raise AssertionError('Truncated relay')
                            received += chunk
                        assert received == payload
            finally:
                stop.touch()
                try:
                    process.wait(timeout=7)
                finally:
                    finished.set(); server.close(); thread.join(timeout=2)
        assert not thread.is_alive()
    print('Opaque TCP relay: two binary round trips and clean shutdown PASS')


if __name__ == '__main__':
    main()
