//! Permanent MindCore-Desk server bake for the desktop client.
//!
//! Mirrors the Android agent: the public ID / relay / API endpoints are compiled in,
//! a LAN host can still replace them, and the public host flips between the IP and
//! `mindcore.network` after repeated connection failures.

use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};

use hbb_common::config::{self, keys, Config};

pub const PRODUCT_NAME: &str = "MindCore-Desk";
pub const ORG_ID: &str = "com.mindcore";
pub const BUNDLE_ID: &str = "com.mindcore.desk";
pub const PUBLIC_HOST: &str = "104.207.90.103";
pub const FALLBACK_HOST: &str = "mindcore.network";
pub const ID_PORT: i32 = 21116;
pub const RELAY_PORT: i32 = 21117;
pub const API_PORT: i32 = 21121;
/// Same public key the Android agent bakes (`id_ed25519.pub`).
pub const SERVER_KEY: &str = "ddU+/IrwdxX+Y/CGwJK7Ap3/lGNvYrLMTXcizekHlWo=";
pub const CDAP_URL: &str = "wss://mindcore.network/cdap";
pub const SOURCE_REPO_URL: &str = "https://github.com/corey4smith1980-max/MindConnect-Client";
pub const MAC_LAUNCHD_DAEMON_PLIST: &str = "/Library/LaunchDaemons/com.mindcore.desk.service.plist";
pub const MAC_LAUNCHD_AGENT_PLIST: &str = "/Library/LaunchAgents/com.mindcore.desk.server.plist";
pub const MAC_LAUNCHD_DAEMON_LABEL: &str = "com.mindcore.desk.service";
pub const MAC_LAUNCHD_AGENT_LABEL: &str = "com.mindcore.desk.server";

const FAILURES_BEFORE_HOST_SWITCH: u32 = 2;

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
        apply_public_server_defaults();
    }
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
        format!("http://{host}:{API_PORT}"),
    );
    defaults.insert(keys::OPTION_KEY.to_owned(), SERVER_KEY.to_owned());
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
