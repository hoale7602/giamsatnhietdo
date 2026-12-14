"""Exercise transport restoration on success, cancellation and device rejection."""
import contextlib
import io
import json
import sys
import tempfile
import types
import unittest
from pathlib import Path
from unittest.mock import patch
import compare_esp_transports as program

DEVICE='11111111-1111-1111-1111-111111111111'
PASSWORD='fixture-secret-1234567890'

class FakeConnection:
    def __init__(self,clock,directory,*,cancel=False,reject_restore=False):
        self.clock=clock;self.directory=directory;self.cancel=cancel;self.reject_restore=reject_restore
        self.is_open=False;self.buffer=bytearray();self.transport='MQTT';self.writes=[];self.cancelled=False
    @property
    def in_waiting(self):return len(self.buffer)
    def open(self):self.is_open=True
    def close(self):self.is_open=False
    def flush(self):pass
    def write(self,data):
        self.writes.append(data)
        if data==b'cloud status\n':
            self.buffer.extend(f'Cloud API: http://192.168.1.10:8080 | Device: {DEVICE} | Status: APPROVED\nTransport: {self.transport} | Report interval: 5000 ms\n'.encode())
        else:
            payload=json.loads(data.decode().removeprefix('cloud transport ').strip())
            if payload['transport']=='mqtt' and self.reject_restore:
                self.buffer.extend(b'CLOUD_TRANSPORT_ERROR: mqtt_probe\n')
            else:
                self.transport=payload['transport'].upper()
                # Simulate accidental device echo: the recorder must redact it.
                self.buffer.extend(f'echo {PASSWORD}\nCLOUD_TRANSPORT_SAVED\n'.encode())
    def read(self,count):
        self.clock[0]+=.2
        if self.cancel and self.transport=='HTTP' and not self.buffer and not self.cancelled:
            self.cancelled=True;(self.directory/'STOP').write_text('test cancellation')
        result=bytes(self.buffer[:count]);del self.buffer[:count];return result

class CompareTests(unittest.TestCase):
    def exercise(self,*,cancel=False,reject_restore=False):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);output=root/'trial';credential=root/'credential';credential.write_text(PASSWORD)
            clock=[0.0];connection=FakeConnection(clock,output,cancel=cancel,reject_restore=reject_restore)
            args=['compare','--device',DEVICE,'--host','192.168.1.10','--password-file',str(credential),'--output',str(output),'--http-seconds','30','--mqtt-seconds','30']
            with patch.object(sys,'argv',args),patch.object(program.serial,'Serial',return_value=connection),patch.object(program,'time',types.SimpleNamespace(monotonic=lambda:clock[0])),contextlib.redirect_stdout(io.StringIO()):
                code=program.main()
            status=json.loads((output/'status.json').read_text())
            recording=(output/'serial.log').read_text()+(output/'serial.jsonl').read_text()+(output/'status.json').read_text()
            self.assertNotIn(PASSWORD,recording)
            self.assertFalse(connection.is_open)
            transports=[json.loads(x.decode().removeprefix('cloud transport ').strip())['transport'] for x in connection.writes if x.startswith(b'cloud transport ')]
            return code,status,connection.transport,transports
    def test_success_restores_mqtt_and_redacts_echo(self):
        code,status,selected,transports=self.exercise()
        self.assertEqual(code,0);self.assertEqual(status['state'],'COMPLETED')
        self.assertTrue(status['restoredOriginal']);self.assertEqual(selected,'MQTT');self.assertEqual(transports,['http','mqtt'])
    def test_stop_during_http_still_restores_mqtt(self):
        code,status,selected,transports=self.exercise(cancel=True)
        self.assertEqual(code,1);self.assertEqual(status['state'],'FAILED')
        self.assertTrue(status['restoredOriginal']);self.assertEqual(selected,'MQTT');self.assertEqual(transports,['http','mqtt'])
    def test_restore_rejection_is_explicit_not_reported_as_restored(self):
        code,status,selected,transports=self.exercise(reject_restore=True)
        self.assertEqual(code,1);self.assertEqual(status['state'],'RESTORE_FAILED')
        self.assertFalse(status['restoredOriginal']);self.assertEqual(selected,'HTTP');self.assertEqual(transports,['http','mqtt','mqtt','mqtt','mqtt'])

if __name__=='__main__':unittest.main()
