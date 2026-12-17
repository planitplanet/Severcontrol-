# Severcontrol

Rewrite of ProxFold 0.1.0-debug (Proxmox VE client), in Kotlin + Compose. Package `com.severcontrol`, v0.2.0.

| Area | Status |
|---|---|
| Server types dropdown (Proxmox VE, TrueNAS, Synology DSM) | Built, untested against real servers |
| Multi-address failover (ordered, sticky 30 s, auto-return to primary) | Built, unit-tested |
| Auto-discover other cluster node IPs on save (Proxmox `cluster/status`) | Built, untested |
| Dashboard, VMs & CTs (start/shutdown/reboot), Tasks | Built, untested on device |
| File manager: Proxmox storage (API), node (SFTP), LXC (`pct`), TrueNAS/DSM browse | Built, untested |
| Updater (GitHub releases, SHA-256 if `.sha256` asset published) | Built, parsing unit-tested |
| Add-ons (QuickJS, manifest permissions) | Built, untested at runtime |
| Shell tab (terminal/VNC console) | Not ported |
| Snapshots, clone, migrate, backups, charts, per-guest detail | Not ported |

## Add-on format
`manifest.json`: `id`, `name`, `version`, `description`, `permissions` (`servers`, `network`), `hosts`.
`main.js` defines `addon = { commands: [{id, title}], run(id) { return "text"; } }` and may call `host.log`, `host.servers()`, `host.httpGet(url)`.

## Known gaps
- SFTP accepts any SSH host key (TODO: trust on first use).
- Self-signed trust is a per-server switch and disables certificate checks for that server.
- Needs `REQUEST_INSTALL_PACKAGES` approval on the phone for in-app updates.

## Build
`ANDROID_HOME=<sdk> gradle :app:assembleDebug`; tests: `gradle :app:testDebugUnitTest`.
