//! Who may connect: the laptop's own identity, paired phones, the pairing prompt, Wi-Fi discovery and USB setup.

use std::collections::HashMap;
use std::error::Error;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use rustls::client::danger::HandshakeSignatureValid;
use rustls::crypto::{CryptoProvider, verify_tls12_signature, verify_tls13_signature};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, UnixTime};
use rustls::server::danger::{ClientCertVerified, ClientCertVerifier};
use rustls::{DigitallySignedStruct, DistinguishedName, ServerConfig, SignatureScheme};

pub const SERVICE: &str = "_phonecam._tcp.local.";

fn dir() -> PathBuf {
    std::env::var_os("XDG_CONFIG_HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(std::env::var_os("HOME").unwrap_or_default()).join(".config"))
        .join("phonecam")
}

pub fn fingerprint(der: &[u8]) -> String {
    ring::digest::digest(&ring::digest::SHA256, der).as_ref().iter().map(|b| format!("{b:02x}")).collect()
}

/// Six digits both screens show; the same on both only if nobody sits in the middle. Must match the phone's pairingCode().
pub fn pairing_code(a: &str, b: &str) -> String {
    let (lo, hi) = if a < b { (a, b) } else { (b, a) };
    let d = ring::digest::digest(&ring::digest::SHA256, format!("{lo}{hi}").as_bytes());
    let n = u32::from_be_bytes(d.as_ref()[..4].try_into().unwrap()) % 1_000_000;
    format!("{:03} {:03}", n / 1000, n % 1000)
}

pub struct Identity {
    pub cert: CertificateDer<'static>,
    key: Vec<u8>,
    pub fingerprint: String,
}

/// Made once and kept, so paired phones recognise this laptop after every restart.
pub fn identity() -> Result<Identity, Box<dyn Error>> {
    use std::os::unix::fs::OpenOptionsExt;
    let (cert_path, key_path) = (dir().join("identity.crt"), dir().join("identity.key"));
    if !(cert_path.exists() && key_path.exists()) {
        std::fs::create_dir_all(dir())?;
        let made = rcgen::generate_simple_self_signed(vec!["phonecam".to_string()])?;
        std::fs::write(&cert_path, made.cert.der())?;
        let mut f = std::fs::OpenOptions::new().write(true).create(true).truncate(true).mode(0o600).open(&key_path)?;
        std::io::Write::write_all(&mut f, &made.signing_key.serialize_der())?;
    }
    let cert = std::fs::read(cert_path)?;
    let fingerprint = fingerprint(&cert);
    Ok(Identity { cert: CertificateDer::from(cert), key: std::fs::read(key_path)?, fingerprint })
}

/// TLS 1.3 only. Any phone certificate is accepted here; whether that phone is allowed is decided after, by its fingerprint.
// ring has no post-quantum key exchange; aws-lc-rs would, but needs cmake and a much heavier build
#[allow(deprecated)]
pub fn server_config(id: &Identity) -> Result<Arc<ServerConfig>, Box<dyn Error>> {
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let key = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(id.key.clone()));
    let config = ServerConfig::builder_with_provider(provider.clone())
        .with_protocol_versions(&[&rustls::version::TLS13])?
        .with_client_cert_verifier(Arc::new(AnyPhone(provider)))
        .with_single_cert(vec![id.cert.clone()], key)?;
    Ok(Arc::new(config))
}

#[derive(Debug)]
struct AnyPhone(Arc<CryptoProvider>);

impl ClientCertVerifier for AnyPhone {
    fn root_hint_subjects(&self) -> &[DistinguishedName] {
        &[]
    }
    fn verify_client_cert(&self, _: &CertificateDer<'_>, _: &[CertificateDer<'_>], _: UnixTime) -> Result<ClientCertVerified, rustls::Error> {
        Ok(ClientCertVerified::assertion())
    }
    // the phone must still prove it holds the key of the certificate it showed
    fn verify_tls12_signature(&self, m: &[u8], c: &CertificateDer<'_>, d: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls12_signature(m, c, d, &self.0.signature_verification_algorithms)
    }
    fn verify_tls13_signature(&self, m: &[u8], c: &CertificateDer<'_>, d: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls13_signature(m, c, d, &self.0.signature_verification_algorithms)
    }
    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.0.signature_verification_algorithms.supported_schemes()
    }
}

/// Paired phones, one per line: fingerprint, then name. The window edits the same file.
pub fn paired() -> Vec<(String, String)> {
    std::fs::read_to_string(dir().join("paired"))
        .unwrap_or_default()
        .lines()
        .filter_map(|l| l.split_once(' ').map(|(f, n)| (f.to_string(), n.to_string())))
        .collect()
}

fn save_paired(list: &[(String, String)]) -> std::io::Result<()> {
    std::fs::create_dir_all(dir())?;
    std::fs::write(dir().join("paired"), list.iter().map(|(f, n)| format!("{f} {n}\n")).collect::<String>())
}

pub fn add_paired(fp: &str, name: &str) -> std::io::Result<()> {
    let mut list: Vec<_> = paired().into_iter().filter(|(f, _)| f != fp).collect();
    list.push((fp.to_string(), name.replace('\n', " ")));
    save_paired(&list)
}

pub fn remove_paired(fp: &str) -> std::io::Result<()> {
    save_paired(&paired().into_iter().filter(|(f, _)| f != fp).collect::<Vec<_>>())
}

