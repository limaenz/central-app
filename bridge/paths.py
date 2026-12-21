import os
from pathlib import Path

HOST_NAME = "com.central_trabalho.bridge"
FIREFOX_ADDON_ID = "central-trabalho@local"


def state_path():
    override = os.environ.get("CENTRAL_STATE_DIR")
    return Path(override).expanduser() if override else Path(
        os.environ.get("XDG_STATE_HOME") or Path.home() / ".local" / "state",
    ) / "central-trabalho"


def check_state_directory(path):
    path.mkdir(mode=0o700, parents=True, exist_ok=True)
    info = path.stat()
    if info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise ValueError("Use um diretório de estado próprio com permissões 0700.")
    return path
