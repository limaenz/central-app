#!/usr/bin/env python3
"""Native Messaging process. The service owns state and listens on a private Unix socket."""

import os
import socket
import sys
import threading

if __package__:
    from .paths import state_path
else:
    from paths import state_path


def to_browser(connection):
    try:
        while data := connection.recv(65536):
            sys.stdout.buffer.write(data)
            sys.stdout.buffer.flush()
    except OSError:
        pass


def from_browser(connection):
    try:
        while data := os.read(sys.stdin.fileno(), 65536):
            connection.sendall(data)
    except OSError:
        pass
    finally:
        try:
            connection.shutdown(socket.SHUT_WR)
        except OSError:
            pass


def main():
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as connection:
        try:
            connection.connect(str(state_path() / "browser.sock"))
        except OSError:
            print("Central de Trabalho: serviço local indisponível.", file=sys.stderr)
            return 1
        threading.Thread(target=from_browser, args=(connection,), daemon=True).start()
        to_browser(connection)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
