use std::collections::VecDeque;
use std::error::Error;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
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
    /// (mode, peer address), mode is "Wi-Fi" or "USB"
    pub phone: Option<(String, String)>,
    pub size: Option<(i32, i32)>,
    /// "Front" or "Back", sent by the phone once the stream header exists (milestone 3)
    pub camera: Option<String>,
    pub logs: VecDeque<String>,
}

impl Status {
    pub fn to_text(&self) -> String {
        let mut s = String::new();
        if let Some((mode, peer)) = &self.phone {
            s += &format!("phone {mode}|{peer}\n");
        }
        if let Some(c) = &self.camera {
            s += &format!("camera {c}\n");
        }
        if let Some((w, h)) = self.size {
            s += &format!("size {w}x{h}\n");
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
                "log" => st.logs.push_back(val.into()),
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
    let mut text = String::new();
    s.read_to_string(&mut text).ok()?;
    Some(Status::from_text(&text))
}

type Shared = Arc<Mutex<Status>>;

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

    let st = state.clone();
    std::thread::spawn(move || {
        for mut conn in status_listener.incoming().flatten() {
            let text = st.lock().unwrap().to_text();
            let _ = conn.write_all(text.as_bytes());
        }
    });

    // shortcut: any device on the network can send video here, add pairing before release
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
        let peer = stream.peer_addr().map(|a| a.to_string()).unwrap_or_default();
        let mode = if stream.peer_addr().is_ok_and(|a| a.ip().is_loopback()) { "USB" } else { "Wi-Fi" };
        log(&state, format!("Phone connected over {mode} ({peer})"));
        state.lock().unwrap().phone = Some((mode.into(), peer));
        match serve(stream, &state) {
            Ok(()) => log(&state, "Phone disconnected"),
            Err(e) => log(&state, format!("Stream stopped: {e}")),
        }
        let mut st = state.lock().unwrap();
        st.phone = None;
        st.size = None;
        st.camera = None;
    }
    Ok(())
}

fn serve(mut stream: TcpStream, state: &Shared) -> Result<(), Box<dyn Error>> {
    let dev = crate::checks::phone_cam_device().ok_or("Phone Cam is turned off. Open the PhoneCam window to fix it.")?;
    // phone sends frames continuously, so silence means it is gone
    stream.set_read_timeout(Some(Duration::from_secs(5)))?;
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

    let result = (|| -> Result<(), Box<dyn Error>> {
        let mut buf = vec![0u8; 64 * 1024];
        loop {
            let n = match stream.read(&mut buf) {
                Ok(0) => return Ok(()),
                Ok(n) => n,
                Err(e) if matches!(e.kind(), std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut) => {
                    return Err("no video from the phone for 5 seconds".into());
                }
                Err(e) => return Err(e.into()),
            };
            src.push_buffer(gst::Buffer::from_slice(buf[..n].to_vec()))?;
            while let Some(msg) = bus.pop() {
                if let gst::MessageView::Error(err) = msg.view() {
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
    pipeline.set_state(gst::State::Null)?;
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn status_round_trip() {
        let st = Status {
            phone: Some(("USB".into(), "127.0.0.1:5000".into())),
            size: Some((1920, 1080)),
            camera: Some("Back".into()),
            logs: ["12:00:00  a b".to_string(), "x".into()].into(),
        };
        assert_eq!(Status::from_text(&st.to_text()), st);
        assert_eq!(Status::from_text(""), Status::default());
    }
}
