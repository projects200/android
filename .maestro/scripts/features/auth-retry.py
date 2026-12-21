"""구글 제공자 오류와 앱 복귀 후 재시도를 관측합니다."""

import importlib.util
from pathlib import Path
import time

SPEC = importlib.util.spec_from_file_location("auth_cancel", Path(__file__).with_name("auth-cancel.py"))
auth_cancel = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(auth_cancel)

FLOW = "auth-retry-google"


def provider_denied(ui):
    # 주소와 오류 코드가 같은 화면에 있어야 단순 취소를 실패로 집계하지 않습니다
    return (
        auth_cancel.provider_screen_visible(ui, "auth-cancel-google")
        and (b"access_denied" in ui or b"Access blocked" in ui)
    )


def wait_for_denial(device, timeout=180):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        code, windows, _ = device.call("shell", "dumpsys", "window", timeout=10)
        if code == 0 and auth_cancel.focused_package(windows) == auth_cancel.BROWSER_PACKAGE:
            if provider_denied(auth_cancel.provider_ui(device)):
                return
        time.sleep(1)
    raise RuntimeError("auth-provider-denial-unconfirmed")


def run_suite(args, core):
    started = time.monotonic()
    errors = []
    device = core.Device(args.device)
    folder = args.output / "auth-retry"
    folder.mkdir(parents=True, exist_ok=True)
    try:
        if device.require("shell", "getprop", "ro.kernel.qemu").strip() != b"1":
            raise core.RunnerFailure("auth-retry-requires-emulator")
        if args.configure_emulator:
            device.configure_emulator()
        device.verify_locale()
        if args.apk:
            device.install(Path(args.apk).resolve())
        device.verify_setup()
        device.clear()
        redactor = core.Redactor({})
        core.run_maestro(device, FLOW, folder, redactor, args.flow_timeout)
        auth_cancel.observe_provider(device, "auth-cancel-google")
        print("전용 DEV 계정으로 구글 제공자의 접근 거부 오류를 재현해 주세요.", flush=True)
        wait_for_denial(device)
        auth_cancel.wait_for_app(device, timeout=60)
        core.run_maestro(device, "auth-retry-return", folder, redactor, args.flow_timeout)
        auth_cancel.observe_provider(device, "auth-cancel-google")
        device.require("shell", "input", "keyevent", "KEYCODE_BACK")
        auth_cancel.wait_for_app(device)
    except core.RunInterrupted:
        errors.append("run-interrupted")
    except core.RunnerFailure as failure:
        errors.extend(core.failure_codes(failure))
    except RuntimeError as failure:
        errors.append(str(failure))
    except Exception:
        errors.append("auth-retry-driver-failed")
    finally:
        try:
            device.require("shell", "am", "force-stop", auth_cancel.BROWSER_PACKAGE)
            device.clear()
        except Exception:
            errors.append("auth-retry-cleanup-failed")
    return [(FLOW, time.monotonic() - started, errors)]
