use crate::config::RouterStats;
use crate::router_rules::{
    RoutingMode, RuleEngine, BUILTIN_AD_SUFFIXES, BUILTIN_CAMPUS_DIRECT_SUFFIXES,
    BUILTIN_DIRECT_SUFFIXES, BUILTIN_PROXY_SUFFIXES, FOREIGN_APP_IPV4_RANGES,
};
use anyhow::{anyhow, Result};
use std::io::{ErrorKind, Read, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::Duration;

const ACCEPT_POLL_MS: u64 = 2;
const PAC_THREAD_STACK_BYTES: usize = 131_072;

pub struct PacServer {
    listen_addr: SocketAddr,
    stop_flag: Arc<AtomicBool>,
    handle: Option<JoinHandle<()>>,
}

impl PacServer {
    pub fn start(
        listen: &str,
        proxy_port: u16,
        rules: Arc<RuleEngine>,
        stats: Arc<RouterStats>,
    ) -> Result<Self> {
        let listener = TcpListener::bind(listen)
            .map_err(|e| anyhow!("failed to bind PAC server on {listen}: {e}"))?;
        listener.set_nonblocking(true)?;
        let listen_addr = listener.local_addr()?;

        let template = Arc::new(build_pac_template(&rules, proxy_port));
        let etag = Arc::new(format!(
            "\"lmr-{}-{}-{}\"",
            rules.mode().as_str(),
            proxy_port,
            fnv1a64(template.as_bytes())
        ));
        let stop_flag = Arc::new(AtomicBool::new(false));
        let stop_c = Arc::clone(&stop_flag);
        let stats_c = Arc::clone(&stats);

        let handle = thread::Builder::new()
            .name("router-pac".into())
            .stack_size(PAC_THREAD_STACK_BYTES)
            .spawn(move || {
                stats_c.log(format!(
                    "PAC server listening on http://{listen_addr}/proxy.pac (proxy_port={proxy_port}, mode={})",
                    rules.mode().as_str()
                ));
                while !stop_c.load(Ordering::Acquire) {
                    match listener.accept() {
                        Ok((stream, _)) => {
                            let _ = handle_pac_connection(stream, proxy_port, &template, &etag);
                        }
                        Err(e) if e.kind() == ErrorKind::WouldBlock => {
                            thread::sleep(Duration::from_millis(ACCEPT_POLL_MS));
                        }
                        Err(e) => {
                            if !stop_c.load(Ordering::Acquire) {
                                stats_c.set_error(format!("PAC accept error: {e}"));
                            }
                            thread::sleep(Duration::from_millis(ACCEPT_POLL_MS));
                        }
                    }
                }
                stats_c.log(format!("PAC server stopped on {listen_addr}"));
            })
            .map_err(|e| anyhow!("failed to spawn PAC thread: {e}"))?;

        Ok(Self {
            listen_addr,
            stop_flag,
            handle: Some(handle),
        })
    }

    pub fn listen_addr(&self) -> SocketAddr {
        self.listen_addr
    }

    pub fn stop(&mut self) {
        self.stop_flag.store(true, Ordering::Release);
        if let Some(h) = self.handle.take() {
            let _ = h.join();
        }
    }
}

impl Drop for PacServer {
    fn drop(&mut self) {
        self.stop();
    }
}

fn fnv1a64(bytes: &[u8]) -> u64 {
    let mut hash: u64 = 0xcbf2_9ce4_8422_2325;
    for &b in bytes {
        hash ^= b as u64;
        hash = hash.wrapping_mul(0x0100_0000_01b3);
    }
    hash
}

/// Strictly validates an HTTP `Host` header and returns the safe host literal
/// suitable for embedding in `PROXY <host>:<port>; SOCKS5 <host>:<port>; DIRECT`.
/// IPv6 literals are returned wrapped in brackets, e.g. `[::1]`.
pub fn validate_and_extract_host(raw_host_header: &str) -> Result<String> {
    let h = raw_host_header.trim();
    if h.is_empty() || h.len() > 260 {
        return Err(anyhow!("invalid Host header length"));
    }
    if h.bytes().any(|b| b <= 0x20 || b >= 0x7f) {
        return Err(anyhow!("Host header contains illegal control/whitespace bytes"));
    }

    // Case 1: Bracketed IPv6 literal, with optional `:port`
    if let Some(after_open) = h.strip_prefix('[') {
        let Some((ip_str, rest)) = after_open.split_once(']') else {
            return Err(anyhow!("unclosed IPv6 bracket in Host header"));
        };
        if !rest.is_empty() {
            let Some(port_str) = rest.strip_prefix(':') else {
                return Err(anyhow!("unexpected trailing characters after IPv6 Host"));
            };
            validate_port_str(port_str)?;
        }
        let ip: Ipv6Addr = ip_str
            .parse()
            .map_err(|_| anyhow!("invalid IPv6 address in Host header"))?;
        return Ok(format!("[{ip}]"));
    }

    // Reject stray brackets or extra colons (unbracketed IPv6 is invalid in Host)
    if h.contains('[') || h.contains(']') {
        return Err(anyhow!("malformed brackets in Host header"));
    }

    let (host_part, port_opt) = match h.split_once(':') {
        Some((host, rest)) => {
            if rest.contains(':') {
                return Err(anyhow!("multiple colons in non-bracketed Host header"));
            }
            (host, Some(rest))
        }
        None => (h, None),
    };

    if let Some(port_str) = port_opt {
        validate_port_str(port_str)?;
    }

    if host_part.is_empty() || host_part.len() > 253 {
        return Err(anyhow!("invalid hostname length in Host header"));
    }

    // Case 2: Valid IPv4 literal
    if let Ok(ip) = host_part.parse::<Ipv4Addr>() {
        return Ok(ip.to_string());
    }

    // Case 3: Strict RFC 1123 hostname (prevents JS/header injection)
    if host_part.starts_with('.') || host_part.ends_with('.') || host_part.contains("..") {
        return Err(anyhow!("invalid dot placement in Host header"));
    }
    for label in host_part.split('.') {
        if label.is_empty() || label.len() > 63 {
            return Err(anyhow!("invalid DNS label length in Host header"));
        }
        if label.starts_with('-') || label.ends_with('-') {
            return Err(anyhow!("DNS label cannot start or end with hyphen"));
        }
        if !label
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-')
        {
            return Err(anyhow!("Host header contains disallowed character"));
        }
    }

    Ok(host_part.to_string())
}

fn validate_port_str(port_str: &str) -> Result<u16> {
    if port_str.is_empty() || !port_str.bytes().all(|b| b.is_ascii_digit()) {
        return Err(anyhow!("invalid port in Host header"));
    }
    let port: u16 = port_str
        .parse()
        .map_err(|_| anyhow!("port out of range in Host header"))?;
    if port == 0 {
        return Err(anyhow!("port 0 not allowed in Host header"));
    }
    Ok(port)
}

fn js_escape_domain(d: &str) -> Option<String> {
    let clean = d.trim().trim_end_matches('.').to_ascii_lowercase();
    if clean.is_empty()
        || !clean
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'-')
    {
        return None;
    }
    Some(clean)
}

