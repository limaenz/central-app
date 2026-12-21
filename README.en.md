# Central de Trabalho

Central de Trabalho is a native Android inbox for the Teams Web and Outlook Web tabs you already use on a computer. Read the available Teams history and reply from Android. Browse and read Outlook mail. Your Microsoft 365 session stays in the desktop browser.

[Português](README.md) · [APK and extension downloads](https://github.com/limaenz/central-app/releases/latest) · [Full setup guide in Portuguese](docs/INSTALACAO.md)

Conversation and email lists are newest first. Teams chat history is oldest first and opens at the latest message.

## Set up a connection

1. Download the signed APK and extension ZIP from [GitHub Releases](https://github.com/limaenz/central-app/releases/latest). Use the bridge source from the same tag. Install the APK directly on Android 8 or later.
2. On a Linux or Windows computer with Python 3.11 or later, load the unpacked extension and register its Native Messaging host. Start the bridge in the same user profile as the browser.
3. Sign in to Teams Web and Outlook Web on the computer and bind the tabs from the extension menu.
4. Pair the Android app over Tailscale or HTTPS on a private LAN. The [setup guide](docs/INSTALACAO.md) covers both routes, artifact checks and common errors.

## What the app can read

The extension works with the web interfaces and uses Native Messaging to send visible metadata to the local Python bridge. The Android app connects over HTTPS and can search and filter synchronized items. Teams and Outlook source search can run while the browser window is in the background. Teams search shows message previews. Availability depends on verified search controls and results. Opening an item may change its read status in the original service. The available history and metadata depend on what each tab renders.

This is preview software. Chromium integration tests run against generated pages, with separate coverage for Windows components. Check the [compatibility notes](README.md#compatibilidade-da-prévia) and the release notes for browser and device verification.

[Contributing](CONTRIBUTING.md) · [Security and privacy](SECURITY.md) · [Changelog](CHANGELOG.md) · [Apache License 2.0](LICENSE)
