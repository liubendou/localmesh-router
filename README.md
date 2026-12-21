<div align="center">
  <h1>LocalMesh Router</h1>
  <p><strong>Turn an unrooted Android phone into a 5GHz soft-router (Rust VLESS+XHTTP+REALITY) + offline LocalMesh QUIC &amp; MeshVerse LAN hub — built &amp; audited end-to-end with <a href="https://github.com/liubendou/aibridge">AIBridge MCP v3.4.0</a> without opening Android Studio.</strong></p>

  <p>
    <a href="https://github.com/liubendou/localmesh-router/releases"><img src="https://img.shields.io/github/v/release/liubendou/localmesh-router" alt="Release"></a>
    <a href="LICENSE"><img src="https://img.shields.io/github/license/liubendou/localmesh-router" alt="License"></a>
    <a href="https://github.com/liubendou/localmesh-router/actions"><img src="https://img.shields.io/badge/tests-45%2F45%20pass-10b981" alt="45/45 Tests"></a>
    <a href="docs/aibridge-case-study.md"><img src="https://img.shields.io/badge/AIBridge%20Audit-100%2F100-38bdf8" alt="AIBridge Security Audit 100/100"></a>
    <a href="benchmarks/README.md"><img src="https://img.shields.io/badge/16KB%20ELF64-9%2F9%20PASS-10b981" alt="16KB ELF64 PASS"></a>
    <a href="README.zh-CN.md">简体中文</a>
  </p>
</div>

