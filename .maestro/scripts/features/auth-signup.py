"""Run one-shot DEV signup, then prove the account takes the existing-member route."""

import importlib.util
import json
from pathlib import Path
import time


FLOWS = ("auth-signup-new",)
LOGIN_PATH = Path(__file__).with_name("auth-login.py")
LOGIN_SPEC = importlib.util.spec_from_file_location("auth_signup_login_helpers", LOGIN_PATH)
LOGIN = importlib.util.module_from_spec(LOGIN_SPEC)
LOGIN_SPEC.loader.exec_module(LOGIN)


def export_member(device):
    try:
        device.bootstrap("export")
        payload = device.require("shell", "-T", "run-as", LOGIN.APP_PACKAGE, "cat", "files/maestro-session.json")
        if len(payload) > 1048576:
            raise RuntimeError("signup-export-invalid")
        session = json.loads(payload)
        if (not isinstance(session, dict) or not isinstance(session.get("authState"), dict)
                or not session["authState"] or not isinstance(session.get("memberId"), str)
                or not session["memberId"]):
            raise RuntimeError("signup-export-invalid")
        return session["memberId"]
    except (TypeError, ValueError):
        raise RuntimeError("signup-export-invalid") from None
    finally:
        device.remove_private(include_session=True)


def start_oauth(core, args, device, folder, provider, verify_provider=True):
    flow = "auth-login-" + provider
    device.clear()
    core.run_maestro(device, flow, folder, core.Redactor({}), args.flow_timeout, sensitive=True)
    if verify_provider:
        LOGIN.wait_for_provider(device, flow)
    print("auth-signup: complete " + provider + " OAuth in the emulator with the dedicated DEV account")
    LOGIN.wait_for_return(device, args.flow_timeout)


def run_one(core, args, device, provider):
    started = time.monotonic()
    errors = []
    folder = args.output / "auth-signup"
    folder.mkdir(parents=True, exist_ok=True)
    try:
        start_oauth(core, args, device, folder, provider)
        core.run_maestro(device, "auth-signup-permission", folder, core.Redactor({}),
                         args.flow_timeout, sensitive=True)
        print("auth-signup: review and accept required terms in the emulator")
        core.run_maestro(device, "auth-signup-new", folder, core.Redactor({}),
                         args.flow_timeout, sensitive=True)
        print("auth-signup: enter the dedicated DEV profile and submit the signup form in the emulator")
        core.run_maestro(device, "auth-login-main", folder, core.Redactor({}),
                         args.flow_timeout, sensitive=True)
        new_member = export_member(device)
        start_oauth(core, args, device, folder, provider, verify_provider=False)
        core.run_maestro(device, "auth-login-main", folder, core.Redactor({}),
                         args.flow_timeout, sensitive=True)
        if export_member(device) != new_member:
            raise RuntimeError("signup-repeat-member-mismatch")
        core.run_maestro(device, "auth-login-relaunch", folder, core.Redactor({}),
                         args.flow_timeout, sensitive=True)
    except core.RunInterrupted:
        errors.append("run-interrupted")
    except core.RunnerFailure as failure:
        errors.extend(core.failure_codes(failure))
    except RuntimeError as failure:
        errors.append(str(failure))
    except Exception:
        errors.append("auth-signup-driver-failed")
    finally:
        try:
            device.require("shell", "am", "force-stop", LOGIN.BROWSER_PACKAGE)
            device.remove_private(include_session=True)
            device.clear()
        except Exception:
            errors.append("auth-signup-cleanup-failed")
    return "auth-signup-new", time.monotonic() - started, errors


def run_suite(args, core):
    try:
        device = core.Device(args.device)
        if device.require("shell", "getprop", "ro.kernel.qemu").strip() != b"1":
            raise core.RunnerFailure("auth-signup-requires-emulator")
        if args.configure_emulator:
            device.configure_emulator()
        device.verify_locale()
        if args.apk:
            device.install(Path(args.apk).resolve())
        device.verify_setup()
    except core.RunInterrupted:
        return [("auth-signup-new", 0, ["run-interrupted"])]
    except core.RunnerFailure as failure:
        return [("auth-signup-new", 0, core.failure_codes(failure))]
    except Exception:
        return [("auth-signup-new", 0, ["auth-signup-setup-failed"])]
    return [run_one(core, args, device, "google")]
