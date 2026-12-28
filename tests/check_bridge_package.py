"""Exercise the distributed bridge in an isolated Linux user profile."""

import json
import os
import re
import select
import subprocess
import sys
import tempfile
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import ProxyHandler, build_opener
from zipfile import ZipFile


def check(package, root):
    with ZipFile(package) as archive:
        archive.extractall(root)
        host = "bridge/native_host.py"
        (root / host).chmod(archive.getinfo(host).external_attr >> 16 & 0o777)
    profile = root / "profile"
    extension_id = "a" * 32
    command = [sys.executable, "-E", "-s", "-m", "bridge", "install-host",
               "--browser", "chrome", "--extension-id", extension_id, "--serve", "--port", "0"]
    env = {"HOME": str(profile), "PATH": os.environ["PATH"], "CENTRAL_STATE_DIR": str(profile / "state")}
    with subprocess.Popen(command, cwd=root, env=env, stdout=subprocess.PIPE, bufsize=0) as process:
        try:
            for _ in range(2):
                if not select.select([process.stdout], [], [], 10)[0]:
                    raise TimeoutError("The bridge did not start.")
                line = process.stdout.readline().decode().strip()
            if not re.fullmatch(r"Local API at http://127\.0\.0\.1:\d+", line):
                raise RuntimeError("Unexpected local endpoint.")
            base = line.split()[-1]
            manifest = profile / ".config/google-chrome/NativeMessagingHosts/com.central_trabalho.bridge.json"
            registration = json.loads(manifest.read_text())
            if (registration["allowed_origins"] != [f"chrome-extension://{extension_id}/"]
                    or Path(registration["path"]) != root / host):
                raise RuntimeError("Registro incorreto do host.")
            client = build_opener(ProxyHandler({}))
            with client.open(base + "/v1/health", timeout=5) as response:
                if json.load(response) != {"ok": True}:
                    raise RuntimeError("Bridge verification failed.")
            try:
                client.open(base + "/v1/inbox", timeout=5).close()
            except HTTPError as exc:
                exc.close()
                if exc.code != 401:
                    raise
            else:
                raise RuntimeError("The bridge allowed unauthenticated access.")
        finally:
            process.terminate()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="central package ") as directory:
        check(sys.argv[1], Path(directory).resolve())
