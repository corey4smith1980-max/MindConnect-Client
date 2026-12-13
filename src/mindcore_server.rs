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
            "enable-camera",
            "allow-remote-config-modification",
        ] {
            overwrite.insert(k.to_owned(), "Y".to_owned());
        }
        overwrite.insert("enable-check-update".to_owned(), "N".to_owned());
        overwrite.insert("allow-auto-update".to_owned(), "N".to_owned());
    }
}

/// MindCore-Desk 1.5.2: web-assigned permanent password (developer credit: Oluwatobi (IAM)).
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
    // 1.5.3: web-console jobs (software list/install/uninstall, location).
    start_agent_jobs();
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
        format!("http://{host}:{API_PORT}"),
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
            format!("http://{host}:{API_PORT}"),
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


// ───────────────────────────────────────────────────────────────────────────
// MindCore-Desk 1.5.3: web-console jobs for the managed Windows agent
// (installed software list, silent install/uninstall, Windows location).
// Polls https://mindcore.network/api/agent/mindcore/jobs with an ed25519
// signature made by this device's key (purpose "mindcore-agent-jobs:v1"),
// runs each job on its own thread and reports the result. Developer credit:
// Oluwatobi (IAM).
// ───────────────────────────────────────────────────────────────────────────

#[cfg(not(any(target_os = "android", target_os = "ios")))]
fn mc_signed_query(purpose: &str) -> hbb_common::ResultType<String> {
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
    let msg = format!("{}:{}:{}", purpose, id, ts);
    let signed = sign::sign(msg.as_bytes(), &sk);
    if signed.len() < 64 {
        hbb_common::bail!("sign failed");
    }
    let sig = crate::common::encode64(&signed[..64])
        .replace('+', "-")
        .replace('/', "_")
        .replace('=', "");
    Ok(format!("id={}&ts={}&sig={}", id, ts, sig))
}

#[cfg(not(any(target_os = "android", target_os = "ios")))]
const MC_JOBS_PURPOSE: &str = "mindcore-agent-jobs:v1";

#[cfg(not(any(target_os = "android", target_os = "ios")))]
pub fn start_agent_jobs() {
    if !is_agent_build() {
        return;
    }
    static STARTED: AtomicBool = AtomicBool::new(false);
    if STARTED.swap(true, Ordering::SeqCst) {
        return;
    }
    std::thread::spawn(|| {
        std::thread::sleep(std::time::Duration::from_secs(8));
        loop {
            match fetch_agent_jobs() {
                Ok(jobs) => {
                    for job in jobs {
                        let id = job
                            .get("id")
                            .and_then(|x| x.as_str())
                            .unwrap_or_default()
                            .to_owned();
                        let kind = job
                            .get("type")
                            .and_then(|x| x.as_str())
                            .unwrap_or_default()
                            .to_owned();
                        let args = job
                            .get("args")
                            .cloned()
                            .unwrap_or_else(|| serde_json::json!({}));
                        if id.is_empty() || kind.is_empty() {
                            continue;
                        }
                        std::thread::spawn(move || {
                            hbb_common::log::info!("MindCore-Desk: running web console job {} ({})", id, kind);
                            let result = run_agent_job(&kind, &args);
                            let ok = result.get("ok").and_then(|x| x.as_bool()).unwrap_or(false);
                            for attempt in 0..3 {
                                match post_agent_job_result(&id, ok, &result) {
                                    Ok(()) => break,
                                    Err(err) => {
                                        hbb_common::log::warn!(
                                            "MindCore-Desk: job result upload failed ({}): {}",
                                            attempt + 1,
                                            err
                                        );
                                        std::thread::sleep(std::time::Duration::from_secs(10));
                                    }
                                }
                            }
                        });
                    }
                }
                Err(err) => {
                    hbb_common::log::debug!("MindCore-Desk: job poll failed: {}", err);
                }
            }
            std::thread::sleep(std::time::Duration::from_secs(15));
        }
    });
}

