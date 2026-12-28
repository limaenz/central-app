# Central de Trabalho

Central de Trabalho is a native Android inbox for the Teams Web and Outlook Web tabs you already use on a computer. Read the available Teams history and reply from Android. Browse and read Outlook mail. Your Microsoft 365 session stays in the desktop browser.

[Português](README.md) · [APK and extension downloads](https://github.com/limaenz/central-app/releases/latest) · [Full setup guide in Portuguese](docs/INSTALACAO.md)

Android keeps an encrypted copy of the Teams list and previously loaded messages. Reopen the app to read and search saved conversations offline, even when the computer is off. Local storage is capped at 5 MiB. New messages and replies still require a connected session.

The optional **Code** tab is a native T3 Code client for the agents of a server you choose. The phone connects straight to that server over HTTPS, without the bridge or the browser. Follow runs live, send messages, approve commands and answer questions.

The app opens turned off. One button connects everything, and both connecting and sending a Teams message ask for your biometrics or PIN. Pick the services you use in **Settings**. A hidden service leaves the app and its alerts. No server, account or credential ships in the code. The [configuration reference](docs/INSTALACAO.md#configuração) (in Portuguese) covers the bridge, browser, network and builds under your own app ID.

Conversation and email lists are newest first. The inbox and open threads refresh automatically and show when each source was last checked. Teams chat history is oldest first and opens at the latest message.

## [Downloads v0.6.2](https://github.com/limaenz/central-app/releases/tag/v0.6.2)

[Android APK](https://github.com/limaenz/central-app/releases/download/v0.6.2/central-app-v0.6.2.apk) · [Chromium / Edge](https://github.com/limaenz/central-app/releases/download/v0.6.2/central-app-v0.6.2-chromium.zip) · [Firefox](https://github.com/limaenz/central-app/releases/download/v0.6.2/central-app-v0.6.2-firefox.zip) · [Bridge](https://github.com/limaenz/central-app/releases/download/v0.6.2/central-app-v0.6.2-bridge.zip) · [Source](https://github.com/limaenz/central-app/archive/refs/tags/v0.6.2.zip) · [SHA256SUMS](https://github.com/limaenz/central-app/releases/download/v0.6.2/SHA256SUMS)

Search loaded messages by author or text. The arrows move between matches and keep the surrounding conversation visible. Closing search restores your reading position.

<p>
  <img src="docs/images/chat.png" alt="Teams conversation" width="260">
  <img src="docs/images/chat-search.png" alt="Search within chat history" width="260">
</p>

_Conversation and search with sample messages._

## Set up a connection

1. Download the signed APK, extension ZIP and bridge ZIP from [GitHub Releases](https://github.com/limaenz/central-app/releases/latest). Install the APK directly on Android 8 or later.
2. On a Linux or Windows computer with Python 3.11 or later, extract the two ZIPs into separate folders and load the unpacked extension. From the directory containing `bridge/`, substitute the extension ID shown in your browser and run the command for your platform.

   - Chrome on Linux — `python3 -m bridge install-host --browser chrome --extension-id EXTENSION_ID --serve`
   - Edge on Windows — `py -3 -m bridge install-host --browser edge --extension-id EXTENSION_ID --serve`

3. Sign in to Teams Web and Outlook Web on the computer and bind the tabs from the extension menu.
4. Pair the Android app over Tailscale or HTTPS on a private LAN. The [setup guide](docs/INSTALACAO.md) covers both routes, artifact checks and common errors.

## What the app can read

The extension works with the web interfaces and uses Native Messaging to send visible metadata to the local Python bridge. The Android app connects over HTTPS and can search and filter synchronized items. Teams and Outlook source search can run while the browser window is in the background. Teams search shows message previews. Availability depends on verified search controls and results. Opening an item may change its read status in the original service. The available history and metadata depend on what each tab renders.

Chromium integration tests run against generated pages, with separate coverage for Windows components. Check the [compatibility notes](README.md#compatibilidade) and the release notes for browser and device verification.

[Contributing](CONTRIBUTING.md) · [Security and privacy](SECURITY.md) · [Changelog](CHANGELOG.md) · [Apache License 2.0](LICENSE)
