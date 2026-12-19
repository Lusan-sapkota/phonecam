use std::collections::VecDeque;
use std::error::Error;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::Arc as StdArc;
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use gstreamer as gst;
use gst::prelude::*;

pub const PORT: u16 = 47800;
const MAX_LOGS: usize = 300;

#[derive(Default, Clone, Debug, PartialEq)]
pub struct Status {
    /// (mode, phone name), mode is "Wi-Fi" or "USB"
    pub phone: Option<(String, String)>,
    /// (phone name, code) while a new phone waits for Allow
    pub pairing: Option<(String, String)>,
    pub size: Option<(i32, i32)>,
    /// "Front" or "Back", sent by the phone once the stream header exists (milestone 3)
    pub camera: Option<String>,
    /// the phone's settings as it describes them, one control per line, see the phone's describeControls()
    pub controls: Vec<String>,
    pub logs: VecDeque<String>,
}

impl Status {
    pub fn to_text(&self) -> String {
        let mut s = String::new();
        if let Some((mode, peer)) = &self.phone {
            s += &format!("phone {mode}|{peer}\n");
        }
        if let Some((name, code)) = &self.pairing {
            s += &format!("pairing {name}|{code}\n");
        }
        if let Some(c) = &self.camera {
            s += &format!("camera {c}\n");
        }
        if let Some((w, h)) = self.size {
            s += &format!("size {w}x{h}\n");
        }
        for c in &self.controls {
            s += &format!("control {c}\n");
        }
        for l in &self.logs {
            s += &format!("log {l}\n");
        }
        s
    }

    pub fn from_text(text: &str) -> Status {
        let mut st = Status::default();
        for line in text.lines() {
            let (key, val) = line.split_once(' ').unwrap_or((line, ""));
            match key {
                "phone" => st.phone = val.split_once('|').map(|(m, p)| (m.into(), p.into())),
                "size" => st.size = val.split_once('x').and_then(|(w, h)| Some((w.parse().ok()?, h.parse().ok()?))),
                "camera" => st.camera = Some(val.into()),
                "pairing" => st.pairing = val.split_once('|').map(|(n, c)| (n.into(), c.into())),
                "log" => st.logs.push_back(val.into()),
                "control" => st.controls.push(val.into()),
                _ => {}
            }
        }
        st
    }
}

pub fn socket_path() -> PathBuf {
    let dir = std::env::var_os("XDG_RUNTIME_DIR").map(PathBuf::from).unwrap_or_else(std::env::temp_dir);
    dir.join("phonecam.sock")
}

/// Asks the running daemon for its status. None if it is not running.
pub fn fetch() -> Option<Status> {
    let mut s = UnixStream::connect(socket_path()).ok()?;
    s.set_read_timeout(Some(Duration::from_secs(1))).ok()?;
    s.shutdown(std::net::Shutdown::Write).ok()?;
    let mut text = String::new();
    s.read_to_string(&mut text).ok()?;
    Some(Status::from_text(&text))
}

/// Tells the daemon `allow` or `deny` for a phone waiting to pair, or `react <name>`, from the window.
pub fn command(cmd: &str) {
    if let Ok(mut s) = UnixStream::connect(socket_path()) {
        let _ = s.write_all(format!("{cmd}\n").as_bytes());
        let _ = s.shutdown(std::net::Shutdown::Write);
        let _ = s.read_to_end(&mut Vec::new());
    }
}

/// What the phone can draw over the picture; the phone ignores names it does not know.
/// Name and icon of each reaction; icons are Noto Color Emoji, the same art the phone shows.
pub const REACTIONS: [(&str, &[u8]); 8] = [
    ("like", include_bytes!("../assets/reactions/like.png")),
    ("dislike", include_bytes!("../assets/reactions/dislike.png")),
    ("love", include_bytes!("../assets/reactions/love.png")),
    ("balloons", include_bytes!("../assets/reactions/balloons.png")),
    ("confetti", include_bytes!("../assets/reactions/confetti.png")),
    ("fireworks", include_bytes!("../assets/reactions/fireworks.png")),
    ("rain", include_bytes!("../assets/reactions/rain.png")),
    ("lasers", include_bytes!("../assets/reactions/lasers.png")),
];

