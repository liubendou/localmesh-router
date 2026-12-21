use if_addrs::IfAddr;
use socket2::{Domain, Protocol, Socket, Type};
use std::collections::HashSet;
use std::io::ErrorKind;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

pub const MDNS_MULTICAST_V4: Ipv4Addr = Ipv4Addr::new(224, 0, 0, 251);
pub const MDNS_PORT: u16 = 5353;
const MDNS_POLL_MS: u64 = 50;
const MDNS_RESCAN_SECS: u64 = 5;
const MDNS_TARGET_HOSTS: &[&str] = &["mesh.local", "lm.local"];

#[derive(Debug, Clone)]
pub struct LanIface {
    pub name: String,
    pub ip: Ipv4Addr,
    pub netmask: Ipv4Addr,
}

impl LanIface {
    pub fn same_subnet(&self, other: Ipv4Addr) -> bool {
        let m = u32::from(self.netmask);
        if m == 0 {
            return false;
        }
        (u32::from(self.ip) & m) == (u32::from(other) & m)
    }

    pub fn priority_rank(&self) -> u8 {
        let n = self.name.to_ascii_lowercase();
        let o = self.ip.octets();
        if n == "wlan2"
            || n == "wlan1"
            || n.starts_with("ap")
            || n.starts_with("swlan")
            || n.starts_with("softap")
        {
            0
        } else if n.starts_with("rndis") || n.starts_with("ncm") || n.starts_with("usb") {
            1
        } else if o[0] == 192 && o[1] == 168 {
            2
        } else if n == "wlan0" {
            3
        } else {
            4
        }
    }
}

pub fn list_lan_ifaces() -> Vec<LanIface> {
    let Ok(addrs) = if_addrs::get_if_addrs() else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for iface in addrs {
        if iface.is_loopback() {
            continue;
        }
        if let IfAddr::V4(v4) = iface.addr {
            if v4.ip.is_loopback() || v4.ip.is_unspecified() {
                continue;
            }
            out.push(LanIface {
                name: iface.name,
                ip: v4.ip,
                netmask: v4.netmask,
            });
        }
    }
    out.sort_by_key(|i| (i.priority_rank(), i.name.clone(), i.ip));
    out
}

/// Returns active LAN IPv4 strings sorted with hotspot interfaces (`wlan2`/`wlan1`/`ap*`/`swlan*`) first.
pub fn ordered_lan_ips() -> Vec<String> {
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for iface in list_lan_ifaces() {
        let s = iface.ip.to_string();
        if seen.insert(s.clone()) {
            out.push(s);
        }
    }
    out
}

/// Picks the best LAN IPv4 for a client querying from `src_ip`:
/// 1. Exact same subnet as `src_ip` (e.g. `10.42.0.10` -> `wlan2 = 10.42.0.1/24`).
/// 2. Hotspot / tethering interface name priority (`wlan2`/`wlan1`/`ap*`/`swlan*` > `rndis*`/`ncm*`/`usb*` > `192.168.*` > `wlan0`).
pub fn pick_best_mdns_ipv4(ifaces: &[LanIface], src_ip: Option<Ipv4Addr>) -> Option<Ipv4Addr> {
    let candidates: Vec<&LanIface> = ifaces
        .iter()
        .filter(|i| !i.ip.is_loopback() && !i.ip.is_unspecified())
        .collect();
    if candidates.is_empty() {
        return None;
    }

    if let Some(src) = src_ip {
        if let Some(same) = candidates
            .iter()
            .filter(|i| i.same_subnet(src))
            .min_by_key(|i| i.priority_rank())
        {
            return Some(same.ip);
        }
    }

    candidates
        .into_iter()
        .min_by_key(|i| (i.priority_rank(), i.name.clone(), i.ip))
        .map(|i| i.ip)
}

