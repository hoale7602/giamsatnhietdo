import unittest
from configure_esp import validate_url


class LocalApiUrlTest(unittest.TestCase):
    def test_private_lan_addresses(self):
        self.assertEqual(validate_url('https://192.168.1.2:8443'), 'https://192.168.1.2:8443')
        self.assertEqual(validate_url('http://192.168.1.12:8080/'), 'http://192.168.1.12:8080')
        self.assertEqual(validate_url('http://10.0.0.5:8080'), 'http://10.0.0.5:8080')

    def test_reject_public_localhost_and_credentials(self):
        for url in ['http://localhost:8080', 'http://127.0.0.1:8080', 'http://8.8.8.8', 'http://192.168.1.2:0', 'http://user:secret@192.168.1.2', 'http://192.168.1.2/api', 'https://8.8.8.8', 'https://user@192.168.1.2']:
            with self.subTest(url=url), self.assertRaises(ValueError):
                validate_url(url)


if __name__ == '__main__':
    unittest.main()
