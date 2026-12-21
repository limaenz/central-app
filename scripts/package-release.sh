#!/bin/sh
set -eu

repo_dir=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
cd "$repo_dir"

tag=${1:-}
if ! printf '%s\n' "$tag" | grep -Eq '^v[0-9]+\.[0-9]+\.[0-9]+$'; then
    printf '%s\n' 'Uso: scripts/package-release.sh vX.Y.Z' >&2
    exit 2
fi
: "${CENTRAL_ANDROID_SDK:?Informe o caminho do SDK Android}"
: "${CENTRAL_SIGNING_KEYSTORE:?Informe o arquivo da chave de assinatura}"
: "${CENTRAL_SIGNING_PASSFILE:?Informe o arquivo protegido com a senha da chave}"

apk_tools="$CENTRAL_ANDROID_SDK/build-tools/36.0.0"
destination="$repo_dir/dist/$tag"
if [ -e "$destination" ]; then
    printf 'Diretório de saída já existe: %s\n' "$destination" >&2
    exit 1
fi
mkdir -p "$repo_dir/dist"
staging=$(mktemp -d "$repo_dir/dist/.package.XXXXXXXX")
trap 'rm -rf -- "$staging"' EXIT
trap 'exit 1' HUP INT TERM

(
    cd "$repo_dir/android"
    ./gradlew :app:assembleRelease
)
unsigned="$repo_dir/android/app/build/outputs/apk/release/app-release-unsigned.apk"
aligned="$staging/aligned.apk"
apk="central-app-$tag.apk"
"$apk_tools/zipalign" -P 16 -f 4 "$unsigned" "$aligned"
"$apk_tools/apksigner" sign --ks "$CENTRAL_SIGNING_KEYSTORE" \
    --ks-key-alias "${CENTRAL_SIGNING_ALIAS:-central-app}" \
    --ks-pass "file:$CENTRAL_SIGNING_PASSFILE" --out "$staging/$apk" "$aligned"
"$apk_tools/apksigner" verify --verbose "$staging/$apk"
apk_metadata=$("$apk_tools/aapt" dump badging "$staging/$apk")
printf '%s\n' "$apk_metadata" | grep -q "^package: name='io.github.limaenz.centralapp'.* versionName='${tag#v}' "
rm -f -- "$aligned"

for browser in chromium firefox; do
    node extension/build-package.mjs "$browser" "$staging/$browser"
    (cd "$staging/$browser" && zip -q "$staging/central-app-$tag-$browser.zip" ./*)
    rm -r -- "$staging/$browser"
done
(
    cd "$staging"
    sha256sum "$apk" "central-app-$tag-chromium.zip" "central-app-$tag-firefox.zip" > SHA256SUMS
)
mv -- "$staging" "$destination"
printf 'Artefatos em %s\n' "$destination"
