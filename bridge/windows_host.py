"""Register Chromium and Firefox native messaging hosts for the Windows user."""

import sys

from .paths import HOST_NAME, check_state_directory, state_path


REGISTRY_BROWSER_PATHS = {
    "chrome": r"Software\Google\Chrome\NativeMessagingHosts",
    "chromium": r"Software\Chromium\NativeMessagingHosts",
    "edge": r"Software\Microsoft\Edge\NativeMessagingHosts",
    "firefox": r"Software\Mozilla\NativeMessagingHosts",
}


def launcher_source(python, checkout):
    # Batch files expand percent signs even inside quoted paths.
    python = str(python).replace("%", "%%")
    checkout = str(checkout).replace("%", "%%")
    return (
        "@echo off\r\n"
        "chcp 65001 >nul\r\n"
        "setlocal DisableDelayedExpansion\r\n"
        f'cd /d "{checkout}" || exit /b 1\r\n'
        f'"{python}" -E -s -m bridge.native_host\r\n'
    ).encode("utf-8")


def launcher(browser, directory, checkout):
    if browser not in REGISTRY_BROWSER_PATHS:
        raise ValueError("No Windows, selecione Chrome, Chromium, Edge ou Firefox.")
    if directory is None:
        directory = check_state_directory(state_path()) / "native-host" / browser
    directory = directory.resolve()
    directory.mkdir(parents=True, exist_ok=True)
    target = directory / "central-native-host.bat"
    expected = launcher_source(sys.executable, checkout)
    try:
        with target.open("xb") as output:
            output.write(expected)
    except FileExistsError:
        if target.read_bytes() != expected:
            raise ValueError(f"A different launcher already exists at {target}.") from None
    return target


def register_manifest(browser, target):
    import winreg

    registry_path = REGISTRY_BROWSER_PATHS[browser] + "\\" + HOST_NAME
    with winreg.CreateKeyEx(winreg.HKEY_CURRENT_USER, registry_path, access=winreg.KEY_READ | winreg.KEY_WRITE) as key:
        try:
            actual, kind = winreg.QueryValueEx(key, "")
        except FileNotFoundError:
            winreg.SetValueEx(key, "", 0, winreg.REG_SZ, str(target))
        else:
            if kind != winreg.REG_SZ or actual != str(target):
                raise ValueError(f"A different registration already exists at HKCU\\{registry_path}.")