/// Floats a reaction over the live picture. Does nothing while no phone is live.
pub fn react(name: &str) {
    if REACTIONS.iter().any(|(n, _)| *n == name) {
        to_phone(format!("REACT {name}"));
    }
}

/// Changes one of the phone's settings; the phone checks the value itself.
pub fn set_control(key: &str, value: &str) {
    let clean = |s: &str| !s.is_empty() && s.len() <= 40 && s.chars().all(|c| c.is_ascii_alphanumeric() || "._-".contains(c));
    if clean(key) && clean(value) {
        to_phone(format!("SET {key} {value}"));
    }
}

fn to_phone(line: String) {
    if let Some(tx) = OUTBOX.lock().unwrap().as_ref() {
        let _ = tx.send(line);
    }
}

pub type Shared = Arc<Mutex<Status>>;

fn log(state: &Shared, msg: impl AsRef<str>) {
    let msg = msg.as_ref().replace('\n', " ");
    let time = gst::glib::DateTime::now_local().ok().and_then(|t| t.format("%H:%M:%S").ok()).unwrap_or_default();
    eprintln!("{msg}");
    let mut st = state.lock().unwrap();
    st.logs.push_back(format!("{time}  {msg}"));
    if st.logs.len() > MAX_LOGS {
        st.logs.pop_front();
    }
}

pub fn run() -> Result<(), Box<dyn Error>> {
    let path = socket_path();
    if UnixStream::connect(&path).is_ok() {
        return Err("PhoneCam is already running.".into());
    }
    let _ = std::fs::remove_file(&path);
    let status_listener = UnixListener::bind(&path)?;
    let state = Shared::default();

    for c in crate::checks::run() {
        match c.problem {
            None => log(&state, format!("Check {}: OK", c.name)),
            Some(p) => log(&state, format!("Check {}: {p}", c.name)),
        }
    }

    let tray = crate::tray::spawn(state.clone()).inspect_err(|e| log(&state, format!("No tray icon: {e}"))).ok();

    let st = state.clone();
    std::thread::spawn(move || {
        for mut conn in status_listener.incoming().flatten() {
            let text = st.lock().unwrap().to_text();
            let _ = conn.write_all(text.as_bytes());
            // a client may then say allow or deny; the socket sits in the user's private runtime folder
            let _ = conn.set_read_timeout(Some(Duration::from_secs(1)));
            let mut said = String::new();
            let _ = (&conn).take(128).read_to_string(&mut said);
            let answer = match said.trim() {
                "allow" => true,
                "deny" => false,
                other => {
                    if let Some(name) = other.strip_prefix("react ") {
                        react(name);
                    } else if let Some((key, value)) = other.strip_prefix("set ").and_then(|kv| kv.split_once(' ')) {
                        set_control(key, value);
                    }
                    continue;
                }
            };
            if let Some(tx) = PAIR_ANSWER.lock().unwrap().as_ref() {
                let _ = tx.send(answer);
            }
        }
    });

    let id = StdArc::new(crate::link::identity()?);
    let tls = crate::link::server_config(&id)?;
    let _mdns = crate::link::advertise(PORT, &id.fingerprint).inspect_err(|e| log(&state, format!("Wi-Fi discovery is off: {e}"))).ok();
    {
        let st = state.clone();
        crate::link::watch_usb(PORT, move |m| log(&st, m));
    }

    let listener = TcpListener::bind(("0.0.0.0", PORT))?;
    log(&state, format!("Waiting for the phone on port {PORT}"));
    for stream in listener.incoming() {
        let stream = match stream {
            Ok(s) => s,
            Err(e) => {
                log(&state, format!("Connection failed: {e}"));
                continue;
            }
        };
        // adb reverse arrives from localhost; the cable and Android's USB debugging prompt already proved it is yours
        let usb = stream.peer_addr().is_ok_and(|a| a.ip().is_loopback());
        let (tls, id, state, tray) = (tls.clone(), id.clone(), state.clone(), tray.clone());
        // one thread per phone, so a second phone hears "busy" instead of hanging
        std::thread::spawn(move || {
            let refresh = || {
                if let Some(t) = &tray {
                    t.update(|_| {});
                }
            };
            match serve(stream, usb, &tls, &id, &state, &refresh) {
                Ok(()) => log(&state, "Phone disconnected"),
                Err(e) => log(&state, format!("Stream stopped: {e}")),
            }
        });
    }
    Ok(())
}

