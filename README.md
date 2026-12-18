# Severcontrol

Kotlin + Compose rewrite of ProxFold 0.1.0-debug (a Proxmox VE client). Package `com.severcontrol`.

## Status

| Area | Status |
|---|---|
| Server types dropdown (Proxmox VE, TrueNAS, Synology DSM) | Built; only Proxmox flows are deep, NAS types are basic |
| Multi-address failover (ordered, sticky 30 s, auto-return to primary) | Built, unit-tested |
| Auto-add other cluster node IPs on save | Built |
| Dashboard, VMs & CTs, Tasks (with live task log and stop) | Built |
| Node detail: syslog, services start/stop/restart | Built |
| Guest detail: charts, snapshots, clone, migrate, backups, backup restore (new guest or over existing), config | Built |
| Shell: node/LXC terminal (termproxy), VM screen (VNC), quick commands | Built, protocol unit-tested |
| Console survives leaving the app (foreground service + Disconnect action) | Built, needs a device to verify |
| Adaptive layout: navigation rail + two-pane guests on wide screens and around a vertical fold | Built, needs a foldable/tablet to verify |
| File manager: storage (API), node SFTP, LXC (`pct`), TrueNAS (browse, download, upload, new folder) and DSM (all operations); view/edit text, rename, upload, download, delete | Built |
| SSH host keys: trust on first use, forget in Settings | Built, unit-tested |
| Add-ons tab (JS, permissions) | Built; JS runtime not unit-testable on the JVM |
| In-app updater (GitHub releases, SHA-256) | Built; needs a published release |

Nothing here has been run on a device or against a real server. Expect bugs, especially in the console, NAS backends and add-ons.

## Not ported / not done
Tabletop posture only covers the terminal (the VNC screen is not split), TrueNAS delete/rename (no REST API), DSM and TrueNAS endpoints are written from API docs and untested against real servers, Proxmox VM serial terminals.

## Add-on format
Repo root holds `manifest.json` and `main.js`. See `examples/hello-addon`.

| Manifest field | Meaning |
|---|---|
| `id`, `name`, `version`, `description` | Identity (`id`: lowercase letters, digits, `.-_`) |
| `permissions` | `servers` (names/types only, never credentials), `resources` (active server's nodes/guests), `network` |
| `hosts` | https hosts the add-on may fetch with `host.httpGet` (needs `network`) |

QuickJS cannot be interrupted: an add-on that loops forever is abandoned after 10 s but keeps using a thread until the app restarts.

## Releases (updater)
1. Create a signing key once and keep it safe (losing it means users must reinstall):
   `keytool -genkeypair -v -keystore release.jks -alias severcontrol -keyalg RSA -keysize 4096 -validity 10000`
2. Add four repository secrets (Settings > Secrets and variables > Actions): `KEYSTORE_BASE64` (`base64 -w0 release.jks`), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
3. Tag and push: `git tag v0.3.0 && git push origin v0.3.0`. The workflow runs tests, builds a signed APK, writes `.apk.sha256`, and creates the release. The app's Settings > Check for updates reads it.

Debug builds from other machines are signed with different keys and cannot update each other.

## Build
`ANDROID_HOME=<sdk> gradle :app:assembleDebug` and `gradle :app:testDebugUnitTest`.

## Security notes
- Server credentials are stored with AndroidX EncryptedSharedPreferences. Add-ons never receive them.
- Self-signed servers: the leaf certificate is pinned per host:port on first connect; a changed certificate is refused (Settings > Pinned certificates).
- SSH: host keys are trusted on first use (Settings > SSH hosts).
- Cleartext http:// addresses are allowed for homelab use; prefer https.