pub fn pick_preferred_lan_ipv4(ips: &[Ipv4Addr]) -> Option<Ipv4Addr> {
    let ifaces = list_lan_ifaces();
    if let Some(best) = pick_best_mdns_ipv4(&ifaces, None) {
        return Some(best);
    }
    let rank = |ip: &Ipv4Addr| -> u8 {
        let o = ip.octets();
        if o[0] == 192 && o[1] == 168 && o[2] == 43 {
            0
        } else if o[0] == 192 && o[1] == 168 {
            1
        } else if o[0] == 10 {
            2
        } else if o[0] == 172 && (16..=31).contains(&o[1]) {
            3
        } else {
            4
        }
    };
    ips.iter()
        .copied()
        .filter(|ip| !ip.is_loopback() && !ip.is_unspecified())
        .min_by_key(rank)
}

pub struct MdnsResponder {
    stop_flag: Arc<AtomicBool>,
    handle: Option<JoinHandle<()>>,
}

impl MdnsResponder {
    /// Starts a lightweight pure-Rust mDNS responder for `mesh.local.` and `lm.local.`.
    /// Hot-joins newly created hotspot interfaces every 5 seconds so starting the hotspot
    /// after the app still responds to mDNS queries on `wlan2` / `ap*`.
    pub fn try_start() -> Option<Self> {
        let (socket, mut joined_ips) = match bind_mdns_socket() {
            Ok(res) => res,
            Err(e) => {
                tracing::warn!("mDNS responder unavailable (graceful fallback): {e}");
                return None;
            }
        };

        let stop_flag = Arc::new(AtomicBool::new(false));
        let stop_c = Arc::clone(&stop_flag);
        let handle = thread::Builder::new()
            .name("mdns-responder".into())
            .stack_size(131_072)
            .spawn(move || {
                let mut buf = [0u8; 1500];
                let mcast_dest = SocketAddr::V4(SocketAddrV4::new(MDNS_MULTICAST_V4, MDNS_PORT));
                let mut last_rescan = Instant::now();

                while !stop_c.load(Ordering::Acquire) {
                    if last_rescan.elapsed() >= Duration::from_secs(MDNS_RESCAN_SECS) {
                        last_rescan = Instant::now();
                        for iface in list_lan_ifaces() {
                            if joined_ips.insert(iface.ip) {
                                let _ = socket.join_multicast_v4(&MDNS_MULTICAST_V4, &iface.ip);
                                tracing::info!(
                                    "mDNS hot-joined multicast on {} ({})",
                                    iface.name,
                                    iface.ip
                                );
                            }
                        }
                    }

                    match socket.recv_from(&mut buf) {
                        Ok((n, src)) => {
                            let src_v4 = match src.ip() {
                                IpAddr::V4(v4) => Some(v4),
                                IpAddr::V6(v6) => v6.to_ipv4_mapped(),
                            };
                            let ifaces = list_lan_ifaces();
                            let Some(answer_ip) = pick_best_mdns_ipv4(&ifaces, src_v4) else {
                                continue;
                            };
                            if let Some((resp, unicast)) =
                                handle_mdns_query(&buf[..n], answer_ip)
                            {
                                let _ = socket.send_to(&resp, mcast_dest);
                                if unicast {
                                    let _ = socket.send_to(&resp, src);
                                }
                            }
                        }
                        Err(e) if e.kind() == ErrorKind::WouldBlock => {
                            thread::sleep(Duration::from_millis(MDNS_POLL_MS));
                        }
                        Err(_) => {
                            thread::sleep(Duration::from_millis(MDNS_POLL_MS));
                        }
                    }
                }
            })
            .ok()?;

        tracing::info!("mDNS responder active for mesh.local & lm.local on 224.0.0.251:5353");
        Some(Self {
            stop_flag,
            handle: Some(handle),
        })
    }

    pub fn stop(&mut self) {
        self.stop_flag.store(true, Ordering::Release);
        if let Some(h) = self.handle.take() {
            let _ = h.join();
        }
    }
}

impl Drop for MdnsResponder {
    fn drop(&mut self) {
        self.stop();
    }
}

