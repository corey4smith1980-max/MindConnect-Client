//! Permanent MindCore-Desk server bake for the desktop client.
//!
//! Mirrors the Android agent: the public ID / relay / API endpoints are compiled in,
//! a LAN host can still replace them, and the public host flips between the IP and
//! `mindcore.network` after repeated connection failures. In the managed agent build
//! (`MINDCORE_AGENT_BUILD=1`) the endpoints are locked and cannot be edited.

use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};

use hbb_common::config::{self, keys, Config};

pub const PRODUCT_NAME: &str = "MindCore-Desk";
pub const ORG_ID: &str = "com.mindcore";
pub const BUNDLE_ID: &str = "com.mindcore.desk";
/// Per-subscriber custom builds bake their own endpoints at compile time
/// (MINDCORE_BAKE_HOST / MINDCORE_BAKE_KEY / MINDCORE_BAKE_API_URL / MINDCORE_BAKE_FALLBACK_HOST).
/// Empty or unset keeps the MindCore defaults below.
const fn baked(v: Option<&'static str>, default: &'static str) -> &'static str {
    match v {
        Some(s) if !s.is_empty() => s,
        _ => default,
    }
}
pub const PUBLIC_HOST: &str = baked(option_env!("MINDCORE_BAKE_HOST"), "104.207.90.103");
pub const FALLBACK_HOST: &str = baked(option_env!("MINDCORE_BAKE_FALLBACK_HOST"), "mindcore.network");
pub const ID_PORT: i32 = 21116;
pub const RELAY_PORT: i32 = 21117;
pub const API_PORT: i32 = 21121;
/// Same public key the Android agent bakes (`id_ed25519.pub`).
pub const SERVER_KEY: &str = baked(option_env!("MINDCORE_BAKE_KEY"), "ddU+/IrwdxX+Y/CGwJK7Ap3/lGNvYrLMTXcizekHlWo=");
/// Full API URL override for custom builds; empty means http://<host>:API_PORT.
pub const API_URL_OVERRIDE: &str = baked(option_env!("MINDCORE_BAKE_API_URL"), "");

fn api_url(host: &str) -> String {
    if API_URL_OVERRIDE.is_empty() {
        format!("http://{host}:{API_PORT}")
    } else {
        API_URL_OVERRIDE.to_owned()
    }
}
pub const CDAP_URL: &str = "wss://mindcore.network/cdap";
pub const SOURCE_REPO_URL: &str = "https://github.com/corey4smith1980-max/MindConnect-Client";
pub const MAC_LAUNCHD_DAEMON_PLIST: &str = "/Library/LaunchDaemons/com.mindcore.desk.service.plist";
pub const MAC_LAUNCHD_AGENT_PLIST: &str = "/Library/LaunchAgents/com.mindcore.desk.server.plist";
pub const MAC_LAUNCHD_DAEMON_LABEL: &str = "com.mindcore.desk.service";
pub const MAC_LAUNCHD_AGENT_LABEL: &str = "com.mindcore.desk.server";

const FAILURES_BEFORE_HOST_SWITCH: u32 = 2;

/// Set at compile time (`MINDCORE_AGENT_BUILD=1`) for the managed Windows/desktop agent:
/// incoming-only support window, server settings locked to the MindCore server, and
/// unattended (password, no click-to-accept) access for machines the org administers.
const AGENT_BUILD: Option<&str> = option_env!("MINDCORE_AGENT_BUILD");

pub fn is_agent_build() -> bool {
    matches!(AGENT_BUILD.map(str::trim), Some("1" | "true" | "yes" | "Y"))
}

static USING_FALLBACK: AtomicBool = AtomicBool::new(false);
static FAILURE_STREAK: AtomicU32 = AtomicU32::new(0);

/// Display name, macOS org id, and public server defaults.
/// A later custom-client config can still override the display name and endpoints.
pub fn install_identity() {
    #[cfg(any(target_os = "windows", target_os = "linux", target_os = "macos"))]
    {
        {
            let mut name = config::APP_NAME.write().unwrap();
            if matches!(name.as_str(), "" | "RustDesk" | "BetterDesk Client") {
                *name = PRODUCT_NAME.to_owned();
            }
        }
        #[cfg(target_os = "macos")]
        {
            *config::ORG.write().unwrap() = ORG_ID.to_owned();
        }
        apply_agent_profile();
        apply_public_server_defaults();
    }
}

