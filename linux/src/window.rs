use std::error::Error;
use std::sync::{Arc, mpsc};
use std::time::{Duration, Instant};

use eframe::egui::{
    self, Align, Align2, Color32, CornerRadius, FontData, FontDefinitions, FontFamily, FontId, Layout, Margin, Pos2, Rect,
    RichText, Sense, Stroke, StrokeKind, Theme, Vec2, vec2,
};

use crate::checks::{self, Check};
use crate::daemon::{self, Status};

const ICON: &[u8] = include_bytes!("../assets/icon-128.png");
const AMBER: Color32 = Color32::from_rgb(0xFF, 0xC8, 0x3D);
const INK: Color32 = Color32::from_rgb(0x23, 0x1F, 0x3A);
const GREEN: Color32 = Color32::from_rgb(0x34, 0xD3, 0x99);
const RED: Color32 = Color32::from_rgb(0xFF, 0x6B, 0x6B);

struct Palette {
    bg: Color32,
    card: Color32,
    stage: Color32,
    text: Color32,
    muted: Color32,
    link: Color32,
}

fn palette(dark: bool) -> Palette {
    if dark {
        Palette {
            bg: Color32::from_rgb(0x12, 0x10, 0x1A),
            card: Color32::from_rgb(0x1E, 0x1B, 0x2B),
            stage: Color32::from_rgb(0x1A, 0x17, 0x27),
            text: Color32::from_rgb(0xF4, 0xF2, 0xFA),
            muted: Color32::from_rgb(0x9C, 0x97, 0xB0),
            link: AMBER,
        }
    } else {
        Palette {
            bg: Color32::from_rgb(0xF5, 0xF4, 0xF9),
            card: Color32::WHITE,
            stage: Color32::from_rgb(0xEC, 0xEA, 0xF4),
            text: Color32::from_rgb(0x1A, 0x17, 0x27),
            muted: Color32::from_rgb(0x6E, 0x69, 0x82),
            link: Color32::from_rgb(0x9A, 0x66, 0x00),
        }
    }
}

pub fn run() -> Result<(), Box<dyn Error>> {
    // Right after install the service is enabled but not started until the next login.
    if daemon::fetch().is_none() {
        let _ = std::process::Command::new("systemctl").args(["--user", "start", "phonecam.service"]).status();
    }
    let icon = eframe::icon_data::from_png_bytes(ICON)?;
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("PhoneCam")
            .with_app_id("phonecam")
            .with_inner_size([520.0, 600.0])
            .with_min_inner_size([440.0, 520.0])
            .with_icon(icon.clone()),
        ..Default::default()
    };
    eframe::run_native(
        "PhoneCam",
        options,
        Box::new(move |cc| {
            style(&cc.egui_ctx);
            let bus = zbus::blocking::Connection::session().ok();
            if let Some(t) = bus.as_ref().and_then(system_theme) {
                cc.egui_ctx.set_theme(t);
            }
            let logo = cc.egui_ctx.load_texture(
                "logo",
                egui::ColorImage::from_rgba_unmultiplied([icon.width as usize, icon.height as usize], &icon.rgba),
                Default::default(),
            );
            let reactions = daemon::REACTIONS
                .iter()
                .filter_map(|(name, png)| {
                    let i = eframe::icon_data::from_png_bytes(png).ok()?;
                    let image = egui::ColorImage::from_rgba_unmultiplied([i.width as usize, i.height as usize], &i.rgba);
                    Some(cc.egui_ctx.load_texture(*name, image, Default::default()))
                })
                .collect();
            Ok(Box::new(App::new(logo, reactions, bus)))
        }),
    )?;
    Ok(())
}

struct App {
    logo: egui::TextureHandle,
    reactions: Vec<egui::TextureHandle>,
    bus: Option<zbus::blocking::Connection>,
    page: Page,
    copied: Option<Instant>,
    status: Option<Status>,
    checks: Vec<Check>,
    last_poll: Instant,
    fixing: Option<mpsc::Receiver<Option<String>>>,
    fix_error: Option<String>,
    paired: Vec<(String, String)>,
    /// fingerprint and name of the phone waiting for "Remove" to be confirmed
    confirm_remove: Option<(String, String)>,
    /// values just set here, shown until the phone confirms them so a click never seems to bounce back
    pending: std::collections::HashMap<String, (String, Instant)>,
    last_sent: Instant,
    last_checks: Instant,
}

