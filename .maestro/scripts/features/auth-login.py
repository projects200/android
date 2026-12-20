"""Run actual provider authentication with operator-supplied DEV accounts."""

import json
import os
import re
import time
import uuid
from pathlib import Path


FLOWS = ("auth-login-google", "auth-login-kakao")
APP_PACKAGE = "com.project200.undabang"
BROWSER_PACKAGE = "com.android.chrome"
PROVIDER_MARKERS = {
    "auth-login-google": (b"Google", b"accounts.google.com"),
    "auth-login-kakao": (b"Kakao", "카카오".encode("utf-8"), b"accounts.kakao.com"),
}
MEMBER_KEYS = {
    "auth-login-google": "MAESTRO_AUTH_GOOGLE_MEMBER_ID",
    "auth-login-kakao": "MAESTRO_AUTH_KAKAO_MEMBER_ID",
}


def focused_package(window_dump):
    if not isinstance(window_dump, bytes) or len(window_dump) > 262144:
        return None
    match = re.search(rb"mCurrentFocus=Window\{[^\n]*?\s([a-zA-Z0-9_.]+)/[a-zA-Z0-9_.$]+", window_dump)
    return match.group(1).decode("ascii") if match else None


def provider_screen_visible(ui_dump, flow):
    if not isinstance(ui_dump, bytes) or len(ui_dump) > 1048576 or b"<hierarchy" not in ui_dump:
        return False
    return any(marker in ui_dump for marker in PROVIDER_MARKERS[flow])


def provider_ui(device):
    path = "/sdcard/undabang-auth-" + uuid.uuid4().hex + ".xml"
    # 제공자 화면 원문은 기기의 임시 파일에서만 읽고 즉시 지웁니다
    script = "trap 'rm -f " + path + "' EXIT; uiautomator dump " + path + " >/dev/null && cat " + path
    code, output, _ = device.call("shell", "sh", "-c", script, timeout=15)
    return output if code == 0 else b""


def wait_for_provider(device, flow, timeout=30):
    deadline = time.monotonic() + timeout
    saw_browser = False
    while time.monotonic() < deadline:
        code, windows, _ = device.call("shell", "dumpsys", "window", timeout=10)
        if code == 0 and focused_package(windows) == BROWSER_PACKAGE:
            saw_browser = True
            if provider_screen_visible(provider_ui(device), flow):
                return
        time.sleep(1)
    raise RuntimeError("auth-provider-screen-unconfirmed" if saw_browser else "auth-browser-not-opened")


def wait_for_return(device, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        code, windows, _ = device.call("shell", "dumpsys", "window", timeout=10)
        if code == 0 and focused_package(windows) == APP_PACKAGE:
            return
        time.sleep(2)
    raise RuntimeError("auth-app-return-unconfirmed")


def verified_member(device, expected):
    try:
        device.bootstrap("export")
        payload = device.require("shell", "-T", "run-as", APP_PACKAGE, "cat", "files/maestro-session.json")
        if len(payload) > 1048576:
            raise RuntimeError("auth-export-invalid")
        session = json.loads(payload)
        if not isinstance(session, dict) or not isinstance(session.get("authState"), dict) or not session["authState"]:
            raise RuntimeError("auth-export-invalid")
        if session.get("memberId") != expected:
            raise RuntimeError("auth-member-mismatch")
    except (TypeError, ValueError):
        raise RuntimeError("auth-export-invalid") from None
    finally:
        device.remove_private(include_session=True)


def run_one(core, args, device, flow):
    started = time.monotonic()
    errors = []
    folder = args.output / "auth-login" / flow
    folder.mkdir(parents=True, exist_ok=True)
    try:
        device.clear()
        core.run_maestro(device, flow, folder, core.Redactor({}), args.flow_timeout, sensitive=True)
        wait_for_provider(device, flow)
        print(flow + ": complete OAuth in the emulator with the dedicated DEV account")
        wait_for_return(device, args.flow_timeout)
        core.run_maestro(device, "auth-login-main", folder, core.Redactor({}), args.flow_timeout,
                         sensitive=True)
        verified_member(device, os.environ[MEMBER_KEYS[flow]])
        core.run_maestro(device, "auth-login-relaunch", folder, core.Redactor({}), args.flow_timeout,
                         sensitive=True)
    except core.RunInterrupted:
        errors.append("run-interrupted")
    except core.RunnerFailure as failure:
        errors.extend(core.failure_codes(failure))
    except RuntimeError as failure:
        errors.append(str(failure))
    except Exception:
        errors.append("auth-login-driver-failed")
    finally:
        try:
            device.require("shell", "am", "force-stop", BROWSER_PACKAGE)
            device.remove_private(include_session=True)
            device.clear()
        except Exception:
            errors.append("auth-login-cleanup-failed")
    return flow, time.monotonic() - started, errors


def run_suite(args, core):
    try:
        device = core.Device(args.device)
        if device.require("shell", "getprop", "ro.kernel.qemu").strip() != b"1":
            raise core.RunnerFailure("auth-login-requires-emulator")
        if args.configure_emulator:
            device.configure_emulator()
        device.verify_locale()
        if args.apk:
            device.install(Path(args.apk).resolve())
        device.verify_setup()
    except core.RunInterrupted:
        return [(flow, 0, ["run-interrupted"]) for flow in FLOWS]
    except core.RunnerFailure as failure:
        return [(flow, 0, core.failure_codes(failure)) for flow in FLOWS]
    except Exception:
        return [(flow, 0, ["auth-login-setup-failed"]) for flow in FLOWS]
    return [run_one(core, args, device, flow) for flow in FLOWS]
