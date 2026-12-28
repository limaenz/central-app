# Releases

Keep the tag `vX.Y.Z`, Android `versionName`, and the versions in the extension manifest, package file, and lockfile in sync. Update the README download links and changelog, and increment Android `versionCode`. The official application ID is `io.github.limaenz.centralapp`. Development builds use the `.debug` suffix.

## Prepare the commit

Run `scripts/package-release.sh --check vX.Y.Z` to check version consistency and reproducibility of the ZIPs. CI validates the bridge on Linux and Windows, runs the Chromium integration tests, and builds, tests, and lints Android. Record any physical device verification in the release notes.

## Package and sign

Use Linux, Git, JDK 17, Android SDK 36, Build Tools 36.0.0, Node.js, and Python 3. Create an annotated tag for the validated commit and run the packaging script.

```sh
tag=vX.Y.Z
commit=$(git rev-parse HEAD)
git tag -a "$tag" -m "Central App $tag" "$commit"
scripts/package-release.sh "$tag"
```

Set the following absolute paths in the environment before packaging.

| Variable | Value |
| --- | --- |
| `CENTRAL_ANDROID_SDK` | Android SDK directory |
| `CENTRAL_SIGNING_KEYSTORE` | Distribution PKCS#12 keystore |
| `CENTRAL_SIGNING_PASSFILE` | Protected password file |
| `CENTRAL_SIGNING_ALIAS` | Optional alias, defaults to `central-app` |

Keep the keystore and password outside the checkout. The script builds from the tagged source archive and verifies APK version, alignment, and signature. ZIP metadata is fixed for reproducibility.

The official signing certificate has SHA-256 `8e87a92f8076c0ad197865d77676518e44c75c1178314a8e1295cfab5381d2ed`. The script requires this certificate for the official application ID.

The release and local `optimized` variant use the same R8 configuration. Release mapping files are stored in `artifacts/mapping/<tag>/<commit>/mapping.txt` for crash diagnosis. Keep them outside the public downloads.

### Custom builds

Use a separate application ID and signing key for a fork so it can be installed alongside the official app.

| Variable | Value |
| --- | --- |
| `CENTRAL_APPLICATION_ID` | Custom application ID |
| `CENTRAL_SIGNING_CERTIFICATE` | Signing certificate SHA-256. Optional for the first release. |

For a debug build, use `./gradlew :app:assembleDebug -Pcentral.applicationId=org.example.central`.

Find the five files in `dist/<tag>/`.

- `central-app-<tag>.apk`
- `central-app-<tag>-chromium.zip`
- `central-app-<tag>-firefox.zip`
- `central-app-<tag>-bridge.zip`
- `SHA256SUMS`

## Verify and publish

Push the annotated tag, verify the remote commit and CI result, and prepare English release notes in `notes_file`.

```sh
git push origin "refs/tags/$tag"
test "$(git ls-remote origin "refs/tags/$tag^{}" | cut -f1)" = "$commit"
gh release create "$tag" --verify-tag --draft --title "Central App $tag" \
  --notes-file "$notes_file" \
  "dist/$tag/central-app-$tag.apk" "dist/$tag/central-app-$tag-chromium.zip" \
  "dist/$tag/central-app-$tag-firefox.zip" "dist/$tag/central-app-$tag-bridge.zip" "dist/$tag/SHA256SUMS"
```

Use `--prerelease` when applicable. Mark stable releases as latest.

Download the draft assets and compare them with the local checksums.

```sh
verification=$(mktemp -d)
gh release download "$tag" --dir "$verification"
cmp "dist/$tag/SHA256SUMS" "$verification/SHA256SUMS"
(cd "$verification" && sha256sum -c SHA256SUMS)
```

Publish using `gh release edit "$tag" --draft=false` and repeat the download verification.

Run `sha256sum -c SHA256SUMS` before installing. Android also verifies the APK signature during the update.