impl App {
    fn new(logo: egui::TextureHandle, reactions: Vec<egui::TextureHandle>, bus: Option<zbus::blocking::Connection>) -> Self {
        Self {
            logo,
            reactions,
            bus,
            page: Page::Home,
            copied: None,
            status: daemon::fetch(),
            checks: checks::run(),
            last_poll: Instant::now(),
            fixing: None,
            fix_error: None,
            paired: crate::link::paired(),
            confirm_remove: None,
            pending: Default::default(),
            last_sent: Instant::now(),
            last_checks: Instant::now(),
        }
    }

    fn phone_cam_ready(&self) -> bool {
        self.checks.iter().find(|c| c.name == "Phone Cam").is_some_and(|c| c.problem.is_none())
    }
}

impl eframe::App for App {
    fn logic(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        // quicker while live, so a change made on the phone shows up here quickly
        let live = self.status.as_ref().is_some_and(|s| s.phone.is_some());
        if self.last_poll.elapsed() >= Duration::from_millis(if live { 400 } else { 1000 }) {
            self.status = daemon::fetch();
            self.last_poll = Instant::now();
        }
        if self.last_checks.elapsed() >= Duration::from_secs(1) {
            self.checks = checks::run();
            self.paired = crate::link::paired();
            self.last_checks = Instant::now();
            if let Some(t) = self.bus.as_ref().and_then(system_theme) {
                ctx.set_theme(t);
            }
        }
        if let Some(rx) = &self.fixing
            && let Ok(result) = rx.try_recv()
        {
            self.fix_error = result;
            self.fixing = None;
            self.checks = checks::run();
        }
        ctx.request_repaint_after(Duration::from_millis(if live { 400 } else { 1000 }));
    }

    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        let p = palette(ui.visuals().dark_mode);
        egui::CentralPanel::default()
            .frame(egui::Frame::NONE.fill(p.bg).inner_margin(Margin::symmetric(28, 24)))
            .show(ui, |ui| {
                self.header(ui, &p);
                ui.add_space(22.0);
                match self.page {
                    Page::Home => {
                        egui::ScrollArea::vertical().auto_shrink(false).show(ui, |ui| {
                            egui::Frame::NONE.inner_margin(Margin { right: 12, ..Margin::ZERO }).show(ui, |ui| self.home(ui, &p));
                        });
                    }
                    Page::Activity => self.activity(ui, &p),
                    Page::About => about(ui, &p, &self.logo),
                }
            });
    }
}

