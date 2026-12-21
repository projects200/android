"""구글 제공자 오류와 앱 복귀 후 재시도를 관측합니다."""

from pathlib import Path
import time

from auth_provider import (
    BROWSER_PACKAGE, GOOGLE_MARKER, focused_package, provider_address_visible,
    provider_ui, wait_for_provider, wait_for_return,
)

FLOW = "auth-retry-google"


def provider_denied(ui):
    # 주소와 오류 코드가 같은 화면에 있어야 단순 취소를 실패로 집계하지 않습니다
    return (
        provider_address_visible(ui, GOOGLE_MARKER)
        and (b"access_denied" in ui or b"Access blocked" in ui)
    )


def wait_for_denial(device, timeout=180):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        code, windows, _ = device.call("shell", "dumpsys", "window", timeout=10)
        if code == 0 and focused_package(windows) == BROWSER_PACKAGE:
            if provider_denied(provider_ui(device)):
                return
        time.sleep(1)
    raise RuntimeError("auth-provider-denial-unconfirmed")


def run_suite(args, core):
    started = time.monotonic()
    errors = []
    device = core.Device(args.device)
    folder = args.output / "auth-retry"
    folder.mkdir(parents=True, exist_ok=True)
    setup_complete = False
    try:
        if device.require("shell", "getprop", "ro.kernel.qemu").strip() != b"1":
            raise core.RunnerFailure("auth-retry-requires-emulator")
        if args.configure_emulator:
            device.configure_emulator()
        device.verify_locale()
        if args.apk:
            device.install(Path(args.apk).resolve())
        device.verify_setup()
        setup_complete = True
        device.clear()
        redactor = core.Redactor({})
        core.run_maestro(device, FLOW, folder, redactor, args.flow_timeout, sensitive=True)
        wait_for_provider(device, "auth-cancel-google")
        print("전용 DEV 계정으로 구글 제공자의 접근 거부 오류를 재현해 주세요.", flush=True)
        wait_for_denial(device)
        wait_for_return(device, timeout=60)
        core.run_maestro(device, "auth-retry-return", folder, redactor, args.flow_timeout, sensitive=True)
        wait_for_provider(device, "auth-cancel-google")
        device.require("shell", "input", "keyevent", "KEYCODE_BACK")
        wait_for_return(device)
    except core.RunInterrupted:
        errors.append("run-interrupted")
    except core.RunnerFailure as failure:
        errors.extend(core.failure_codes(failure))
    except RuntimeError as failure:
        errors.append(str(failure))
    except Exception:
        errors.append("auth-retry-driver-failed")
    finally:
        if setup_complete:
            try:
                device.require("shell", "am", "force-stop", BROWSER_PACKAGE)
                device.clear()
            except Exception:
                errors.append("auth-retry-cleanup-failed")
    return [(FLOW, time.monotonic() - started, errors)]