/// Lines for the live phone: reactions and setting changes.
static OUTBOX: Mutex<Option<std::sync::mpsc::Sender<String>>> = Mutex::new(None);

static PAIR_ANSWER: Mutex<Option<std::sync::mpsc::Sender<bool>>> = Mutex::new(None);

static CLAIMED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// Phone Cam is one camera, so one phone at a time holds it; dropping this frees it and clears the status.
struct Claim<'a>(&'a Shared, &'a dyn Fn());

impl<'a> Claim<'a> {
    fn take(state: &'a Shared, refresh: &'a dyn Fn()) -> Option<Self> {
        (!CLAIMED.swap(true, std::sync::atomic::Ordering::SeqCst)).then_some(Claim(state, refresh))
    }
}

impl Drop for Claim<'_> {
    fn drop(&mut self) {
        let mut st = self.0.lock().unwrap();
        st.phone = None;
        st.pairing = None;
        st.size = None;
        st.camera = None;
        st.controls.clear();
        drop(st);
        (self.1)();
        CLAIMED.store(false, std::sync::atomic::Ordering::SeqCst);
    }
}

type Tls = rustls::StreamOwned<rustls::ServerConnection, TcpStream>;

fn read_line(s: &mut Tls) -> Result<String, Box<dyn Error>> {
    let mut line = Vec::new();
    let mut b = [0u8; 1];
    while line.len() < 256 {
        s.read_exact(&mut b)?;
        if b[0] == b'\n' {
            return Ok(String::from_utf8_lossy(&line).into_owned());
        }
        line.push(b[0]);
    }
    Err("line too long".into())
}

fn send(s: &mut Tls, line: &str) -> std::io::Result<()> {
    s.write_all(format!("{line}\n").as_bytes())?;
    s.flush()
}