impl App {
    fn header(&mut self, ui: &mut egui::Ui, p: &Palette) {
        ui.horizontal(|ui| {
            ui.add(egui::Image::new(&self.logo).fit_to_exact_size(vec2(34.0, 34.0)).corner_radius(10));
            ui.add_space(4.0);
            ui.vertical(|ui| {
                ui.spacing_mut().item_spacing.y = 0.0;
                ui.label(RichText::new("PhoneCam").font(bold(17.0)).color(p.text));
                ui.label(RichText::new("Phone as webcam").size(12.0).color(p.muted));
            });
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                egui::Frame::NONE.fill(p.card).corner_radius(255).inner_margin(Margin::same(4)).show(ui, |ui| {
                    ui.spacing_mut().item_spacing.x = 2.0;
                    for (page, icon, tip) in [
                        (Page::About, Icon::About, "About"),
                        (Page::Activity, Icon::Activity, "Activity"),
                        (Page::Home, Icon::Phone, "Status"),
                    ] {
                        let (rect, _) = ui.allocate_exact_size(Vec2::splat(34.0), Sense::hover());
                        if icon_button(ui, rect, icon, self.page == page, p).on_hover_text(tip).clicked() {
                            self.page = page;
                        }
                    }
                });
            });
        });
    }

    fn home(&mut self, ui: &mut egui::Ui, p: &Palette) {
        let streaming = self.status.as_ref().is_some_and(|s| s.phone.is_some());
        let pairing = self.status.as_ref().and_then(|s| s.pairing.clone());
        let (state, title, hint) = match (&self.status, &pairing) {
            (None, _) => (Stage::Stopped, "Service stopped".into(), "Log out and back in to start PhoneCam.".into()),
            (Some(_), Some((name, code))) => {
                (Stage::Waiting, format!("Allow {name}?"), format!("Allow only if the phone shows {code}."))
            }
            (Some(s), None) if streaming => {
                let phone = s.phone.as_ref().map_or("Your phone", |(_, n)| n.as_str());
                (Stage::Live, phone.to_string(), "Pick Phone Cam as camera in any app.".into())
            }
            (Some(_), None) => (Stage::Waiting, "Waiting for your phone".into(), "Open PhoneCam on the phone and pick a camera.".into()),
        };
        let s = self.status.clone().unwrap_or_default();
        let dash = || "—".to_string();
        let ready = self.phone_cam_ready();
        let facts = [
            ("CONNECTION", s.phone.as_ref().map(|(m, _)| m.clone()).unwrap_or_else(dash), None),
            ("CAMERA", s.camera.clone().unwrap_or_else(dash), None),
            ("QUALITY", s.size.map(|(w, h)| format!("{}p", w.min(h))).unwrap_or_else(dash), None),
            ("PHONE CAM", if ready { "Ready" } else { "Off" }.to_string(), Some(if ready { GREEN } else { RED })),
        ];
        let rect = stage(ui, p, state, &title, &hint, &facts, if streaming { 84.0 } else { 0.0 });
        if streaming {
            let padding = std::mem::replace(&mut ui.spacing_mut().button_padding, Vec2::ZERO);
            let (size, gap) = (32.0, 6.0);
            let top = rect.center().y - (4.0 * size + 3.0 * gap) / 2.0;
            for (i, ((name, _), icon)) in daemon::REACTIONS.iter().zip(&self.reactions).enumerate() {
                let x = rect.right() - 18.0 - size - (1 - i % 2) as f32 * (size + gap);
                let at = Rect::from_min_size(Pos2::new(x, top + (i / 2) as f32 * (size + gap)), Vec2::splat(size));
                let button = egui::Button::image(egui::Image::new(icon).fit_to_exact_size(Vec2::splat(19.0))).corner_radius(CornerRadius::same(255));
                if ui.put(at, button).on_hover_text(crate::tray::capitalize(name)).clicked() {
                    daemon::command(&format!("react {name}"));
                }
            }
            ui.spacing_mut().button_padding = padding;
        }
        ui.add_space(10.0);
        if pairing.is_some() {
            ui.add_space(10.0);
            ui.allocate_ui_with_layout(vec2(ui.available_width(), 34.0), Layout::centered_and_justified(egui::Direction::LeftToRight), |ui| {
                ui.horizontal(|ui| {
                    ui.add_space((ui.available_width() - 170.0).max(0.0) / 2.0);
                    if ui.add(accent_button("Allow")).clicked() {
                        daemon::command("allow");
                        self.status = daemon::fetch();
                    }
                    if ui.add(egui::Button::new(RichText::new("Deny").color(p.muted)).corner_radius(CornerRadius::same(255))).clicked() {
                        daemon::command("deny");
                        self.status = daemon::fetch();
                    }
                });
            });
        }
        let problems: Vec<_> = self.checks.iter().filter(|c| c.problem.is_some()).collect();
        if !problems.is_empty() || self.fix_error.is_some() {
            ui.add_space(14.0);
        }
        let mut fix_clicked = false;
        for c in problems {
            egui::Frame::NONE
                .fill(RED.gamma_multiply(0.12))
                .stroke(Stroke::new(1.0, RED.gamma_multiply(0.35)))
                .corner_radius(14)
                .inner_margin(Margin::symmetric(16, 12))
                .show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.allocate_ui_with_layout(vec2(ui.available_width(), 30.0), Layout::left_to_right(Align::Center), |ui| {
                        dot(ui, RED, 8.0);
                        ui.label(RichText::new(c.problem.as_deref().unwrap_or_default()).color(p.text));
                        if c.fixable {
                            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                                if self.fixing.is_some() {
                                    ui.spinner();
                                } else if ui.add(accent_button("Turn on")).on_hover_text("Asks for your password").clicked() {
                                    fix_clicked = true;
                                }
                            });
                        }
                    });
                });
            ui.add_space(8.0);
        }
        if fix_clicked {
            let (tx, rx) = mpsc::channel();
            std::thread::spawn(move || tx.send(checks::fix_phone_cam()));
            self.fixing = Some(rx);
            self.fix_error = None;
        }
        if let Some(e) = &self.fix_error {
            ui.label(RichText::new(e).color(RED));
        }

        self.controls(ui, p);

        if !self.paired.is_empty() {
            ui.add_space(14.0);
            ui.label(RichText::new("PAIRED PHONES").font(bold(10.5)).color(p.muted));
            ui.add_space(4.0);
            let mut remove = None;
            for (fp, name) in &self.paired {
                egui::Frame::NONE.fill(p.card).corner_radius(14).inner_margin(Margin::symmetric(16, 10)).show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.allocate_ui_with_layout(vec2(ui.available_width(), 28.0), Layout::left_to_right(Align::Center), |ui| {
                        ui.label(RichText::new(name).color(p.text));
                        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                            let button = egui::Button::new(RichText::new("Remove").color(p.muted)).frame(false);
                            if ui.add(button).on_hover_text("It will need Allow again next time").clicked() {
                                remove = Some((fp.clone(), name.clone()));
                            }
                        });
                    });
                });
                ui.add_space(6.0);
            }
            if remove.is_some() {
                self.confirm_remove = remove;
            }
        }
        if let Some((fp, name)) = self.confirm_remove.clone() {
            let modal = egui::Modal::new(egui::Id::new("confirm_remove")).show(ui.ctx(), |ui| {
                ui.set_width(320.0);
                ui.label(RichText::new(format!("Remove {name}?")).font(bold(16.0)).color(p.text));
                ui.add_space(6.0);
                ui.label(RichText::new("It can still connect later, after you allow it again.").color(p.muted));
                ui.add_space(14.0);
                ui.horizontal(|ui| {
                    if ui.add(accent_button("Remove")).clicked() {
                        let _ = crate::link::remove_paired(&fp);
                        self.paired = crate::link::paired();
                        self.confirm_remove = None;
                    }
                    if ui.button("Cancel").clicked() {
                        self.confirm_remove = None;
                    }
                });
            });
            if modal.should_close() {
                self.confirm_remove = None;
            }
        }
    }

    /// The live phone's settings, drawn from the list it sends; each change goes straight back to the phone.
    fn controls(&mut self, ui: &mut egui::Ui, p: &Palette) {
        let lines = self.status.as_ref().map(|s| s.controls.clone()).unwrap_or_default();
        if lines.is_empty() {
            return;
        }
        self.pending.retain(|_, (_, at)| at.elapsed() < Duration::from_millis(2500));
        let mut set: Option<(String, String, bool)> = None;
        let mut sections: Vec<(&str, Vec<[&str; 5]>)> = Vec::new();
        for line in &lines {
            let f: Vec<&str> = line.split('\t').collect();
            let Ok(row) = <[&str; 5]>::try_from(f) else { continue };
            if row[1] == "section" {
                sections.push((row[2], Vec::new()));
            } else if let Some((_, rows)) = sections.last_mut() {
                rows.push(row);
            }
        }
        for (title, rows) in &sections {
            ui.add_space(14.0);
            ui.label(RichText::new(title.to_uppercase()).font(bold(10.5)).color(p.muted));
            ui.add_space(4.0);
            egui::Frame::NONE.fill(p.card).corner_radius(14).inner_margin(Margin::symmetric(16, 6)).show(ui, |ui| {
                ui.set_width(ui.available_width());
                for (i, [key, kind, label, value, options]) in rows.iter().copied().enumerate() {
                    if i > 0 {
                        let y = ui.cursor().top();
                        ui.painter().hline(ui.max_rect().x_range(), y, Stroke::new(1.0, p.bg));
                    }
                    let value = self.pending.get(key).map(|(v, _)| v.as_str()).unwrap_or(value);
                    ui.allocate_ui_with_layout(vec2(ui.available_width(), 44.0), Layout::left_to_right(Align::Center), |ui| {
                        ui.label(RichText::new(label).color(p.text));
                        ui.with_layout(Layout::right_to_left(Align::Center), |ui| match kind {
                            "toggle" => {
                                let mut on = value == "1";
                                if toggle(ui, &mut on).clicked() {
                                    set = Some((key.into(), if on { "1" } else { "0" }.into(), true));
                                }
                            }
                            "choice" => {
                                let opts: Vec<(&str, &str)> = options.split(';').filter_map(|o| o.split_once('=')).collect();
                                if let Some(v) = choice(ui, p, key, &opts, value) {
                                    set = Some((key.into(), v, true));
                                }
                            }
                            "slider" => {
                                let (lo, hi) = options.split_once(';').and_then(|(a, b)| Some((a.parse().ok()?, b.parse().ok()?))).unwrap_or((0.0, 1.0));
                                let mut v: f32 = value.parse().unwrap_or(lo);
                                ui.spacing_mut().slider_width = 200.0;
                                let r = ui.add(egui::Slider::new(&mut v, lo..=hi).show_value(false));
                                if r.changed() || r.drag_stopped() {
                                    // while dragging, about ten updates a second are plenty for the phone
                                    set = Some((key.into(), format!("{v:.2}"), r.drag_stopped() || !r.dragged()));
                                }
                            }
                            _ => {}
                        });
                    });
                }
            });
        }
        if let Some((key, value, now)) = set {
            self.pending.insert(key.clone(), (value.clone(), Instant::now()));
            if now || self.last_sent.elapsed() >= Duration::from_millis(100) {
                daemon::command(&format!("set {key} {value}"));
                self.last_sent = Instant::now();
            }
        }
    }

    fn activity(&mut self, ui: &mut egui::Ui, p: &Palette) {
        let logs = self.status.as_ref().map(|s| s.logs.iter().cloned().collect::<Vec<_>>().join("\n")).unwrap_or_default();
        let copied = self.copied.is_some_and(|t| t.elapsed() < Duration::from_millis(1500));
        let card = egui::Frame::NONE.fill(p.card).corner_radius(16).inner_margin(Margin::same(16)).show(ui, |ui| {
            ui.set_width(ui.available_width());
            egui::ScrollArea::vertical().stick_to_bottom(true).auto_shrink(false).show(ui, |ui| {
                let text = if logs.is_empty() { "Nothing yet." } else { &logs };
                ui.label(RichText::new(text).monospace().color(p.muted));
            });
        });
        if !logs.is_empty() {
            let rect = Rect::from_min_size(card.response.rect.right_top() + vec2(-46.0, 10.0), Vec2::splat(34.0));
            ui.painter().circle_filled(rect.center(), 17.0, p.card);
            let icon = if copied { Icon::Check } else { Icon::Copy };
            if icon_button(ui, rect, icon, false, p).on_hover_text("Copy for a bug report").clicked() {
                ui.ctx().copy_text(logs);
                self.copied = Some(Instant::now());
                ui.ctx().request_repaint_after(Duration::from_millis(1600));
            }
        }
    }
}

