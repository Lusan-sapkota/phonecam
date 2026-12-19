mod checks;
mod daemon;
mod link;
mod tray;
mod window;

fn main() {
    if let Err(e) = gstreamer::init() {
        eprintln!("GStreamer failed to start: {e}");
        std::process::exit(1);
    }
    let result = match std::env::args().nth(1).as_deref() {
        Some("daemon") => daemon::run(),
        None => window::run(),
        Some(other) => Err(format!("Unknown command '{other}'. Use 'phonecam' or 'phonecam daemon'.").into()),
    };
    if let Err(e) = result {
        eprintln!("{e}");
        std::process::exit(1);
    }
}
