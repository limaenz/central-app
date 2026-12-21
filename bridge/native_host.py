#!/usr/bin/env python3
"""Relay native messaging between the browser and the local bridge."""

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


def connect_local():
    if os.name == "nt":
        import msvcrt

        from .windows_ipc import connect

        for stream in (sys.stdin, sys.stdout):
            msvcrt.setmode(stream.fileno(), os.O_BINARY)
        return connect(state_path())
    connection = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    try:
        connection.connect(str(state_path() / "browser.sock"))
    except OSError:
        connection.close()
        raise
    return connection


def main():
    try:
        with connect_local() as connection:
            threading.Thread(target=from_browser, args=(connection,), daemon=True).start()
            to_browser(connection)
    except OSError:
        print("Central de Trabalho: serviço local indisponível.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