fn bind_mdns_socket() -> std::io::Result<(UdpSocket, HashSet<Ipv4Addr>)> {
    let sock = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))?;
    sock.set_reuse_address(true)?;
    #[cfg(unix)]
    let _ = sock.set_reuse_port(true);
    let bind_addr = SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, MDNS_PORT);
    sock.bind(&bind_addr.into())?;
    sock.set_nonblocking(true)?;
    sock.set_multicast_ttl_v4(255)?;
    let _ = sock.set_multicast_loop_v4(false);

    let mut joined = HashSet::new();
    let _ = sock.join_multicast_v4(&MDNS_MULTICAST_V4, &Ipv4Addr::UNSPECIFIED);
    for iface in list_lan_ifaces() {
        if sock.join_multicast_v4(&MDNS_MULTICAST_V4, &iface.ip).is_ok() {
            joined.insert(iface.ip);
        }
    }

    Ok((sock.into(), joined))
}

/// Parses an mDNS/DNS query packet. If it contains an `A` (or `ANY`) IN query for
/// `mesh.local.` or `lm.local.`, returns `(response_bytes, wants_unicast_reply)`.
pub fn handle_mdns_query(packet: &[u8], answer_ip: Ipv4Addr) -> Option<(Vec<u8>, bool)> {
    if packet.len() < 12 {
        return None;
    }
    let tx_id = u16::from_be_bytes([packet[0], packet[1]]);
    let flags = u16::from_be_bytes([packet[2], packet[3]]);
    if (flags & 0x8000) != 0 || ((flags >> 11) & 0x0f) != 0 {
        return None;
    }
    let qdcount = u16::from_be_bytes([packet[4], packet[5]]) as usize;
    if qdcount == 0 || qdcount > 64 {
        return None;
    }

    let mut pos = 12usize;
    for _ in 0..qdcount {
        let (name, next_pos) = decode_dns_name(packet, pos)?;
        pos = next_pos;
        if pos + 4 > packet.len() {
            return None;
        }
        let qtype = u16::from_be_bytes([packet[pos], packet[pos + 1]]);
        let qclass_raw = u16::from_be_bytes([packet[pos + 2], packet[pos + 3]]);
        pos += 4;

        let unicast = (qclass_raw & 0x8000) != 0;
        let qclass = qclass_raw & 0x7fff;
        if qclass != 1 {
            continue;
        }
        if qtype != 1 && qtype != 255 {
            continue;
        }
        let norm = name.trim_end_matches('.').to_ascii_lowercase();
        if let Some(&matched) = MDNS_TARGET_HOSTS.iter().find(|&&h| h == norm) {
            let resp = build_mdns_a_response(tx_id, matched, answer_ip, unicast);
            return Some((resp, unicast));
        }
    }
    None
}

fn decode_dns_name(packet: &[u8], start: usize) -> Option<(String, usize)> {
    let mut labels = Vec::new();
    let mut pos = start;
    let mut end_pos: Option<usize> = None;
    let mut jumps = 0usize;

    loop {
        if pos >= packet.len() || jumps > 8 {
            return None;
        }
        let len = packet[pos];
        if len == 0 {
            if end_pos.is_none() {
                end_pos = Some(pos + 1);
            }
            break;
        }
        if (len & 0xc0) == 0xc0 {
            if pos + 1 >= packet.len() {
                return None;
            }
            if end_pos.is_none() {
                end_pos = Some(pos + 2);
            }
            let ptr = (((len & 0x3f) as usize) << 8) | (packet[pos + 1] as usize);
            if ptr >= packet.len() {
                return None;
            }
            pos = ptr;
            jumps += 1;
            continue;
        }
        if (len & 0xc0) != 0 {
            return None;
        }
        let l = len as usize;
        pos += 1;
        if pos + l > packet.len() {
            return None;
        }
        let label = std::str::from_utf8(&packet[pos..pos + l]).ok()?;
        labels.push(label.to_string());
        pos += l;
        if labels.len() > 16 {
            return None;
        }
    }

    Some((labels.join("."), end_pos?))
}

