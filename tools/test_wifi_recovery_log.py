import unittest
from test_esp_wifi_recovery import DirectEvents

class DirectEventsTest(unittest.TestCase):
    def test_dumped_ready_and_ack_do_not_pass_hardware_recovery(self):
        events=DirectEvents()
        events.accept('LOG_BEGIN: 40')
        self.assertIsNone(events.accept('[+1s][INFO][WIFI_RECOVERY] step=GOT_IP generation=1 ip=192.168.1.2'))
        self.assertIsNone(events.accept('[+1s][INFO][DELIVERY] id='+'a'*32+'-1 code=200 via=MQTT ageMs=200'))
        events.accept('LOG_END')
        self.assertEqual(events.accept('[+2s][INFO][WIFI_RECOVERY] step=GOT_IP generation=2 ip=192.168.1.2')[0],'ready')

    def test_old_or_pending_sample_is_not_fresh_recovery(self):
        events=DirectEvents()
        prefix='[+1s][INFO][DELIVERY] id='+'a'*32+'-1 '
        self.assertIsNone(events.accept(prefix+'code=-6 via=MQTT ageMs=4000'))
        self.assertIsNone(events.accept(prefix+'code=200 via=HTTP ageMs=20000'))
        self.assertEqual(events.accept(prefix+'code=200 via=HTTP ageMs=2000')[0],'fresh_ack')

if __name__=='__main__':
    unittest.main()
