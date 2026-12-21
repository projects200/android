"""Check OAuth browser observation without provider accounts or a device."""

import importlib.util
import json
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock


CORE_SPEC = importlib.util.spec_from_file_location("auth_cancel_test_core", Path(__file__).parents[1] / "run-tests.py")
runner = importlib.util.module_from_spec(CORE_SPEC)
CORE_SPEC.loader.exec_module(runner)
SPEC = importlib.util.spec_from_file_location("maestro_auth_cancel_driver", Path(__file__).with_name("auth-cancel.py"))
auth_cancel = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(auth_cancel)


class AuthCancelTests(unittest.TestCase):
    def test_browser_requires_foreground_package_and_provider_screen(self):
        window = b"mCurrentFocus=Window{a1 u0 com.android.chrome/com.google.android.apps.chrome.Main}"
        self.assertEqual(auth_cancel.focused_package(window), "com.android.chrome")
        self.assertTrue(auth_cancel.provider_screen_visible(b'<hierarchy text="accounts.google.com"/>', "auth-cancel-google"))
        self.assertFalse(auth_cancel.provider_screen_visible(b'<hierarchy text="Google"/>', "auth-cancel-google"))
        self.assertFalse(auth_cancel.provider_screen_visible(b'<hierarchy text="Kakao"/>', "auth-cancel-google"))
        self.assertFalse(auth_cancel.provider_screen_visible(b'<hierarchy text="Google"/>', "auth-cancel-kakao"))
        self.assertIsNone(auth_cancel.focused_package(b"mCurrentFocus=null"))

    def test_browser_probe_rejects_app_screen_even_with_provider_text(self):
        device = mock.Mock()
        device.call.return_value = (
            0,
            b"mCurrentFocus=Window{a1 u0 com.project200.undabang/.auth.LoginActivity}",
            b"",
        )
        with mock.patch.object(auth_cancel.time, "monotonic", side_effect=[0, 0, 1]), mock.patch.object(
            auth_cancel.time, "sleep",
        ), self.assertRaisesRegex(
            RuntimeError, "auth-browser-not-opened",
        ):
            auth_cancel.observe_provider(device, "auth-cancel-google", timeout=1)
        self.assertEqual(device.call.call_count, 1)

    def test_failed_provider_probe_never_sends_back_and_clears_app(self):
        core = mock.Mock()
        core.RunInterrupted = type("RunInterrupted", (Exception,), {})
        core.RunnerFailure = type("RunnerFailure", (Exception,), {})
        device = mock.Mock()
        with mock.patch.object(auth_cancel, "observe_provider", side_effect=RuntimeError("auth-browser-not-opened")):
            result = auth_cancel.run_one(
                core, SimpleNamespace(output=Path(tempfile.mkdtemp()), flow_timeout=10),
                device, "auth-cancel-google", core.Redactor.return_value,
            )
        self.assertEqual(result[2], ["auth-browser-not-opened"])
        self.assertNotIn(mock.call("shell", "input", "keyevent", "KEYCODE_BACK"), device.require.call_args_list)
        self.assertEqual(device.clear.call_count, 2)

    def test_apk_is_installed_after_emulator_validation(self):
        core = mock.Mock()
        core.RunInterrupted = type("RunInterrupted", (Exception,), {})
        core.RunnerFailure = type("RunnerFailure", (Exception,), {})
        device = core.Device.return_value
        device.require.return_value = b"1"
        args = SimpleNamespace(device="emulator", configure_emulator=False, apk="test.apk")
        with mock.patch.object(auth_cancel, "run_one", return_value=("flow", 0, [])):
            auth_cancel.run_suite(args, core)
        device.install.assert_called_once_with(Path("test.apk").resolve())
        device.verify_setup.assert_called_once()

    def test_suite_is_independent_and_does_not_need_bootstrap_credentials(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / ".maestro" / "suites").mkdir(parents=True)
            (root / ".maestro" / "flows").mkdir()
            for flow in (*auth_cancel.FLOWS, "smoke-tabs", "login-screen"):
                (root / ".maestro" / "flows" / (flow + ".yaml")).write_text("appId: test\n---\n")
            (root / ".maestro" / "suites" / "auth-cancel.json").write_text(json.dumps({
                "flows": list(auth_cancel.FLOWS), "apiLevel": 34, "fixture": False,
                "requiredEnvironment": [], "driver": "auth-cancel",
            }))
            (root / ".maestro" / "scripts" / "features").mkdir(parents=True)
            (root / ".maestro" / "scripts" / "features" / "auth-cancel.py").write_text("")
            with mock.patch.object(runner, "ROOT", root):
                self.assertEqual(runner.selected_flows(runner.select_suites("auth-cancel")), list(auth_cancel.FLOWS))
                self.assertNotIn("auth-cancel-kakao", runner.selected_flows(runner.select_suites("ci")))
                self.assertTrue(all(flow in runner.UNAUTHENTICATED_FLOWS for flow in auth_cancel.FLOWS))


if __name__ == "__main__":
    unittest.main()
