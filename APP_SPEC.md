# APP_SPEC.md — LocalMesh Router (v0.5.0)

## 1. Product Goal & Core Problem
Unified **PC-free 24/7 unrooted Android Soft-Router + Offline LocalMesh Intranet + MeshVerse LAN Playground** running on modern Android devices (`arm64-v8a`, hardware STA+AP concurrency).
Combines two pure-Rust engines inside a single 16KB-aligned `libmesh_router.so` managed by an Android Foreground Service:
1. **Soft-Router Proxy Engine (`mini-reality-xhttp` + `mesh-router-ffi`)**:
   - Persistent `VLESS + XHTTP(stream-one) + HTTP/2 + XTLS-REALITY` mixed SOCKS5/HTTP proxy (`0.0.0.0:1080`) with 2-tunnel pool, 20s H2 `PING` heartbeat, IPv4-first direct connect, and SSRF guard.
   - Smart split-routing (`foreign_apps` default covering Google / YouTube / Telegram domains + all 7 official Telegram IPv4 CIDRs / GitHub / AI / X / Discord; plus `bypass_cn`, `global`, `direct`, optional adblock, and custom rules).
   - Pure-numeric/regex dynamic `/proxy.pac` (`0.0.0.0:8088`, zero blocking `isInNet`/`dnsResolve` calls, strict `Host` validation).
   - HTTPS subscription importer (`vless://` Base64/plain + JSON), Captive Portal keep-alive probe, and live connected-client counter.
2. **LocalMesh Intranet & MeshVerse Engine (`mesh-core` + `mesh-daemon` + `meshverse`)**:
   - Encrypted QUIC TLS 1.3 transfer (`:7777`), UDP LAN discovery (`:7778`), multi-stream parallel BLAKE3 resume, and 1-to-N P2P swarm relay from [`liubendou/localmesh`](https://github.com/liubendou/localmesh).
   - Zero-CDN MeshVerse offline mini-internet (`:7788` HTTP + `:7443` self-signed HTTPS): Screen-1 1-tap photo/file airdrop, `tg://socks` 1-tap Telegram proxy button, zero-data APK sharing (`/api/verse/app.apk`), WebSocket LAN chat, live collaborative whiteboard, and zero-STUN LAN WebRTC voice.
   - Pure-Rust mDNS responder (`224.0.0.251:5353`) for `mesh.local` and `lm.local` with caller-subnet matching and hotspot interface (`wlan2`/`wlan1`/`ap*`) prioritization.

## 2. Target Stack & Architecture
- **Android App**: Kotlin 2.2 + Jetpack Compose (Material 3, Edge-to-Edge, UDF `ViewModel`/`StateFlow` + `collectAsStateWithLifecycle`) + `QRose` + `Quickie` + `ImmutableCollections` + `MediaStore.Downloads` public export + Android Share Sheet (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`).
- **Native Engine**: Rust 2021 JNI `libmesh_router.so` compiled with NDK `-Wl,-z,max-page-size=16384` (Google Play API 35+ 16KB ELF64 & ZIP alignment).
- **Development & QA Harness**: Built, audited, and verified end-to-end without opening Android Studio using [**AIBridge MCP v3.4.0**](https://github.com/liubendou/aibridge).

## 3. Honest Platform Boundaries (Unrooted Android)
- Unrooted Android cannot modify kernel `iptables`/`nftables` or force tethering traffic (`wlan2 -> wlan0`) through `VpnService` (`tun0`).
- Therefore, downstream clients connect via:
  - **Browsers**: PAC URL (`http://<hotspot_ip>:8088/proxy.pac`) or mixed HTTP/SOCKS5 proxy (`:1080`).
  - **Telegram**: 1-tap `tg://socks?server=<hotspot_ip>&port=1080` directly from the MeshVerse landing page.
  - **Full native app proxying on another unrooted phone**: planned Client `VpnService` mode (per-app split tunnel to host `:1080`), or Root transparent `REDIRECT` mode on rooted devices.

## 4. Acceptance Criteria
- Rust unit & integration suite: `cargo test --workspace` — 21/21 PASS.
- Android unit test suite: `./gradlew testDebugUnitTest --no-daemon` — 24/24 PASS.
- `aib_security_audit`: 100 / 100 (`0 CRITICAL`, `0 HIGH`, `0 MEDIUM`, `0 LOW`).
- `aib_apk_audit`: `all_16kb_aligned = true` across all 9 64-bit native `.so` binaries including `libmesh_router.so`.
- Verified live on stock unrooted Android 16 hardware via AIBridge (`aib_devices`, `aib_screenshot`, `aib_logcat_tail`).
