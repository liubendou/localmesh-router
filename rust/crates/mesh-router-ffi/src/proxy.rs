use crate::config::RouterStats;
use crate::router_rules::{normalize_host, RuleAction, RuleEngine};
use anyhow::{anyhow, Result};
use mini_reality_xhttp::{
    H2VlessStream, NodeEndpoint, RealityWriter, TunnelManager, VlessAddr, VlessTarget,
};
use std::io::{self, ErrorKind, Read, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, Shutdown, SocketAddr, TcpListener, TcpStream, ToSocketAddrs};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

const MAX_CONCURRENT_CLIENTS: usize = 256;
const ACCEPT_POLL_MS: u64 = 2;
const PROXY_THREAD_STACK_BYTES: usize = 262_144;
const RELAY_BUF_SIZE: usize = 65_536;
const DIRECT_CONNECT_TIMEOUT: Duration = Duration::from_secs(3);

pub struct ProxyServer {
    listen_addr: SocketAddr,
    stop_flag: Arc<AtomicBool>,
    manager: Arc<Mutex<Option<Arc<TunnelManager>>>>,
    rules: Arc<Mutex<Arc<RuleEngine>>>,
    node_server: Mutex<String>,
    handle: Option<JoinHandle<()>>,
    stats: Arc<RouterStats>,
}

impl ProxyServer {
    pub fn start(
        listen: &str,
        endpoint: NodeEndpoint,
        rules: Arc<RuleEngine>,
        stats: Arc<RouterStats>,
    ) -> Result<Self> {
        let listener = TcpListener::bind(listen)
            .map_err(|e| anyhow!("failed to bind proxy on {listen}: {e}"))?;
        listener.set_nonblocking(true)?;
        let listen_addr = listener.local_addr()?;

        let server_label = format!("{}:{}", endpoint.server, endpoint.port);
        let mgr = TunnelManager::new(endpoint);
        let manager = Arc::new(Mutex::new(Some(mgr)));
        let rules_cell = Arc::new(Mutex::new(rules));
        let stop_flag = Arc::new(AtomicBool::new(false));

        let stop_c = Arc::clone(&stop_flag);
        let manager_c = Arc::clone(&manager);
        let rules_c = Arc::clone(&rules_cell);
        let stats_c = Arc::clone(&stats);

        let handle = thread::Builder::new()
            .name("router-proxy".into())
            .stack_size(PROXY_THREAD_STACK_BYTES)
            .spawn(move || {
                stats_c.log(format!("proxy listening on {listen_addr}"));
                while !stop_c.load(Ordering::Acquire) {
                    match listener.accept() {
                        Ok((stream, peer)) => {
                            let cur = stats_c.active_connections.load(Ordering::Relaxed);
                            if cur >= MAX_CONCURRENT_CLIENTS {
                                stats_c.log(format!("proxy busy ({cur}), dropping connection"));
                                drop(stream);
                                continue;
                            }
                            let mgr_opt = manager_c.lock().ok().and_then(|g| g.clone());
                            let Some(active_mgr) = mgr_opt else {
                                drop(stream);
                                continue;
                            };
                            let active_rules = rules_c
                                .lock()
                                .map(|g| Arc::clone(&g))
                                .unwrap_or_else(|_| Arc::new(RuleEngine::default()));
                            stats_c.total_connections.fetch_add(1, Ordering::Relaxed);
                            stats_c.active_connections.fetch_add(1, Ordering::SeqCst);
                            let cli_stats = Arc::clone(&stats_c);
                            let peer_ip = peer.ip();
                            stats_c.record_proxy_client(peer_ip);
                            let spawned = thread::Builder::new()
                                .name("proxy-cli".into())
                                .stack_size(PROXY_THREAD_STACK_BYTES)
                                .spawn(move || {
                                    let _guard = ActiveConnGuard(Arc::clone(&cli_stats));
                                    if let Err(e) =
                                        handle_client(stream, peer_ip, active_mgr, active_rules, &cli_stats)
                                    {
                                        if !is_benign_disconnect(&e) {
                                            cli_stats.set_error(format!("proxy client: {e}"));
                                        }
                                    }
                                });
                            if spawned.is_err() {
                                stats_c.active_connections.fetch_sub(1, Ordering::SeqCst);
                            }
                        }
                        Err(e) if e.kind() == ErrorKind::WouldBlock => {
                            thread::sleep(Duration::from_millis(ACCEPT_POLL_MS));
                        }
                        Err(e) => {
                            if !stop_c.load(Ordering::Acquire) {
                                stats_c.set_error(format!("proxy accept error: {e}"));
                            }
                            thread::sleep(Duration::from_millis(ACCEPT_POLL_MS));
                        }
                    }
                }
                stats_c.log(format!("proxy stopped on {listen_addr}"));
            })
            .map_err(|e| anyhow!("failed to spawn proxy thread: {e}"))?;

        Ok(Self {
            listen_addr,
            stop_flag,
            manager,
            rules: rules_cell,
            node_server: Mutex::new(server_label),
            handle: Some(handle),
            stats,
        })
    }