fn about(ui: &mut egui::Ui, p: &Palette, logo: &egui::TextureHandle) {
    ui.add_space(12.0);
    ui.vertical_centered(|ui| {
        ui.add(egui::Image::new(logo).fit_to_exact_size(vec2(72.0, 72.0)).corner_radius(20));
        ui.add_space(8.0);
        ui.label(RichText::new("PhoneCam").font(bold(22.0)).color(p.text));
        ui.label(RichText::new(concat!("Version ", env!("CARGO_PKG_VERSION"))).color(p.muted));
        ui.add_space(4.0);
        ui.label(RichText::new("Use your phone as a webcam on Linux.").color(p.text));
    });
    ui.add_space(20.0);
    egui::Frame::NONE.fill(p.card).corner_radius(16).inner_margin(Margin::symmetric(18, 8)).show(ui, |ui| {
        ui.set_width(ui.available_width());
        let rows: [(&str, &str, Option<&str>); 4] = [
            ("Website", "phonecam.lusansapkota.com.np", Some("https://phonecam.lusansapkota.com.np")),
            ("Made by", "Lusan Sapkota", Some("https://lusansapkota.com.np")),
            ("License", "GNU GPL v3", Some("https://www.gnu.org/licenses/gpl-3.0.html")),
            ("Built with", "Rust, egui and GStreamer", None),
        ];
        for (i, (label, value, url)) in rows.into_iter().enumerate() {
            if i > 0 {
                ui.separator();
            }
            ui.allocate_ui_with_layout(vec2(ui.available_width(), 34.0), Layout::left_to_right(Align::Center), |ui| {
                ui.label(RichText::new(label).color(p.muted));
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| match url {
                    Some(url) => {
                        ui.hyperlink_to(RichText::new(value).color(p.link), url);
                    }
                    None => {
                        ui.label(RichText::new(value).color(p.text));
                    }
                });
            });
        }
    });
    ui.add_space(12.0);
    ui.vertical_centered(|ui| ui.label(RichText::new("Free software with no warranty.").size(12.0).color(p.muted)));
}

