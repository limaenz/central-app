import re
import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BINARY = {".png", ".jpg", ".jpeg", ".webp", ".jar", ".ico"}
PRIVATE_FILES = re.compile(
    r"(?:^|/)(?:\.env(?:\..+)?|local\.properties|id_(?:rsa|ed25519)|.+\.(?:jks|keystore|p12|pkcs12|pfx|pem|key|(?:sqlite3?|db)(?:-journal|-shm|-wal)?|log|har|apk|idsig|crx|pass|pyc))$",
    re.IGNORECASE)
SECRETS = {
    "chave privada": r"-----BEGIN [A-Z ]*PRIVATE KEY-----",
    "token do GitHub": r"\b(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{30,})",
    "chave da AWS": r"\bAKIA[0-9A-Z]{16}\b",
    "chave do Google": r"\bAIza[0-9A-Za-z_-]{35}\b",
    "chave de API": r"\bsk-[A-Za-z0-9_-]{24,}",
    "token do Slack": r"\bxox[abprs]-[A-Za-z0-9-]{10,}",
    "chave do Tailscale": r"\btskey-[a-z]+-[A-Za-z0-9]{8,}",
    "JWT": r"\beyJ[A-Za-z0-9_-]{16,}\.eyJ[A-Za-z0-9_-]{16,}",
    "pasta pessoal": r"(?:/home/|/Users/|[A-Za-z]:\\\\?Users\\\\?)(?!(?:runner|user|usuario|example)\b)[A-Za-z0-9][\w.-]*",
    "endereço de rede Tailscale": r"\b(?:tail[0-9a-f]{4,}|[a-z]+-[a-z]+)\.ts\.net\b",
    "e-mail": r"\b[\w.+-]+@(?:gmail|hotmail|outlook|live|yahoo|icloud|proton|protonmail)\.[a-z.]{2,}\b",
}


class RepositoryTest(unittest.TestCase):
    """This project is public. New files are checked before they are committed."""

    def test_has_no_credentials_or_personal_data(self):
        listing = subprocess.run(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
                                 cwd=ROOT, capture_output=True)
        if listing.returncode:
            self.skipTest("Código baixado sem o histórico do Git.")
        patterns = {name: re.compile(pattern) for name, pattern in SECRETS.items()}
        found = []
        for name in filter(None, listing.stdout.decode().split("\0")):
            path = ROOT / name
            if not path.is_file():
                continue
            if PRIVATE_FILES.search(name):
                found.append(f"{name}: tipo de arquivo privado")
            data = path.read_bytes()
            if path.suffix.lower() in BINARY:
                if path.suffix.lower() == ".png" and any(chunk in data for chunk in (b"eXIf", b"tEXt", b"iTXt", b"zTXt")):
                    found.append(f"{name}: metadados na imagem")
                continue
            for number, line in enumerate(data.decode("utf-8", "replace").splitlines(), 1):
                # Report the place, never the value.
                found += [f"{name}:{number}: {kind}" for kind, pattern in patterns.items() if pattern.search(line)]
        self.assertEqual(found, [], "Retire estes dados antes de publicar.")


if __name__ == "__main__":
    unittest.main()