    pub fn listen_addr(&self) -> SocketAddr {
        self.listen_addr
    }

    pub fn node_server(&self) -> String {
        self.node_server
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default()
    }

    pub fn reload(&self, endpoint: NodeEndpoint) {
        let server_label = format!("{}:{}", endpoint.server, endpoint.port);
        let new_mgr = TunnelManager::new(endpoint);
        let old = self
            .manager
            .lock()
            .ok()
            .and_then(|mut g| g.replace(new_mgr));
        if let Some(prev) = old {
            prev.shutdown();
        }
        if let Ok(mut ns) = self.node_server.lock() {
            *ns = server_label.clone();
        }
        self.stats
            .log(format!("proxy hot-reloaded node -> {server_label}"));
    }

    pub fn reload_rules(&self, new_rules: Arc<RuleEngine>) {
        if let Ok(mut r) = self.rules.lock() {
            *r = new_rules;
        }
    }

    pub fn stop(&mut self) {
        self.stop_flag.store(true, Ordering::Release);
        if let Ok(mut g) = self.manager.lock() {
            if let Some(prev) = g.take() {
                prev.shutdown();
            }
        }
        if let Some(h) = self.handle.take() {
            let _ = h.join();
        }
    }
}

impl Drop for ProxyServer {
    fn drop(&mut self) {
        self.stop();
    }
}

struct ActiveConnGuard(Arc<RouterStats>);
impl Drop for ActiveConnGuard {
    fn drop(&mut self) {
        self.0.active_connections.fetch_sub(1, Ordering::SeqCst);
    }
}

fn is_benign_disconnect(err: &io::Error) -> bool {
    matches!(
        err.kind(),
        ErrorKind::UnexpectedEof
            | ErrorKind::ConnectionReset
            | ErrorKind::ConnectionAborted
            | ErrorKind::BrokenPipe
            | ErrorKind::TimedOut
            | ErrorKind::WouldBlock
    )
}

fn handle_client(
    mut client: TcpStream,
    peer_ip: IpAddr,
    mgr: Arc<TunnelManager>,
    rules: Arc<RuleEngine>,
    stats: &Arc<RouterStats>,
) -> io::Result<()> {
    let _ = client.set_nodelay(true);
    let _ = client.set_nonblocking(false);
    let _ = client.set_read_timeout(Some(Duration::from_secs(30)));
    let _ = client.set_write_timeout(Some(Duration::from_secs(30)));

    let mut first = [0u8; 1];
    client.read_exact(&mut first)?;
    if first[0] == 0x05 {
        handle_socks5(client, peer_ip, mgr, rules, stats)
    } else {
        handle_http_proxy(client, peer_ip, first[0], mgr, rules, stats)
    }
}

