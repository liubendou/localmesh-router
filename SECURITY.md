# Security Policy

## Security Architecture
LocalMesh Router is designed for local-network operation on unrooted Android devices with explicit defense-in-depth boundaries:

- **Zero Hardcoded Secrets**: No subscription URLs, UUIDs, REALITY public keys, or Wi-Fi credentials are stored in source control. User nodes are stored only in app-private `SharedPreferences` on-device.
- **SSRF Protection**: Non-loopback proxy clients are rejected when targeting `127.0.0.0/8`, `::1`, or `0.0.0.0` (`router_rules.rs` / `proxy.rs`).
- **Safe PAC Generation**: Strict `Host` header validation and IPv6 bracket normalization prevent JavaScript injection inside dynamically served `/proxy.pac`.
- **Safe File Handling**: Airdrop uploads sanitize filenames against path traversal (`../`, hidden dotfiles), compute BLAKE3 hashes, and force `Content-Disposition: attachment` for active content types such as SVG.
- **APK Share Boundary**: `/api/verse/app.apk` strictly validates the registered `.apk` path and rejects non-`.apk` or traversal paths.
- **Cleartext & Static Audit**: Verified at **100 / 100** (`0 CRITICAL`, `0 HIGH`, `0 MEDIUM`, `0 LOW`) by AIBridge's 24-point `aib_security_audit`.

## Honest Unrooted Android Boundary
On unrooted Android, the OS kernel routes hotspot tethering traffic (`wlan2 -> wlan0`) directly outside any user-space app or `VpnService`. LocalMesh Router **does not** attempt privilege escalation, hidden root bypasses, or undocumented kernel workarounds. Downstream devices opt in explicitly via PAC, SOCKS5/HTTP proxy, or `tg://socks`.

## Reporting a Vulnerability
Please open a GitHub Security Advisory at `https://github.com/liubendou/localmesh-router/security/advisories` or contact the maintainer via GitHub Issues (without posting live credentials or private server endpoints).
