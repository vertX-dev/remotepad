//! Starting the server when the user logs in.
//! Linux: an XDG autostart entry (KDE, GNOME and most desktops read it).
//! Windows: the per-user "Run" registry key.

use anyhow::{Context, Result};

/// Arguments the autostarted server gets: no console window on Windows.
const ARGS: &str = "--background";

#[cfg(target_os = "linux")]
mod imp {
    use super::*;
    use std::path::PathBuf;

    fn entry_path() -> Result<PathBuf> {
        Ok(dirs::config_dir()
            .context("couldn't find the user's config folder")?
            .join("autostart")
            .join("remotepad-server.desktop"))
    }

    pub fn is_enabled() -> bool {
        entry_path().map(|p| p.exists()).unwrap_or(false)
    }

    pub fn set(enabled: bool) -> Result<()> {
        let path = entry_path()?;
        if !enabled {
            if path.exists() {
                std::fs::remove_file(&path).with_context(|| format!("couldn't remove {}", path.display()))?;
            }
            return Ok(());
        }
        let exe = std::env::current_exe().context("couldn't find this program's path")?;
        let entry = format!(
            "[Desktop Entry]\nType=Application\nName=RemotePad server\n\
             Comment=Control this PC from your phone\nExec=\"{}\" {ARGS}\n\
             Icon=input-touchpad\nTerminal=false\nX-GNOME-Autostart-enabled=true\n",
            exe.display()
        );
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        std::fs::write(&path, entry).with_context(|| format!("couldn't write {}", path.display()))
    }
}

#[cfg(windows)]
mod imp {
    use super::*;
    use windows_sys::Win32::System::Registry::{
        HKEY_CURRENT_USER, REG_SZ, RRF_RT_REG_SZ, RegDeleteKeyValueW, RegGetValueW, RegSetKeyValueW,
    };

    const RUN_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
    const VALUE: &str = "RemotePad";

    fn wide(s: &str) -> Vec<u16> {
        s.encode_utf16().chain(std::iter::once(0)).collect()
    }

    pub fn is_enabled() -> bool {
        let (key, value) = (wide(RUN_KEY), wide(VALUE));
        let mut size = 0u32;
        let status = unsafe {
            RegGetValueW(
                HKEY_CURRENT_USER,
                key.as_ptr(),
                value.as_ptr(),
                RRF_RT_REG_SZ,
                std::ptr::null_mut(),
                std::ptr::null_mut(),
                &mut size,
            )
        };
        status == 0
    }

    pub fn set(enabled: bool) -> Result<()> {
        let (key, value) = (wide(RUN_KEY), wide(VALUE));
        let status = if enabled {
            let exe = std::env::current_exe().context("couldn't find this program's path")?;
            let command = wide(&format!("\"{}\" {ARGS}", exe.display()));
            unsafe {
                RegSetKeyValueW(
                    HKEY_CURRENT_USER,
                    key.as_ptr(),
                    value.as_ptr(),
                    REG_SZ,
                    command.as_ptr().cast(),
                    (command.len() * 2) as u32,
                )
            }
        } else {
            let s = unsafe { RegDeleteKeyValueW(HKEY_CURRENT_USER, key.as_ptr(), value.as_ptr()) };
            if s == 2 { 0 } else { s } // ERROR_FILE_NOT_FOUND: already off
        };
        if status != 0 {
            anyhow::bail!("registry error {status}");
        }
        Ok(())
    }
}

#[cfg(not(any(target_os = "linux", windows)))]
mod imp {
    use super::*;
    pub fn is_enabled() -> bool {
        false
    }
    pub fn set(_enabled: bool) -> Result<()> {
        anyhow::bail!("start at login isn't supported on this OS yet")
    }
}

pub use imp::{is_enabled, set};
