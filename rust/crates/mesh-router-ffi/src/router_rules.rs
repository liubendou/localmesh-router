use std::collections::HashSet;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RoutingMode {
    ForeignApps,
    BypassCn,
    Global,
    Direct,
}

impl RoutingMode {
    pub fn parse(raw: &str) -> Self {
        match raw.trim().to_ascii_lowercase().as_str() {
            "bypass_cn" => Self::BypassCn,
            "global" => Self::Global,
            "direct" => Self::Direct,
            "foreign_apps" | "" => Self::ForeignApps,
            _ => Self::ForeignApps,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::ForeignApps => "foreign_apps",
            Self::BypassCn => "bypass_cn",
            Self::Global => "global",
            Self::Direct => "direct",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RuleAction {
    Direct,
    Proxy,
    Reject,
}

/// Normalizes a domain or IP literal for deterministic suffix/CIDR matching.
/// - trims whitespace
/// - strips matching outer `[` `]` (IPv6 literals)
/// - strips trailing root-zone dots (e.g. `google.com.` -> `google.com`)
/// - lowercases ASCII
pub fn normalize_host(raw: &str) -> String {
    let mut s = raw.trim();
    if let Some(inner) = s.strip_prefix('[').and_then(|v| v.strip_suffix(']')) {
        s = inner.trim();
    }
    s = s.trim_end_matches('.');
    s.to_ascii_lowercase()
}

pub fn is_valid_host_token(host: &str) -> bool {
    !host.is_empty()
        && host.len() <= 253
        && !host.bytes().any(|b| b <= 0x20 || b >= 0x7f)
}

#[derive(Debug, Clone, Copy)]
struct Ipv4Cidr {
    network: u32,
    mask: u32,
    prefix: u8,
}

impl Ipv4Cidr {
    fn contains(self, ip: Ipv4Addr) -> bool {
        (u32::from(ip) & self.mask) == self.network
    }
}

#[derive(Debug, Clone, Copy)]
struct Ipv6Cidr {
    network: u128,
    mask: u128,
    prefix: u8,
}

impl Ipv6Cidr {
    fn contains(self, ip: Ipv6Addr) -> bool {
        (u128::from(ip) & self.mask) == self.network
    }
}

fn parse_ipv4_cidr(s: &str) -> Option<Ipv4Cidr> {
    let (ip_s, pfx_s) = s.split_once('/')?;
    let ip: Ipv4Addr = ip_s.parse().ok()?;
    let prefix: u8 = pfx_s.parse().ok()?;
    if prefix > 32 {
        return None;
    }
    let mask = if prefix == 0 {
        0
    } else {
        (!0u32) << (32 - prefix)
    };
    Some(Ipv4Cidr {
        network: u32::from(ip) & mask,
        mask,
        prefix,
    })
}

fn parse_ipv6_cidr(s: &str) -> Option<Ipv6Cidr> {
    let (ip_s, pfx_s) = s.split_once('/')?;
    let ip: Ipv6Addr = ip_s.trim_matches(['[', ']']).parse().ok()?;
    let prefix: u8 = pfx_s.parse().ok()?;
    if prefix > 128 {
        return None;
    }
    let mask = if prefix == 0 {
        0
    } else {
        (!0u128) << (128 - prefix)
    };
    Some(Ipv6Cidr {
        network: u128::from(ip) & mask,
        mask,
        prefix,
    })
}

pub const BUILTIN_DIRECT_SUFFIXES: &[&str] = &[
    // Country & LAN/Campus
    "cn",
    "local",
    "lan",
    "home.arpa",
    "edu.cn",
    // Captive portal probes
    "connect.rom.miui.com",
    "wifi.vivo.com.cn",
    // Major domestic ecosystems & CDNs
    "baidu.com",
    "bdstatic.com",
    "baidupcs.com",
    "qq.com",
    "gtimg.com",
    "qpic.cn",
    "wechat.com",
    "weixin.qq.com",
    "myqcloud.com",
    "tencent.com",
    "taobao.com",
    "tmall.com",
    "alicdn.com",
    "alipay.com",
    "alipayobjects.com",
    "aliyun.com",
    "aliyuncs.com",
    "amap.com",
    "dingtalk.com",
    "quark.cn",
    "jd.com",
    "360buyimg.com",
    "bytedance.com",
    "douyin.com",
    "douyinvod.com",
    "snssdk.com",
    "toutiao.com",
    "feishu.cn",
    "pstatp.com",
    "volces.com",
    "bilibili.com",
    "bilivideo.com",
    "hdslb.com",
    "biliapi.net",
    "163.com",
    "126.net",
    "netease.com",
    "music.126.net",
    "mihoyo.com",
    "zhihu.com",
    "zhimg.com",
    "weibo.com",
    "sinaimg.cn",
    "xiaohongshu.com",
    "xhscdn.com",
    "meituan.com",
    "dianping.com",
    "pinduoduo.com",
    "yangkeduo.com",
    "115.com",
    "iqiyi.com",
    "youku.com",
    "mgtv.com",
    "kuaishou.com",
    "xiaomi.com",
    "mi.com",
    "huawei.com",
    "vivo.com",
    "oppo.com",
];

pub const BUILTIN_PROXY_SUFFIXES: &[&str] = &[
    // Google & YouTube
    "google.com",
    "google.com.hk",
    "google.co.jp",
    "googleapis.com",
    "gstatic.com",
    "googleusercontent.com",
    "youtube.com",
    "googlevideo.com",
    "ytimg.com",
    "youtu.be",
    "ggpht.com",
    "gmail.com",
    "gvt1.com",
    "gvt2.com",
    "android.com",
    "deepmind.com",
    "withgoogle.com",
    // Telegram
    "t.me",
    "telegram.org",
    "telegram.me",
    "tdesktop.com",
    "telegra.ph",
    "telesco.pe",
    "tx.me",
    "cdn-telegram.org",
    // AI platforms
    "openai.com",
    "chatgpt.com",
    "oaistatic.com",
    "oaiusercontent.com",
    "anthropic.com",
    "claude.ai",
    "gemini.google.com",
    "ai.google.dev",
    "huggingface.co",
    "hf.co",
    "perplexity.ai",
    // Developer & registries
    "github.com",
    "githubusercontent.com",
    "githubassets.com",
    "github.io",
    "gitlab.com",
    "cursor.sh",
    "cursor.com",
    "docker.com",
    "docker.io",
    "pypi.org",
    "pythonhosted.org",
    "crates.io",
    "static.crates.io",
    "npmjs.org",
    "npmjs.com",
    "jsdelivr.net",
    "vercel.app",
    // Social, messaging, media & reference
    "x.com",
    "twitter.com",
    "twimg.com",
    "t.co",
    "discord.com",
    "discord.gg",
    "discordapp.com",
    "discordapp.net",
    "instagram.com",
    "cdninstagram.com",
    "facebook.com",
    "fbcdn.net",
    "whatsapp.com",
    "whatsapp.net",
    "reddit.com",
    "redd.it",
    "wikipedia.org",
    "wikimedia.org",
    "spotify.com",
    "scdn.co",
    "netflix.com",
    "nflxvideo.net",
    "tiktok.com",
    "tiktokv.com",
    "cloudflare.com",
    "cloudflare-dns.com",
    "notion.so",
    "medium.com",
    "stackoverflow.com",
];

/// Curated foreign-app IPv4 ranges (7 official Telegram DC CIDRs + 1.1.1.1/8.8.8.8/8.8.4.4).
/// Strictly sorted and non-overlapping for O(log N) lookup with zero DNS resolution.
pub static FOREIGN_APP_IPV4_RANGES: &[(u32, u32)] = &[
    (ipv4(1, 1, 1, 1), ipv4(1, 1, 1, 1)),             // 1.1.1.1/32
    (ipv4(8, 8, 4, 4), ipv4(8, 8, 4, 4)),             // 8.8.4.4/32
    (ipv4(8, 8, 8, 8), ipv4(8, 8, 8, 8)),             // 8.8.8.8/32
    (ipv4(91, 108, 4, 0), ipv4(91, 108, 7, 255)),     // Telegram 91.108.4.0/22
    (ipv4(91, 108, 8, 0), ipv4(91, 108, 11, 255)),    // Telegram 91.108.8.0/22
    (ipv4(91, 108, 12, 0), ipv4(91, 108, 15, 255)),   // Telegram 91.108.12.0/22
    (ipv4(91, 108, 16, 0), ipv4(91, 108, 19, 255)),   // Telegram 91.108.16.0/22
    (ipv4(91, 108, 56, 0), ipv4(91, 108, 59, 255)),   // Telegram 91.108.56.0/22
    (ipv4(95, 161, 64, 0), ipv4(95, 161, 79, 255)),   // Telegram 95.161.64.0/20
    (ipv4(149, 154, 160, 0), ipv4(149, 154, 175, 255)), // Telegram 149.154.160.0/20
];

pub fn is_foreign_app_ipv4(ip: Ipv4Addr) -> bool {
    let val = u32::from(ip);
    let idx = FOREIGN_APP_IPV4_RANGES.partition_point(|&(start, _)| start <= val);
    if idx == 0 {
        return false;
    }
    let (start, end) = FOREIGN_APP_IPV4_RANGES[idx - 1];
    val >= start && val <= end
}

pub const BUILTIN_AD_SUFFIXES: &[&str] = &[
    "doubleclick.net",
    "googlesyndication.com",
    "google-analytics.com",
    "googleadservices.com",
    "cpro.baidu.com",
    "pos.baidu.com",
    "mmstat.com",
    "pangolin-sdk-toutiao.com",
    "adservice.google.com",
    "tanx.com",
];

pub const BUILTIN_CAMPUS_DIRECT_SUFFIXES: &[&str] = &[
    "local",
    "lan",
    "home.arpa",
    "edu.cn",
    "localhost",
    "connect.rom.miui.com",
    "wifi.vivo.com.cn",
];

const fn ipv4(a: u8, b: u8, c: u8, d: u8) -> u32 {
    ((a as u32) << 24) | ((b as u32) << 16) | ((c as u32) << 8) | (d as u32)
}

/// Curated compact sorted non-overlapping CN IPv4 CIDR table (major ISPs, cloud & CERNET).
/// Binary-searched in O(log N) nanoseconds with zero heap allocations and zero DNS lookups.
static CN_IPV4_RANGES: &[(u32, u32)] = &[
    (ipv4(1, 0, 1, 0), ipv4(1, 0, 3, 255)),         // 1.0.1.0/24 + 1.0.2.0/23
    (ipv4(1, 0, 8, 0), ipv4(1, 0, 15, 255)),        // 1.0.8.0/21
    (ipv4(1, 0, 32, 0), ipv4(1, 0, 63, 255)),       // 1.0.32.0/19
    (ipv4(1, 1, 0, 0), ipv4(1, 1, 0, 255)),         // 1.1.0.0/24 (excludes 1.1.1.1)
    (ipv4(1, 2, 0, 0), ipv4(1, 2, 1, 255)),         // 1.2.0.0/23
    (ipv4(14, 116, 0, 0), ipv4(14, 116, 255, 255)), // ChinaNet GD
    (ipv4(27, 115, 0, 0), ipv4(27, 115, 255, 255)), // Unicom SH
    (ipv4(36, 96, 0, 0), ipv4(36, 127, 255, 255)),  // ChinaNet
    (ipv4(39, 128, 0, 0), ipv4(39, 191, 255, 255)), // China Mobile
    (ipv4(42, 192, 0, 0), ipv4(42, 195, 255, 255)), // Tencent Cloud
    (ipv4(47, 92, 0, 0), ipv4(47, 95, 255, 255)),   // Alibaba Cloud
    (ipv4(47, 96, 0, 0), ipv4(47, 111, 255, 255)),  // Alibaba Cloud
    (ipv4(58, 16, 0, 0), ipv4(58, 31, 255, 255)),   // ChinaNet
    (ipv4(59, 64, 0, 0), ipv4(59, 79, 255, 255)),   // CERNET
    (ipv4(101, 224, 0, 0), ipv4(101, 239, 255, 255)), // ChinaNet SH
    (ipv4(106, 12, 0, 0), ipv4(106, 15, 255, 255)), // Baidu Cloud
    (ipv4(110, 242, 0, 0), ipv4(110, 242, 255, 255)), // Baidu
    (ipv4(111, 0, 0, 0), ipv4(111, 63, 255, 255)),  // China Mobile
    (ipv4(112, 64, 0, 0), ipv4(112, 127, 255, 255)), // Unicom / CMCC
    (ipv4(114, 114, 114, 0), ipv4(114, 114, 114, 255)), // 114DNS
    (ipv4(114, 240, 0, 0), ipv4(114, 255, 255, 255)), // Unicom BJ
    (ipv4(115, 192, 0, 0), ipv4(115, 223, 255, 255)), // ChinaNet ZJ
    (ipv4(116, 128, 0, 0), ipv4(116, 159, 255, 255)), // China Mobile
    (ipv4(117, 128, 0, 0), ipv4(117, 191, 255, 255)), // China Mobile
    (ipv4(119, 28, 0, 0), ipv4(119, 29, 255, 255)), // Tencent / DNSPod
    (ipv4(120, 224, 0, 0), ipv4(120, 255, 255, 255)), // China Mobile
    (ipv4(121, 0, 0, 0), ipv4(121, 7, 255, 255)),   // ChinaNet
    (ipv4(122, 96, 0, 0), ipv4(122, 111, 255, 255)), // ChinaNet
    (ipv4(123, 112, 0, 0), ipv4(123, 127, 255, 255)), // Unicom BJ
    (ipv4(124, 220, 0, 0), ipv4(124, 223, 255, 255)), // Tencent Cloud
    (ipv4(125, 64, 0, 0), ipv4(125, 95, 255, 255)), // ChinaNet
    (ipv4(139, 196, 0, 0), ipv4(139, 199, 255, 255)), // Alibaba Cloud
    (ipv4(180, 76, 0, 0), ipv4(180, 76, 255, 255)), // Baidu
    (ipv4(180, 96, 0, 0), ipv4(180, 111, 255, 255)), // ChinaNet
    (ipv4(182, 144, 0, 0), ipv4(182, 159, 255, 255)), // ChinaNet
    (ipv4(183, 128, 0, 0), ipv4(183, 159, 255, 255)), // ChinaNet ZJ
    (ipv4(202, 112, 0, 0), ipv4(202, 119, 255, 255)), // CERNET
    (ipv4(202, 120, 0, 0), ipv4(202, 123, 255, 255)), // CERNET SH
    (ipv4(210, 25, 0, 0), ipv4(210, 25, 255, 255)), // CERNET
    (ipv4(211, 64, 0, 0), ipv4(211, 79, 255, 255)), // CERNET
    (ipv4(218, 0, 0, 0), ipv4(218, 31, 255, 255)),  // ChinaNet
    (ipv4(219, 216, 0, 0), ipv4(219, 223, 255, 255)), // CERNET
    (ipv4(220, 181, 0, 0), ipv4(220, 181, 255, 255)), // ChinaNet / Baidu
    (ipv4(221, 176, 0, 0), ipv4(221, 191, 255, 255)), // China Mobile
    (ipv4(222, 128, 0, 0), ipv4(222, 159, 255, 255)), // Unicom / CERNET
    (ipv4(223, 5, 5, 0), ipv4(223, 5, 5, 255)),     // AliDNS
    (ipv4(223, 6, 6, 0), ipv4(223, 6, 6, 255)),     // AliDNS
    (ipv4(223, 64, 0, 0), ipv4(223, 95, 255, 255)), // China Mobile
];

pub fn is_cn_ipv4(ip: Ipv4Addr) -> bool {
    let val = u32::from(ip);
    let idx = CN_IPV4_RANGES.partition_point(|&(start, _)| start <= val);
    if idx == 0 {
        return false;
    }
    let (start, end) = CN_IPV4_RANGES[idx - 1];
    val >= start && val <= end
}

pub fn is_private_or_campus_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            let oct = v4.octets();
            v4.is_loopback()
                || v4.is_private()
                || v4.is_link_local()
                || v4.is_multicast()
                || v4.is_unspecified()
                // CGNAT 100.64.0.0/10 (widely used by campus / carrier Wi-Fi)
                || (oct[0] == 100 && (oct[1] & 0xC0) == 64)
        }
        IpAddr::V6(v6) => {
            let seg0 = v6.segments()[0];
            v6.is_loopback()
                || v6.is_unspecified()
                || v6.is_multicast()
                // Link-local fe80::/10
                || (seg0 & 0xffc0) == 0xfe80
                // ULA fc00::/7
                || (seg0 & 0xfe00) == 0xfc00
        }
    }
}

