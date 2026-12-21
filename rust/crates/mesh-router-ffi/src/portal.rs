use crate::config::{NodeConfigJson, RouterConfigJson};
use anyhow::{anyhow, Result};
use mini_reality_xhttp::{TunnelManager, VlessAddr, VlessTarget};
use serde::Serialize;
use std::io::{Read, Write};
use std::net::{TcpStream, ToSocketAddrs};
use std::time::{Duration, Instant};

pub const DEFAULT_PORTAL_PROBE_URL: &str = "http://connect.rom.miui.com/generate_204";
const PORTAL_TIMEOUT: Duration = Duration::from_secs(3);

#[derive(Debug, Clone, Serialize)]
pub struct PortalProbeResult {
    pub online: bool,
    pub captive_portal: bool,
    pub status_code: u16,
    pub redirect_url: String,
    pub latency_ms: u64,
}

#[derive(Debug, Clone, Serialize)]
pub struct NodeTestResult {
    pub status_code: u16,
    pub latency_ms: u64,
    pub detail: String,
}

pub fn probe_portal(probe_url: &str) -> Result<PortalProbeResult> {
    let url = if probe_url.trim().is_empty() {
        DEFAULT_PORTAL_PROBE_URL
    } else {
        probe_url.trim()
    };
    let (host, port, path) = parse_http_url(url)?;

    let t0 = Instant::now();
    let connect_target = if host.contains(':') {
        format!("[{host}]:{port}")
    } else {
        format!("{host}:{port}")
    };
    let addr = connect_target
        .to_socket_addrs()
        .map_err(|e| anyhow!("DNS resolve failed for {host}: {e}"))?
        .next()
        .ok_or_else(|| anyhow!("no address resolved for {host}"))?;

    let mut tcp = TcpStream::connect_timeout(&addr, PORTAL_TIMEOUT)
        .map_err(|e| anyhow!("portal probe connect failed: {e}"))?;
    let _ = tcp.set_read_timeout(Some(PORTAL_TIMEOUT));
    let _ = tcp.set_write_timeout(Some(PORTAL_TIMEOUT));

    let host_hdr = if host.contains(':') {
        if port == 80 {
            format!("[{host}]")
        } else {
            format!("[{host}]:{port}")
        }
    } else if port == 80 {
        host.clone()
    } else {
        format!("{host}:{port}")
    };

    let req = format!(
        "GET {path} HTTP/1.1\r\n\
         Host: {host_hdr}\r\n\
         User-Agent: LocalMeshRouter/0.1\r\n\
         Connection: close\r\n\r\n"
    );
    tcp.write_all(req.as_bytes())?;
    tcp.flush()?;

    let mut raw = Vec::with_capacity(1024);
    let mut buf = [0u8; 1024];
    loop {
        match tcp.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                raw.extend_from_slice(&buf[..n]);
                if raw.len() >= 8192 {
                    break;
                }
            }
            Err(_) => break,
        }
    }
    let latency_ms = t0.elapsed().as_millis() as u64;
    parse_portal_http_response(&raw, latency_ms)
}

pub fn parse_portal_http_response(raw: &[u8], latency_ms: u64) -> Result<PortalProbeResult> {
    if raw.is_empty() {
        return Err(anyhow!("empty response from probe URL"));
    }
    let text = String::from_utf8_lossy(raw);
    let (hdr_part, body_part) = match text.split_once("\r\n\r\n") {
        Some((h, b)) => (h, b),
        None => (text.as_ref(), ""),
    };

    let mut lines = hdr_part.lines();
    let status_line = lines.next().unwrap_or("");
    let status_code = status_line
        .split_whitespace()
        .nth(1)
        .and_then(|s| s.parse::<u16>().ok())
        .ok_or_else(|| anyhow!("malformed HTTP status line: {status_line}"))?;

    let mut redirect_url = String::new();
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            if k.trim().eq_ignore_ascii_case("location") {
                redirect_url = v.trim().to_string();
                break;
            }
        }
    }

    let (online, captive_portal) = match status_code {
        204 => (true, false),
        301 | 302 | 303 | 307 | 308 => (false, true),
        200 => {
            if body_part.trim() == "Success" || body_part.contains("<BODY>Success</BODY>") {
                (true, false)
            } else {
                if redirect_url.is_empty() {
                    redirect_url = extract_js_or_meta_redirect(body_part);
                }
                (false, true)
            }
        }
        _ => (false, false),
    };

    Ok(PortalProbeResult {
        online,
        captive_portal,
        status_code,
        redirect_url,
        latency_ms,
    })
}

