use ksni::blocking::{Handle, TrayMethods};
use ksni::menu::StandardItem;

use crate::daemon::Shared;

const ICON: &[u8] = include_bytes!("../assets/icon-128.png");

pub struct Tray {
    state: Shared,
    icon: Vec<ksni::Icon>,
}

/// Shows PhoneCam in the panel. Waits for the panel if it is not up yet, so a login race is fine.
pub fn spawn(state: Shared) -> Result<Handle<Tray>, String> {
    let icon = eframe::icon_data::from_png_bytes(ICON).map_err(|e| e.to_string())?;
    let tray = Tray { state, icon: vec![argb(icon.width, icon.height, &icon.rgba)] };
    tray.assume_sni_available(true).spawn().map_err(|e| e.to_string())
}

/// The tray protocol wants ARGB in network byte order, the PNG decodes to RGBA.
fn argb(width: u32, height: u32, rgba: &[u8]) -> ksni::Icon {
    let data = rgba.chunks_exact(4).flat_map(|p| [p[3], p[0], p[1], p[2]]).collect();
    ksni::Icon { width: width as i32, height: height as i32, data }
}

fn open_window() {
    if let Ok(exe) = std::env::current_exe() {
        let _ = std::process::Command::new(exe).spawn();
    }
}

impl ksni::Tray for Tray {
    fn id(&self) -> String {
        "phonecam".into()
    }

    fn title(&self) -> String {
        "PhoneCam".into()
    }

    fn icon_pixmap(&self) -> Vec<ksni::Icon> {
        self.icon.clone()
    }

    fn tool_tip(&self) -> ksni::ToolTip {
        let description = match &self.state.lock().unwrap().phone {
            _ if crate::checks::phone_cam_device().is_none() => "Phone Cam is off. Open PhoneCam to fix it.".into(),
            Some((mode, _)) => format!("Phone connected over {mode}"),
            None => "Waiting for the phone".into(),
        };
        ksni::ToolTip { title: "PhoneCam".into(), description, ..Default::default() }
    }

    fn activate(&mut self, _x: i32, _y: i32) {
        open_window();
    }

    fn menu(&self) -> Vec<ksni::MenuItem<Self>> {
        vec![
            StandardItem { label: "Open PhoneCam".into(), activate: Box::new(|_| open_window()), ..Default::default() }.into(),
            ksni::menu::SubMenu {
                label: "React".into(),
                visible: self.state.lock().unwrap().phone.is_some(),
                submenu: crate::daemon::REACTIONS
                    .iter()
                    .map(|(name, icon)| {
                        StandardItem {
                            label: capitalize(name),
                            icon_data: icon.to_vec(),
                            activate: Box::new(move |_| crate::daemon::react(name)),
                            ..Default::default()
                        }
                        .into()
                    })
                    .collect(),
                ..Default::default()
            }
            .into(),
            // a clean exit, so systemd does not restart it until the next login
            StandardItem { label: "Stop PhoneCam".into(), activate: Box::new(|_| std::process::exit(0)), ..Default::default() }
                .into(),
        ]
    }
}

pub fn capitalize(s: &str) -> String {
    let mut c = s.chars();
    c.next().map(|f| f.to_uppercase().chain(c).collect()).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    #[test]
    fn argb_reorders_pixels() {
        let icon = super::argb(1, 1, &[1, 2, 3, 4]);
        assert_eq!(icon.data, [4, 1, 2, 3]);
    }
}
