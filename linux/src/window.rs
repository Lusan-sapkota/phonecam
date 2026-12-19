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
            Ok(Box::new(App::new(logo, bus)))
        }),
    )?;
    Ok(())
}

struct App {
    logo: egui::TextureHandle,
    bus: Option<zbus::blocking::Connection>,
    page: Page,
    copied: Option<Instant>,
    status: Option<Status>,
    checks: Vec<Check>,
    last_poll: Instant,
    fixing: Option<mpsc::Receiver<Option<String>>>,
    fix_error: Option<String>,
    paired: Vec<(String, String)>,
}

impl App {
    fn new(logo: egui::TextureHandle, bus: Option<zbus::blocking::Connection>) -> Self {
        Self {
            logo,
            bus,
            page: Page::Home,
            copied: None,
            status: daemon::fetch(),
            checks: checks::run(),
            last_poll: Instant::now(),
            fixing: None,
            fix_error: None,
            paired: crate::link::paired(),
        }
    }

    fn phone_cam_ready(&self) -> bool {
        self.checks.iter().find(|c| c.name == "Phone Cam").is_some_and(|c| c.problem.is_none())
    }
}

impl eframe::App for App {
    fn logic(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        if self.last_poll.elapsed() >= Duration::from_secs(1) {
            self.status = daemon::fetch();
            self.checks = checks::run();
            self.paired = crate::link::paired();
            self.last_poll = Instant::now();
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
        ctx.request_repaint_after(Duration::from_secs(1));
    }

    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        let p = palette(ui.visuals().dark_mode);
        egui::CentralPanel::default()
            .frame(egui::Frame::NONE.fill(p.bg).inner_margin(Margin::symmetric(28, 24)))
            .show(ui, |ui| {
                self.header(ui, &p);
                ui.add_space(22.0);
                match self.page {
                    Page::Home => self.home(ui, &p),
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
                (Stage::Waiting, format!("Allow {name}?"), format!("Use the notification. The phone should show {code}."))
            }
            (Some(_), None) if streaming => (Stage::Live, "Live on Phone Cam".into(), "Pick \"Phone Cam\" as the camera in any app.".into()),
            (Some(_), None) => (Stage::Waiting, "Waiting for your phone".into(), "Open PhoneCam on the phone and pick a camera.".into()),
        };
        stage(ui, p, state, &title, &hint);
        ui.add_space(14.0);

        let s = self.status.clone().unwrap_or_default();
        let dash = || "—".to_string();
        let ready = self.phone_cam_ready();
        let tiles = [
            ("CONNECTION", s.phone.as_ref().map(|(m, _)| m.clone()).unwrap_or_else(dash), None),
            ("CAMERA", s.camera.clone().unwrap_or_else(dash), None),
            ("QUALITY", s.size.map(|(_, h)| format!("{h}p")).unwrap_or_else(dash), None),
            ("PHONE CAM", if ready { "Ready" } else { "Off" }.to_string(), Some(if ready { GREEN } else { RED })),
        ];
        let gap = 10.0;
        let w = (ui.available_width() - gap * 3.0) / 4.0;
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = gap;
            for (label, value, accent) in tiles {
                tile(ui, p, w, label, &value, accent);
            }
        });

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
                                remove = Some(fp.clone());
                            }
                        });
                    });
                });
                ui.add_space(6.0);
            }
            if let Some(fp) = remove {
                let _ = crate::link::remove_paired(&fp);
                self.paired = crate::link::paired();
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

fn stage(ui: &mut egui::Ui, p: &Palette, state: Stage, title: &str, hint: &str) {
    let w = ui.available_width();
    let (rect, _) = ui.allocate_exact_size(vec2(w, (w * 9.0 / 16.0).min(260.0)), Sense::hover());
    let painter = ui.painter_at(rect);
    painter.rect_filled(rect, 22, p.stage);

    let color = match state {
        Stage::Waiting => AMBER,
        Stage::Live => GREEN,
        Stage::Stopped => RED,
    };
    let center = Pos2::new(rect.center().x, rect.top() + rect.height() * 0.40);

    painter.circle_filled(center, 54.0, color.gamma_multiply(0.10));
    phone_glyph(&painter, center, color, p.text);

    if state == Stage::Live {
        let pill = Rect::from_min_size(rect.min + vec2(16.0, 16.0), vec2(58.0, 24.0));
        painter.rect_filled(pill, 255, INK);
        painter.circle_filled(pill.left_center() + vec2(13.0, 0.0), 4.0, RED);
        painter.text(pill.left_center() + vec2(23.0, 0.0), Align2::LEFT_CENTER, "LIVE", bold(11.5), Color32::WHITE);
    }

    painter.text(Pos2::new(rect.center().x, rect.bottom() - 56.0), Align2::CENTER_CENTER, title, bold(20.0), p.text);
    painter.text(
        Pos2::new(rect.center().x, rect.bottom() - 30.0),
        Align2::CENTER_CENTER,
        hint,
        FontId::proportional(13.5),
        p.muted,
    );
}

fn phone_glyph(painter: &egui::Painter, center: Pos2, accent: Color32, line: Color32) {
    let body = Rect::from_center_size(center, vec2(38.0, 64.0));
    painter.rect_filled(body, 9, INK);
    painter.rect_stroke(body, 9, Stroke::new(2.0, line.gamma_multiply(0.85)), StrokeKind::Inside);
    let lens = Pos2::new(center.x, body.top() + 13.0);
    painter.circle_filled(lens, 5.5, accent);
    painter.circle_filled(lens, 2.2, INK);
    painter.line_segment(
        [Pos2::new(center.x - 7.0, body.bottom() - 7.0), Pos2::new(center.x + 7.0, body.bottom() - 7.0)],
        Stroke::new(2.0, Color32::from_white_alpha(120)),
    );
}

fn tile(ui: &mut egui::Ui, p: &Palette, width: f32, label: &str, value: &str, accent: Option<Color32>) {
    egui::Frame::NONE.fill(p.card).corner_radius(14).inner_margin(Margin::symmetric(14, 12)).show(ui, |ui| {
        ui.set_width(width - 28.0);
        ui.vertical(|ui| {
            ui.spacing_mut().item_spacing.y = 4.0;
            ui.label(RichText::new(label).font(bold(10.5)).color(p.muted));
            ui.horizontal(|ui| {
                if let Some(c) = accent {
                    dot(ui, c, 7.0);
                }
                ui.label(RichText::new(value).font(bold(16.0)).color(p.text));
            });
        });
    });
}

fn dot(ui: &mut egui::Ui, color: Color32, size: f32) {
    let (rect, _) = ui.allocate_exact_size(Vec2::splat(size), Sense::hover());
    ui.painter().circle_filled(rect.center(), size / 2.0, color);
}

fn bold(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name("bold".into()))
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
