# Installation and pairing

Use Android 8 or later and a Linux or Windows computer with Python 3.11 or later. Keep the bridge running and the linked Teams and Outlook browser tabs signed in.

## Download and install

Download the signed APK, bridge ZIP, browser extension ZIP, and `SHA256SUMS` from [GitHub Releases](https://github.com/limaenz/central-app/releases/latest). Verify all four packages with `sha256sum -c SHA256SUMS` on Linux. On Windows, compare each file with its entry in the manifest using `Get-FileHash -Algorithm SHA256 FILE`. Install the APK on Android and extract the ZIPs into separate permanent folders.

For upgrades, install the official APK over the existing app to keep pairing and data. Keep the extension folder path unchanged and replace its files. Chromium builds from v0.6.0 onward detect the manifest version change. Reload earlier builds manually. Stop the bridge before replacing its files, then start it again. Reload Firefox's temporary extension after an upgrade or browser restart.

## Connect the browser and bridge

1. Enable developer mode at `chrome://extensions` or `edge://extensions`. Choose **Load unpacked** and select the extension folder. In Firefox, use **Load Temporary Add-on** at `about:debugging#/runtime/this-firefox` and open the Firefox package's manifest.
2. Copy the **Installation ID** from the extension menu. Open a terminal in the extracted bridge directory.

   ```sh
   python3 -m bridge install-host --browser chrome --extension-id EXTENSION_ID --serve
   ```

   ```powershell
   py -3 -m bridge install-host --browser edge --extension-id EXTENSION_ID --serve
   ```

   Use `--browser chromium` for Chromium or `--browser firefox` for Firefox. Firefox has a fixed extension ID. Use `--manifest-dir DIRECTORY` on Linux for browsers with a custom Native Messaging path. When installing from source, check that `bridge/native_host.py` is executable.
3. Leave the bridge running. To restart it later, run `python3 -m bridge serve` or `py -3 -m bridge serve`.
4. Sign in on both tabs in the same browser profile. Use the extension menu on each tab to bind it and grant site access. Restore the browser session at startup. A unique authorized tab for each service can reconnect automatically.
5. Enable message previews and timestamps in Teams under **Settings → Chats and channels**. Expand any folders you want the extension to read.

## Pair over the network

### Tailscale

Install the official Tailscale clients and join the same private network on both devices. With the bridge running, use `python3 -m bridge setup-tailscale` on Linux or `py -3 -m bridge setup-tailscale` on Windows. Match the bridge's `--port` if you changed it. Use `--https-port` to select another HTTPS port. Approve HTTPS certificates if Tailscale prompts you. The terminal can render a QR code if the Python `qrcode` package is installed.

In Central, select **Tailscale** and scan the QR code, paste the invitation, or enter the endpoint and code manually. The invitation can be used once and expires after ten minutes. Keep it private and verify each service after pairing.

### Private LAN

Use a hostname the phone can resolve and a certificate it trusts. Start the bridge bound to the computer's private IP address.

```sh
python3 -m bridge serve --pair --bind PRIVATE_IP --cert CERTIFICATE --key PRIVATE_KEY
```

Select **Local network** in Central. Enter the HTTPS endpoint, including port 8787 if using the default, and the pairing code.

## Connect T3 Code

Open **Settings → Connections** in T3 Code, select an environment, and create a pairing link. Scan or paste it in Central's **Code** tab. The phone must be able to reach the T3 server over HTTPS. You can create the invitation from the server terminal as well.

```sh
t3 auth pairing create --scope orchestration:read --scope orchestration:operate --ttl 10m --label Central --base-url https://HOSTNAME
```

Use **Options → Disconnect** in the Code tab to change environments. Manage or revoke the phone's session in T3 Code's connections settings.

## Configuration

| Option | Default | Purpose |
| --- | --- | --- |
| `--port` | `8787` | Local bridge port |
| `--bind` | `127.0.0.1` | Listener address |
| `--cert`, `--key` | Unset | TLS certificate and key for direct LAN access |
| `--state-dir` or `CENTRAL_STATE_DIR` | User data directory | Bridge database and pairing state. The bridge and Native Messaging host must use the same location. |

Settings lets you choose which services appear in Central and require biometric or PIN unlock. See [custom builds](RELEASE.md#custom-builds) for distribution under your own app ID.

## Daily use

- Select **Connect** and confirm with the device's biometric prompt or PIN. The last update indicates when each linked page was read. New messages still depend on the service, browser, and network.
- The Android app can read saved Teams conversations offline. It stores up to 200 entries, 160 messages per conversation, 64 histories, and 5 MiB total. The app discards the oldest saved histories first.
- Pull down to refresh. Use **Search** to find saved items. Source search requires verified controls in the linked browser tab. Opening an item may mark it as read in the original service.
- Confirm the recipient and text before sending a Teams reply. If delivery is uncertain, check the original conversation before retrying. Outlook supports reading and search.
- Replacing pairing or losing authorization can invalidate the offline copy. See [Security and privacy](../SECURITY.md).

## Troubleshooting

| Symptom | Check |
| --- | --- |
| Extension cannot connect | Verify the bridge is running and that the Native Messaging registration matches the extension ID and current path. |
| One service is stale | Check that its browser session is signed in and its tab is linked. For multiple tabs from the same service, select the intended tab in the extension menu. |
| Pairing fails | Verify the endpoint and generate a new single-use invitation. |
| HTTPS fails | Check the DNS name, certificate, bridge port, and private-network access rules. |
| An older item is missing | The bridge only indexes what the site rendered within its retention window. Try search in the linked tab. |