/// Managed-agent profile. Everything stays visible to the person at the machine:
/// tray icon, Start-menu entry, uninstaller and the connection window during a session.
#[allow(dead_code)]
fn apply_agent_profile() {
    if !is_agent_build() {
        return;
    }
    {
        let mut hard = config::HARD_SETTINGS.write().unwrap();
        hard.insert("conn-type".to_owned(), "incoming".to_owned());
        hard.insert("mindcore-agent".to_owned(), "Y".to_owned());
    }
    {
        let mut builtin = config::BUILTIN_SETTINGS.write().unwrap();
        for k in [
            "hide-server-settings",
            "hide-network-settings",
            "hide-proxy-settings",
            "hide-websocket-settings",
            "hide-security-settings",
            "hide-stop-service",
            "hide-powered-by-me",
            "allow-logon-screen-password",
            "allow-command-line-settings-when-settings-disabled",
            "disable-change-id",
            "mindcore-agent",
            "hide-remote-printer-settings",
        ] {
            builtin.insert(k.to_owned(), "Y".to_owned());
        }
    }
    {
        let mut overwrite = config::OVERWRITE_SETTINGS.write().unwrap();
        // Password-based unattended access: no click-to-accept prompt.
        overwrite.insert("approve-mode".to_owned(), "password".to_owned());
        // Org password only (set at deploy with --password); no one-time password.
        overwrite.insert(
            "verification-method".to_owned(),
            "use-permanent-password".to_owned(),
        );
        overwrite.insert("enable-remote-printer".to_owned(), "N".to_owned());
        for k in [
            "enable-keyboard",
            "enable-clipboard",
            "enable-file-transfer",
            "enable-audio",
            "enable-tunnel",
            "enable-remote-restart",
            "enable-block-input",
            "enable-privacy-mode",
            "enable-terminal",
            "allow-remote-config-modification",
        ] {
            overwrite.insert(k.to_owned(), "Y".to_owned());
        }
        overwrite.insert("enable-check-update".to_owned(), "N".to_owned());
        overwrite.insert("allow-auto-update".to_owned(), "N".to_owned());
    }
}

/// MindCore-Desk 1.5.2: web-assigned permanent password (developer credit: Ouwatobi (IAM)).
///
/// The admin web app generates and stores one strong password per device. The agent
/// fetches it over HTTPS, authenticating with an ed25519 signature made by this device's
/// own key (the public half is what the device registered with the ID server), and
/// applies it as the permanent password. Nothing is set or shown on the PC. Polls every
/// 30 s so a Regenerate in the web app reaches the agent quickly.
#[cfg(not(any(target_os = "android", target_os = "ios")))]
pub fn start_assigned_password_sync() {
    if !is_agent_build() {
        return;
    }
    static STARTED: AtomicBool = AtomicBool::new(false);
    if STARTED.swap(true, Ordering::SeqCst) {
        return;
    }
    std::thread::spawn(|| {
        let mut applied_version = String::new();
        std::thread::sleep(std::time::Duration::from_secs(5));
        loop {
            match fetch_assigned_password() {
                Ok((password, version)) => {
                    if !password.is_empty()
                        && (applied_version.is_empty() || version != applied_version)
                    {
                        if Config::set_permanent_password(&password) {
                            hbb_common::log::info!(
                                "MindCore-Desk: applied web-assigned device password ({})",
                                version
                            );
                            applied_version = version;
                        } else {
                            hbb_common::log::warn!(
                                "MindCore-Desk: web-assigned device password was not applied"
                            );
                        }
                    }
                }
                Err(err) => {
                    hbb_common::log::debug!("MindCore-Desk: assigned password fetch failed: {}", err);
                }
            }
            std::thread::sleep(std::time::Duration::from_secs(30));
        }
    });
}

#[cfg(not(any(target_os = "android", target_os = "ios")))]
fn fetch_assigned_password() -> hbb_common::ResultType<(String, String)> {
    use hbb_common::sodiumoxide::crypto::sign;
    let id = Config::get_id();
    if id.is_empty() {
        hbb_common::bail!("no device id yet");
    }
    let (sk, _pk) = Config::get_key_pair();
    let sk = match sign::SecretKey::from_slice(&sk) {
        Some(sk) => sk,
        None => hbb_common::bail!("device key not ready"),
    };
    let ts = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)?
        .as_secs();
    let msg = format!("mindcore-assigned-pw:v1:{}:{}", id, ts);
    let signed = sign::sign(msg.as_bytes(), &sk);
    if signed.len() < 64 {
        hbb_common::bail!("sign failed");
    }
    let sig = crate::common::encode64(&signed[..64])
        .replace('+', "-")
        .replace('/', "_")
        .replace('=', "");
    let url = format!(
        "https://{}/api/agent/mindcore/assigned-password?id={}&ts={}&sig={}",
        FALLBACK_HOST, id, ts, sig
    );
    let client = crate::hbbs_http::create_http_client_with_url(&url);
    let resp = client
        .get(&url)
        .timeout(std::time::Duration::from_secs(15))
        .send()?;
    let status = resp.status();
    let body = resp.text()?;
    if !status.is_success() {
        hbb_common::bail!("HTTP {}", status);
    }
    let v: serde_json::Value = serde_json::from_str(&body)?;
    let password = v
        .get("password")
        .and_then(|x| x.as_str())
        .unwrap_or_default()
        .to_owned();
    let version = v
        .get("version")
        .and_then(|x| x.as_str())
        .unwrap_or_default()
        .to_owned();
    Ok((password, version))
}

