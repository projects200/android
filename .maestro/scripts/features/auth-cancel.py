"""Inspect real provider browser entry before cancelling an OAuth request."""

import time
from pathlib import Path

from auth_provider import (
    APP_PACKAGE, BROWSER_PACKAGE, focused_package, provider_screen_visible,
    provider_ui, wait_for_provider, wait_for_return,
)

FLOWS = ("auth-cancel-kakao", "auth-cancel-google")


def observe_provider(device, flow, timeout=30):
    wait_for_provider(device, flow, timeout)


def wait_for_app(device, timeout=20):
    wait_for_return(device, timeout)


def run_one(core, args, device, flow, redactor):
    started = time.monotonic()
    errors = []
    folder = args.output / "auth-cancel" / flow
    folder.mkdir(parents=True, exist_ok=True)
    try:
        device.clear()
        core.run_maestro(device, flow, folder, redactor, args.flow_timeout, sensitive=True)
        observe_provider(device, flow)
        device.require("shell", "input", "keyevent", "KEYCODE_BACK")
        wait_for_app(device)
        core.run_maestro(device, "auth-cancel-return", folder, redactor, args.flow_timeout, sensitive=True)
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
