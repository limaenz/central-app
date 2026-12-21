import os
from pathlib import Path

HOST_NAME = "com.central_trabalho.bridge"
FIREFOX_ADDON_ID = "central-trabalho@local"


def windows_app_data():
    return Path(os.environ.get("LOCALAPPDATA") or Path.home() / "AppData" / "Local")


def state_path():
    override = os.environ.get("CENTRAL_STATE_DIR")
    if override:
        return Path(override).expanduser()
    if os.name == "nt":
        return windows_app_data() / "central-trabalho"
    return Path(
        os.environ.get("XDG_STATE_HOME") or Path.home() / ".local" / "state",
    ) / "central-trabalho"


def check_state_directory(path):
    if os.name == "nt":
        path = path.resolve()
        app_data = windows_app_data().resolve()
        # The endpoint key and database inherit the current profile's private ACL.
        if path == app_data or not path.is_relative_to(app_data):
            raise ValueError("No Windows, use um diretório de estado dentro de %LOCALAPPDATA%.")
        path.mkdir(parents=True, exist_ok=True)
        return path
    path.mkdir(mode=0o700, parents=True, exist_ok=True)
    info = path.stat()
    if info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise ValueError("Use um diretório de estado próprio com permissões 0700.")
    return path