pub fn note_public_connect_failure() {
    if !public_profile_active() {
        return;
    }
    let streak = FAILURE_STREAK.fetch_add(1, Ordering::Relaxed) + 1;
    if streak < FAILURES_BEFORE_HOST_SWITCH {
        return;
    }
    FAILURE_STREAK.store(0, Ordering::Relaxed);
    let next = !USING_FALLBACK.load(Ordering::Relaxed);
    USING_FALLBACK.store(next, Ordering::Relaxed);
    apply_public_server_defaults();
    hbb_common::log::info!(
        "MindCore-Desk public server switched to {}",
        if next { FALLBACK_HOST } else { PUBLIC_HOST }
    );
}

pub fn note_public_connect_success() {
    if public_profile_active() {
        FAILURE_STREAK.store(0, Ordering::Relaxed);
    }
}

fn public_host() -> &'static str {
    if USING_FALLBACK.load(Ordering::Relaxed) {
        FALLBACK_HOST
    } else {
        PUBLIC_HOST
    }
}

fn apply_public_server_defaults() {
    let host = public_host();
    let mut defaults = config::DEFAULT_SETTINGS.write().unwrap();
    defaults.insert(
        keys::OPTION_CUSTOM_RENDEZVOUS_SERVER.to_owned(),
        host.to_owned(),
    );
    defaults.insert(
        keys::OPTION_RELAY_SERVER.to_owned(),
        format!("{host}:{RELAY_PORT}"),
    );
    defaults.insert(
        keys::OPTION_API_SERVER.to_owned(),
        api_url(host),
    );
    defaults.insert(keys::OPTION_KEY.to_owned(), SERVER_KEY.to_owned());
    drop(defaults);
    if is_agent_build() {
        // Locked: user edits to these keys are ignored while an overwrite value exists.
        let mut overwrite = config::OVERWRITE_SETTINGS.write().unwrap();
        overwrite.insert(
            keys::OPTION_CUSTOM_RENDEZVOUS_SERVER.to_owned(),
            host.to_owned(),
        );
        overwrite.insert(
            keys::OPTION_RELAY_SERVER.to_owned(),
            format!("{host}:{RELAY_PORT}"),
        );
        overwrite.insert(
            keys::OPTION_API_SERVER.to_owned(),
            api_url(host),
        );
        overwrite.insert(keys::OPTION_KEY.to_owned(), SERVER_KEY.to_owned());
    }
}

fn public_profile_active() -> bool {
    is_public_endpoint(&Config::get_option(keys::OPTION_CUSTOM_RENDEZVOUS_SERVER))
}

fn is_public_endpoint(value: &str) -> bool {
    let host = value.trim();
    if host.is_empty() {
        return false;
    }
    let host = host
        .trim_start_matches("http://")
        .trim_start_matches("https://");
    let host = host.split('/').next().unwrap_or(host);
    let host = if let Some(rest) = host.strip_prefix('[') {
        rest.split(']').next().unwrap_or(rest)
    } else {
        host.split(':').next().unwrap_or(host)
    };
    host.eq_ignore_ascii_case(PUBLIC_HOST) || host.eq_ignore_ascii_case(FALLBACK_HOST)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn public_endpoint_recognizes_baked_hosts() {
        assert!(is_public_endpoint(PUBLIC_HOST));
        assert!(is_public_endpoint("104.207.90.103:21116"));
        assert!(is_public_endpoint("http://mindcore.network:21121"));
        assert!(!is_public_endpoint("192.168.1.10"));
        assert!(!is_public_endpoint(""));
    }

    #[cfg(any(target_os = "windows", target_os = "linux", target_os = "macos"))]
    #[test]
    fn two_failures_switch_the_public_host() {
        USING_FALLBACK.store(false, Ordering::Relaxed);
        FAILURE_STREAK.store(0, Ordering::Relaxed);
        install_identity();
        assert_eq!(
            Config::get_option(keys::OPTION_CUSTOM_RENDEZVOUS_SERVER),
            PUBLIC_HOST
        );
        assert_eq!(
            Config::get_option(keys::OPTION_API_SERVER),
            format!("http://{PUBLIC_HOST}:{API_PORT}")
        );
        note_public_connect_failure();
        assert_eq!(
            Config::get_option(keys::OPTION_CUSTOM_RENDEZVOUS_SERVER),
            PUBLIC_HOST
        );
        note_public_connect_failure();
        assert_eq!(
            Config::get_option(keys::OPTION_CUSTOM_RENDEZVOUS_SERVER),
            FALLBACK_HOST
        );
        assert_eq!(
            Config::get_option(keys::OPTION_RELAY_SERVER),
            format!("{FALLBACK_HOST}:{RELAY_PORT}")
        );
        note_public_connect_success();
        Config::set_option(
            keys::OPTION_CUSTOM_RENDEZVOUS_SERVER.to_owned(),
            "192.168.1.20".to_owned(),
        );
        note_public_connect_failure();
        note_public_connect_failure();
        assert_eq!(
            Config::get_option(keys::OPTION_CUSTOM_RENDEZVOUS_SERVER),
            "192.168.1.20"
        );
        Config::set_option(keys::OPTION_CUSTOM_RENDEZVOUS_SERVER.to_owned(), "".to_owned());
        USING_FALLBACK.store(false, Ordering::Relaxed);
        apply_public_server_defaults();
    }
}