/// TLS handshake, then HELLO from the phone. A phone that is not paired (or says it lost the pairing) needs Allow first.
fn serve(
    mut tcp: TcpStream,
    usb: bool,
    tls: &StdArc<rustls::ServerConfig>,
    id: &crate::link::Identity,
    state: &Shared,
    refresh: &dyn Fn(),
) -> Result<(), Box<dyn Error>> {
    // phone sends frames continuously, so silence means it is gone
    tcp.set_read_timeout(Some(Duration::from_secs(5)))?;
    let mut conn = rustls::ServerConnection::new(tls.clone())?;
    while conn.is_handshaking() {
        conn.complete_io(&mut tcp)?;
    }
    let phone_fp = conn
        .peer_certificates()
        .and_then(|c| c.first())
        .map(|c| crate::link::fingerprint(c))
        .ok_or("the phone sent no certificate")?;
    let mut s = rustls::StreamOwned::new(conn, tcp);

    let hello = read_line(&mut s)?;
    let mut parts = hello.splitn(4, ' ');
    let (Some("HELLO"), Some("1"), Some(known), Some(name)) = (parts.next(), parts.next(), parts.next(), parts.next()) else {
        return Err("not a PhoneCam phone".into());
    };
    let laptop = crate::link::hostname();
    let Some(_claim) = Claim::take(state, refresh) else {
        let _ = send(&mut s, &format!("BUSY {laptop}"));
        return Err(format!("{name} waits, another phone is live").into());
    };
    let paired = crate::link::paired().iter().any(|(f, _)| *f == phone_fp);
    if !(usb || (known == "known" && paired)) {
        let code = crate::link::pairing_code(&id.fingerprint, &phone_fp);
        send(&mut s, &format!("PAIR {laptop}"))?;
        log(state, format!("{name} wants to connect, code {code}"));
        state.lock().unwrap().pairing = Some((name.into(), code.clone()));
        refresh();
        // the notification and the window's buttons both answer here, whichever comes first
        let (tx, rx) = std::sync::mpsc::channel();
        *PAIR_ANSWER.lock().unwrap() = Some(tx.clone());
        crate::link::ask_to_pair(name, &code, tx);
        let allowed = rx.recv_timeout(Duration::from_secs(60)).unwrap_or(false);
        *PAIR_ANSWER.lock().unwrap() = None;
        state.lock().unwrap().pairing = None;
        refresh();
        if !allowed {
            let _ = send(&mut s, "DENIED");
            return Err(format!("{name} was not allowed").into());
        }
        // the phone must also confirm the code, or a fake laptop in the middle could see the video
        s.sock.set_read_timeout(Some(Duration::from_secs(60)))?;
        if read_line(&mut s)? != "CONFIRM" {
            return Err(format!("{name} cancelled pairing").into());
        }
        s.sock.set_read_timeout(Some(Duration::from_secs(5)))?;
        crate::link::add_paired(&phone_fp, name)?;
        log(state, format!("Paired with {name}"));
    } else if usb && !paired {
        // the cable proves it is the owner's phone, so Wi-Fi works later without asking
        crate::link::add_paired(&phone_fp, name)?;
    }
    send(&mut s, &format!("OK {laptop}"))?;
    let mode = if usb { "USB" } else { "Wi-Fi" };
    log(state, format!("{name} connected over {mode}"));
    state.lock().unwrap().phone = Some((mode.into(), name.into()));
    refresh();
    stream_video(s, state)
}

/// The decoder feeding Phone Cam. It outlives a phone's connection, see [park].
struct Output {
    pipeline: gst::Pipeline,
    src: gstreamer_app::AppSrc,
    sink_pad: gst::Pad,
    bus: gst::Bus,
    dev: PathBuf,
}

static PARKED: Mutex<Option<(Output, std::time::Instant)>> = Mutex::new(None);
const KEEP_OPEN: Duration = Duration::from_secs(15);

fn open_output() -> Result<Output, Box<dyn Error>> {
    if let Some((out, _)) = PARKED.lock().unwrap().take() {
        return Ok(out);
    }
    let dev = crate::checks::phone_cam_device().ok_or("Phone Cam is turned off. Open the PhoneCam window to fix it.")?;
    let pipeline = gst::parse::launch(&format!(
        "appsrc name=src is-live=true do-timestamp=true format=time caps=video/x-h264,stream-format=byte-stream \
         ! h264parse ! avdec_h264 ! videoconvert ! video/x-raw,format=YUY2 ! v4l2sink name=sink device={} sync=false",
        dev.display()
    ))?
    .downcast::<gst::Pipeline>()
    .map_err(|_| "not a pipeline")?;
    let src = pipeline.by_name("src").unwrap().downcast::<gstreamer_app::AppSrc>().unwrap();
    let sink_pad = pipeline.by_name("sink").unwrap().static_pad("sink").unwrap();
    let bus = pipeline.bus().unwrap();
    pipeline.set_state(gst::State::Playing)?;
    Ok(Output { pipeline, src, sink_pad, bus, dev })
}

