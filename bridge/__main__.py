import argparse
import errno
import ipaddress
import json
import os
import re
import socket
import sqlite3
import ssl
import sys
import threading
from contextlib import contextmanager
from pathlib import Path

from .browser import BrowserRouter
from .http_api import ApiServer
from .paths import FIREFOX_ADDON_ID, HOST_NAME, check_state_directory, state_path
from .state import State, revoke_all
from .tailscale_setup import add_commands

BROWSERS = {
    "chrome": ".config/google-chrome/NativeMessagingHosts",
    "chromium": ".config/chromium/NativeMessagingHosts",
    "brave": ".config/BraveSoftware/Brave-Browser/NativeMessagingHosts",
    "edge": ".config/microsoft-edge/NativeMessagingHosts",
    "vivaldi": ".config/vivaldi/NativeMessagingHosts",
    "firefox": ".mozilla/native-messaging-hosts",
}


def existing_socket(path):
    if not path.exists():
        return False
    if not path.is_socket():
        raise ValueError("O caminho browser.sock já existe e não é um socket.")
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as probe:
        try:
            probe.connect(str(path))
        except OSError as exc:
            if exc.errno != errno.ECONNREFUSED:
                raise
            path.unlink()
            return False
    return True


def loopback(host):
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return host == "localhost"


@contextmanager
def service_lock(directory):
    with (directory / "service.lock").open("a+b") as lock:
        try:
            if os.name == "nt":
                import msvcrt

                lock.seek(0)
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl

                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as exc:
            if exc.errno not in (errno.EACCES, errno.EAGAIN, errno.EDEADLK):
                raise
            raise ValueError("O serviço já está em execução neste diretório.") from exc
        yield


@contextmanager
def browser_server(directory, router):
    if os.name == "nt":
        from .windows_ipc import BrowserIpcServer

        with BrowserIpcServer(directory, router) as browser:
            yield browser
        return

    from .browser import BrowserServer

    path = directory / "browser.sock"
    if existing_socket(path):
        raise ValueError("O socket do navegador já está em uso.")
    with BrowserServer(path, router) as browser:
        try:
            path.chmod(0o600)
            yield browser
        finally:
            path.unlink(missing_ok=True)


def serve(args):
    if bool(args.cert) != bool(args.key):
        raise ValueError("Informe --cert e --key juntos.")
    if not loopback(args.bind) and not args.cert:
        raise ValueError("A API requer TLS para escutar fora de 127.0.0.1.")
    directory = check_state_directory(args.state_dir)
    with service_lock(directory):
        state = State(directory / "central.sqlite3")
        router = BrowserRouter(state)
        with ApiServer((args.bind, args.port), state, router) as api:
            if args.cert:
                context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
                context.minimum_version = ssl.TLSVersion.TLSv1_2
                context.load_cert_chain(args.cert, args.key)
                # Handshake is performed inside the request thread, avoiding a slow client on accept.
                api.socket = context.wrap_socket(api.socket, server_side=True, do_handshake_on_connect=False)
            with browser_server(directory, router) as browser:
                threading.Thread(target=browser.serve_forever, daemon=True).start()
                try:
                    scheme = "https" if args.cert else "http"
                    print(f"API local em {scheme}://{args.bind}:{api.server_port}", flush=True)
                    if args.pair:
                        code = state.issue_pairing_code()
                        print(f"Código de pareamento: {code} (uso único, válido por 10 minutos)", flush=True)
                    api.serve_forever()
                except KeyboardInterrupt:
                    pass
                finally:
                    browser.shutdown()


def install_host(args):
    manifest = {
        "name": HOST_NAME,
        "description": "Ponte local da Central de Trabalho",
        "type": "stdio",
    }
    if args.browser == "firefox":
        manifest["allowed_extensions"] = [args.extension_id or FIREFOX_ADDON_ID]
    else:
        if not args.extension_id or not re.fullmatch(r"[a-p]{32}", args.extension_id):
            raise ValueError("Informe o ID da extensão mostrado no Chromium.")
        manifest["allowed_origins"] = [f"chrome-extension://{args.extension_id}/"]
    if os.name == "nt":
        from .windows_host import launcher

        executable = launcher(args.browser, args.manifest_dir, Path(__file__).resolve().parents[1])
        directory = executable.parent
    else:
        executable = Path(__file__).with_name("native_host.py").resolve()
        if not os.access(executable, os.X_OK):
            raise ValueError("Dê permissão de execução a bridge/native_host.py antes de registrar o host.")
        directory = args.manifest_dir or Path.home() / BROWSERS[args.browser]
        directory.mkdir(parents=True, exist_ok=True)
    manifest["path"] = str(executable)
    target = directory / f"{HOST_NAME}.json"
    try:
        with target.open("x", encoding="utf-8") as output:
            json.dump(manifest, output, indent=2)
            output.write("\n")
    except FileExistsError:
        if json.loads(target.read_text(encoding="utf-8")) != manifest:
            raise ValueError(f"Já existe um cadastro diferente em {target}.")
    if os.name == "nt":
        from .windows_host import register_manifest

        register_manifest(args.browser, target)
    print(target)
    if args.serve:
        serve(args)


def revoke(args):
    path = args.state_dir / "central.sqlite3"
    if not path.is_file():
        print("Nenhum pareamento encontrado.")
        return
    with sqlite3.connect(path) as db:
        count = revoke_all(db)
    print(f"Pareamentos revogados: {count}")


def main():
    parser = argparse.ArgumentParser(description="Central de Trabalho no computador")
    commands = parser.add_subparsers(required=True)
    start = commands.add_parser("serve", help="Executa a ponte HTTP e o canal do navegador")
    start.add_argument("--state-dir", type=Path, default=state_path())
    start.add_argument("--bind", default="127.0.0.1")
    start.add_argument("--port", default=8787, type=int)
    start.add_argument("--cert", type=Path)
    start.add_argument("--key", type=Path)
    start.add_argument("--pair", action="store_true", help="Mostra um código de pareamento na inicialização")
    start.set_defaults(action=serve)
    install = commands.add_parser("install-host", help="Registra o host no navegador deste usuário")
    install.add_argument("--browser", choices=BROWSERS, required=True)
    install.add_argument("--extension-id")
    install.add_argument("--manifest-dir", type=Path)
    install.add_argument("--serve", action="store_true", help="Inicia a ponte local após o registro")
    install.add_argument("--port", default=8787, type=int, help="Porta local para --serve")
    install.set_defaults(action=install_host, state_dir=state_path(), bind="127.0.0.1", cert=None, key=None, pair=False)
    remove = commands.add_parser("revoke-all", help="Revoga aparelhos e convites pendentes")
    remove.add_argument("--state-dir", type=Path, default=state_path())
    remove.set_defaults(action=revoke)
    add_commands(commands)
    args = parser.parse_args()
    try:
        args.action(args)
    except (OSError, ValueError, sqlite3.Error) as exc:
        print(str(exc), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