fn build_js_set(items: impl IntoIterator<Item = String>) -> String {
    let mut entries = Vec::new();
    for item in items {
        if let Some(safe) = js_escape_domain(&item) {
            entries.push(format!("'{safe}'"));
        }
    }
    if entries.is_empty() {
        return "Object.create(null)".to_string();
    }
    format!(
        "(function(){{var m=Object.create(null);var a=[{}];for(var i=0;i<a.length;i++)m[a[i]]=1;return m;}})()",
        entries.join(",")
    )
}

fn build_js_ip_ranges(ranges: &[(u32, u32)]) -> String {
    let pairs: Vec<String> = ranges
        .iter()
        .map(|&(s, e)| format!("[{s},{e}]"))
        .collect();
    format!("[{}]", pairs.join(","))
}

/// Builds a pre-compiled PAC JS template with a `__PROXY_HOST__` placeholder.
/// Zero `isInNet()` and zero `dnsResolve()` calls — eliminates blocking local DNS leaks!
pub fn build_pac_template(rules: &RuleEngine, proxy_port: u16) -> String {
    if rules.mode() == RoutingMode::Direct {
        return "function FindProxyForURL(url, host) {\n  return 'DIRECT';\n}\n".to_string();
    }

    let mut campus_domains: Vec<String> = BUILTIN_CAMPUS_DIRECT_SUFFIXES
        .iter()
        .map(|s| (*s).to_string())
        .collect();
    if let Some(ph) = rules.portal_host() {
        campus_domains.push(ph.to_string());
    }

    let campus_js = build_js_set(campus_domains);
    let custom_direct_js = build_js_set(rules.custom_direct_domains());
    let custom_proxy_js = build_js_set(rules.custom_proxy_domains());
    let custom_reject_js = build_js_set(rules.custom_reject_domains());
    let proxy_js = build_js_set(BUILTIN_PROXY_SUFFIXES.iter().map(|s| (*s).to_string()));
    let direct_js = build_js_set(BUILTIN_DIRECT_SUFFIXES.iter().map(|s| (*s).to_string()));
    let foreign_ip_js = build_js_ip_ranges(FOREIGN_APP_IPV4_RANGES);
    let ads_js = if rules.block_ads() {
        build_js_set(BUILTIN_AD_SUFFIXES.iter().map(|s| (*s).to_string()))
    } else {
        "null".to_string()
    };

    let proxy_ret = match rules.mode() {
        RoutingMode::Global => {
            format!("'PROXY __PROXY_HOST__:{proxy_port}; SOCKS5 __PROXY_HOST__:{proxy_port}'")
        }
        _ => {
            format!("'PROXY __PROXY_HOST__:{proxy_port}; SOCKS5 __PROXY_HOST__:{proxy_port}; DIRECT'")
        }
    };

    let mode_logic = match rules.mode() {
        RoutingMode::Global => {
            "  if (ADS && hasSuffix(h, ADS)) return 'PROXY 127.0.0.1:0';\n  return P;\n"
        }
        RoutingMode::ForeignApps => {
            "  if (ADS && hasSuffix(h, ADS)) return 'PROXY 127.0.0.1:0';\n\
             \x20 if (inIpRanges(h, FOREIGN_IPS)) return P;\n\
             \x20 if (hasSuffix(h, CORE_PROXY)) return P;\n\
             \x20 return 'DIRECT';\n"
        }
        _ => {
            "  if (ADS && hasSuffix(h, ADS)) return 'PROXY 127.0.0.1:0';\n\
             \x20 if (inIpRanges(h, FOREIGN_IPS)) return P;\n\
             \x20 if (hasSuffix(h, CORE_PROXY)) return P;\n\
             \x20 if (hasSuffix(h, CN_DIRECT)) return 'DIRECT';\n\
             \x20 return P;\n"
        }
    };

    format!(
        "var CAMPUS = {campus_js};\n\
         var C_DIRECT = {custom_direct_js};\n\
         var C_PROXY = {custom_proxy_js};\n\
         var C_REJECT = {custom_reject_js};\n\
         var CORE_PROXY = {proxy_js};\n\
         var CN_DIRECT = {direct_js};\n\
         var FOREIGN_IPS = {foreign_ip_js};\n\
         var ADS = {ads_js};\n\
         var IPV4_RE = /^\\d{{1,3}}(\\.\\d{{1,3}}){{3}}$/;\n\
         var IPV6_PRIV_RE = /^(::1|fe[89ab][0-9a-f]:|f[cd][0-9a-f]{{2}}:)/;\n\
         function normHost(h) {{\n\
         \x20 h = (h || '').toLowerCase();\n\
         \x20 if (h.length > 1 && h.charAt(0) === '[' && h.charAt(h.length - 1) === ']') h = h.slice(1, -1);\n\
         \x20 while (h.length > 0 && h.charAt(h.length - 1) === '.') h = h.slice(0, -1);\n\
         \x20 return h;\n\
         }}\n\
         function ipv4ToInt(h) {{\n\
         \x20 if (!IPV4_RE.test(h)) return -1;\n\
         \x20 var p = h.split('.');\n\
         \x20 var a = +p[0], b = +p[1], c = +p[2], d = +p[3];\n\
         \x20 if (a > 255 || b > 255 || c > 255 || d > 255) return -1;\n\
         \x20 return (((a << 24) | (b << 16) | (c << 8) | d) >>> 0);\n\
         }}\n\
         function inIpRanges(h, ranges) {{\n\
         \x20 var n = ipv4ToInt(h);\n\
         \x20 if (n < 0) return false;\n\
         \x20 for (var i = 0; i < ranges.length; i++) {{\n\
         \x20   if (n >= ranges[i][0] && n <= ranges[i][1]) return true;\n\
         \x20 }}\n\
         \x20 return false;\n\
         }}\n\
         function isPrivateIpLiteral(h) {{\n\
         \x20 if (IPV4_RE.test(h)) {{\n\
         \x20   var p = h.split('.');\n\
         \x20   var a = +p[0], b = +p[1];\n\
         \x20   if (a === 10 || a === 127 || a === 0) return true;\n\
         \x20   if (a === 172 && b >= 16 && b <= 31) return true;\n\
         \x20   if (a === 192 && b === 168) return true;\n\
         \x20   if (a === 169 && b === 254) return true;\n\
         \x20   if (a === 100 && b >= 64 && b <= 127) return true;\n\
         \x20   return false;\n\
         \x20 }}\n\
         \x20 return IPV6_PRIV_RE.test(h);\n\
         }}\n\
         function hasSuffix(h, tbl) {{\n\
         \x20 var cur = h;\n\
         \x20 while (cur.length > 0) {{\n\
         \x20   if (tbl[cur]) return true;\n\
         \x20   var i = cur.indexOf('.');\n\
         \x20   if (i < 0) break;\n\
         \x20   cur = cur.slice(i + 1);\n\
         \x20 }}\n\
         \x20 return false;\n\
         }}\n\
         function FindProxyForURL(url, host) {{\n\
         \x20 var P = {proxy_ret};\n\
         \x20 var h = normHost(host);\n\
         \x20 if (!h) return 'DIRECT';\n\
         \x20 if (hasSuffix(h, C_REJECT)) return 'PROXY 127.0.0.1:0';\n\
         \x20 if (hasSuffix(h, C_DIRECT)) return 'DIRECT';\n\
         \x20 if (hasSuffix(h, C_PROXY)) return P;\n\
         \x20 if (h.indexOf('.') < 0 && h.indexOf(':') < 0) return 'DIRECT';\n\
         \x20 if (isPrivateIpLiteral(h) || hasSuffix(h, CAMPUS)) return 'DIRECT';\n\
         {mode_logic}\
         }}\n"
    )
}

