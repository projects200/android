"""Run actual provider authentication with operator-supplied DEV accounts."""

import json
import os
import time
from pathlib import Path

from auth_provider import (
    APP_PACKAGE, BROWSER_PACKAGE, focused_package, provider_screen_visible,
    provider_ui, wait_for_provider, wait_for_return,
)

FLOWS = ("auth-login-google",)
MEMBER_KEYS = {"auth-login-google": "MAESTRO_AUTH_GOOGLE_MEMBER_ID"}


def export_member(device):
    try:
        device.bootstrap("export")
        payload = device.require("shell", "-T", "run-as", APP_PACKAGE, "cat", "files/maestro-session.json")
        if len(payload) > 1048576:
            raise RuntimeError("auth-export-invalid")
        session = json.loads(payload)
        if (not isinstance(session, dict) or not isinstance(session.get("authState"), dict)
                or not session["authState"] or not isinstance(session.get("memberId"), str)
                or not session["memberId"]):
            raise RuntimeError("auth-export-invalid")
        return session["memberId"]
    except (TypeError, ValueError):
        raise RuntimeError("auth-export-invalid") from None
    finally:
        device.remove_private(include_session=True)


def verified_member(device, expected):
    if export_member(device) != expected:
        raise RuntimeError("auth-member-mismatch")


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
