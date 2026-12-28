#!/bin/sh
set -eu

repo_dir=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
cd "$repo_dir"

fail() {
    printf '%s\n' "$*" >&2
    exit 1
}

release_versions() {
    python3 - "$1" "$2" <<'PY'
import json
import re
import sys
from pathlib import Path

source = Path(sys.argv[1])
tag = sys.argv[2]
extension = json.loads((source / "extension/manifest.json").read_text(encoding="utf-8"))
package = json.loads((source / "extension/package.json").read_text(encoding="utf-8"))
lock = json.loads((source / "extension/package-lock.json").read_text(encoding="utf-8"))
gradle = (source / "android/app/build.gradle.kts").read_text(encoding="utf-8")
names = re.findall(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', gradle, flags=re.MULTILINE)
codes = re.findall(r'^\s*versionCode\s*=\s*([1-9]\d*)\s*$', gradle, flags=re.MULTILINE)
version = extension.get("version")
if (
    not isinstance(version, str) or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version)
    or names != [version] or len(codes) != 1 or (tag and tag != f"v{version}")
    or any(meta.get("version") != version for meta in (package, lock, lock["packages"][""]))
):
    sys.exit("Versões incompatíveis entre Android, extensão e tag.")
for readme in ("README.md", "README.en.md"):
    content = (source / readme).read_text(encoding="utf-8")
    for suffix in (".apk", "-bridge.zip", "-chromium.zip", "-firefox.zip", "SHA256SUMS"):
        name = suffix if suffix == "SHA256SUMS" else f"central-app-v{version}{suffix}"
        if f"/releases/download/v{version}/{name})" not in content:
            sys.exit(f"Confira o link de {name} em {readme}.")
if f"## [{version}]" not in (source / "CHANGELOG.md").read_text(encoding="utf-8"):
    sys.exit("Atualize o histórico de versões.")
print(version, codes[0])
PY
}

verify_notices() {
    python3 - "$1" "$2" "$3" <<'PY'
import sys
from pathlib import Path
from zipfile import ZipFile

source, package, prefix = sys.argv[1:]
with ZipFile(package) as archive:
    for name in ("LICENSE", "NOTICE"):
        if archive.read(prefix + name) != (Path(source) / name).read_bytes():
            sys.exit(f"{name} divergente em {package}")
PY
}

package_component() {
    source_dir=$1
    browser=$2
    output=$3
    version=$4
    build_dir="$output/$browser"
    if [ "$browser" = bridge ]; then
        mkdir -p "$build_dir/bridge" "$build_dir/docs" "$build_dir/extension"
        for module in __init__ __main__ browser http_api inbox_items native_host paths protocol state tailscale_setup windows_host windows_ipc; do
            cp "$source_dir/bridge/$module.py" "$build_dir/bridge/"
        done
        for doc in LICENSE NOTICE SECURITY.md CONTRIBUTING.md docs/INSTALACAO.md extension/README.md; do
            cp "$source_dir/$doc" "$build_dir/$doc"
        done
    else
        node "$source_dir/extension/build-package.mjs" "$browser" "$build_dir"
    fi
    python3 - "$build_dir" "$output/central-app-v$version-$browser.zip" "$version" <<'PY'
import json
import sys
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

source = Path(sys.argv[1])
version = sys.argv[3]
if source.name != "bridge":
    manifest = json.loads((source / "manifest.json").read_text(encoding="utf-8"))
    if manifest.get("version") != version:
        sys.exit("Versão incorreta no manifesto empacotado.")
    if "fixtureAllowed: false" not in (source / "config.js").read_text() or "127.0.0.1" in json.dumps(manifest):
        sys.exit("Configuração de teste indevida no pacote da extensão.")
with ZipFile(sys.argv[2], mode="x") as archive:
    for path in sorted(source.rglob("*")):
        if not path.is_file():
            continue
        member = ZipInfo(path.relative_to(source).as_posix())
        member.create_system = 3
        member.external_attr = (0o100755 if member.filename == "bridge/native_host.py" else 0o100644) << 16
        archive.writestr(member, path.read_bytes(), compress_type=ZIP_DEFLATED, compresslevel=9)
PY
    verify_notices "$source_dir" "$output/central-app-v$version-$browser.zip" ""
    rm -r -- "$build_dir"
}

if [ "${1:-}" = "--check" ]; then
    [ "$#" -le 2 ] || fail 'Uso: scripts/package-release.sh --check [vX.Y.Z]'
    versions=$(release_versions "$repo_dir" "${2:-}")
    version=${versions% *}
    staging=$(mktemp -d "${TMPDIR:-/tmp}/central-release-check.XXXXXXXX")
    trap 'rm -rf -- "$staging"' EXIT
    trap 'exit 1' HUP INT TERM
    mkdir -- "$staging/first" "$staging/second"
    for browser in chromium firefox bridge; do
        package_component "$repo_dir" "$browser" "$staging/first" "$version"
        package_component "$repo_dir" "$browser" "$staging/second" "$version"
        asset="central-app-v$version-$browser.zip"
        cmp "$staging/first/$asset" "$staging/second/$asset"
    done
    python3 tests/check_bridge_package.py "$staging/first/central-app-v$version-bridge.zip"
    printf 'Versões consistentes (%s) e ZIPs reproduzidos nesta máquina.\n' "$versions"
    exit
fi

