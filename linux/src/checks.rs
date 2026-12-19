use std::path::{Path, PathBuf};
use std::process::Command;

pub const CARD_LABEL: &str = "Phone Cam";
pub const ELEMENTS: [&str; 5] = ["appsrc", "h264parse", "avdec_h264", "videoconvert", "v4l2sink"];

pub struct Check {
    pub name: &'static str,
    pub problem: Option<String>,
    pub fixable: bool,
}

pub fn phone_cam_device() -> Option<PathBuf> {
    std::fs::read_dir("/sys/class/video4linux").ok()?.flatten().find_map(|e| {
        let name = std::fs::read_to_string(e.path().join("name")).ok()?;
        (name.trim() == CARD_LABEL).then(|| Path::new("/dev").join(e.file_name()))
    })
}

pub fn run() -> Vec<Check> {
    vec![phone_cam(), decoder(), adb()]
}

fn phone_cam() -> Check {
    let (problem, fixable) = if phone_cam_device().is_some() {
        (None, false)
    } else if Path::new("/sys/module/v4l2loopback").exists() {
        (Some("The camera driver is busy with other settings. Restart the computer.".into()), false)
    } else if !Command::new("modinfo").arg("v4l2loopback").output().is_ok_and(|o| o.status.success()) {
        (Some("The camera driver is missing. Reinstall PhoneCam.".into()), false)
    } else {
        (Some("Phone Cam is turned off.".into()), true)
    };
    Check { name: "Phone Cam", problem, fixable }
}

fn decoder() -> Check {
    let missing: Vec<_> = ELEMENTS.into_iter().filter(|e| gstreamer::ElementFactory::find(e).is_none()).collect();
    let problem = (!missing.is_empty()).then(|| format!("Video parts are missing ({}). Reinstall PhoneCam.", missing.join(", ")));
    Check { name: "Video decoder", problem, fixable: false }
}

fn adb() -> Check {
    let found = std::env::var_os("PATH").is_some_and(|p| std::env::split_paths(&p).any(|d| d.join("adb").is_file()));
    let problem = (!found).then(|| "adb is missing, so USB mode will not work. Wi-Fi still works.".into());
    Check { name: "USB", problem, fixable: false }
}

/// Loads the Phone Cam module through the system password prompt. Returns a message on failure.
pub fn fix_phone_cam() -> Option<String> {
    let out = Command::new("pkexec")
        .args(["/usr/sbin/modprobe", "v4l2loopback", "devices=1", "video_nr=10", "card_label=Phone Cam", "exclusive_caps=1"])
        .output();
    let out = match out {
        Ok(o) => o,
        Err(e) => return Some(format!("Could not ask for the password: {e}")),
    };
    let err = String::from_utf8_lossy(&out.stderr);
    match out.status.code() {
        Some(0) => None,
        // pkexec: 126 = prompt dismissed, 127 = not authorized
        Some(126) | Some(127) => None,
        _ if err.contains("Key was rejected") => Some(
            "Secure Boot blocked the camera driver. Restart, choose \"Enroll MOK\" in the blue screen, and enter the password set during install.".into(),
        ),
        _ => Some(format!("Could not turn on Phone Cam: {}", err.trim())),
    }
}