fn build_mdns_a_response(tx_id: u16, fqdn: &str, ip: Ipv4Addr, unicast: bool) -> Vec<u8> {
    let mut out = Vec::with_capacity(64);
    out.extend_from_slice(&tx_id.to_be_bytes());
    out.extend_from_slice(&0x8400u16.to_be_bytes());
    out.extend_from_slice(&0u16.to_be_bytes());
    out.extend_from_slice(&1u16.to_be_bytes());
    out.extend_from_slice(&0u16.to_be_bytes());
    out.extend_from_slice(&0u16.to_be_bytes());

    for label in fqdn.split('.') {
        out.push(label.len() as u8);
        out.extend_from_slice(label.as_bytes());
    }
    out.push(0);
    out.extend_from_slice(&1u16.to_be_bytes());
    let cls: u16 = if unicast { 0x0001 } else { 0x8001 };
    out.extend_from_slice(&cls.to_be_bytes());
    out.extend_from_slice(&60u32.to_be_bytes());
    out.extend_from_slice(&4u16.to_be_bytes());
    out.extend_from_slice(&ip.octets());
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn build_query(name: &str, qtype: u16, qclass: u16) -> Vec<u8> {
        let mut p = Vec::new();
        p.extend_from_slice(&0x1234u16.to_be_bytes());
        p.extend_from_slice(&0x0000u16.to_be_bytes());
        p.extend_from_slice(&1u16.to_be_bytes());
        p.extend_from_slice(&[0; 6]);
        for label in name.split('.') {
            p.push(label.len() as u8);
            p.extend_from_slice(label.as_bytes());
        }
        p.push(0);
        p.extend_from_slice(&qtype.to_be_bytes());
        p.extend_from_slice(&qclass.to_be_bytes());
        p
    }

    #[test]
    fn mdns_answers_mesh_and_lm_local_a_queries() {
        let ip = Ipv4Addr::new(10, 42, 0, 1);
        for host in ["mesh.local", "MESH.LOCAL", "lm.local"] {
            let q = build_query(host, 1, 0x0001);
            let (resp, unicast) = handle_mdns_query(&q, ip).expect("should answer");
            assert!(!unicast);
            assert_eq!(resp[2], 0x84);
            assert_eq!(&resp[resp.len() - 4..], &[10, 42, 0, 1]);
        }

        let q_qu = build_query("mesh.local", 1, 0x8001);
        let (_, unicast) = handle_mdns_query(&q_qu, ip).expect("should answer QU");
        assert!(unicast);

        assert!(handle_mdns_query(&build_query("other.local", 1, 1), ip).is_none());
        assert!(handle_mdns_query(&build_query("mesh.local", 28, 1), ip).is_none());
    }

    #[test]
    fn mdns_matches_same_subnet_and_prefers_wlan2_over_wlan0() {
        let ifaces = vec![
            LanIface {
                name: "wlan0".into(),
                ip: Ipv4Addr::new(10, 20, 30, 40),
                netmask: Ipv4Addr::new(255, 255, 240, 0),
            },
            LanIface {
                name: "wlan2".into(),
                ip: Ipv4Addr::new(10, 42, 0, 1),
                netmask: Ipv4Addr::new(255, 255, 255, 0),
            },
        ];

        // Same-subnet match for hotspot client
        assert_eq!(
            pick_best_mdns_ipv4(&ifaces, Some(Ipv4Addr::new(10, 42, 0, 10))),
            Some(Ipv4Addr::new(10, 42, 0, 1))
        );
        // Same-subnet match for upstream Wi-Fi client
        assert_eq!(
            pick_best_mdns_ipv4(&ifaces, Some(Ipv4Addr::new(10, 20, 31, 12))),
            Some(Ipv4Addr::new(10, 20, 30, 40))
        );
        // Default fallback without source IP must pick wlan2 over wlan0
        assert_eq!(
            pick_best_mdns_ipv4(&ifaces, None),
            Some(Ipv4Addr::new(10, 42, 0, 1))
        );
    }
}
