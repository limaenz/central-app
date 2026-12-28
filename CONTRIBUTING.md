# Contributing

Use US English for project communication, user-facing text, and documentation. Check existing issues before filing a report. Include the component versions, environment, reproduction steps, and expected and observed behavior. Use synthetic or anonymized examples and report vulnerabilities privately. [Security policy](SECURITY.md)

## Development and verification

Use Python 3.11 or later for the bridge, Node.js 24 and Playwright Chromium for the extension, and JDK 17 with Android SDK 36 for the APK.

```sh
python3 -m unittest discover -s tests -v
(cd extension && npm ci && npx playwright install chromium && npm test)
PLAYWRIGHT_MODULE="$PWD/extension/node_modules/playwright" node tests/browser_integration.cjs
(cd android && ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug)
```

Use `CENTRAL_BENCH_ROUNDS=50` with the integration command to measure how long it takes for a background tab update to reach the local API. The test uses generated pages and an isolated bridge. On Windows, run bridge tests with `py -3 -m unittest discover -s tests -v`.

Build the unpacked extensions using `node extension/build-package.mjs chromium OUTPUT_DIR` or the `firefox` target. The output directory must be new and outside `extension/`. Follow the [installation guide](docs/INSTALLATION.md) for manual verification and the [release guide](docs/RELEASE.md) for signed packages.
