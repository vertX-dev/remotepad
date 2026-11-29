//! What the server remembers between runs: its own id and the paired phones
//! with their secrets. Lives in the user's config folder
//! (`~/.config/remotepad` on Linux, `%APPDATA%\remotepad` on Windows),
//! readable only by the user.

use anyhow::{Context, Result, bail};
use remotepad_protocol::crypto::{Id, Secret, from_hex, hex};
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Device {
    /// Hex id the phone sends when connecting.
    pub id: String,
    pub name: String,
    /// Hex 256-bit secret shared with the phone.
    pub secret: String,
    /// Unix seconds.
    pub paired_at: u64,
}

#[derive(Serialize, Deserialize)]
struct ServerFile {
    server_id: String,
}

pub struct Store {
    dir: PathBuf,
    pub server_id: Id,
    devices: Vec<Device>,
}

pub fn default_dir() -> Result<PathBuf> {
    Ok(dirs::config_dir()
        .context("couldn't find the user's config folder")?
        .join("remotepad"))
}

fn random<const N: usize>() -> Result<[u8; N]> {
    let mut b = [0u8; N];
    getrandom::fill(&mut b).map_err(|e| anyhow::anyhow!("no randomness: {e}"))?;
    Ok(b)
}

impl Store {
    /// Opens (creating if needed) the store in `dir`.
    pub fn open(dir: PathBuf) -> Result<Self> {
        create_private_dir(&dir)?;
        let server_path = dir.join("server.json");
        let server_id = match fs::read_to_string(&server_path) {
            Ok(text) => {
                let f: ServerFile = serde_json::from_str(&text)
                    .with_context(|| format!("{} is damaged", server_path.display()))?;
                from_hex(&f.server_id).with_context(|| format!("bad server_id in {}", server_path.display()))?
            }
            Err(_) => {
                let id = random::<16>()?;
                write_private(&server_path, &serde_json::to_string_pretty(&ServerFile { server_id: hex(&id) })?)?;
                id
            }
        };
        let devices = read_devices(&dir)?;
        Ok(Store { dir, server_id, devices })
    }

    /// Picks up changes made by another process (e.g. `remotepad-server unpair`
    /// while the server runs).
    fn reload(&mut self) -> Result<()> {
        self.devices = read_devices(&self.dir)?;
        Ok(())
    }

    pub fn dir(&self) -> &Path {
        &self.dir
    }

    pub fn devices(&mut self) -> &[Device] {
        if let Err(e) = self.reload() {
            log::warn!("{e:#}");
        }
        &self.devices
    }

    /// The name and secret of a paired device.
    pub fn find(&mut self, id: &Id) -> Option<(String, Secret)> {
        if let Err(e) = self.reload() {
            log::warn!("{e:#}");
            return None;
        }
        let id_hex = hex(id);
        self.devices
            .iter()
            .find(|d| d.id == id_hex)
            .and_then(|d| Some((d.name.clone(), from_hex(&d.secret)?)))
    }

    /// Pairs a new device: makes up its id and secret and saves them.
    pub fn add(&mut self, name: &str) -> Result<(Id, Secret)> {
        self.reload()?;
        let id = random::<16>()?;
        let secret = random::<32>()?;
        let paired_at = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
        self.devices.push(Device {
            id: hex(&id),
            name: if name.trim().is_empty() { "Phone".into() } else { name.trim().into() },
            secret: hex(&secret),
            paired_at,
        });
        self.save()?;
        Ok((id, secret))
    }

    /// Forgets devices whose id starts with `query` (at least 4 hex digits)
    /// or whose name is exactly `query`. Returns what was removed.
    pub fn remove(&mut self, query: &str) -> Result<Vec<Device>> {
        self.reload()?;
        let q = query.trim();
        let by_id = q.len() >= 4 && q.chars().all(|c| c.is_ascii_hexdigit());
        let (gone, kept): (Vec<_>, Vec<_>) = self.devices.drain(..).partition(|d| {
            (by_id && d.id.starts_with(&q.to_ascii_lowercase())) || d.name == q
        });
        self.devices = kept;
        if gone.len() > 1 && !by_id {
            // Several phones with the same name: don't guess.
            self.devices.extend(gone);
            bail!("several phones are called \"{q}\"; use the id instead (see `remotepad-server devices`)");
        }
        if !gone.is_empty() {
            self.save()?;
        }
        Ok(gone)
    }

    fn save(&self) -> Result<()> {
        write_private(&self.dir.join("devices.json"), &serde_json::to_string_pretty(&self.devices)?)
    }
}

fn read_devices(dir: &Path) -> Result<Vec<Device>> {
    let path = dir.join("devices.json");
    match fs::read_to_string(&path) {
        Ok(text) => serde_json::from_str(&text).with_context(|| format!("{} is damaged", path.display())),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(Vec::new()),
        Err(e) => Err(e).with_context(|| format!("couldn't read {}", path.display())),
    }
}

fn create_private_dir(dir: &Path) -> Result<()> {
    fs::create_dir_all(dir).with_context(|| format!("couldn't create {}", dir.display()))?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(dir, fs::Permissions::from_mode(0o700))?;
    }
    Ok(())
}

/// Writes atomically (temp file + rename), readable only by the user.
fn write_private(path: &Path, contents: &str) -> Result<()> {
    let tmp = path.with_extension("tmp");
    {
        #[cfg(unix)]
        let mut f = {
            use std::os::unix::fs::OpenOptionsExt;
            fs::OpenOptions::new().write(true).create(true).truncate(true).mode(0o600).open(&tmp)
        }
        .with_context(|| format!("couldn't write {}", tmp.display()))?;
        #[cfg(not(unix))]
        let mut f = fs::File::create(&tmp).with_context(|| format!("couldn't write {}", tmp.display()))?;
        use std::io::Write;
        f.write_all(contents.as_bytes())?;
        f.sync_all()?;
    }
    fs::rename(&tmp, path).with_context(|| format!("couldn't replace {}", path.display()))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("remotepad-store-test-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&d);
        d
    }

    #[test]
    fn keeps_its_id_and_devices_across_restarts() {
        let dir = temp_dir("persist");
        let mut s = Store::open(dir.clone()).unwrap();
        let (id, secret) = s.add("Pixel").unwrap();
        let mut s2 = Store::open(dir.clone()).unwrap();
        assert_eq!(s2.server_id, s.server_id);
        assert_eq!(s2.find(&id), Some(("Pixel".into(), secret)));
        assert_eq!(s2.find(&[0; 16]), None);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = fs::metadata(dir.join("devices.json")).unwrap().permissions().mode() & 0o777;
            assert_eq!(mode, 0o600);
        }
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn removes_by_id_prefix_or_unique_name() {
        let dir = temp_dir("remove");
        let mut s = Store::open(dir.clone()).unwrap();
        let (a, _) = s.add("A35").unwrap();
        s.add("Tablet").unwrap();
        s.add("Tablet").unwrap();
        assert_eq!(s.remove(&hex(&a)[..6]).unwrap().len(), 1);
        assert!(s.remove("Tablet").is_err()); // ambiguous
        assert_eq!(s.devices().len(), 2);
        // Another process removing a device is seen by this one.
        let mut other = Store::open(dir.clone()).unwrap();
        let id = other.devices()[0].id.clone();
        other.remove(&id).unwrap();
        assert_eq!(s.devices().len(), 1);
        assert_eq!(s.remove("nobody").unwrap().len(), 0);
        fs::remove_dir_all(dir).unwrap();
    }
}