pub fn is_loopback_or_unspecified_target(host: &str, ip_opt: Option<IpAddr>) -> bool {
    if host == "localhost" || host.ends_with(".localhost") {
        return true;
    }
    match ip_opt {
        Some(IpAddr::V4(v4)) => v4.is_loopback() || v4.is_unspecified(),
        Some(IpAddr::V6(v6)) => {
            v6.is_loopback()
                || v6.is_unspecified()
                || v6
                    .to_ipv4_mapped()
                    .map(|v4| v4.is_loopback() || v4.is_unspecified())
                    .unwrap_or(false)
        }
        None => false,
    }
}

fn match_domain_suffix(domain: &str, set: &HashSet<&'static str>) -> bool {
    let mut cur = domain;
    loop {
        if set.contains(cur) {
            return true;
        }
        match cur.split_once('.') {
            Some((_, rest)) if !rest.is_empty() => cur = rest,
            _ => return false,
        }
    }
}

fn match_owned_suffix(domain: &str, set: &HashSet<String>) -> Option<usize> {
    let mut cur = domain;
    loop {
        if set.contains(cur) {
            return Some(cur.len());
        }
        match cur.split_once('.') {
            Some((_, rest)) if !rest.is_empty() => cur = rest,
            _ => return None,
        }
    }
}

