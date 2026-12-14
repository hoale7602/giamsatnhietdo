import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from watch_esp_serial import write_status


class StatusSharingTest(unittest.TestCase):
    def test_transient_windows_reader_does_not_stop_recording(self):
        with tempfile.TemporaryDirectory() as directory:
            original = Path.replace
            attempts = []
            def sharing_collision(source, target):
                attempts.append(1)
                if len(attempts) == 1:
                    raise PermissionError('Windows reader sharing violation')
                return original(source, target)
            with patch.object(Path, 'replace', sharing_collision), patch('watch_esp_serial.time.sleep'):
                self.assertTrue(write_status(Path(directory), {'state': 'RECORDING'}))
            self.assertEqual(len(attempts), 2)
            self.assertIn('RECORDING', (Path(directory) / 'status.json').read_text())

    def test_persistent_status_collision_returns_without_interrupting_serial(self):
        with tempfile.TemporaryDirectory() as directory:
            with patch.object(Path, 'replace', side_effect=PermissionError('busy')), patch('watch_esp_serial.time.sleep'):
                self.assertFalse(write_status(Path(directory), {'state': 'RECORDING'}))


if __name__ == '__main__':
    unittest.main()
