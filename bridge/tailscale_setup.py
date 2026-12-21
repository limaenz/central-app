import json
import os
import re
import shutil
import sqlite3
import subprocess
import sys
import time
from contextlib import closing
from pathlib import Path
from urllib.request import ProxyHandler, build_opener

from .paths import check_state_directory, state_path
from .state import PAIR_TTL_SECONDS, issue_pairing_code


def tailscale_binary():
    if command := shutil.which("tailscale"):
        return command
    if os.name == "nt":
        command = Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Tailscale" / "tailscale.exe"
        if command.is_file():
            return str(command)
    raise ValueError("Instale o cliente oficial do Tailscale e entre na sua rede privada.")


def tailscale_json(command, *args):
    try:
        process = subprocess.run(
            [command, *args], capture_output=True, check=True, text=True, timeout=12,
        )
        result = json.loads(process.stdout)
    except (subprocess.SubprocessError, ValueError) as exc:
        raise ValueError("Não foi possível consultar o Tailscale. Verifique se ele está em execução.") from exc
    if not isinstance(result, dict):
        raise ValueError("Resposta inesperada do Tailscale. Atualize o cliente oficial.")
    return result


def tailscale_host(status):
    if status.get("BackendState") != "Running":
        raise ValueError("Conecte o Tailscale do computador à mesma rede privada do Android.")
    hostname = ((status.get("Self") or {}).get("DNSName") or "").rstrip(".").lower()
    if len(hostname) > 253 or not re.fullmatch(
        r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.){2,}ts\.net", hostname,
    ):
        raise ValueError("O Tailscale não informou um endereço .ts.net válido para o computador.")
    return hostname


def port_in_use(config, port):
    ending = f":{port}"
    return (
        str(port) in (config.get("TCP") or {})
        or any(host.endswith(ending) for host in (config.get("Web") or {}))
        or any(host.endswith(ending) and active for host, active in (config.get("AllowFunnel") or {}).items())
        or any(port_in_use(session, port) for session in (config.get("Foreground") or {}).values())
    )


def serve_matches(config, hostname, port, target):
    key = f"{hostname}:{port}"
    if any(host.endswith(f":{port}") and active for host, active in (config.get("AllowFunnel") or {}).items()):
        raise ValueError("Há um Funnel ativo nessa porta. Escolha outra com --https-port.")
    if any(port_in_use(session, port) for session in (config.get("Foreground") or {}).values()):
        raise ValueError("Há um Serve em primeiro plano nessa porta. Escolha outra com --https-port.")
    listener = (config.get("TCP") or {}).get(str(port), {})
    web = {host: settings for host, settings in (config.get("Web") or {}).items() if host.endswith(f":{port}")}
    if listener == {"HTTPS": True} and web == {key: {"Handlers": {"/": {"Proxy": target}}}}:
        return True
    if port_in_use(config, port):
        raise ValueError("A porta HTTPS já está configurada no Tailscale. Escolha outra com --https-port.")
    return False


def bridge_healthy(url):
    try:
        # The private host and loopback port go directly to the local network stack.
        with build_opener(ProxyHandler({})).open(f"{url}/v1/health", timeout=4) as response:
            return (
                response.url == f"{url}/v1/health"
                and response.headers.get("Server", "").strip() == "CentralTrabalho"
                and json.loads(response.read(256)) == {"ok": True}
            )
    except (OSError, ValueError):
        return False


def running_pairing_code(directory):
    path = directory / "central.sqlite3"
    if not path.is_file():
        raise ValueError("Use o mesmo --state-dir da ponte em execução.")
    check_state_directory(directory)
    with closing(sqlite3.connect(f"{path.resolve().as_uri()}?mode=rw", uri=True)) as connection:
        if connection.execute("SELECT 1 FROM sqlite_master WHERE name = 'pairing' AND type = 'table'").fetchone() is None:
            raise ValueError("Reinicie a ponte uma vez com esta versão para habilitar novos convites.")
        return issue_pairing_code(connection)


def prepare_tailscale(port, https_port):
    target = f"http://127.0.0.1:{port}"
    if not bridge_healthy(target):
        raise ValueError(f"A ponte precisa estar em execução em {target}. Confira a opção --port.")
    command = tailscale_binary()
    hostname = tailscale_host(tailscale_json(command, "status", "--json"))
    existing = tailscale_json(command, "serve", "status", "--json")
    if not serve_matches(existing, hostname, https_port, target):
        try:
            subprocess.run([command, "serve", "--bg", f"--https={https_port}", target], check=True)
        except subprocess.CalledProcessError as exc:
            raise ValueError("Conclua as etapas informadas pelo Tailscale e execute novamente.") from exc
        configured = tailscale_json(command, "serve", "status", "--json")
        if not serve_matches(configured, hostname, https_port, target):
            raise ValueError("O Tailscale ainda não confirmou o encaminhamento HTTPS privado.")
    suffix = "" if https_port == 443 else f":{https_port}"
    endpoint = f"https://{hostname}{suffix}"
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        if bridge_healthy(endpoint):
            return endpoint
        time.sleep(1)
    raise ValueError("O Serve está configurado, mas o HTTPS da Central ainda não respondeu. Confira o DNS e o certificado do Tailscale.")


def setup_tailscale(args):
    endpoint = prepare_tailscale(args.port, args.https_port)
    code = running_pairing_code(args.state_dir)
    print(f"Endereço: {endpoint}")
    print(f"Código: {code} (uso único, válido por {PAIR_TTL_SECONDS // 60} minutos)")
    print(f"Convite: {endpoint}#{code}")
    if not args.no_qr and sys.stdout.isatty():
        try:
            from qrcode import QRCode
        except ImportError:
            return
        qr = QRCode()
        qr.add_data(f"{endpoint}#{code}")
        qr.print_ascii(invert=True)


def valid_port(value):
    port = int(value)
    if not 1 <= port <= 65535:
        raise ValueError("A porta precisa estar entre 1 e 65535.")
    return port


def add_commands(commands):
    setup = commands.add_parser("setup-tailscale", help="Configura HTTPS privado e gera um convite para o Android")
    setup.add_argument("--port", default=8787, type=valid_port, help="Porta local da ponte")
    setup.add_argument("--https-port", default=443, type=valid_port, help="Porta HTTPS na rede Tailscale")
    setup.add_argument("--state-dir", type=Path, default=state_path())
    setup.add_argument("--no-qr", action="store_true", help="Mostra o endereço, o código e o convite em texto")
    setup.set_defaults(action=setup_tailscale)