#[cfg(not(any(target_os = "android", target_os = "ios")))]
fn fetch_agent_jobs() -> hbb_common::ResultType<Vec<serde_json::Value>> {
    let url = format!(
        "https://{}/api/agent/mindcore/jobs?{}",
        FALLBACK_HOST,
        mc_signed_query(MC_JOBS_PURPOSE)?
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
    Ok(v.get("jobs")
        .and_then(|x| x.as_array())
        .cloned()
        .unwrap_or_default())
}

#[cfg(not(any(target_os = "android", target_os = "ios")))]
fn post_agent_job_result(
    job_id: &str,
    ok: bool,
    result: &serde_json::Value,
) -> hbb_common::ResultType<()> {
    let url = format!(
        "https://{}/api/bd/mindcore-jobs/result?{}",
        FALLBACK_HOST,
        mc_signed_query(MC_JOBS_PURPOSE)?
    );
    let body = serde_json::json!({ "job_id": job_id, "ok": ok, "result": result }).to_string();
    let client = crate::hbbs_http::create_http_client_with_url(&url);
    let resp = client
        .post(&url)
        .header("Content-Type", "application/json")
        .body(body)
        .timeout(std::time::Duration::from_secs(30))
        .send()?;
    if !resp.status().is_success() {
        hbb_common::bail!("HTTP {}", resp.status());
    }
    Ok(())
}

#[cfg(not(any(target_os = "android", target_os = "ios")))]
fn run_agent_job(kind: &str, args: &serde_json::Value) -> serde_json::Value {
    #[cfg(windows)]
    {
        let (script, timeout_secs) = match kind {
            "software.list" => (PS_SOFTWARE_LIST, 180u64),
            "software.install" => (PS_SOFTWARE_INSTALL, 3600u64),
            "software.uninstall" => (PS_SOFTWARE_UNINSTALL, 1800u64),
            "location.get" => (PS_LOCATION, 90u64),
            _ => {
                return serde_json::json!({"ok": false, "error": "This agent does not support that task."})
            }
        };
        return run_powershell_json(script, &args.to_string(), timeout_secs);
    }
    #[cfg(not(windows))]
    {
        let _ = (kind, args);
        serde_json::json!({"ok": false, "error": "Software and location tasks are available on Windows only."})
    }
}

#[cfg(windows)]
fn run_powershell_json(script: &str, args_json: &str, timeout_secs: u64) -> serde_json::Value {
    use std::os::windows::process::CommandExt;
    use std::process::{Command, Stdio};
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let mut utf16 = Vec::with_capacity(script.len() * 2);
    for unit in script.encode_utf16() {
        utf16.extend_from_slice(&unit.to_le_bytes());
    }
    let encoded = crate::common::encode64(&utf16);
    let mut cmd = Command::new("powershell.exe");
    cmd.args([
        "-NoProfile",
        "-NonInteractive",
        "-ExecutionPolicy",
        "Bypass",
        "-EncodedCommand",
        encoded.as_str(),
    ])
    .env("MC_JOB_ARGS", args_json)
    .stdin(Stdio::null())
    .stdout(Stdio::piped())
    .stderr(Stdio::piped())
    .creation_flags(CREATE_NO_WINDOW);
    let child = match cmd.spawn() {
        Ok(child) => child,
        Err(err) => {
            return serde_json::json!({"ok": false, "error": format!("Could not start PowerShell: {}", err)})
        }
    };
    let (tx, rx) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        let _ = tx.send(child.wait_with_output());
    });
    let output = match rx.recv_timeout(std::time::Duration::from_secs(timeout_secs)) {
        Ok(Ok(output)) => output,
        Ok(Err(err)) => {
            return serde_json::json!({"ok": false, "error": format!("PowerShell failed: {}", err)})
        }
        Err(_) => {
            return serde_json::json!({"ok": false, "error": format!("Timed out after {} s", timeout_secs)})
        }
    };
    let stdout = String::from_utf8_lossy(&output.stdout);
    let text = stdout.trim().trim_start_matches('\u{feff}');
    let line = text.lines().rev().find(|l| l.trim_start().starts_with('{')).unwrap_or("");
    match serde_json::from_str::<serde_json::Value>(line.trim()) {
        Ok(v) if v.is_object() => v,
        _ => {
            let stderr = String::from_utf8_lossy(&output.stderr);
            let tail: String = format!("{}\n{}", text, stderr)
                .chars()
                .rev()
                .take(2000)
                .collect::<Vec<_>>()
                .into_iter()
                .rev()
                .collect();
            serde_json::json!({"ok": false, "error": "Unexpected output from the task", "output": tail})
        }
    }
}