#[derive(PartialEq, Clone, Copy)]
enum Page {
    Home,
    Activity,
    About,
}

#[derive(Clone, Copy)]
enum Icon {
    Phone,
    Activity,
    About,
    Copy,
    Check,
}

/// Round icon button painted with shapes, highlighted when selected.
fn icon_button(ui: &mut egui::Ui, rect: Rect, icon: Icon, selected: bool, p: &Palette) -> egui::Response {
    let resp = ui.interact(rect, ui.id().with(rect.min.x as i32).with(rect.min.y as i32), Sense::click());
    let resp = resp.on_hover_cursor(egui::CursorIcon::PointingHand);
    let painter = ui.painter();
    let c = rect.center();
    if selected {
        painter.circle_filled(c, 17.0, AMBER);
    } else if resp.hovered() {
        painter.circle_filled(c, 17.0, p.muted.gamma_multiply(0.18));
    }
    let color = if selected { INK } else { p.text };
    let st = Stroke::new(1.8, color);
    match icon {
        Icon::Phone => {
            let body = Rect::from_center_size(c, vec2(11.0, 17.0));
            painter.rect_stroke(body, 3, st, StrokeKind::Middle);
            painter.circle_filled(Pos2::new(c.x, body.top() + 4.0), 1.6, color);
        }
        Icon::Activity => {
            for (dy, w) in [(-5.0, 14.0), (0.0, 10.0), (5.0, 12.0)] {
                painter.line_segment([Pos2::new(c.x - 7.0, c.y + dy), Pos2::new(c.x - 7.0 + w, c.y + dy)], st);
            }
        }
        Icon::About => {
            painter.circle_stroke(c, 8.0, st);
            painter.circle_filled(Pos2::new(c.x, c.y - 3.5), 1.3, color);
            painter.line_segment([Pos2::new(c.x, c.y - 0.5), Pos2::new(c.x, c.y + 4.5)], st);
        }
        Icon::Copy => {
            painter.rect_stroke(Rect::from_min_size(c + vec2(-6.0, -6.0), vec2(9.0, 11.0)), 2, st, StrokeKind::Middle);
            painter.rect_stroke(Rect::from_min_size(c + vec2(-2.0, -2.0), vec2(9.0, 11.0)), 2, st, StrokeKind::Middle);
        }
        Icon::Check => {
            let st = Stroke::new(2.0, GREEN);
            painter.line_segment([c + vec2(-6.0, 0.0), c + vec2(-2.0, 4.0)], st);
            painter.line_segment([c + vec2(-2.0, 4.0), c + vec2(6.0, -4.0)], st);
        }
    }
    resp
}