fn handle_socks5(
    mut client: TcpStream,
    peer_ip: IpAddr,
    mgr: Arc<TunnelManager>,
    rules: Arc<RuleEngine>,
    stats: &Arc<RouterStats>,
) -> io::Result<()> {
    let mut nmethods = [0u8; 1];
    client.read_exact(&mut nmethods)?;
    let mut methods = vec![0u8; nmethods[0] as usize];
    if !methods.is_empty() {
        client.read_exact(&mut methods)?;
    }
    // Reply: no authentication required
    client.write_all(&[0x05, 0x00])?;

    let mut req_hdr = [0u8; 4];
    client.read_exact(&mut req_hdr)?;
    if req_hdr[0] != 0x05 || req_hdr[1] != 0x01 {
        let _ = client.write_all(&[0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0]);
        return Err(io::Error::new(
            ErrorKind::Unsupported,
            "only SOCKS5 TCP CONNECT is supported",
        ));
    }

    let (raw_host, addr) = match req_hdr[3] {
        0x01 => {
            let mut b = [0u8; 4];
            client.read_exact(&mut b)?;
            let ip = Ipv4Addr::from(b);
            (ip.to_string(), VlessAddr::Ipv4(ip))
        }
        0x03 => {
            let mut l = [0u8; 1];
            client.read_exact(&mut l)?;
            let mut d = vec![0u8; l[0] as usize];
            client.read_exact(&mut d)?;
            let norm = normalize_host(&String::from_utf8_lossy(&d));
            let vaddr = parse_addr(&norm);
            (norm, vaddr)
        }
        0x04 => {
            let mut b = [0u8; 16];
            client.read_exact(&mut b)?;
            let ip = Ipv6Addr::from(b);
            (ip.to_string(), VlessAddr::Ipv6(ip))
        }
        _ => return Err(io::Error::new(ErrorKind::InvalidData, "bad SOCKS5 atyp")),
    };
    let mut port_b = [0u8; 2];
    client.read_exact(&mut port_b)?;
    let port = u16::from_be_bytes(port_b);

    match rules.decide(peer_ip, &raw_host) {
        RuleAction::Reject => {
            let _ = client.write_all(&[0x05, 0x02, 0x00, 0x01, 0, 0, 0, 0, 0, 0]);
            return Ok(());
        }
        RuleAction::Direct => {
            let upstream = match connect_direct(&raw_host, port) {
                Ok(s) => s,
                Err(e) => {
                    let _ = client.write_all(&[0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0]);
                    return Err(e);
                }
            };
            client.write_all(&[0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0])?;
            relay_direct_bidirectional(client, upstream, stats)
        }
        RuleAction::Proxy => {
            let target = VlessTarget {
                addr,
                port,
                is_udp: false,
            };
            let tunnel = match mgr.open_stream(&target, &[]) {
                Ok(t) => t,
                Err(e) => {
                    let _ = client.write_all(&[0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0]);
                    return Err(e);
                }
            };
            client.write_all(&[0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0])?;
            relay_bidirectional(client, tunnel, stats)
        }
    }
}