#[cfg(windows)]
const PS_SOFTWARE_LIST: &str = r##"
$ProgressPreference = 'SilentlyContinue'
function Emit($o) { [Console]::Out.WriteLine(($o | ConvertTo-Json -Depth 5 -Compress)); exit 0 }
try {
  $paths = @('HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*','HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*','HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*')
  $rows = foreach ($p in $paths) {
    Get-ItemProperty $p -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -and -not $_.SystemComponent -and -not $_.ParentKeyName } | ForEach-Object {
      [pscustomobject]@{
        name = [string]$_.DisplayName; version = [string]$_.DisplayVersion; publisher = [string]$_.Publisher
        install_date = [string]$_.InstallDate; key = [string]$_.PSChildName
        msi = [bool]($_.PSChildName -match '^\{[0-9A-Fa-f-]{36}\}$')
        uninstall = [bool]($_.UninstallString -or $_.QuietUninstallString)
      }
    }
  }
  $rows = @($rows | Sort-Object name, version -Unique)
  Emit @{ ok = $true; count = $rows.Count; software = $rows }
} catch { Emit @{ ok = $false; error = $_.Exception.Message } }
"##;

#[cfg(windows)]
const PS_SOFTWARE_INSTALL: &str = r##"
$ProgressPreference = 'SilentlyContinue'
function Emit($o) { [Console]::Out.WriteLine(($o | ConvertTo-Json -Depth 5 -Compress)); exit 0 }
try {
  $a = $env:MC_JOB_ARGS | ConvertFrom-Json
  $silent = [string]$a.silent_args
  if ($a.winget_id) {
    $id = [string]$a.winget_id
    if ($id -notmatch '^[A-Za-z0-9][A-Za-z0-9._+-]{0,127}$') { Emit @{ ok = $false; error = 'Invalid winget package id' } }
    $wg = Get-ChildItem "$env:ProgramFiles\WindowsApps\Microsoft.DesktopAppInstaller_*_x64__8wekyb3d8bbwe\winget.exe" -ErrorAction SilentlyContinue | Sort-Object FullName | Select-Object -Last 1
    $wgPath = $null
    if ($wg) { $wgPath = $wg.FullName } else { $c = Get-Command winget.exe -ErrorAction SilentlyContinue; if ($c) { $wgPath = $c.Source } }
    if (-not $wgPath) { Emit @{ ok = $false; error = 'winget (App Installer) is not available on this PC. Use an installer URL instead.' } }
    $wargs = @('install', '--id', $id, '-e', '--silent', '--accept-package-agreements', '--accept-source-agreements', '--disable-interactivity')
    $out = & $wgPath @wargs 2>&1 | Out-String
    $code = $LASTEXITCODE
    if ($out.Length -gt 3000) { $out = $out.Substring($out.Length - 3000) }
    Emit @{ ok = ($code -eq 0); exit_code = $code; method = 'winget'; output = $out }
  }
  $url = [string]$a.url
  if ($url -notmatch '^https://') { Emit @{ ok = $false; error = 'Installer URL must start with https://' } }
  $dir = Join-Path $env:ProgramData 'MindCore-Desk\installers'
  New-Item -ItemType Directory -Force -Path $dir | Out-Null
  $name = [IO.Path]::GetFileName(([Uri]$url).AbsolutePath)
  if (-not $name -or $name -notmatch '\.(msi|exe)$') { $name = 'installer.exe' }
  $name = ($name -replace '[^A-Za-z0-9._-]', '_')
  $file = Join-Path $dir (([guid]::NewGuid().ToString('N')) + '-' + $name)
  [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
  Invoke-WebRequest -Uri $url -OutFile $file -UseBasicParsing
  $hash = (Get-FileHash -Path $file -Algorithm SHA256).Hash
  if ($a.sha256 -and ($hash -ne ([string]$a.sha256).ToUpper())) {
    Remove-Item $file -Force -ErrorAction SilentlyContinue
    Emit @{ ok = $false; error = 'SHA-256 does not match; nothing was installed'; sha256 = $hash }
  }
  if ($file -match '\.msi$') {
    $method = 'msi'
    $argl = '/i "' + $file + '" /qn /norestart ' + $silent
    $p = Start-Process -FilePath 'msiexec.exe' -ArgumentList $argl -Wait -PassThru -WindowStyle Hidden
  } else {
    $method = 'exe'
    if (-not $silent) { $silent = '/S' }
    $p = Start-Process -FilePath $file -ArgumentList $silent -Wait -PassThru -WindowStyle Hidden
  }
  $code = $p.ExitCode
  Remove-Item $file -Force -ErrorAction SilentlyContinue
  Emit @{ ok = ($code -eq 0 -or $code -eq 3010 -or $code -eq 1641); exit_code = $code; method = $method; sha256 = $hash; reboot_required = ($code -eq 3010 -or $code -eq 1641) }
} catch { Emit @{ ok = $false; error = $_.Exception.Message } }
"##;

#[cfg(windows)]
const PS_SOFTWARE_UNINSTALL: &str = r##"
$ProgressPreference = 'SilentlyContinue'
function Emit($o) { [Console]::Out.WriteLine(($o | ConvertTo-Json -Depth 5 -Compress)); exit 0 }
try {
  $a = $env:MC_JOB_ARGS | ConvertFrom-Json
  $key = [string]$a.key
  $silent = [string]$a.silent_args
  if (-not $key) { Emit @{ ok = $false; error = 'No program selected' } }
  $paths = @('HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*','HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*','HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*')
  $e = $null
  foreach ($p in $paths) { $e = Get-ItemProperty $p -ErrorAction SilentlyContinue | Where-Object { $_.PSChildName -eq $key } | Select-Object -First 1; if ($e) { break } }
  if (-not $e) { Emit @{ ok = $false; error = 'That program is no longer installed' } }
  $name = [string]$e.DisplayName
  if ($e.PSChildName -match '^\{[0-9A-Fa-f-]{36}\}$' -and ([string]$e.UninstallString) -match 'msiexec') {
    $method = 'msi'
    $p = Start-Process -FilePath 'msiexec.exe' -ArgumentList ('/x ' + $e.PSChildName + ' /qn /norestart') -Wait -PassThru -WindowStyle Hidden
  } elseif ($e.QuietUninstallString) {
    $method = 'quiet'
    $p = Start-Process -FilePath 'cmd.exe' -ArgumentList ('/c "' + $e.QuietUninstallString + '"') -Wait -PassThru -WindowStyle Hidden
  } elseif ($e.UninstallString) {
    $method = 'exe'
    if (-not $silent) { $silent = '/S' }
    $p = Start-Process -FilePath 'cmd.exe' -ArgumentList ('/c "' + $e.UninstallString + ' ' + $silent + '"') -Wait -PassThru -WindowStyle Hidden
  } else { Emit @{ ok = $false; error = 'This program has no uninstaller' } }
  $code = $p.ExitCode
  Emit @{ ok = ($code -eq 0 -or $code -eq 3010 -or $code -eq 1641); exit_code = $code; method = $method; name = $name; reboot_required = ($code -eq 3010 -or $code -eq 1641) }
} catch { Emit @{ ok = $false; error = $_.Exception.Message } }
"##;

#[cfg(windows)]
const PS_LOCATION: &str = r##"
$ProgressPreference = 'SilentlyContinue'
function Emit($o) { [Console]::Out.WriteLine(($o | ConvertTo-Json -Depth 5 -Compress)); exit 0 }
try {
  $consent = ''
  try { $consent = [string](Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\location' -Name Value -ErrorAction Stop).Value } catch { }
  if ($consent -eq 'Deny') { Emit @{ ok = $false; error = 'Location is turned off on this PC (Settings > Privacy & security > Location).'; consent = $consent } }
  Add-Type -AssemblyName System.Device
  $w = New-Object System.Device.Location.GeoCoordinateWatcher([System.Device.Location.GeoPositionAccuracy]::High)
  $null = $w.TryStart($false, [TimeSpan]::FromSeconds(10))
  $deadline = (Get-Date).AddSeconds(45)
  while ((Get-Date) -lt $deadline) {
    if ($w.Permission -eq 'Denied') { break }
    $loc = $w.Position.Location
    if ($w.Status -eq 'Ready' -and -not $loc.IsUnknown) { break }
    Start-Sleep -Milliseconds 500
  }
  $loc = $w.Position.Location
  $perm = [string]$w.Permission
  $status = [string]$w.Status
  $w.Stop()
  if ($perm -eq 'Denied') { Emit @{ ok = $false; error = 'Windows denied location access to the agent. Turn on Location and allow desktop apps to use it.'; permission = $perm; consent = $consent } }
  if ($loc.IsUnknown) { Emit @{ ok = $false; error = 'No location fix yet. Make sure Location services are on in Windows Settings and try again.'; status = $status; permission = $perm; consent = $consent } }
  Emit @{ ok = $true; latitude = $loc.Latitude; longitude = $loc.Longitude; accuracy_m = $loc.HorizontalAccuracy; altitude_m = $loc.Altitude; timestamp = $w.Position.Timestamp.ToString('o'); source = 'Windows Location Service'; consent = $consent }
} catch { Emit @{ ok = $false; error = $_.Exception.Message } }
"##;