#[derive(PartialEq, Clone, Copy)]
enum Stage {
    Waiting,
    Live,
    Stopped,
}

/// The status card: what is happening, then the four facts that matter, leaving `right` free for the reactions.
fn stage(ui: &mut egui::Ui, p: &Palette, state: Stage, title: &str, hint: &str, facts: &[(&str, String, Option<Color32>)], right: f32) -> Rect {
    let w = ui.available_width();
    let (rect, _) = ui.allocate_exact_size(vec2(w, 184.0), Sense::hover());
    let painter = ui.painter_at(rect);
    painter.rect_filled(rect, 22, p.stage);
    let color = match state {
        Stage::Waiting => AMBER,
        Stage::Live => GREEN,
        Stage::Stopped => RED,
    };
    let left = rect.left() + 22.0;
    let inner = rect.width() - 44.0 - right;

    let center = Pos2::new(left + 28.0, rect.top() + 50.0);
    painter.circle_filled(center, 28.0, color.gamma_multiply(0.12));
    phone_glyph(&painter, center, color, p.text, 0.5);
    let x = left + 72.0;
    let t = painter.text(Pos2::new(x, rect.top() + 38.0), Align2::LEFT_CENTER, title, bold(18.0), p.text);
    if state == Stage::Live {
        let pill = Rect::from_min_size(Pos2::new(t.right() + 10.0, t.center().y - 11.0), vec2(54.0, 22.0));
        painter.rect_filled(pill, 255, INK);
        painter.circle_filled(pill.left_center() + vec2(12.0, 0.0), 3.5, RED);
        painter.text(pill.left_center() + vec2(21.0, 0.0), Align2::LEFT_CENTER, "LIVE", bold(10.5), Color32::WHITE);
    }
    painter.text(Pos2::new(x, rect.top() + 63.0), Align2::LEFT_CENTER, hint, FontId::proportional(12.5), p.muted);

    let y = rect.top() + 100.0;
    painter.hline(left..=left + inner, y, Stroke::new(1.0, p.bg));
    let col = inner / facts.len() as f32;
    for (i, (label, value, accent)) in facts.iter().enumerate() {
        let fx = left + col * i as f32;
        painter.text(Pos2::new(fx, y + 22.0), Align2::LEFT_CENTER, *label, bold(10.0), p.muted);
        let mut vx = fx;
        if let Some(c) = accent {
            painter.circle_filled(Pos2::new(fx + 4.0, y + 47.0), 3.5, *c);
            vx += 13.0;
        }
        painter.text(Pos2::new(vx, y + 47.0), Align2::LEFT_CENTER, value, bold(15.0), p.text);
    }
    rect
}