**LocalMesh Router** is an open-source Rust JNI and Android Jetpack Compose application built for turning an unrooted Android phone (with hardware 5GHz STA+AP concurrency) into a persistent split-routing soft-router (`VLESS + XHTTP(stream-one) + HTTP/2 + XTLS-REALITY`) and an offline zero-CDN local intranet (`MeshVerse` + [`LocalMesh`](https://github.com/liubendou/localmesh) QUIC file transfer). Every layer—from project scaffolding and Gradle optimization to 24-point security auditing and 16KB ELF64 native `.so` verification—was built and verified on a stock unrooted Android 16 phone in one workflow using [**AIBridge MCP (`liubendou/aibridge`)**](https://github.com/liubendou/aibridge), natively compatible with **Claude Code, Cursor, Codex, and Antigravity**.

## Before / After: Building a Rust + Compose Android App with AIBridge MCP

![Before vs After building LocalMesh Router with AIBridge MCP](./assets/aibridge-demo.gif)

| Stage | Without AIBridge (Manual Android Studio + ADB) | With [AIBridge MCP v3.4.0](https://github.com/liubendou/aibridge) (Measured on `v0.4.0`) |
| :--- | :--- | :--- |
| **IDE & Project Setup** | Open Android Studio (~3 GB RAM), configure Gradle/Compose/Edge-to-Edge manually | **0 Android Studio launches** — `aib_project_scaffold` generated AGP 9.0.1 + Compose M3 + UDF in 1 call |
| **Build Loop Speed** | Unoptimized Gradle daemon + separate `gradle` / `adb install` / `am start` / `logcat` calls | **`8s` incremental `assembleDebug`** via `aib_speedup`, plus 1-call `aib_run` build-install-verify loop |
| **Security & Compose Quality** | `usesCleartextTraffic`, lifecycle leaks, or `GlobalScope` caught late in review | **`100 / 100` on 24-point `aib_security_audit`** (`0 CRITICAL · 0 HIGH · 0 MEDIUM · 0 LOW`) |
| **Google Play 16KB ELF64 Check** | Cross-compiled Rust `.so` page misalignment missed until Play Console rejection | **`9 / 9` 64-bit `.so` PASS** via pure-Python `aib_apk_audit` (verifies `12.3 MB` `libmesh_router.so` `0x4000` ELF + ZIP alignment) |
| **Unrooted Device QA** | Guesswork around OEM battery killers and hotspot interfaces | `aib_devices(diagnose=True)` + `aib_screenshot` + `aib_logcat_tail` verified live on **unrooted Android 16** |

> Full command logs, JSON audit outputs, and lessons learned are documented in [`docs/aibridge-case-study.md`](./docs/aibridge-case-study.md) and [`benchmarks/README.md`](./benchmarks/README.md).

---

## Fastest Setup: Ask Your AI Agent to Install & Verify

Paste this single prompt into **Claude Code, Cursor, Codex, or Antigravity**:

> Install AIBridge MCP from `https://github.com/liubendou/aibridge`, clone `https://github.com/liubendou/localmesh-router`, and run `./scripts/verify-all.sh --yes --with-apk --json` to build and audit the 16KB-aligned APK.

Or run directly in your terminal:

```bash
# 1. Install the companion Agent Skill (for Claude Code / Cursor / Codex / Antigravity)
npx skills add liubendou/localmesh-router

# 2. Install AIBridge MCP server (23 unrooted-safe Android tools, zero root needed)
pip install aibridge
claude mcp add aibridge -- aibridge-mcp
```

---

## What LocalMesh Router Does (Inside One 16KB-Aligned `libmesh_router.so`)

```text
Upstream 5GHz Wi-Fi (wlan0) ◄──► Android Phone (Unrooted, STA+AP Concurrency) ◄──► Hotspot Clients (wlan2 / USB-C)
                                  ├─ :1080  Mixed SOCKS5/HTTP Proxy (2-tunnel VLESS+XHTTP+H2+REALITY pool)
                                  ├─ :8088  Dynamic /proxy.pac (pure regex/numeric, zero blocking DNS calls)
                                  ├─ :5353  Subnet-aware mDNS Responder (mesh.local & lm.local -> wlan2 first)
                                  ├─ :7777  LocalMesh QUIC TLS 1.3 + BLAKE3 multi-stream transfer (from liubendou/localmesh)
                                  ├─ :7788  MeshVerse Offline Mini-Internet (Zero-CDN: 1-tap drop, chat, canvas, tg://socks, APK share)
                                  └─ :7443  Self-signed HTTPS mirror (wss:// + zero-STUN LAN WebRTC voice)
```

### Key Capabilities (`v0.4.0`)
- **Pure-Rust Split-Routing Soft-Router (`mini-reality-xhttp` + `mesh-router-ffi`)**:
  - Unlocked mobile throughput: `16 KiB` TLS records, `4 MiB` H2 stream window, `16 MiB` connection window, 2-tunnel round-robin pool, `20s` H2 `PING` heartbeat with `10s` zombie recovery, and IPv4-first `connect_direct()` (`3s` timeout).
  - Smart split routing: `foreign_apps` default (Google, YouTube, GitHub, AI tools, X, Discord, plus Telegram domains and all 7 official Telegram IPv4 CIDRs -> `PROXY`; domestic & LAN -> `DIRECT`), plus `bypass_cn`, `global`, `direct`, optional adblock, and SSRF guard.
  - HTTPS Base64/plain subscription importer and Captive Portal keep-alive probe (`30s` socket check).
- **MeshVerse Offline LAN Playground (`:7788` / `:7443`) + LocalMesh QUIC (`:7777`)**:
  - Screen-1 1-tap photo/file drop zone, auto-exported into public `Downloads/LocalMesh` via `MediaStore.Downloads` (zero storage permissions on Android 10–16), plus Android Share Sheet (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) direct drop.
  - Real-time WebSocket LAN chat, BLAKE3-verified airdrop wall, live collaborative whiteboard, zero-STUN LAN WebRTC voice (`iceServers: []`), 1-tap `tg://socks` Telegram proxy button, and zero-data APK sharing (`GET /api/verse/app.apk`).
  - Subnet-aware mDNS (`mesh.local` / `lm.local`) prioritizing hotspot interfaces (`wlan2` / `wlan1` / `ap*`) and live tracking of active WebSocket + recent proxy clients.

---

## 30-Second Minimal Build & Verification

```bash
# Run all 21 Rust tests + 24 Android unit tests
git clone https://github.com/liubendou/localmesh-router.git
cd localmesh-router
./scripts/verify-all.sh --yes --json

# Cross-compile 16KB-aligned libmesh_router.so (auto-detects ANDROID_NDK_HOME) + assemble APK
./scripts/build-android-rust.sh --yes --json
cd android && ./gradlew assembleDebug --no-daemon

# Audit security (24 rules) + 16KB ELF64 alignment with AIBridge CLI/MCP
aibridge audit . --json
aibridge apk-audit ./app/build/outputs/apk/debug/app-debug.apk --json
```

> Want to skip compiling? Download the prebuilt `arm64-v8a` APK directly from [GitHub Releases](https://github.com/liubendou/localmesh-router/releases).

---

## Benchmarks & Honest Comparisons

> All measurements are reproducible via [`benchmarks/README.md`](./benchmarks/README.md) and [`benchmarks/run_local_bench.sh`](./benchmarks/run_local_bench.sh).

### 1. LocalMesh Router vs. Mainstream Alternatives

| Dimension | **LocalMesh Router** | ClashMeta / v2rayNG | LocalSend | OpenWrt Travel Router |
| :--- | :---: | :---: | :---: | :---: |
| **Soft-Router + Offline LAN Hub in 1 App** | **Yes (Proxy + QUIC + MeshVerse)** | Proxy only | File transfer only | Needs custom packages |
| **Hardware Cost** | **$0 (existing Android phone)** | $0 | $0 | $35–$90 dedicated box |
| **Root Required** | **No (unrooted Android 8–16)** | No (phone-local VPN) | No | N/A (full Linux root) |
| **Transparent Hotspot Hijack (Zero Client Config)** | **No** (OS `netd` boundary on unrooted Android) | No (unrooted hotspot bypasses `tun0`) | N/A | **Yes (`iptables`/`nftables`)** |
| **Zero-CDN Browser Intranet (Chat / Drop / Voice)** | **Yes (`:7788` / `:7443`)** | No | No | Manual setup |
| **Measured Live Latency (Unrooted Android 16)** | **580ms Google / 46ms Direct / 10.7ms LAN** | Comparable proxy speed | LAN only | Comparable |

**Honest Selection Advice**:
- Choose an **OpenWrt travel router** (or a **rooted Android phone** with `iptables REDIRECT/TPROXY`) if you require zero-configuration transparent proxying for every native app on connected phones.
- Choose **LocalMesh Router** if you want a **$0, zero-root** Android phone to simultaneously run a split-routing `VLESS+XHTTP+REALITY` gateway (PAC + `tg://socks`) and an instant offline `MeshVerse` + `LocalMesh` QUIC intranet.

### 2. Why We Built This With AIBridge MCP (vs. Other Android AI Tools)

| Dimension | **[AIBridge MCP v3.4.0](https://github.com/liubendou/aibridge)** | `mcp-android-emulator` | `mobile-mcp` | Manual Android Studio |
| :--- | :---: | :---: | :---: | :---: |
| **Unrooted Physical Phone First (Android 8–16)** | **Yes (23 pure-ADB studio tools)** | Emulator-focused | Yes (Android + iOS) | Yes (heavy GUI) |
| **1-Call Build + Install + Launch + Screenshot Loop** | **Yes (`aib_run`)** | Separate calls | UI automation only | Manual clicks |
| **Gradle Build Optimizer (`aib_speedup`)** | **Yes (8s incremental APK build here)** | No | No | Manual tuning |
| **24-Point Static Security & Compose Audit** | **Yes (scored `100/100` here)** | No | No | Manual Lint setup |
| **Pure-Python 16KB ELF64 + ZIP APK Verifier** | **Yes (`9/9` `.so` PASS, zero SDK needed)** | No | No | Requires Android Studio / `readelf` |
| **iOS Simulator / Cross-Platform UI Driving** | Android / KMP / Flutter focus | Android only | **Yes (iOS + Android)** | Android only |

**Honest Selection Advice**:
- Use **`mobile-mcp`** when your primary workflow is cross-platform iOS + Android UI automation.
- Use **[AIBridge MCP](https://github.com/liubendou/aibridge)** when building, speeding up, auditing, and verifying real **Android / Kotlin / Compose / Rust JNI** apps on unrooted phones from Claude Code, Cursor, Codex, or Antigravity without touching Android Studio.

---

## Frequently Asked Questions

### 1. Why can't an unrooted Android phone transparently hijack hotspot traffic?
Android's `netd` routes tethering interfaces (`wlan2 -> wlan0`) directly in the Linux kernel `FORWARD` / NAT path, bypassing both user-space sockets and the host's own `VpnService` (`tun0`). Neither Termux, `proot`, nor Shizuku (`adb shell`, `uid=2000`) holds `CAP_NET_ADMIN` to alter kernel `iptables`/`ip rule` tables. On unrooted Android, downstream devices opt in explicitly via PAC (`:8088`), SOCKS5/HTTP (`:1080`), or the 1-tap `tg://socks` button on `:7788`. Rooted Android devices (e.g., Magisk/KernelSU) can add `iptables -t nat PREROUTING -j REDIRECT` + `SO_ORIGINAL_DST` on top of the exact same Rust engine.

### 2. How does LocalMesh Router ensure 16KB ELF64 alignment for Google Play API 35+?
[`.cargo/config.toml`](./.cargo/config.toml) enforces `-C link-arg=-Wl,-z,max-page-size=16384` for `aarch64-linux-android`, and `aib_apk_audit` (from [AIBridge](https://github.com/liubendou/aibridge)) verifies every 64-bit `.so` in the final APK—confirming all 9 native libraries (including the `12.3 MB` `libmesh_router.so`) have `elf_min_p_align = 16384` and `zip_16k_ok = true`.

### 3. Does this repo work with Claude Code, Cursor, Codex, and Antigravity?
Yes. Install the repository skill with `npx skills add liubendou/localmesh-router`, register AIBridge via `claude mcp add aibridge -- aibridge-mcp`, and point your agent to [`AGENTS.md`](./AGENTS.md) and [`scripts/verify-all.sh`](./scripts/verify-all.sh) (`--yes --json`).

---

## Related Projects by [@liubendou](https://github.com/liubendou)
- [**AIBridge (`liubendou/aibridge`)**](https://github.com/liubendou/aibridge) — Unrooted-first Android dev accelerator & MCP server (`v3.4.0`) that built and audited this entire app.
- [**LocalMesh (`liubendou/localmesh`)**](https://github.com/liubendou/localmesh) — 100% offline, zero-cellular-data QUIC mesh file transfer engine (`v0.1.0`) embedded inside this router.

## License
[MIT](./LICENSE) © 2026 liubendou
