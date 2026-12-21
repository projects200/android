import importlib.util
from pathlib import Path
import unittest
from unittest.mock import Mock, patch

SPEC = importlib.util.spec_from_file_location("auth_retry", Path(__file__).with_name("auth-retry.py"))
retry = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(retry)


class AuthRetryTest(unittest.TestCase):
    def test_non_emulator_never_clears_or_stops_device(self):
        class Failure(Exception):
            pass

        core = Mock()
        core.RunnerFailure = Failure
        core.RunInterrupted = type("Interrupted", (Exception,), {})
        core.failure_codes.return_value = ["auth-retry-requires-emulator"]
        device = core.Device.return_value
        device.require.return_value = b"0"
        import tempfile
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as folder:
            result = retry.run_suite(SimpleNamespace(device="physical", output=Path(folder)), core)
        self.assertTrue(result[0][2])
        device.clear.assert_not_called()
        self.assertEqual(device.require.call_count, 1)

    def test_denial_requires_google_address_and_error(self):
        self.assertTrue(retry.provider_denied(b'<hierarchy text="accounts.google.com Error 403: access_denied"/>'))
        self.assertFalse(retry.provider_denied(b'<hierarchy text="accounts.google.com"/>'))
        self.assertFalse(retry.provider_denied(b'<hierarchy text="access_denied"/>'))
        self.assertFalse(retry.provider_denied(b'<hierarchy text="accounts.google.com Google"/>'))

    def test_browser_without_denial_times_out(self):
        device = Mock()
        device.call.return_value = (0, b"window", b"")
        with patch.object(retry, "focused_package", return_value=retry.BROWSER_PACKAGE), \
             patch.object(retry, "provider_ui", return_value=b'<hierarchy text="accounts.google.com"/>'), \
             patch.object(retry.time, "monotonic", side_effect=[0, 0, 1]), \
             patch.object(retry.time, "sleep"):
            with self.assertRaisesRegex(RuntimeError, "auth-provider-denial-unconfirmed"):
                retry.wait_for_denial(device, timeout=1)

    def test_denial_observed_in_browser(self):
        device = Mock()
        device.call.return_value = (0, b"window", b"")
        with patch.object(retry, "focused_package", return_value=retry.BROWSER_PACKAGE), \
             patch.object(retry, "provider_ui", return_value=b'<hierarchy text="accounts.google.com access_denied"/>'):
            retry.wait_for_denial(device, timeout=1)


if __name__ == "__main__":
    unittest.main()
