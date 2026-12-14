import unittest
from summarize_delivery import summarize


class DeliverySummaryTest(unittest.TestCase):
    def record(self, sequence, code, age):
        return {'category': 'serial', 'at': 'test', 'text': f'[+1s][INFO][DELIVERY] id={"a" * 32}-{sequence} code={code} via=MQTT ageMs={age} ms=100'}

    def test_late_ack_is_one_acknowledged_sample_not_two_losses(self):
        result = summarize([self.record(1, -6, 4000), self.record(1, 200, 4200), self.record(1, 200, 4300)])
        self.assertEqual(result['uniqueSamplesAttempted'], 1)
        self.assertEqual(result['acknowledged'], 1)
        self.assertEqual(result['pendingOrUnconfirmed'], 0)
        self.assertEqual(result['ageMs']['p99'], 4200)

    def test_replayed_history_does_not_improve_live_results(self):
        result = summarize([self.record(1, -2, 10000), {'category': 'serial', 'text': 'LOG_BEGIN: 40'},
                            self.record(1, 200, 200), {'category': 'serial', 'text': 'LOG_END'}])
        self.assertEqual(result['acknowledged'], 0)
        self.assertEqual(result['pendingOrUnconfirmed'], 1)

    def test_empty_recording_does_not_claim_zero_percent_failures(self):
        result = summarize([])
        self.assertEqual(result['uniqueSamplesAttempted'], 0)
        self.assertIsNone(result['ageMs']['p99'])


if __name__ == '__main__':
    unittest.main()