pub fn build_pac_script(safe_host: &str, proxy_port: u16) -> String {
    let default_rules = RuleEngine::default();
    build_pac_template(&default_rules, proxy_port).replace("__PROXY_HOST__", safe_host)
}

fn handle_pac_connection(
    mut stream: TcpStream,
    proxy_port: u16,
    template: &str,
    etag: &str,
) -> std::io::Result<()> {
    let _ = stream.set_nonblocking(false);
    let _ = stream.set_read_timeout(Some(Duration::from_secs(3)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(3)));

    let fallback_host = match stream.local_addr().map(|a| a.ip()) {
        Ok(IpAddr::V4(v4)) if !v4.is_unspecified() => v4.to_string(),
        Ok(IpAddr::V6(v6)) if !v6.is_unspecified() => format!("[{v6}]"),
        _ => "127.0.0.1".to_string(),
    };

    let mut req_buf = Vec::with_capacity(1024);
    let mut tmp = [0u8; 512];
    loop {
        if req_buf.windows(4).any(|w| w == b"\r\n\r\n") {
            break;
        }
        if req_buf.len() >= 8192 {
            return write_http_response(
                &mut stream,
                "431 Request Header Fields Too Large",
                "text/plain; charset=utf-8",
                b"header too large",
                None,
                "no-store",
            );
        }
        let n = stream.read(&mut tmp)?;
        if n == 0 {
            return Ok(());
        }
        req_buf.extend_from_slice(&tmp[..n]);
    }

    let req_text = String::from_utf8_lossy(&req_buf);
    let mut lines = req_text.split("\r\n");
    let request_line = lines.next().unwrap_or("");
    let mut parts = request_line.split_whitespace();
    let method = parts.next().unwrap_or("");
    let raw_target = parts.next().unwrap_or("/");
    let path = raw_target.split('?').next().unwrap_or("/");

    if method != "GET" && method != "HEAD" {
        return write_http_response(
            &mut stream,
            "405 Method Not Allowed",
            "text/plain; charset=utf-8",
            b"method not allowed",
            None,
            "no-store",
        );
    }

    let mut host_header: Option<&str> = None;
    let mut if_none_match: Option<&str> = None;
    for line in lines {
        if line.is_empty() {
            break;
        }
        if let Some((name, val)) = line.split_once(':') {
            let k = name.trim();
            if k.eq_ignore_ascii_case("host") {
                if host_header.is_some() {
                    return write_http_response(
                        &mut stream,
                        "400 Bad Request",
                        "text/plain; charset=utf-8",
                        b"duplicate Host header",
                        None,
                        "no-store",
                    );
                }
                host_header = Some(val.trim());
            } else if k.eq_ignore_ascii_case("if-none-match") {
                if_none_match = Some(val.trim());
            }
        }
    }

    match path {
        "/proxy.pac" => {
            let safe_host = match host_header {
                Some(raw) => match validate_and_extract_host(raw) {
                    Ok(h) => h,
                    Err(_) => {
                        return write_http_response(
                            &mut stream,
                            "400 Bad Request",
                            "text/plain; charset=utf-8",
                            b"invalid Host header",
                            None,
                            "no-store",
                        );
                    }
                },
                None => fallback_host,
            };
            if if_none_match == Some(etag) {
                return write_http_response_with_len(
                    &mut stream,
                    "304 Not Modified",
                    "application/x-ns-proxy-autoconfig; charset=utf-8",
                    0,
                    &[],
                    Some(etag),
                    "max-age=120",
                );
            }
            let body = template.replace("__PROXY_HOST__", &safe_host);
            let bytes = if method == "HEAD" { &[][..] } else { body.as_bytes() };
            write_http_response_with_len(
                &mut stream,
                "200 OK",
                "application/x-ns-proxy-autoconfig; charset=utf-8",
                body.len(),
                bytes,
                Some(etag),
                "max-age=120",
            )
        }
        "/health" => {
            let body = format!(
                r#"{{"ok":true,"service":"localmesh-pac","proxy_port":{proxy_port}}}"#
            );
            let bytes = if method == "HEAD" { &[][..] } else { body.as_bytes() };
            write_http_response_with_len(
                &mut stream,
                "200 OK",
                "application/json; charset=utf-8",
                body.len(),
                bytes,
                None,
                "no-store",
            )
        }
        "/" => {
            let body = format!(
                "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">\
                 <meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\
                 <title>LocalMesh Router PAC</title></head>\
                 <body style=\"font-family:system-ui,sans-serif;padding:24px;line-height:1.5\">\
                 <h2>LocalMesh Router PAC Service</h2>\
                 <p>PAC URL: <a href=\"/proxy.pac\"><code>/proxy.pac</code></a></p>\
                 <p>Proxy Port: <code>{proxy_port}</code> (Mixed SOCKS5 + HTTP/HTTPS)</p>\
                 <p>Health: <a href=\"/health\"><code>/health</code></a></p>\
                 </body></html>"
            );
            let bytes = if method == "HEAD" { &[][..] } else { body.as_bytes() };
            write_http_response_with_len(
                &mut stream,
                "200 OK",
                "text/html; charset=utf-8",
                body.len(),
                bytes,
                None,
                "no-store",
            )
        }
        _ => write_http_response(
            &mut stream,
            "404 Not Found",
            "text/plain; charset=utf-8",
            b"not found",
            None,
            "no-store",
        ),
    }
}

fn write_http_response(
    stream: &mut TcpStream,
    status: &str,
    content_type: &str,
    body: &[u8],
    etag: Option<&str>,
    cache_control: &str,
) -> std::io::Result<()> {
    write_http_response_with_len(stream, status, content_type, body.len(), body, etag, cache_control)
}

fn write_http_response_with_len(
    stream: &mut TcpStream,
    status: &str,
    content_type: &str,
    content_len: usize,
    body: &[u8],
    etag: Option<&str>,
    cache_control: &str,
) -> std::io::Result<()> {
    let etag_hdr = match etag {
        Some(tag) => format!("ETag: {tag}\r\n"),
        None => String::new(),
    };
    let hdr = format!(
        "HTTP/1.1 {status}\r\n\
         Content-Type: {content_type}\r\n\
         Content-Length: {content_len}\r\n\
         Cache-Control: {cache_control}\r\n\
         {etag_hdr}\
         X-Content-Type-Options: nosniff\r\n\
         Connection: close\r\n\r\n"
    );
    stream.write_all(hdr.as_bytes())?;
    if !body.is_empty() {
        stream.write_all(body)?;
    }
    stream.flush()
}
