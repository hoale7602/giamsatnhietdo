import unittest
from summarize_esp_health import summarize


def record(text):
    return dict(category='serial', at='2026-11-18T20:00:00+07:00', text=text)


class HealthSummaryTests(unittest.TestCase):
    def test_replayed_logs_do_not_fake_reset_or_leak(self):
        result = summarize(map(record, [
            '[+100s][INFO][HEALTH] heap=100000 min=90000 largest=80000 stackFree=4500',
            'LOG_BEGIN: 40 recent entries',
            '[+1s][INFO][BOOT] Firmware 1.3.3; device=x',
            '[+2s][INFO][HEALTH] heap=200000 min=190000 largest=180000 stackFree=5000',
            'LOG_END',
            '[+160s][INFO][API] upload acknowledged; free heap=95000',
            '[+160s][INFO][HEALTH] heap=100100 min=89000 largest=80000 stackFree=4400',
        ]))
        sessions = result['observedSessions']
        self.assertEqual(len(sessions), 1)
        self.assertEqual(sessions[0]['memory']['heap']['count'], 2)
        self.assertEqual(sessions[0]['memory']['heap']['delta'], 100)
        self.assertEqual(sessions[0]['memory']['ackHeap']['count'], 1)

    def test_reset_separates_heap_baselines_even_during_dump(self):
        result = summarize(map(record, [
            '[+100s][INFO][HEALTH] heap=100000', 'LOG_BEGIN',
            'rst:0xc (SW_CPU_RESET)',
            '[+1s][INFO][BOOT] Firmware 1.3.4; device=x',
            '[+2s][INFO][HEALTH] heap=120000',
            '[+80s][WARN][RECOVERY] Wi-Fi reconnect requested=1',
        ]))
        sessions = result['observedSessions']
        self.assertEqual(len(sessions), 2)
        self.assertEqual(sessions[1]['memory']['heap']['delta'], 0)
        self.assertEqual(sessions[1]['firmware'], '1.3.4')
        self.assertEqual(sessions[1]['recoveryRequests'], 1)

    def test_one_second_task_interleaving_is_not_a_reset(self):
        result = summarize(map(record, ['[+100s][INFO][HEALTH] heap=10',
                                        '[+99s][INFO][API] message',
                                        '[+101s][INFO][HEALTH] heap=11']))
        self.assertEqual(len(result['observedSessions']), 1)


if __name__ == '__main__':
    unittest.main()