/// Desktop notification with Allow and Deny; a click is sent to `answer`, silence sends nothing.
pub fn ask_to_pair(phone: &str, code: &str, answer: std::sync::mpsc::Sender<bool>) {
    let (phone, code) = (phone.to_owned(), code.to_owned());
    std::thread::spawn(move || {
        let ask = || -> Result<(), Box<dyn Error>> {
            let conn = zbus::blocking::Connection::session()?;
            let rule = zbus::MatchRule::builder()
                .msg_type(zbus::message::Type::Signal)
                .interface("org.freedesktop.Notifications")?
                .member("ActionInvoked")?
                .build();
            // subscribed before showing it, so a very fast click is not missed
            let signals = zbus::blocking::MessageIterator::for_match_rule(rule, &conn, None)?;
            let proxy = zbus::blocking::Proxy::new(
                &conn,
                "org.freedesktop.Notifications",
                "/org/freedesktop/Notifications",
                "org.freedesktop.Notifications",
            )?;
            let hints: HashMap<&str, zbus::zvariant::Value> = HashMap::from([("urgency", zbus::zvariant::Value::U8(2))]);
            // some desktop helpers answer Notify with a bogus error before the real server does,
            // so the click is recognised by its own action key instead of the returned id
            if let Err(e) = proxy.call::<_, _, u32>(
                "Notify",
                &(
                    "PhoneCam",
                    0u32,
                    "phonecam",
                    format!("Allow {phone} to use Phone Cam?"),
                    format!("Check that the phone shows the same code: {code}"),
                    vec!["phonecam-allow", "Allow", "phonecam-deny", "Deny"],
                    hints,
                    60_000i32,
                ),
            ) {
                eprintln!("Pairing notification may not show: {e}");
            }
            let deadline = std::time::Instant::now() + Duration::from_secs(61);
            for msg in signals.flatten() {
                if std::time::Instant::now() > deadline {
                    break;
                }
                let allow = match msg.body().deserialize::<(u32, String)>() {
                    Ok((_, key)) if key == "phonecam-allow" => true,
                    Ok((_, key)) if key == "phonecam-deny" => false,
                    _ => continue,
                };
                let _ = answer.send(allow);
                break;
            }
            Ok(())
        };
        if let Err(e) = ask() {
            eprintln!("Could not show the pairing notification: {e}");
        }
    });
}

pub fn hostname() -> String {
    std::fs::read_to_string("/proc/sys/kernel/hostname").map(|h| h.trim().to_string()).unwrap_or_else(|_| "Linux".into())
}

/// Lets phones on the same Wi-Fi find this laptop by name. The fingerprint lets a phone pick the laptop it is paired with.
pub fn advertise(port: u16, fp: &str) -> Result<mdns_sd::ServiceDaemon, Box<dyn Error>> {
    let mdns = mdns_sd::ServiceDaemon::new()?;
    let host = hostname();
    let props = [("fp", &fp[..16]), ("name", host.as_str())];
    let info = mdns_sd::ServiceInfo::new(SERVICE, &host, &format!("{host}.local."), "", port, &props[..])?.enable_addr_auto();
    mdns.register(info)?;
    Ok(mdns)
}

/// Forwards the phone's localhost port to this laptop over the cable each time a phone with USB debugging appears.
/// `adb track-devices` blocks until something changes, so this costs nothing while idle.
pub fn watch_usb(port: u16, log: impl Fn(String) + Send + 'static) {
    std::thread::spawn(move || {
        loop {
            let child = std::process::Command::new("adb")
                .arg("track-devices")
                .stdout(std::process::Stdio::piped())
                .stderr(std::process::Stdio::null())
                .spawn();
            let Ok(mut child) = child else { return };
            let mut out = child.stdout.take().unwrap();
            let mut ready: Vec<String> = Vec::new();
            loop {
                // each update: four hex digits of length, then "serial\tstate" lines
                let mut len = [0u8; 4];
                if std::io::Read::read_exact(&mut out, &mut len).is_err() {
                    break;
                }
                let Ok(n) = usize::from_str_radix(std::str::from_utf8(&len).unwrap_or(""), 16) else { break };
                let mut body = vec![0u8; n];
                if std::io::Read::read_exact(&mut out, &mut body).is_err() {
                    break;
                }
                let now: Vec<String> = String::from_utf8_lossy(&body)
                    .lines()
                    .filter_map(|l| l.split_once('\t'))
                    .filter(|(_, state)| *state == "device")
                    .map(|(serial, _)| serial.to_string())
                    .collect();
                for serial in now.iter().filter(|s| !ready.contains(s)) {
                    let spec = format!("tcp:{port}");
                    let ok = std::process::Command::new("adb")
                        .args(["-s", serial, "reverse", &spec, &spec])
                        .output()
                        .is_ok_and(|o| o.status.success());
                    if ok {
                        log(format!("USB ready on {serial}"));
                    }
                }
                ready = now;
            }
            let _ = child.kill();
            let _ = child.wait();
            // adb server restarted or went away; try again shortly
            std::thread::sleep(Duration::from_secs(5));
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn code_is_symmetric_and_stable() {
        let (a, b) = (fingerprint(b"laptop"), fingerprint(b"phone"));
        assert_eq!(pairing_code(&a, &b), pairing_code(&b, &a));
        // the phone app checks against this same value
        assert_eq!(pairing_code("aa", "bb"), pairing_code_vector());
        assert_eq!(pairing_code("aa", "bb").len(), 7);
    }

    fn pairing_code_vector() -> String {
        let d = ring::digest::digest(&ring::digest::SHA256, b"aabb");
        let n = u32::from_be_bytes(d.as_ref()[..4].try_into().unwrap()) % 1_000_000;
        format!("{:03} {:03}", n / 1000, n % 1000)
    }
}
