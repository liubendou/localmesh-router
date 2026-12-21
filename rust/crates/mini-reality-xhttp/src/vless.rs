use std::io;
use std::net::{Ipv4Addr, Ipv6Addr};

#[derive(Debug, Clone)]
pub enum VlessAddr {
    Ipv4(Ipv4Addr),
    Domain(String),
    Ipv6(Ipv6Addr),
}

#[derive(Debug, Clone)]
pub struct VlessTarget {
    pub addr: VlessAddr,
    pub port: u16,
    pub is_udp: bool,
}

/// Builds a VLESS v0 request header:
/// [0x00][uuid: 16B][addons_len: 0x00][cmd: 1=TCP / 2=UDP][port: u16 BE][addr_type][addr]
pub fn encode_vless_request(uuid: &[u8; 16], target: &VlessTarget, initial_payload: &[u8]) -> io::Result<Vec<u8>> {
    let mut out = Vec::with_capacity(32 + initial_payload.len());
    out.push(0x00); // version 0
    out.extend_from_slice(uuid);
    out.push(0x00); // addons length = 0
    out.push(if target.is_udp { 0x02 } else { 0x01 });
    out.extend_from_slice(&target.port.to_be_bytes());

    match &target.addr {
        VlessAddr::Ipv4(ip) => {
            out.push(0x01);
            out.extend_from_slice(&ip.octets());
        }
        VlessAddr::Domain(host) => {
            let b = host.as_bytes();
            if b.is_empty() || b.len() > 255 {
                return Err(io::Error::new(io::ErrorKind::InvalidInput, "invalid domain length"));
            }
            out.push(0x02);
            out.push(b.len() as u8);
            out.extend_from_slice(b);
        }
        VlessAddr::Ipv6(ip) => {
            out.push(0x03);
            out.extend_from_slice(&ip.octets());
        }
    }

    out.extend_from_slice(initial_payload);
    Ok(out)
}

/// Parses a standard UUID string ("xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx" or 32 hex chars).
pub fn parse_uuid(raw: &str) -> io::Result<[u8; 16]> {
    let hex: String = raw.chars().filter(|c| *c != '-').collect();
    if hex.len() != 32 {
        return Err(io::Error::new(io::ErrorKind::InvalidInput, "UUID must have 32 hex chars"));
    }
    let mut out = [0u8; 16];
    for i in 0..16 {
        out[i] = u8::from_str_radix(&hex[i * 2..i * 2 + 2], 16)
            .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "invalid hex in UUID"))?;
    }
    Ok(out)
}

/// Stateful stripper for the 2-byte (+ optional addons) VLESS response header on a stream.
#[derive(Default)]
pub struct VlessRespStripper {
    buf: Vec<u8>,
    done: bool,
}

impl VlessRespStripper {
    pub fn is_done(&self) -> bool {
        self.done
    }

    pub fn process(&mut self, incoming: &[u8]) -> io::Result<Vec<u8>> {
        if self.done {
            return Ok(incoming.to_vec());
        }
        self.buf.extend_from_slice(incoming);
        if self.buf.len() < 2 {
            return Ok(Vec::new());
        }
        if self.buf[0] != 0x00 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                format!("unexpected VLESS response version: {}", self.buf[0]),
            ));
        }
        let addon_len = self.buf[1] as usize;
        let header_len = 2 + addon_len;
        if self.buf.len() < header_len {
            return Ok(Vec::new());
        }
        self.done = true;
        let rest = self.buf[header_len..].to_vec();
        self.buf.clear();
        Ok(rest)
    }
}

