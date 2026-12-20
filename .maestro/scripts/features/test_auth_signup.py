"""Verify signup evidence and cleanup without exposing exported credentials."""

import importlib.util
import json
from pathlib import Path
import unittest
from unittest import mock


PATH = Path(__file__).with_name("auth-signup.py")
SPEC = importlib.util.spec_from_file_location("auth_signup_driver", PATH)
DRIVER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(DRIVER)


class FakeDevice:
    def __init__(self, session):
        self.session = session
        self.cleaned = False

    def bootstrap(self, operation):
        assert operation == "export"

    def require(self, *arguments):
        return json.dumps(self.session).encode("utf-8")

    def remove_private(self, include_session=False):
        self.cleaned = include_session


class SignupEvidenceTest(unittest.TestCase):
    def test_export_returns_only_server_verified_member(self):
        device = FakeDevice({"authState": {"private": "token"}, "memberId": "registered-123"})
        self.assertEqual(DRIVER.export_member(device), "registered-123")
        self.assertTrue(device.cleaned)

    def test_empty_session_cannot_prove_signup(self):
        device = FakeDevice({"authState": {}, "memberId": "registered-123"})
        with self.assertRaisesRegex(RuntimeError, "signup-export-invalid"):
            DRIVER.export_member(device)
        self.assertTrue(device.cleaned)

    def test_suite_uses_google_account_only(self):
        core = mock.Mock()
        device = core.Device.return_value
        device.require.return_value = b"1"
        with mock.patch.object(DRIVER, "run_one", return_value=("auth-signup-new", 0, [])) as run_one:
            DRIVER.run_suite(mock.Mock(configure_emulator=False, apk=None), core)
        run_one.assert_called_once()
        self.assertEqual(run_one.call_args.args[-1], "google")


if __name__ == "__main__":
    unittest.main()