fn handle_http_proxy(
    mut client: TcpStream,
    peer_ip: IpAddr,
    first_byte: u8,
    mgr: Arc<TunnelManager>,
    rules: Arc<RuleEngine>,
    stats: &Arc<RouterStats>,
) -> io::Result<()> {
    let mut header_buf = vec![first_byte];
    let mut tmp = [0u8; 1024];
    let header_end = loop {
        if let Some(pos) = header_buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break pos + 4;
        }
        if header_buf.len() > 8192 {
            let _ = client.write_all(b"HTTP/1.1 431 Request Header Fields Too Large\r\n\r\n");
            return Err(io::Error::new(
                ErrorKind::InvalidData,
                "HTTP header too large",
            ));
        }
        let n = client.read(&mut tmp)?;
        if n == 0 {
            return Ok(());
        }
        header_buf.extend_from_slice(&tmp[..n]);
    };

    let header_str = String::from_utf8_lossy(&header_buf[..header_end]);
    let first_line = header_str.lines().next().unwrap_or("");
    let parts: Vec<&str> = first_line.split_whitespace().collect();
    if parts.len() < 3 {
        let _ = client.write_all(b"HTTP/1.1 400 Bad Request\r\n\r\n");
        return Err(io::Error::new(ErrorKind::InvalidData, "bad HTTP line"));
    }

    if parts[0].eq_ignore_ascii_case("CONNECT") {
        let (host_raw, port) = split_host_port(parts[1], 443);
        let host = normalize_host(&host_raw);
        let extra = &header_buf[header_end..];

        match rules.decide(peer_ip, &host) {
            RuleAction::Reject => {
                let _ = client.write_all(b"HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n");
                Ok(())
            }
            RuleAction::Direct => {
                let mut upstream = match connect_direct(&host, port) {
                    Ok(s) => s,
                    Err(e) => {
                        let _ = client.write_all(b"HTTP/1.1 502 Bad Gateway\r\n\r\n");
                        return Err(e);
                    }
                };
                client.write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")?;
                if !extra.is_empty() {
                    upstream.write_all(extra)?;
                    stats
                        .bytes_up
                        .fetch_add(extra.len() as u64, Ordering::Relaxed);
                }
                relay_direct_bidirectional(client, upstream, stats)
            }
            RuleAction::Proxy => {
                let target = VlessTarget {
                    addr: parse_addr(&host),
                    port,
                    is_udp: false,
                };
                let tunnel = match mgr.open_stream(&target, extra) {
                    Ok(t) => t,
                    Err(e) => {
                        let _ = client.write_all(b"HTTP/1.1 502 Bad Gateway\r\n\r\n");
                        return Err(e);
                    }
                };
                client.write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")?;
                if !extra.is_empty() {
                    stats
                        .bytes_up
                        .fetch_add(extra.len() as u64, Ordering::Relaxed);
                }
                relay_bidirectional(client, tunnel, stats)
            }
        }
    } else {
        let url = strip_http_scheme_case_insensitive(parts[1]);
        let (raw_auth, path) = match url.find('/') {
            Some(i) => (&url[..i], &url[i..]),
            None => (url, "/"),
        };
        // Strip optional userinfo@ prefix if present in proxy URI.
        let authority = raw_auth.rsplit_once('@').map(|(_, a)| a).unwrap_or(raw_auth);
        let (host_raw, port) = split_host_port(authority, 80);
        let host = normalize_host(&host_raw);

        let mut rebuilt = format!("{} {} {}\r\n", parts[0], path, parts[2]).into_bytes();
        for line in header_str.lines().skip(1) {
            if !line.to_ascii_lowercase().starts_with("proxy-connection:") {
                rebuilt.extend_from_slice(line.as_bytes());
                rebuilt.extend_from_slice(b"\r\n");
            }
        }
        rebuilt.extend_from_slice(&header_buf[header_end..]);

        match rules.decide(peer_ip, &host) {
            RuleAction::Reject => {
                let _ = client.write_all(b"HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n");
                Ok(())
            }
            RuleAction::Direct => {
                let mut upstream = match connect_direct(&host, port) {
                    Ok(s) => s,
                    Err(e) => {
                        let _ = client.write_all(b"HTTP/1.1 502 Bad Gateway\r\n\r\n");
                        return Err(e);
                    }
                };
                upstream.write_all(&rebuilt)?;
                stats
                    .bytes_up
                    .fetch_add(rebuilt.len() as u64, Ordering::Relaxed);
                relay_direct_bidirectional(client, upstream, stats)
            }
            RuleAction::Proxy => {
                let target = VlessTarget {
                    addr: parse_addr(&host),
                    port,
                    is_udp: false,
                };
                let tunnel = match mgr.open_stream(&target, &rebuilt) {
                    Ok(t) => t,
                    Err(e) => {
                        let _ = client.write_all(b"HTTP/1.1 502 Bad Gateway\r\n\r\n");
                        return Err(e);
                    }
                };
                stats
                    .bytes_up
                    .fetch_add(rebuilt.len() as u64, Ordering::Relaxed);
                relay_bidirectional(client, tunnel, stats)
            }
        }
    }
}

fn strip_http_scheme_case_insensitive(raw: &str) -> &str {
    if raw.len() >= 7 && raw[..7].eq_ignore_ascii_case("http://") {
        &raw[7..]
    } else {
        raw
    }
}

/// Orders resolved socket addresses IPv4-first to prevent 3-second stalls on broken campus IPv6.
pub fn order_addrs_ipv4_first(addrs: Vec<SocketAddr>) -> Vec<SocketAddr> {
    let mut v4 = Vec::with_capacity(addrs.len());
    let mut v6 = Vec::new();
    for a in addrs {
        if a.is_ipv4() {
            v4.push(a);
        } else {
            v6.push(a);
        }
    }
    v4.extend(v6);
    v4
}

fn connect_direct(host: &str, port: u16) -> io::Result<TcpStream> {
    let target = if host.contains(':') {
        format!("[{host}]:{port}")
    } else {
        format!("{host}:{port}")
    };
    let resolved: Vec<SocketAddr> = target.to_socket_addrs()?.collect();
    if resolved.is_empty() {
        return Err(io::Error::new(
            ErrorKind::NotFound,
            format!("cannot resolve {host}"),
        ));
    }
    let ordered = order_addrs_ipv4_first(resolved);
    let mut last_err = None;
    for addr in ordered {
        match TcpStream::connect_timeout(&addr, DIRECT_CONNECT_TIMEOUT) {
            Ok(sock) => {
                let _ = sock.set_nodelay(true);
                let _ = sock.set_read_timeout(Some(Duration::from_secs(60)));
                let _ = sock.set_write_timeout(Some(Duration::from_secs(30)));
                return Ok(sock);
            }
            Err(e) => last_err = Some(e),
        }
    }
    Err(last_err.unwrap_or_else(|| {
        io::Error::new(ErrorKind::ConnectionRefused, format!("connect failed for {host}"))
    }))
}

