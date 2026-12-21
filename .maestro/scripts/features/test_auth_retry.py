import importlib.util
from pathlib import Path
import unittest
from unittest.mock import Mock, patch

SPEC = importlib.util.spec_from_file_location("auth_retry", Path(__file__).with_name("auth-retry.py"))
retry = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(retry)


class AuthRetryTest(unittest.TestCase):
    def test_denial_requires_google_address_and_error(self):
        self.assertTrue(retry.provider_denied(b'<hierarchy text="accounts.google.com Error 403: access_denied"/>'))
        self.assertFalse(retry.provider_denied(b'<hierarchy text="accounts.google.com"/>'))
        self.assertFalse(retry.provider_denied(b'<hierarchy text="access_denied"/>'))
        self.assertFalse(retry.provider_denied(b'<hierarchy text="accounts.google.com Google"/>'))

    def test_browser_without_denial_times_out(self):
        device = Mock()
        device.call.return_value = (0, b"window", b"")
        with patch.object(retry.auth_cancel, "focused_package", return_value=retry.auth_cancel.BROWSER_PACKAGE), \
             patch.object(retry.auth_cancel, "provider_ui", return_value=b'<hierarchy text="accounts.google.com"/>'), \
             patch.object(retry.time, "monotonic", side_effect=[0, 0, 1]), \
             patch.object(retry.time, "sleep"):
            with self.assertRaisesRegex(RuntimeError, "auth-provider-denial-unconfirmed"):
                retry.wait_for_denial(device, timeout=1)

    def test_denial_observed_in_browser(self):
        device = Mock()
        device.call.return_value = (0, b"window", b"")
        with patch.object(retry.auth_cancel, "focused_package", return_value=retry.auth_cancel.BROWSER_PACKAGE), \
             patch.object(retry.auth_cancel, "provider_ui", return_value=b'<hierarchy text="accounts.google.com access_denied"/>'):
            retry.wait_for_denial(device, timeout=1)


if __name__ == "__main__":
    unittest.main()