/// Keeps Phone Cam open for a while after the phone drops, so a call app does not turn the camera off
/// when the phone reconnects after a Wi-Fi hiccup; it shows the last frame meanwhile.
fn park(out: Output) {
    *PARKED.lock().unwrap() = Some((out, std::time::Instant::now()));
    std::thread::spawn(|| {
        std::thread::sleep(KEEP_OPEN);
        let mut parked = PARKED.lock().unwrap();
        if parked.as_ref().is_some_and(|(_, at)| at.elapsed() >= KEEP_OPEN)
            && let Some((out, _)) = parked.take()
        {
            let _ = out.pipeline.set_state(gst::State::Null);
        }
    });
}

fn stream_video(mut stream: Tls, state: &Shared) -> Result<(), Box<dyn Error>> {
    let out = open_output()?;
    let Output { src, sink_pad, bus, dev, .. } = &out;
    let mut broken = false;
    let (outbox, to_send) = std::sync::mpsc::channel::<String>();
    *OUTBOX.lock().unwrap() = Some(outbox);

    let result = (|| -> Result<(), Box<dyn Error>> {
        loop {
            // each message: 1 byte type (1 video, 2 camera name), 4 bytes length, then the payload
            let mut head = [0u8; 5];
            let read = stream.read_exact(&mut head).and_then(|_| {
                let len = u32::from_be_bytes(head[1..].try_into().unwrap()) as usize;
                if len > 8 << 20 {
                    return Err(std::io::Error::other("message too large"));
                }
                let mut payload = vec![0u8; len];
                stream.read_exact(&mut payload).map(|_| payload)
            });
            let payload = match read {
                Ok(p) => p,
                Err(e) if e.kind() == std::io::ErrorKind::UnexpectedEof => return Ok(()),
                Err(e) if matches!(e.kind(), std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut) => {
                    return Err("no video from the phone for 5 seconds".into());
                }
                Err(e) => return Err(e.into()),
            };
            match head[0] {
                1 => {
                    src.push_buffer(gst::Buffer::from_slice(payload))?;
                }
                2 => state.lock().unwrap().camera = Some(String::from_utf8_lossy(&payload).into_owned()),
                3 => state.lock().unwrap().controls = String::from_utf8_lossy(&payload).lines().map(String::from).collect(),
                _ => {}
            }
            // frames arrive many times a second, so a reaction or setting goes out almost at once
            while let Ok(line) = to_send.try_recv() {
                send(&mut stream, &line)?;
            }
            while let Some(msg) = bus.pop() {
                if let gst::MessageView::Error(err) = msg.view() {
                    broken = true;
                    return Err(err.error().to_string().into());
                }
            }
            if state.lock().unwrap().size.is_none()
                && let Some(s) = sink_pad.current_caps().as_ref().and_then(|c| c.structure(0))
                && let (Ok(w), Ok(h)) = (s.get::<i32>("width"), s.get::<i32>("height"))
            {
                state.lock().unwrap().size = Some((w, h));
                log(state, format!("Showing {w}x{h} on {}", dev.display()));
            }
        }
    })();
    *OUTBOX.lock().unwrap() = None;
    if broken {
        out.pipeline.set_state(gst::State::Null)?;
    } else {
        park(out);
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn status_round_trip() {
        let st = Status {
            phone: Some(("USB".into(), "Nothing Phone (3a)".into())),
            pairing: Some(("Pixel 8".into(), "482 193".into())),
            size: Some((1920, 1080)),
            camera: Some("Back".into()),
            controls: vec!["zoom\tslider\tZoom\t1.0\t1.0;8.0".into(), "\tsection\tEffects\t\t".into()],
            logs: ["12:00:00  a b".to_string(), "x".into()].into(),
        };
        assert_eq!(Status::from_text(&st.to_text()), st);
        assert_eq!(Status::from_text(""), Status::default());
    }
}