pub struct RuleEngine {
    mode: RoutingMode,
    block_ads: bool,
    portal_host: Option<String>,
    builtin_campus: HashSet<&'static str>,
    builtin_direct: HashSet<&'static str>,
    builtin_proxy: HashSet<&'static str>,
    builtin_ads: HashSet<&'static str>,
    custom_direct_domains: HashSet<String>,
    custom_proxy_domains: HashSet<String>,
    custom_reject_domains: HashSet<String>,
    custom_v4_cidrs: Vec<(Ipv4Cidr, RuleAction)>,
    custom_v6_cidrs: Vec<(Ipv6Cidr, RuleAction)>,
}

impl Default for RuleEngine {
    fn default() -> Self {
        Self::new(RoutingMode::ForeignApps, false, "", None)
    }
}

impl RuleEngine {
    pub fn new(
        mode: RoutingMode,
        block_ads: bool,
        custom_rules: &str,
        portal_host: Option<&str>,
    ) -> Self {
        let mut custom_direct_domains = HashSet::new();
        let mut custom_proxy_domains = HashSet::new();
        let mut custom_reject_domains = HashSet::new();
        let mut custom_v4_cidrs = Vec::new();
        let mut custom_v6_cidrs = Vec::new();

        for raw_line in custom_rules.lines() {
            let line = raw_line.split('#').next().unwrap_or("").trim();
            if line.is_empty() {
                continue;
            }
            let Some((prefix, val_raw)) = line.split_once(':') else {
                continue;
            };
            let action = match prefix.trim().to_ascii_uppercase().as_str() {
                "DIRECT" => RuleAction::Direct,
                "PROXY" => RuleAction::Proxy,
                "REJECT" | "BLOCK" => RuleAction::Reject,
                _ => continue,
            };
            let val = val_raw.trim();
            if val.is_empty() {
                continue;
            }
            if let Some(c4) = parse_ipv4_cidr(val) {
                custom_v4_cidrs.push((c4, action));
            } else if let Some(c6) = parse_ipv6_cidr(val) {
                custom_v6_cidrs.push((c6, action));
            } else {
                let norm = normalize_host(val).trim_start_matches("*.").to_string();
                if is_valid_host_token(&norm) {
                    match action {
                        RuleAction::Direct => {
                            custom_direct_domains.insert(norm);
                        }
                        RuleAction::Proxy => {
                            custom_proxy_domains.insert(norm);
                        }
                        RuleAction::Reject => {
                            custom_reject_domains.insert(norm);
                        }
                    }
                }
            }
        }

        let norm_portal = portal_host
            .map(normalize_host)
            .filter(|h| is_valid_host_token(h));

        Self {
            mode,
            block_ads,
            portal_host: norm_portal,
            builtin_campus: BUILTIN_CAMPUS_DIRECT_SUFFIXES.iter().copied().collect(),
            builtin_direct: BUILTIN_DIRECT_SUFFIXES.iter().copied().collect(),
            builtin_proxy: BUILTIN_PROXY_SUFFIXES.iter().copied().collect(),
            builtin_ads: BUILTIN_AD_SUFFIXES.iter().copied().collect(),
            custom_direct_domains,
            custom_proxy_domains,
            custom_reject_domains,
            custom_v4_cidrs,
            custom_v6_cidrs,
        }
    }

