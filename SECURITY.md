# Security and privacy

Report vulnerabilities using [GitHub private vulnerability reporting](https://github.com/limaenz/central-app/security/advisories/new). Include the affected version, impact, and synthetic reproduction steps. Keep credentials, pairing invitations, addresses, private messages, and real work screenshots out of public issues.

## Data handling

- The extension reads linked tabs on the sites you authorize. Pause it or remove the site permission to stop reading. Microsoft login and cookies remain in the browser. Central App uses the rendered web interfaces and does not collect telemetry.
- The Native Messaging host and bridge communicate over a user-scoped Unix socket on Linux or authenticated loopback IPC on Windows. The bridge defaults to HTTP on loopback. Direct connections beyond loopback require TLS. Tailscale Serve can forward private HTTPS traffic to the local bridge.
- SQLite stores recent identifiers, titles, previews, metadata, and activity on the computer without an application-level encryption layer. Items expire after 24 hours since the last observation. Alerts expire after 24 hours and revision fingerprints can persist for up to 30 days.
- Bodies and history are loaded on demand. Source search sends the query to its service. Teams reply text passes through the bridge during sending. The bridge retains the attempt ID, delivery status, and a fingerprint for deduplication.
- Android protects pairing credentials and saved views with Android Keystore. Offline Teams history is compressed, encrypted with AES-GCM, excluded from backups, and limited to 5 MiB. Changing the pairing, revoking authorization, signing out, or changing the Teams binding invalidates the affected copy when detected.
- Connecting or replying in Teams requires biometric or PIN approval. The system prompt shows the recipient and up to 300 characters of the draft. The Android app sends the approved text and cancels if the draft changes. The bridge trusts the paired device token.
- **Require unlock** protects the app screen and recents preview. It does not change notification visibility or encryption. Android can restore an active background connection after terminating the process. The app screen still requires authentication.
- The Code tab uses a direct HTTPS connection to the paired T3 Code server. Its signing key stays in Android Keystore. The session token and conversation list are encrypted in private storage. Notification titles follow Android lock screen settings.

## Revocation

Pairing codes expire after ten minutes, work once, and become invalid after eight incorrect attempts. A new invitation replaces the previous code. If a device is lost, use the same user account and state directory as the running bridge to revoke every device and outstanding invitation.

```sh
python3 -m bridge revoke-all
```

On Windows, use `py -3 -m bridge revoke-all`. Re-pair trusted devices. Revoke Code access separately on the T3 server. [Installation and network setup](docs/INSTALLATION.md)