pub fn parse_http_url(raw: &str) -> Result<(String, u16, String)> {
    let rest = raw
        .strip_prefix("http://")
        .ok_or_else(|| anyhow!("probe URL must start with http://"))?;
    let (authority, path) = match rest.find('/') {
        Some(i) => (&rest[..i], rest[i..].to_string()),
        None => (rest, "/".to_string()),
    };
    if authority.is_empty() {
        return Err(anyhow!("probe URL missing host"));
    }

    if let Some(after_open) = authority.strip_prefix('[') {
        let Some((ip, tail)) = after_open.split_once(']') else {
            return Err(anyhow!("unclosed IPv6 bracket in URL"));
        };
        let port = if tail.is_empty() {
            80u16
        } else if let Some(p) = tail.strip_prefix(':') {
            p.parse::<u16>()
                .map_err(|_| anyhow!("invalid port in URL: {p}"))?
        } else {
            return Err(anyhow!("invalid authority in URL"));
        };
        return Ok((ip.to_string(), port, path));
    }

    let (host, port) = match authority.rsplit_once(':') {
        Some((h, p)) => (
            h.to_string(),
            p.parse::<u16>()
                .map_err(|_| anyhow!("invalid port in URL: {p}"))?,
        ),
        None => (authority.to_string(), 80u16),
    };
    if host.is_empty() {
        return Err(anyhow!("probe URL missing host"));
    }
    Ok((host, port, path))
}

fn extract_js_or_meta_redirect(body: &str) -> String {
    for marker in [
        "location.href='",
        "location.href=\"",
        "window.location='",
        "window.location=\"",
        "url=",
        "URL=",
    ] {
        if let Some(pos) = body.find(marker) {
            let after = &body[pos + marker.len()..];
            let end = after
                .find(|c: char| {
                    c == '\'' || c == '"' || c == '<' || c == '>' || c.is_whitespace()
                })
                .unwrap_or(after.len());
            let candidate = after[..end].trim();
            if candidate.starts_with("http://") || candidate.starts_with("https://") {
                return candidate.to_string();
            }
        }
    }
    String::new()
}

pub fn test_router_node(config_json: &str) -> Result<NodeTestResult> {
    let node_cfg: NodeConfigJson = if let Ok(wrapped) =
        serde_json::from_str::<RouterConfigJson>(config_json)
    {
        if let Some(n) = wrapped.node {
            n
        } else {
            serde_json::from_str::<NodeConfigJson>(config_json)
                .map_err(|e| anyhow!("missing node config in JSON: {e}"))?
        }
    } else {
        serde_json::from_str::<NodeConfigJson>(config_json)
            .map_err(|e| anyhow!("invalid node config JSON: {e}"))?
    };

    let endpoint = node_cfg.to_endpoint()?;
    let t0 = Instant::now();
    let mgr = TunnelManager::new(endpoint);
    let info = mgr
        .ensure_connected()
        .map_err(|e| anyhow!("REALITY handshake failed: {e}"))?;
    let hs_ms = t0.elapsed().as_millis() as u64;

    let t1 = Instant::now();
    let target = VlessTarget {
        addr: VlessAddr::Domain("www.gstatic.com".to_string()),
        port: 80,
        is_udp: false,
    };
    let req = b"GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nUser-Agent: LocalMeshRouter/0.1\r\nConnection: close\r\n\r\n";
    let stream = mgr
        .open_stream(&target, req)
        .map_err(|e| {
            mgr.shutdown();
            anyhow!("H2 XHTTP stream open failed: {e}")
        })?;
    let (mut r, mut w) = stream.split();

    let mut resp = Vec::new();
    let mut buf = [0u8; 512];
    let read_res = loop {
        match r.read(&mut buf) {
            Ok(0) => break Ok(()),
            Ok(n) => {
                resp.extend_from_slice(&buf[..n]);
                if resp.windows(4).any(|win| win == b"\r\n\r\n") || resp.len() >= 1024 {
                    break Ok(());
                }
            }
            Err(e) => break Err(e),
        }
    };
    w.finish();
    mgr.shutdown();
    read_res.map_err(|e| anyhow!("reading /generate_204 response failed: {e}"))?;

    let req_ms = t1.elapsed().as_millis() as u64;
    let total_ms = t0.elapsed().as_millis() as u64;
    let text = String::from_utf8_lossy(&resp);
    let first_line = text.lines().next().unwrap_or("").trim().to_string();
    let status_code = first_line
        .split_whitespace()
        .nth(1)
        .and_then(|s| s.parse::<u16>().ok())
        .unwrap_or(0);

    let detail = format!(
        "handshake={}ms suite=0x{:04x} verified={} | req={}ms | {}",
        hs_ms, info.cipher_suite, info.reality_verified, req_ms, first_line
    );

    Ok(NodeTestResult {
        status_code,
        latency_ms: total_ms,
        detail,
    })
}