fn phone_glyph(painter: &egui::Painter, center: Pos2, accent: Color32, line: Color32, k: f32) {
    let body = Rect::from_center_size(center, vec2(38.0, 64.0) * k);
    painter.rect_filled(body, 9.0 * k, INK);
    painter.rect_stroke(body, 9.0 * k, Stroke::new(2.0 * k.max(0.75), line.gamma_multiply(0.85)), StrokeKind::Inside);
    let lens = Pos2::new(center.x, body.top() + 13.0 * k);
    painter.circle_filled(lens, 5.5 * k, accent);
    painter.circle_filled(lens, 2.2 * k, INK);
    painter.line_segment(
        [Pos2::new(center.x - 7.0 * k, body.bottom() - 7.0 * k), Pos2::new(center.x + 7.0 * k, body.bottom() - 7.0 * k)],
        Stroke::new(2.0 * k, Color32::from_white_alpha(120)),
    );
}

fn dot(ui: &mut egui::Ui, color: Color32, size: f32) {
    let (rect, _) = ui.allocate_exact_size(Vec2::splat(size), Sense::hover());
    ui.painter().circle_filled(rect.center(), size / 2.0, color);
}

fn bold(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name("bold".into()))
}

/// An on/off switch, like the phone's.
fn toggle(ui: &mut egui::Ui, on: &mut bool) -> egui::Response {
    let size = vec2(40.0, 22.0);
    let (rect, mut response) = ui.allocate_exact_size(size, Sense::click());
    if response.clicked() {
        *on = !*on;
        response.mark_changed();
    }
    let t = ui.ctx().animate_bool(response.id, *on);
    let track = if *on { AMBER } else { ui.visuals().widgets.inactive.bg_fill };
    ui.painter().rect_filled(rect, 255, track);
    let x = egui::lerp(rect.left() + 11.0..=rect.right() - 11.0, t);
    ui.painter().circle_filled(Pos2::new(x, rect.center().y), 8.0, if *on { INK } else { Color32::WHITE });
    response
}