tag=${1:-}
[ "$#" -eq 1 ] && printf '%s\n' "$tag" | grep -Eq '^v[0-9]+\.[0-9]+\.[0-9]+$' ||
    fail 'Uso: scripts/package-release.sh vX.Y.Z'
tag_ref="refs/tags/$tag"
[ "$(git cat-file -t "$tag_ref" 2>/dev/null)" = tag ] || fail 'Crie uma tag anotada para o commit candidato.'
commit=$(git rev-parse --verify "$tag_ref^{commit}")
[ "$commit" = "$(git rev-parse HEAD)" ] || fail 'Abra um checkout no commit indicado pela tag.'

: "${CENTRAL_ANDROID_SDK:?Informe o caminho absoluto do SDK Android}"
: "${CENTRAL_SIGNING_KEYSTORE:?Informe o arquivo da chave de assinatura}"
: "${CENTRAL_SIGNING_PASSFILE:?Informe o arquivo protegido com a senha da chave}"

official_id=io.github.limaenz.centralapp
application_id=${CENTRAL_APPLICATION_ID:-$official_id}
# Android only updates an app signed with the same certificate.
if [ "$application_id" = "$official_id" ]; then
    expected_certificate=8e87a92f8076c0ad197865d77676518e44c75c1178314a8e1295cfab5381d2ed
else
    expected_certificate=${CENTRAL_SIGNING_CERTIFICATE:-}
fi

apk_tools="$CENTRAL_ANDROID_SDK/build-tools/36.0.0"
destination="$repo_dir/dist/$tag"
[ ! -e "$destination" ] || fail "Diretório de saída já existe: $destination"
mkdir -p "$repo_dir/dist"
staging=$(mktemp -d "$repo_dir/dist/.package.XXXXXXXX")
trap 'rm -rf -- "$staging"' EXIT
trap 'exit 1' HUP INT TERM
source="$staging/source"
assets="$staging/assets"
mkdir -- "$source" "$assets"
git archive --format=tar "$commit" | tar -x -C "$source"
versions=$(release_versions "$source" "$tag")
version=${versions% *}
version_code=${versions##* }
previous_tag=$(git describe --tags --abbrev=0 --match 'v[0-9]*.[0-9]*.[0-9]*' "$commit^" 2>/dev/null || true)
if [ -n "$previous_tag" ]; then
    previous_code=$(git show "$previous_tag:android/app/build.gradle.kts" |
        sed -nE 's/^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*([0-9]+)[[:space:]]*$/\1/p')
    [ -n "$previous_code" ] && [ "$version_code" -gt "$previous_code" ] ||
        fail "versionCode precisa ser maior que o da versão $previous_tag."
fi
(
    cd "$source/android"
    ANDROID_HOME="$CENTRAL_ANDROID_SDK" ANDROID_SDK_ROOT="$CENTRAL_ANDROID_SDK" ./gradlew --no-daemon \
        "-Pcentral.applicationId=$application_id" :app:assembleRelease
)
unsigned="$source/android/app/build/outputs/apk/release/app-release-unsigned.apk"
aligned="$staging/aligned.apk"
apk="central-app-$tag.apk"
"$apk_tools/zipalign" -P 16 -f 4 "$unsigned" "$aligned"
"$apk_tools/apksigner" sign --ks "$CENTRAL_SIGNING_KEYSTORE" \
    --ks-key-alias "${CENTRAL_SIGNING_ALIAS:-central-app}" \
    --ks-pass "file:$CENTRAL_SIGNING_PASSFILE" --v4-signing-enabled false --out "$assets/$apk" "$aligned"
signature=$("$apk_tools/apksigner" verify --verbose --print-certs "$assets/$apk")
certificate=$(printf '%s\n' "$signature" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
if ! printf '%s\n' "$signature" | grep -qx 'Number of signers: 1' ||
    [ "$certificate" != "${expected_certificate:-$certificate}" ]; then
    fail 'O certificado do APK difere do certificado esperado para este aplicativo.'
fi
[ -n "$expected_certificate" ] ||
    printf 'Guarde CENTRAL_SIGNING_CERTIFICATE=%s para conferir as próximas versões.\n' "$certificate"
"$apk_tools/zipalign" -c -P 16 4 "$assets/$apk"
verify_notices "$source" "$assets/$apk" "assets/legal/"
apk_metadata=$("$apk_tools/aapt" dump badging "$assets/$apk")
case "$apk_metadata" in
    "package: name='$application_id' versionCode='$version_code' versionName='$version' "*) ;;
    *) fail 'O identificador ou a versão do APK diverge da configuração Android.' ;;
esac

for browser in chromium firefox bridge; do
    package_component "$source" "$browser" "$assets" "$version"
done
python3 "$source/tests/check_bridge_package.py" "$assets/central-app-$tag-bridge.zip"
(
    cd "$assets"
    sha256sum "$apk" "central-app-$tag-chromium.zip" "central-app-$tag-firefox.zip" "central-app-$tag-bridge.zip" > SHA256SUMS
    sha256sum -c SHA256SUMS
)
# Keep diagnostics outside dist so a wildcard upload cannot publish the R8 map.
mapping_dir="$repo_dir/artifacts/mapping/$tag/$commit"
mkdir -p "$mapping_dir"
install -m 600 "$source/android/app/build/outputs/mapping/release/mapping.txt" "$mapping_dir/mapping.txt"
mv -T -- "$assets" "$destination"
printf 'Artefatos do commit %s em %s\n' "$commit" "$destination"
