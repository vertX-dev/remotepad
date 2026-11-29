//! Pairing new phones: a short-lived one-time code, shown as a QR code (in the
//! terminal and as a web page) that the phone scans.

use anyhow::{Context, Result};
use qrcode::QrCode;
use qrcode::render::{svg, unicode};
use remotepad_protocol::crypto::{Id, format_pairing_code, hex, pairing_code_from_random};
use std::net::{IpAddr, Ipv4Addr};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

/// How long a pairing code works.
pub const PAIRING_TIME: Duration = Duration::from_secs(5 * 60);
/// Wrong attempts allowed before the code is thrown away.
pub const MAX_FAILURES: u32 = 5;

pub struct PairingWindow {
    /// Canonical 16-character code (no dashes).
    pub code: String,
    pub expires: Instant,
    pub failures: u32,
}

impl PairingWindow {
    pub fn new() -> Result<Self> {
        let mut bytes = [0u8; 10];
        getrandom::fill(&mut bytes).map_err(|e| anyhow::anyhow!("no randomness: {e}"))?;
        Ok(PairingWindow {
            code: pairing_code_from_random(bytes),
            expires: Instant::now() + PAIRING_TIME,
            failures: 0,
        })
    }

    pub fn is_open(&self) -> bool {
        Instant::now() < self.expires && self.failures < MAX_FAILURES
    }
}

/// The PC's LAN addresses, for the phone to try.
pub fn lan_addresses() -> Vec<Ipv4Addr> {
    let mut addrs: Vec<Ipv4Addr> = if_addrs::get_if_addrs()
        .unwrap_or_default()
        .into_iter()
        .filter(|i| !i.is_loopback() && !i.is_link_local())
        .filter_map(|i| match i.ip() {
            IpAddr::V4(v4) => Some(v4),
            IpAddr::V6(_) => None,
        })
        .collect();
    addrs.sort();
    addrs.dedup();
    addrs
}

/// What the QR code holds:
/// `remotepad://pair?v=4&c=CODE&s=SERVERID&p=PORT&h=IP1,IP2&n=NAME`
pub fn pairing_uri(code: &str, server_id: &Id, port: u16, name: &str, hosts: &[Ipv4Addr]) -> String {
    let hosts: Vec<String> = hosts.iter().map(|h| h.to_string()).collect();
    format!(
        "remotepad://pair?v={}&c={}&s={}&p={}&h={}&n={}",
        remotepad_protocol::PROTOCOL_VERSION,
        code,
        hex(server_id),
        port,
        hosts.join(","),
        percent_encode(name),
    )
}

fn percent_encode(s: &str) -> String {
    s.bytes()
        .map(|b| match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => (b as char).to_string(),
            _ => format!("%{b:02X}"),
        })
        .collect()
}

/// The QR code drawn with Unicode half blocks for a dark terminal: light
/// modules (and the border) are drawn as blocks, dark ones left empty, so
/// it comes out dark-on-light like a printed code. Inverted codes confuse
/// many phone scanners.
pub fn terminal_qr(uri: &str) -> Result<String> {
    let code = QrCode::new(uri).context("pairing link too long for a QR code")?;
    Ok(code
        .render::<unicode::Dense1x2>()
        .dark_color(unicode::Dense1x2::Light)
        .light_color(unicode::Dense1x2::Dark)
        .quiet_zone(true)
        .build())
}

/// Writes a small web page with the QR code and returns its path.
pub fn write_page(dir: &Path, uri: &str, code: &str, server_name: &str, hosts: &[Ipv4Addr], port: u16) -> Result<PathBuf> {
    let svg = QrCode::new(uri)
        .context("pairing link too long for a QR code")?
        .render::<svg::Color>()
        .min_dimensions(300, 300)
        .dark_color(svg::Color("#000000"))
        .light_color(svg::Color("#ffffff"))
        .build();
    let hosts: Vec<String> = hosts.iter().map(|h| format!("{h}:{port}")).collect();
    let html = format!(
        r#"<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Pair a phone · RemotePad</title>
<style>
  body {{ font-family: system-ui, sans-serif; background: #111418; color: #e8eaed; display: grid; place-items: center; min-height: 100vh; margin: 0; }}
  main {{ text-align: center; padding: 24px; }}
  .qr {{ background: #fff; padding: 16px; border-radius: 16px; display: inline-block; }}
  code {{ font-size: 1.6em; letter-spacing: .08em; background: #22262c; padding: 6px 12px; border-radius: 8px; }}
  p {{ color: #b0b6bd; max-width: 34em; margin: 14px auto; line-height: 1.5; }}
</style></head>
<body><main>
  <h1>Pair a phone with “{name}”</h1>
  <p>In the RemotePad app, tap <b>Pair new PC → Scan QR code</b> and point the camera here.</p>
  <div class="qr">{svg}</div>
  <p>No camera? Choose <b>Enter code</b> and type:</p>
  <p><code>{code}</code></p>
  <p>Address: {hosts}</p>
  <p>The code works once, for 5 minutes. Close this page when you're done.</p>
</main></body></html>
"#,
        name = html_escape(server_name),
        svg = svg,
        code = format_pairing_code(code),
        hosts = html_escape(&hosts.join(" or ")),
    );
    let path = dir.join("pair.html");
    std::fs::write(&path, html).with_context(|| format!("couldn't write {}", path.display()))?;
    Ok(path)
}

fn html_escape(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn uri_and_qr() {
        let uri = pairing_uri(
            "ABCDEFGHJKLMNPQR",
            &[0xAB; 16],
            47800,
            "my pc&co",
            &[Ipv4Addr::new(192, 168, 0, 5), Ipv4Addr::new(10, 0, 0, 2)],
        );
        assert_eq!(
            uri,
            "remotepad://pair?v=5&c=ABCDEFGHJKLMNPQR&s=abababababababababababababababab&p=47800\
             &h=192.168.0.5,10.0.0.2&n=my%20pc%26co"
        );
        let qr = terminal_qr(&uri).unwrap();
        assert!(qr.lines().count() > 10);
    }

    #[test]
    fn window_expires_after_too_many_failures() {
        let mut w = PairingWindow::new().unwrap();
        assert!(w.is_open());
        assert_eq!(w.code.len(), 16);
        w.failures = MAX_FAILURES;
        assert!(!w.is_open());
    }
}