/// A segmented switch for a few options, a dropdown for more.
fn choice(ui: &mut egui::Ui, p: &Palette, key: &str, opts: &[(&str, &str)], value: &str) -> Option<String> {
    let mut picked = None;
    if opts.len() > 4 {
        let current = opts.iter().find(|(v, _)| *v == value).map_or(value, |(_, t)| *t);
        egui::ComboBox::from_id_salt(key).selected_text(current).width(170.0).show_ui(ui, |ui| {
            for (v, text) in opts {
                if ui.selectable_label(*v == value, *text).clicked() && *v != value {
                    picked = Some(v.to_string());
                }
            }
        });
        return picked;
    }
    egui::Frame::NONE.fill(p.bg).corner_radius(255).inner_margin(Margin::same(3)).show(ui, |ui| {
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 2.0;
            ui.spacing_mut().button_padding = vec2(12.0, 4.0);
            let rtl = ui.layout().prefer_right_to_left();
            for (v, text) in opts.iter().rev().filter(|_| rtl).chain(opts.iter().filter(|_| !rtl)) {
                let button = if *v == value {
                    accent_button(text)
                } else {
                    egui::Button::new(RichText::new(*text).color(p.muted)).fill(Color32::TRANSPARENT).corner_radius(CornerRadius::same(255))
                };
                if ui.add(button).clicked() && *v != value {
                    picked = Some(v.to_string());
                }
            }
        });
    });
    picked
}

fn accent_button(text: &str) -> egui::Button<'_> {
    egui::Button::new(RichText::new(text).font(bold(13.5)).color(INK)).fill(AMBER).corner_radius(CornerRadius::same(255))
}

fn style(ctx: &egui::Context) {
    let mut fonts = FontDefinitions::default();
    fonts.font_data.insert("noto".into(), Arc::new(FontData::from_static(include_bytes!("../assets/NotoSans-Regular.ttf"))));
    fonts.font_data.insert("noto-bold".into(), Arc::new(FontData::from_static(include_bytes!("../assets/NotoSans-Bold.ttf"))));
    fonts.families.get_mut(&FontFamily::Proportional).unwrap().insert(0, "noto".into());
    fonts.families.insert(FontFamily::Name("bold".into()), vec!["noto-bold".into(), "noto".into()]);
    ctx.set_fonts(fonts);

    for theme in [Theme::Dark, Theme::Light] {
        ctx.style_mut_of(theme, |s| {
            s.spacing.item_spacing = vec2(10.0, 8.0);
            s.spacing.button_padding = vec2(16.0, 7.0);
            s.text_styles.insert(egui::TextStyle::Body, FontId::proportional(14.0));
            s.text_styles.insert(egui::TextStyle::Monospace, FontId::monospace(12.0));
            for w in [&mut s.visuals.widgets.inactive, &mut s.visuals.widgets.hovered, &mut s.visuals.widgets.active] {
                w.corner_radius = CornerRadius::same(255);
                w.bg_stroke = Stroke::NONE;
            }
            s.visuals.widgets.hovered.expansion = 1.0;
            s.visuals.interact_cursor = Some(egui::CursorIcon::PointingHand);
            s.visuals.selection.bg_fill = AMBER.gamma_multiply(0.5);
        });
    }
}

/// Reads light/dark from the desktop portal, since winit does not report it on Linux.
fn system_theme(bus: &zbus::blocking::Connection) -> Option<Theme> {
    let reply = bus
        .call_method(
            Some("org.freedesktop.portal.Desktop"),
            "/org/freedesktop/portal/desktop",
            Some("org.freedesktop.portal.Settings"),
            "ReadOne",
            &("org.freedesktop.appearance", "color-scheme"),
        )
        .ok()?;
    let value: zbus::zvariant::OwnedValue = reply.body().deserialize().ok()?;
    // 1 = prefer dark, 0 = no preference, 2 = prefer light
    Some(if u32::try_from(value).ok()? == 1 { Theme::Dark } else { Theme::Light })
}
