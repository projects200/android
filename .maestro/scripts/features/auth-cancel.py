"""Inspect real provider browser entry before cancelling an OAuth request."""

import re
import time
import uuid
from pathlib import Path


FLOWS = ("auth-cancel-kakao", "auth-cancel-google")
BROWSER_PACKAGE = "com.android.chrome"
APP_PACKAGE = "com.project200.undabang"
PROVIDER_MARKERS = {
    "auth-cancel-kakao": (b"Kakao", "카카오".encode("utf-8"), b"accounts.kakao.com"),
    "auth-cancel-google": (b"Google", b"accounts.google.com"),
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
    # 인증 화면 원문은 호스트 아티팩트에 저장하지 않고 기기 임시 파일도 즉시 지웁니다.
    script = "trap 'rm -f " + path + "' EXIT; uiautomator dump " + path + " >/dev/null && cat " + path
    code, output, _ = device.call("shell", "sh", "-c", script, timeout=15)
    return output if code == 0 else b""


def observe_provider(device, flow, timeout=30):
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


def wait_for_app(device, timeout=20):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        code, windows, _ = device.call("shell", "dumpsys", "window", timeout=10)
        if code == 0 and focused_package(windows) == APP_PACKAGE:
            return
        time.sleep(1)
    raise RuntimeError("auth-app-return-unconfirmed")


def run_one(core, args, device, flow, redactor):
    started = time.monotonic()
    errors = []
    folder = args.output / "auth-cancel" / flow
    folder.mkdir(parents=True, exist_ok=True)
    try:
        device.clear()
        core.run_maestro(device, flow, folder, redactor, args.flow_timeout)
        observe_provider(device, flow)
        device.require("shell", "input", "keyevent", "KEYCODE_BACK")
        wait_for_app(device)
        core.run_maestro(device, "auth-cancel-return", folder, redactor, args.flow_timeout)
    except core.RunInterrupted:
        errors.append("run-interrupted")
    except core.RunnerFailure as failure:
        errors.extend(core.failure_codes(failure))
    except RuntimeError as failure:
        errors.append(str(failure))
    except Exception:
        errors.append("auth-cancel-driver-failed")
    finally:
        try:
            device.require("shell", "am", "force-stop", BROWSER_PACKAGE)
            device.clear()
        except Exception:
            errors.append("auth-cancel-cleanup-failed")
    return flow, time.monotonic() - started, errors


def run_suite(args, core):
    try:
        device = core.Device(args.device)
        if device.require("shell", "getprop", "ro.kernel.qemu").strip() != b"1":
            raise core.RunnerFailure("auth-cancel-requires-emulator")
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
        return [(flow, 0, ["auth-cancel-setup-failed"]) for flow in FLOWS]
    redactor = core.Redactor({})
    return [run_one(core, args, device, flow, redactor) for flow in FLOWS]
