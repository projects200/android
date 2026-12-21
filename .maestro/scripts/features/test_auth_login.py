"""Check that login evidence cannot be supplied by an unrelated session."""

import importlib.util
import json
from pathlib import Path
import unittest


PATH = Path(__file__).with_name("auth-login.py")
SPEC = importlib.util.spec_from_file_location("auth_login_driver", PATH)
DRIVER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(DRIVER)


class FakeDevice:
    def __init__(self, session):
        self.session = session
        self.operations = []

    def bootstrap(self, operation):
        self.operations.append(operation)

    def require(self, *arguments):
        self.operations.append(arguments)
        return json.dumps(self.session).encode("utf-8")

    def remove_private(self, include_session=False):
        self.operations.append(("remove_private", include_session))


class AuthLoginEvidenceTest(unittest.TestCase):
    def test_exported_registered_member_must_match_provider_fixture(self):
        device = FakeDevice({"authState": {"token": "private"}, "memberId": "other-member"})
        with self.assertRaisesRegex(RuntimeError, "auth-member-mismatch") as error:
            DRIVER.verified_member(device, "expected-member")
        self.assertNotIn("other-member", str(error.exception))
        self.assertEqual(device.operations[-1], ("remove_private", True))

    def test_missing_auth_state_cannot_prove_login(self):
        device = FakeDevice({"memberId": "expected-member"})
        with self.assertRaisesRegex(RuntimeError, "auth-export-invalid"):
            DRIVER.verified_member(device, "expected-member")
        self.assertEqual(device.operations[-1], ("remove_private", True))

    def test_provider_screen_requires_a_real_ui_dump(self):
        self.assertFalse(DRIVER.provider_screen_visible(b"Google", "auth-login-google"))
        self.assertFalse(DRIVER.provider_screen_visible(b"<hierarchy>Google</hierarchy>", "auth-login-google"))
        self.assertTrue(DRIVER.provider_screen_visible(b"<hierarchy>accounts.google.com</hierarchy>",
                                                       "auth-login-google"))


if __name__ == "__main__":
    unittest.main()
