# Architecture

Central App connects a native Kotlin and Compose Android client to Teams Web and Outlook Web through a browser extension and a local Python bridge. Microsoft sessions remain in the browser profile.

| Component | Responsibility |
| --- | --- |
| Browser extension | Verifies and links an authorized tab, reads rendered metadata, and handles scoped history, image, search, and Teams reply commands. |
| Native Messaging host | Relays messages between the extension and the bridge through a Unix domain socket on Linux or authenticated local IPC on Windows. |
| Python bridge | Exposes the paired HTTP API, stores recent items and event metadata in SQLite, and routes commands to the correct source binding. |
| Android | Displays the inbox, tracks source freshness, receives activity alerts, and keeps encrypted offline Teams history. |
| Code tab | Connects directly to the selected T3 Code server over HTTPS and operates conversations using that server's pairing. |

## Synchronization

The reader observes changes in the linked webpage. Source snapshots carry a binding and a reading timestamp. The bridge separates initial snapshots and backfills from continuous monitoring so loading older data does not generate new-message alerts. The Android client waits for revisions and periodically checks for changes. It shows the last successful reading separately for each source.

The extension rejects actions for an old binding after a tab or account change. It can recover a discarded tab for a verified read or refresh. The Teams reader can monitor a rendered list under an accessibility overlay while command handlers continue to verify interactive controls separately.

## Data and security

The bridge serves HTTP on loopback by default. Direct private LAN access requires TLS. Tailscale Serve can expose the loopback bridge through HTTPS on the private network. Pairing uses a short-lived single-use code and issues a device token.

The phone loads bodies and histories on demand. Outlook operations are read-only. Teams sends require approval in the Android app and verification of the conversation and draft in the extension. Uncertain sends are retained as such to prevent automatic retries from duplicating messages.

See [Security and privacy](../SECURITY.md) for storage and revocation and [Installation](INSTALLATION.md) for configuration and offline limits.
