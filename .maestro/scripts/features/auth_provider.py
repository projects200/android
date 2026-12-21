"""외부 인증 화면의 주소와 앱 상태를 확인합니다."""

import re
import time
import uuid

APP_PACKAGE = "com.project200.undabang"
BROWSER_PACKAGE = "com.android.chrome"
GOOGLE_MARKER = b"accounts.google.com"
PROVIDER_MARKERS = {
    "auth-cancel-google": GOOGLE_MARKER,
    "auth-login-google": GOOGLE_MARKER,
    "auth-cancel-kakao": b"accounts.kakao.com",
}


def focused_package(window_dump):
    if not isinstance(window_dump, bytes) or len(window_dump) > 262144:
        return None
    match = re.search(rb"mCurrentFocus=Window\{[^\n]*?\s([a-zA-Z0-9_.]+)/[a-zA-Z0-9_.$]+", window_dump)
    return match.group(1).decode("ascii") if match else None


def provider_address_visible(ui, marker):
    return isinstance(ui, bytes) and len(ui) <= 1048576 and b"<hierarchy" in ui and marker in ui


def provider_screen_visible(ui, flow):
    return provider_address_visible(ui, PROVIDER_MARKERS[flow])


def provider_ui(device):
    path = "/sdcard/undabang-auth-" + uuid.uuid4().hex + ".xml"
    # 인증 화면 원문은 기기 임시 파일에서 읽고 즉시 지웁니다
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
        time.sleep(1)
    raise RuntimeError("auth-app-return-unconfirmed")
