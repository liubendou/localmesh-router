# Changelog

All notable changes to **LocalMesh Router** are documented in this file.

## [0.4.0] - 2026-12-21
### Added
- **Subnet-Aware mDNS (`mesh.local` / `lm.local`)**: Matches caller subnet first (e.g. hotspot `wlan2` over upstream `wlan0`) and re-scans/re-joins multicast every 5s when hotspots are enabled after service startup.
- **Live Connected Client Tracking**: Real-time tracking of active MeshVerse WebSocket peers and recent 5-minute proxy client IPs (replacing Android 16 SELinux-blocked `/proc/net/arp`).
- **Zero-Friction Public Downloads Export**: Automatically exports received MeshVerse/LocalMesh drops into public `Downloads/LocalMesh` via `MediaStore.Downloads` (zero storage permissions needed on Android 10–16).
- **Android Share Sheet Integration**: Handles `ACTION_SEND` and `ACTION_SEND_MULTIPLE` directly into the LAN airdrop wall.
- **Screen-1 1-Tap Airdrop + `tg://socks` + Zero-Data APK Distribution**: Instant drop zone, 1-tap Telegram SOCKS5 launcher, and `GET /api/verse/app.apk` on MeshVerse `:7788`.
- **Portable Open-Source Packaging**: Root Cargo workspace using public `liubendou/localmesh@v0.1.0`, portable NDK build script (`scripts/build-android-rust.sh`), GitHub Actions CI, and AIBridge MCP showcase & Agent Skill.

### Fixed
- Unified all downstream QR codes and URLs to `preferredClientIp` (hotspot interface prioritized over upstream Wi-Fi).
- Fixed IPv4-first `connect_direct()` with 3s timeout to eliminate campus IPv6 stalls on direct domestic connections.
- Kept valid nodes containing `"官网"` in `SubscriptionFetcher` filter rules.

## [0.3.0] - 2026-12-21
### Added
- **MeshVerse Offline LAN Playground**: Embedded zero-CDN web portal (`:7788` HTTP + `:7443` self-signed HTTPS) with WebSocket chat, BLAKE3 airdrop wall, collaborative canvas whiteboard, and zero-STUN LAN WebRTC voice.
- **2-Tunnel REALITY+XHTTP Pool**: Unlocked mobile throughput (`16 KiB` TLS records, `4 MiB` H2 stream window, `16 MiB` connection window, 20s H2 `PING` heartbeat + zombie recovery).

## [0.2.0] - 2026-12-21
### Added
- Smart split-routing engine (`foreign_apps` default including all 7 official Telegram IPv4 CIDRs, `bypass_cn`, `global`, `direct`, optional adblock).
- Pure-numeric/regex `/proxy.pac` eliminating blocking `isInNet()`/`dnsResolve()` calls.
- HTTPS Base64/plain subscription importer and node switcher.

## [0.1.0] - 2026-12-21
### Added
- Initial unified Android Jetpack Compose + Rust JNI (`libmesh_router.so`, 16KB ELF64 aligned) app combining `mini-reality-xhttp` soft-router and `liubendou/localmesh` QUIC transfer engine, scaffolded and verified end-to-end with AIBridge MCP v3.4.0.