    pub fn mode(&self) -> RoutingMode {
        self.mode
    }

    pub fn block_ads(&self) -> bool {
        self.block_ads
    }

    pub fn portal_host(&self) -> Option<&str> {
        self.portal_host.as_deref()
    }

    pub fn custom_direct_domains(&self) -> Vec<String> {
        let mut v: Vec<String> = self.custom_direct_domains.iter().cloned().collect();
        v.sort();
        v
    }

    pub fn custom_proxy_domains(&self) -> Vec<String> {
        let mut v: Vec<String> = self.custom_proxy_domains.iter().cloned().collect();
        v.sort();
        v
    }

    pub fn custom_reject_domains(&self) -> Vec<String> {
        let mut v: Vec<String> = self.custom_reject_domains.iter().cloned().collect();
        v.sort();
        v
    }

    fn match_custom(&self, host: &str, ip_opt: Option<IpAddr>) -> Option<RuleAction> {
        let mut best: Option<(usize, u8, RuleAction)> = None;
        let rank = |a: RuleAction| -> u8 {
            match a {
                RuleAction::Reject => 3,
                RuleAction::Direct => 2,
                RuleAction::Proxy => 1,
            }
        };
        let mut consider = |spec: usize, action: RuleAction| {
            let cand = (spec, rank(action), action);
            match best {
                Some((bs, br, _)) if (spec, cand.1) <= (bs, br) => {}
                _ => best = Some(cand),
            }
        };

        if let Some(ip) = ip_opt {
            match ip {
                IpAddr::V4(v4) => {
                    for &(cidr, action) in &self.custom_v4_cidrs {
                        if cidr.contains(v4) {
                            consider(cidr.prefix as usize + 1000, action);
                        }
                    }
                }
                IpAddr::V6(v6) => {
                    for &(cidr, action) in &self.custom_v6_cidrs {
                        if cidr.contains(v6) {
                            consider(cidr.prefix as usize + 1000, action);
                        }
                    }
                }
            }
        }

        if let Some(len) = match_owned_suffix(host, &self.custom_reject_domains) {
            consider(len, RuleAction::Reject);
        }
        if let Some(len) = match_owned_suffix(host, &self.custom_direct_domains) {
            consider(len, RuleAction::Direct);
        }
        if let Some(len) = match_owned_suffix(host, &self.custom_proxy_domains) {
            consider(len, RuleAction::Proxy);
        }

        best.map(|(_, _, a)| a)
    }