fn relay_direct_bidirectional(
    mut client_r: TcpStream,
    mut upstream_r: TcpStream,
    stats: &Arc<RouterStats>,
) -> io::Result<()> {
    let mut client_w = client_r.try_clone()?;
    let mut upstream_w = upstream_r.try_clone()?;
    let down_stats = Arc::clone(stats);

    let down = thread::Builder::new()
        .name("direct-dn".into())
        .stack_size(PROXY_THREAD_STACK_BYTES)
        .spawn(move || {
            let mut buf = vec![0u8; RELAY_BUF_SIZE];
            loop {
                match upstream_r.read(&mut buf) {
                    Ok(0) | Err(_) => break,
                    Ok(n) => {
                        if client_w.write_all(&buf[..n]).is_err() {
                            break;
                        }
                        down_stats
                            .bytes_down
                            .fetch_add(n as u64, Ordering::Relaxed);
                    }
                }
            }
            let _ = client_w.shutdown(Shutdown::Write);
        })?;

    let mut buf = vec![0u8; RELAY_BUF_SIZE];
    loop {
        match client_r.read(&mut buf) {
            Ok(0) | Err(_) => break,
            Ok(n) => {
                if upstream_w.write_all(&buf[..n]).is_err() {
                    break;
                }
                stats.bytes_up.fetch_add(n as u64, Ordering::Relaxed);
            }
        }
    }
    let _ = upstream_w.shutdown(Shutdown::Write);
    let _ = down.join();
    Ok(())
}

fn relay_bidirectional(
    mut client_r: TcpStream,
    tunnel: H2VlessStream<RealityWriter<TcpStream>>,
    stats: &Arc<RouterStats>,
) -> io::Result<()> {
    let mut client_w = client_r.try_clone()?;
    let (mut tun_r, mut tun_w) = tunnel.split();
    let down_stats = Arc::clone(stats);

    let down = thread::Builder::new()
        .name("proxy-dn".into())
        .stack_size(PROXY_THREAD_STACK_BYTES)
        .spawn(move || {
            let mut buf = vec![0u8; RELAY_BUF_SIZE];
            loop {
                match tun_r.read(&mut buf) {
                    Ok(0) | Err(_) => break,
                    Ok(n) => {
                        if client_w.write_all(&buf[..n]).is_err() {
                            break;
                        }
                        down_stats
                            .bytes_down
                            .fetch_add(n as u64, Ordering::Relaxed);
                    }
                }
            }
            let _ = client_w.shutdown(Shutdown::Write);
        })?;

    let mut buf = vec![0u8; RELAY_BUF_SIZE];
    loop {
        match client_r.read(&mut buf) {
            Ok(0) | Err(_) => break,
            Ok(n) => {
                if tun_w.write_all(&buf[..n]).is_err() {
                    break;
                }
                stats.bytes_up.fetch_add(n as u64, Ordering::Relaxed);
            }
        }
    }
    tun_w.finish();
    let _ = down.join();
    Ok(())
}

fn split_host_port(raw: &str, default_port: u16) -> (String, u16) {
    let trimmed = raw.trim();
    if let Some(after_open) = trimmed.strip_prefix('[') {
        if let Some((ip, rest)) = after_open.split_once(']') {
            let port = rest
                .strip_prefix(':')
                .and_then(|p| p.parse::<u16>().ok())
                .unwrap_or(default_port);
            return (ip.to_string(), port);
        }
    }
    if let Some((h, p)) = trimmed.rsplit_once(':') {
        if !h.contains(':') {
            if let Ok(port) = p.parse::<u16>() {
                return (h.to_string(), port);
            }
        }
    }
    (trimmed.trim_matches(['[', ']']).to_string(), default_port)
}

fn parse_addr(host: &str) -> VlessAddr {
    if let Ok(v4) = host.parse::<Ipv4Addr>() {
        VlessAddr::Ipv4(v4)
    } else if let Ok(v6) = host.parse::<Ipv6Addr>() {
        VlessAddr::Ipv6(v6)
    } else {
        VlessAddr::Domain(host.to_string())
    }
}
