# Central App browser extension

Use the Chromium package for Chrome, Chromium, or Edge and the Firefox package for a temporary Firefox installation. Keep the extension in a permanent directory and install the Native Messaging host before binding tabs. [Installation guide](../docs/INSTALLATION.md)

In the extension menu, use **Installation ID** to find the Chromium extension ID. Open Teams Web and Outlook Web and choose **Use this tab** for each service. The extension reads the permitted tabs and reconnects to the local bridge when it restarts.

Build an unpacked package using `node extension/build-package.mjs chromium OUTPUT_DIR` or `node extension/build-package.mjs firefox OUTPUT_DIR`. Use `--fixture` only for local integration tests.