    /// Evaluates routing action for a request from `peer_ip` targeting `raw_host`.
    /// NEVER performs DNS lookups.
    pub fn decide(&self, peer_ip: IpAddr, raw_host: &str) -> RuleAction {
        let host = normalize_host(raw_host);
        if !is_valid_host_token(&host) {
            return RuleAction::Reject;
        }
        let ip_opt = host.parse::<IpAddr>().ok();

        // 1. SSRF protection: remote LAN clients must never hit phone loopback / admin UIs via proxy.
        let peer_is_loopback = match peer_ip {
            IpAddr::V4(v4) => v4.is_loopback(),
            IpAddr::V6(v6) => {
                v6.is_loopback()
                    || v6.to_ipv4_mapped().map(|v4| v4.is_loopback()).unwrap_or(false)
            }
        };
        if !peer_is_loopback && is_loopback_or_unspecified_target(&host, ip_opt) {
            return RuleAction::Reject;
        }

        // 2. User custom overrides (longest match; tie-break REJECT > DIRECT > PROXY).
        if let Some(custom) = self.match_custom(&host, ip_opt) {
            return custom;
        }

        // 3. LAN / campus / portal hard-direct (applies in BypassCn and Global).
        if let Some(ip) = ip_opt {
            if is_private_or_campus_ip(ip) {
                return RuleAction::Direct;
            }
        } else {
            if !host.contains('.') || match_domain_suffix(&host, &self.builtin_campus) {
                return RuleAction::Direct;
            }
            if let Some(ref ph) = self.portal_host {
                if host == *ph || host.ends_with(&format!(".{ph}")) {
                    return RuleAction::Direct;
                }
            }
        }

        // 4. Optional ad/tracker blocking.
        if self.block_ads && ip_opt.is_none() && match_domain_suffix(&host, &self.builtin_ads) {
            return RuleAction::Reject;
        }

        // 5. Mode branch.
        match self.mode {
            RoutingMode::Direct => RuleAction::Direct,
            RoutingMode::Global => RuleAction::Proxy,
            RoutingMode::ForeignApps => {
                if let Some(ip) = ip_opt {
                    match ip {
                        IpAddr::V4(v4) if is_foreign_app_ipv4(v4) => RuleAction::Proxy,
                        _ => RuleAction::Direct,
                    }
                } else if match_domain_suffix(&host, &self.builtin_proxy) {
                    RuleAction::Proxy
                } else {
                    // Everything outside selected foreign apps goes direct at full speed.
                    RuleAction::Direct
                }
            }
            RoutingMode::BypassCn => {
                if let Some(ip) = ip_opt {
                    match ip {
                        IpAddr::V4(v4) if is_foreign_app_ipv4(v4) => RuleAction::Proxy,
                        IpAddr::V4(v4) if is_cn_ipv4(v4) => RuleAction::Direct,
                        _ => RuleAction::Proxy,
                    }
                } else {
                    // Explicit overseas core domains win before CN suffix checks.
                    if match_domain_suffix(&host, &self.builtin_proxy) {
                        RuleAction::Proxy
                    } else if match_domain_suffix(&host, &self.builtin_direct) {
                        RuleAction::Direct
                    } else {
                        // Default fallback: keep domain intact and send to remote VPS for resolution.
                        RuleAction::Proxy
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn lan_peer() -> IpAddr {
        IpAddr::V4(Ipv4Addr::new(192, 168, 43, 55))
    }

    fn loopback_peer() -> IpAddr {
        IpAddr::V4(Ipv4Addr::LOCALHOST)
    }

    #[test]
    fn cn_ipv4_table_is_strictly_sorted_and_non_overlapping() {
        for &(s, e) in CN_IPV4_RANGES {
            assert!(s <= e, "invalid range {s:#x}..={e:#x}");
        }
        for w in CN_IPV4_RANGES.windows(2) {
            assert!(
                w[0].1 < w[1].0,
                "ranges overlap or unsorted: {:#x} >= {:#x}",
                w[0].1,
                w[1].0
            );
        }
        assert!(is_cn_ipv4(Ipv4Addr::new(223, 5, 5, 5)));
        assert!(is_cn_ipv4(Ipv4Addr::new(114, 114, 114, 114)));
        assert!(is_cn_ipv4(Ipv4Addr::new(119, 29, 29, 29)));
        assert!(!is_cn_ipv4(Ipv4Addr::new(1, 1, 1, 1)));
        assert!(!is_cn_ipv4(Ipv4Addr::new(8, 8, 8, 8)));
        assert!(!is_cn_ipv4(Ipv4Addr::new(140, 82, 112, 3)));
    }

    #[test]
    fn rules_handle_trailing_dot_fake_suffix_campus_and_ssrf() {
        let engine = RuleEngine::new(
            RoutingMode::BypassCn,
            true,
            "# comment\nDIRECT:mycorp.example\nPROXY:special.cn\nREJECT:bad.example.com\n",
            Some("portal.myuni.org"),
        );

        // Trailing dot + uppercase normalization
        assert_eq!(engine.decide(lan_peer(), "GOOGLE.COM."), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "api.github.com."), RuleAction::Proxy);
        // Fake suffix must NOT falsely match bilibili.com
        assert_eq!(engine.decide(lan_peer(), "notbilibili.com"), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "www.bilibili.com"), RuleAction::Direct);
        // Campus CGNAT 100.64.0.0/10 & edu.cn & portal host
        assert_eq!(engine.decide(lan_peer(), "100.64.1.1"), RuleAction::Direct);
        assert_eq!(engine.decide(lan_peer(), "auth.zju.edu.cn"), RuleAction::Direct);
        assert_eq!(engine.decide(lan_peer(), "portal.myuni.org"), RuleAction::Direct);
        // SSRF protection: remote LAN client blocked from phone loopback
        assert_eq!(engine.decide(lan_peer(), "127.0.0.1"), RuleAction::Reject);
        assert_eq!(engine.decide(lan_peer(), "::1"), RuleAction::Reject);
        assert_eq!(engine.decide(lan_peer(), "0.0.0.0"), RuleAction::Reject);
        assert_eq!(engine.decide(lan_peer(), "localhost"), RuleAction::Reject);
        // Loopback caller allowed to reach loopback directly
        assert_eq!(engine.decide(loopback_peer(), "127.0.0.1"), RuleAction::Direct);
        // Custom rules override built-ins (PROXY:special.cn beats *.cn)
        assert_eq!(engine.decide(lan_peer(), "special.cn"), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "sub.mycorp.example"), RuleAction::Direct);
        assert_eq!(engine.decide(lan_peer(), "bad.example.com"), RuleAction::Reject);
        // Ad blocking
        assert_eq!(engine.decide(lan_peer(), "stats.doubleclick.net"), RuleAction::Reject);
    }

    #[test]
    fn modes_global_and_direct_behave_correctly() {
        let g = RuleEngine::new(RoutingMode::Global, false, "", None);
        assert_eq!(g.decide(lan_peer(), "bilibili.com"), RuleAction::Proxy);
        assert_eq!(g.decide(lan_peer(), "100.64.0.5"), RuleAction::Direct);
        assert_eq!(g.decide(lan_peer(), "auth.edu.cn"), RuleAction::Direct);

        let d = RuleEngine::new(RoutingMode::Direct, false, "", None);
        assert_eq!(d.decide(lan_peer(), "google.com"), RuleAction::Direct);
        assert_eq!(d.decide(lan_peer(), "127.0.0.1"), RuleAction::Reject);
    }

    #[test]
    fn foreign_app_ipv4_table_sorted_and_default_mode_accurate() {
        for &(s, e) in FOREIGN_APP_IPV4_RANGES {
            assert!(s <= e, "invalid foreign range {s:#x}..={e:#x}");
        }
        for w in FOREIGN_APP_IPV4_RANGES.windows(2) {
            assert!(
                w[0].1 < w[1].0,
                "foreign ranges overlap or unsorted: {:#x} >= {:#x}",
                w[0].1,
                w[1].0
            );
        }

        let engine = RuleEngine::default();
        assert_eq!(engine.mode(), RoutingMode::ForeignApps);
        // Google & Telegram domains + TG official DC IPs + DNS IPs -> Proxy
        assert_eq!(engine.decide(lan_peer(), "youtube.com"), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "www.google.com."), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "t.me"), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "149.154.167.50"), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "91.108.56.100"), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "95.161.76.100"), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "1.1.1.1"), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "8.8.8.8"), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "github.com"), RuleAction::Proxy);
        assert_eq!(engine.decide(lan_peer(), "claude.ai"), RuleAction::Proxy);
        // Domestic & unknown sites -> Direct
        assert_eq!(engine.decide(lan_peer(), "bilibili.com"), RuleAction::Direct);
        assert_eq!(engine.decide(lan_peer(), "unknown-cn-site.net"), RuleAction::Direct);
        assert_eq!(engine.decide(lan_peer(), "100.64.1.1"), RuleAction::Direct);
        // Fake suffix must NOT falsely match t.me or google.com
        assert_eq!(engine.decide(lan_peer(), "notgoogle.com"), RuleAction::Direct);
        assert_eq!(engine.decide(lan_peer(), "not-t.me"), RuleAction::Direct);
        // SSRF still enforced
        assert_eq!(engine.decide(lan_peer(), "127.0.0.1"), RuleAction::Reject);
    }
}
