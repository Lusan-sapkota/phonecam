package com.lusansapkota.phonecam

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal
import kotlin.concurrent.thread

private const val TAG = "PhoneCamLink"
private const val PORT = 47800
private const val SERVICE = "_phonecam._tcp"
private const val KEY_ALIAS = "phonecam"

sealed interface LinkState {
    data object Searching : LinkState
    data class Pairing(val laptop: String, val code: String) : LinkState
    data class Live(val laptop: String, val usb: Boolean = false) : LinkState
    data class Denied(val laptop: String) : LinkState
    /** The laptop is showing another phone; Phone Cam is one camera. */
    data class Busy(val laptop: String) : LinkState
}

/** [host] is where it was last reached, tried first because Wi-Fi often drops the replies to a search. */
data class Laptop(val fingerprint: String, val name: String, val host: String? = null)

object Link {
    var state by mutableStateOf<LinkState?>(null)
        internal set
    /** What the link is doing right now, so a failed connection can be explained. */
    var detail by mutableStateOf<String?>(null)
        internal set
    @Volatile internal var pendingConfirm: CompletableFuture<Boolean>? = null

    /** The user saw the same code on both screens. */
    fun confirm(same: Boolean) {
        pendingConfirm?.complete(same)
    }

    fun laptops(context: Context): List<Laptop> =
        settings(context).getStringSet("laptops", emptySet())!!.mapNotNull {
            val p = it.split('|', limit = 3)
            when (p.size) {
                3 -> Laptop(p[0], p[2], p[1].ifEmpty { null })
                2 -> Laptop(p[0], p[1])
                else -> null
            }
        }.sortedBy { it.name }

    fun forget(context: Context, laptop: Laptop) = saveLaptops(context, laptops(context) - laptop)

    internal fun remember(context: Context, laptop: Laptop) =
        saveLaptops(context, laptops(context).filter { it.fingerprint != laptop.fingerprint } + laptop)

    private fun saveLaptops(context: Context, list: List<Laptop>) {
        settings(context).edit().putStringSet("laptops", list.map { "${it.fingerprint}|${it.host.orEmpty()}|${it.name}" }.toSet()).apply()
    }
}

fun fingerprint(der: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02x".format(it) }

/** Must match pairing_code() in the laptop's link.rs. */
fun pairingCode(a: String, b: String): String {
    val (lo, hi) = if (a < b) a to b else b to a
    val d = MessageDigest.getInstance("SHA-256").digest((lo + hi).toByteArray())
    val n = (ByteBuffer.wrap(d).int.toLong() and 0xFFFFFFFFL) % 1_000_000
    return "%03d %03d".format(n / 1000, n % 1000)
}

/** The phone's TLS key lives in the Android keystore and never leaves it. */
private fun identity(): Pair<PrivateKey, X509Certificate> {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    if (!ks.containsAlias(KEY_ALIAS)) {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                    .setCertificateSubject(X500Principal("CN=PhoneCam"))
                    .setCertificateSerialNumber(BigInteger.ONE)
                    .setCertificateNotBefore(Date(0))
                    .setCertificateNotAfter(Date(4102444800000))
                    .build()
            )
            generateKeyPair()
        }
    }
    return ks.getKey(KEY_ALIAS, null) as PrivateKey to ks.getCertificate(KEY_ALIAS) as X509Certificate
}

@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
private fun sslContext(key: PrivateKey, cert: X509Certificate): SSLContext {
    val keys = object : X509ExtendedKeyManager() {
        override fun chooseClientAlias(t: Array<out String>?, i: Array<out Principal>?, s: Socket?) = KEY_ALIAS
        override fun chooseEngineClientAlias(t: Array<out String>?, i: Array<out Principal>?, e: SSLEngine?) = KEY_ALIAS
        override fun getCertificateChain(alias: String?) = arrayOf(cert)
        override fun getPrivateKey(alias: String?) = key
        override fun getClientAliases(t: String?, i: Array<out Principal>?) = arrayOf(KEY_ALIAS)
        override fun getServerAliases(t: String?, i: Array<out Principal>?) = null
        override fun chooseServerAlias(t: String?, i: Array<out Principal>?, s: Socket?) = null
    }
    // laptops have no CA-signed certificate; they are trusted by fingerprint after pairing instead
    val anyLaptop = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw IOException("not a server")
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }
    return SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(keys), arrayOf(anyLaptop), null) }
}

private val main = android.os.Handler(android.os.Looper.getMainLooper())

private class Target(val host: InetAddress, val port: Int, val name: String?, val fpPrefix: String? = null)

/** Finds the laptop, pairs once, then sends the camera picture as H.264 until stopped. */
class Streamer(private val context: Context, private val wifi: Boolean, private val processor: EffectProcessor) {
    @Volatile private var running = true
    @Volatile private var socket: Socket? = null
    private val worker = thread(name = "stream") { loop() }

    fun stop() {
        running = false
        Link.confirm(false)
        runCatching { socket?.close() }
        worker.interrupt()
    }

    private fun loop() {
        val (key, cert) = identity()
        val myFp = fingerprint(cert.encoded)
        val tls = sslContext(key, cert)
        var again: Target? = null
        try {
            while (running) {
                Link.state = LinkState.Searching
                var wait = 2000L
                try {
                    val (t, raw) = again?.let { open(it) } ?: find() ?: (null to null)
                    again = null
                    if (t != null && raw != null && session(t, raw, tls, myFp)) {
                        again = t
                        wait = 0
                    }
                } catch (e: Exception) {
                    if (running) {
                        Log.i(TAG, "Link dropped: $e")
                        Link.detail = "Connection dropped: ${e.message ?: e.javaClass.simpleName}"
                    }
                } finally {
                    CameraService.laptopConnected = false
                    runCatching { socket?.close() }
                }
                if (Link.state is LinkState.Denied || Link.state is LinkState.Busy) wait = 10_000
                try {
                    Thread.sleep(wait)
                } catch (_: InterruptedException) {
                }
            }
        } finally {
            Link.state = null
            Link.detail = null
        }
    }

    /** A connected laptop: over the cable, at a paired laptop's last address, or one found by the search. */
    private fun find(): Pair<Target, Socket>? {
        if (!wifi) {
            Link.detail = "Waiting for the laptop over USB"
            return open(Target(InetAddress.getLoopbackAddress(), PORT, null))
        }
        val paired = Link.laptops(context)
        for (l in paired) {
            val host = l.host ?: continue
            Link.detail = "Trying ${l.name} at $host"
            open(Target(InetAddress.getByName(host), PORT, l.name))?.let { return it }
        }
        Link.detail = "Looking for laptops on this Wi-Fi"
        val found = search().sortedByDescending { t -> paired.any { t.fpPrefix != null && it.fingerprint.startsWith(t.fpPrefix) } }
        for (t in found) {
            Link.detail = "Found ${t.name} at ${t.host.hostAddress}"
            open(t)?.let { return it }
        }
        Link.detail = if (paired.any { it.host != null }) "Paired laptops did not answer. Is PhoneCam running on the laptop?"
        else "Looking for laptops on this Wi-Fi"
        return null
    }

    private fun open(t: Target): Pair<Target, Socket>? {
        val raw = Socket().also { socket = it }
        return try {
            raw.connect(InetSocketAddress(t.host, t.port), 1500)
            t to raw
        } catch (e: IOException) {
            runCatching { raw.close() }
            null
        }
    }

    /**
     * Asks the Wi-Fi which laptops run PhoneCam. Sent from an ordinary port, so laptops answer this phone
     * directly instead of by multicast, which Wi-Fi often drops.
     */
    private fun search(): List<Target> {
        val found = LinkedHashMap<InetAddress, Target>()
        DatagramSocket().use { udp ->
            wifiNetwork()?.bindSocket(udp)
            udp.soTimeout = 300
            val query = mdnsQuery()
            val group = InetAddress.getByName("224.0.0.251")
            val buf = ByteArray(9000)
            repeat(3) {
                udp.send(DatagramPacket(query, query.size, group, 5353))
                val deadline = System.currentTimeMillis() + 600
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        udp.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val reply = buf.copyOf(packet.length)
                    if (txt(reply, "fp") == null) continue
                    found[packet.address] = Target(packet.address, PORT, txt(reply, "name") ?: packet.address.hostAddress, txt(reply, "fp"))
                }
                if (found.isNotEmpty()) return found.values.toList()
            }
        }
        return found.values.toList()
    }

    @Suppress("DEPRECATION")
    private fun wifiNetwork(): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    /** True when it ended only because the picture size changed, so the same laptop is tried again at once. */
    private fun session(t: Target, raw: Socket, tls: SSLContext, myFp: String): Boolean {
        raw.tcpNoDelay = true
        val s = tls.socketFactory.createSocket(raw, t.host.hostAddress, t.port, true) as SSLSocket
        socket = s
        s.soTimeout = 10_000
        s.startHandshake()
        val laptopFp = fingerprint(s.session.peerCertificates[0].encoded)
        val saved = Link.laptops(context).find { it.fingerprint == laptopFp }
        val input = s.inputStream
        val out = s.outputStream.buffered()
        writeLine(out, "HELLO 1 ${if (saved != null) "known" else "new"} ${deviceName(context)}")
        var reply = readLine(input)
        if (reply.startsWith("BUSY ")) {
            Link.state = LinkState.Busy(reply.removePrefix("BUSY "))
            return false
        }
        if (reply.startsWith("PAIR ")) {
            val confirm = CompletableFuture<Boolean>()
            Link.pendingConfirm = confirm
            Link.state = LinkState.Pairing(reply.removePrefix("PAIR "), pairingCode(myFp, laptopFp))
            Link.detail = "Waiting for Pair here and Allow on the laptop"
            s.soTimeout = 70_000
            val same = runCatching { confirm.get(60, TimeUnit.SECONDS) }.getOrDefault(false)
            Link.pendingConfirm = null
            if (!same || !running) return false
            writeLine(out, "CONFIRM")
            reply = readLine(input)
            s.soTimeout = 10_000
        }
        if (reply.startsWith("DENIED")) {
            val name = (Link.state as? LinkState.Pairing)?.laptop ?: ""
            Link.state = LinkState.Denied(name)
            Link.detail = "$name said no. It asks again in a few seconds."
            return false
        }
        if (!reply.startsWith("OK ")) throw IOException("unexpected reply")
        // the cable's address means nothing on Wi-Fi, so it keeps the last Wi-Fi one
        val host = if (t.host.isLoopbackAddress) saved?.host else t.host.hostAddress
        val laptop = Laptop(laptopFp, reply.removePrefix("OK "), host)
        Link.remember(context, laptop)
        Link.state = LinkState.Live(laptop.name, t.host.isLoopbackAddress)
        Link.detail = if (t.host.isLoopbackAddress) "Sending video over USB" else "Sending video to ${t.host.hostAddress}"
        CameraService.laptopConnected = true
        // the laptop may now send reactions at any time, and silence from it is normal
        s.soTimeout = 0
        thread(name = "link-read") {
            try {
                while (true) {
                    val line = readLine(input)
                    if (line.startsWith("REACT ")) {
                        Reaction.entries.find { it.wire == line.removePrefix("REACT ") }?.let(processor::react)
                    }
                    if (line.startsWith("SET ")) {
                        val (key, value) = line.removePrefix("SET ").split(' ', limit = 2).takeIf { it.size == 2 } ?: continue
                        main.post { applyRemote(context, key, value) }
                    }
                }
            } catch (_: IOException) {
            }
        }
        // Wi-Fi saves power by holding packets back, which shows as lag
        val lock = if (t.host.isLoopbackAddress) null else context.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "phonecam:stream")
            .apply { setReferenceCounted(false); acquire() }
        try {
            return encode(out)
        } finally {
            lock?.release()
        }
    }
    private fun encode(out: OutputStream): Boolean {
        var frame: Size? = processor.frameSize
        while (frame == null && running) {
            Thread.sleep(100)
            frame = processor.frameSize
        }
        if (frame == null) return false
        val size = streamSize(frame)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, if (size.width * size.height > 1280 * 720) 8_000_000 else 4_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // a laptop that joins late or drops a frame recovers at the next key frame
            setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = codec.createInputSurface()
        codec.start()
        processor.setEncoder(surface, size)
        // the screen stays upright like a camera app; only the stream turns with the phone
        val tilt = object : OrientationEventListener(context) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                val now = processor.turn * 90
                // a little past halfway before switching, so a phone near 45 degrees does not flicker
                val off = ((degrees - now + 540) % 360) - 180
                if (kotlin.math.abs(off) > 55) processor.turn = ((degrees + 45) / 90) % 4
            }
        }
        tilt.enable()
        try {
            var front = CameraService.isFront
            send(out, 2, cameraLabel(front))
            var controls = ""
            var controlsAt = 0L
            val info = MediaCodec.BufferInfo()
            while (running) {
                // turning the phone only refits the picture; only a quality change needs a new stream
                if (processor.frameSize?.let(::streamSize) != size) return true
                if (CameraService.isFront != front) {
                    front = !front
                    send(out, 2, cameraLabel(front))
                }
                // settings as they are now, so the laptop shows the same as the phone; only sent when changed
                if (System.currentTimeMillis() - controlsAt > 400) {
                    controlsAt = System.currentTimeMillis()
                    val now = describeControls(context)
                    if (now != controls) {
                        controls = now
                        send(out, 3, now.toByteArray())
                    }
                }
                val i = codec.dequeueOutputBuffer(info, 100_000)
                if (i < 0) continue
                if (info.size > 0) {
                    val bytes = ByteArray(info.size)
                    codec.getOutputBuffer(i)!!.apply { position(info.offset) }.get(bytes)
                    send(out, 1, bytes)
                }
                codec.releaseOutputBuffer(i, false)
            }
            return false
        } finally {
            tilt.disable()
            processor.turn = 0
            processor.clearEncoder(surface)
            runCatching { codec.stop() }
            codec.release()
            surface.release()
        }
    }

    private fun cameraLabel(front: Boolean) =
        context.getString(if (front) R.string.camera_front else R.string.camera_back).toByteArray()

}

/** The name the laptop shows for this phone. */
fun deviceName(context: Context): String =
    (Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL).replace('\n', ' ')

/**
 * Call apps expect a wide webcam whose size never changes mid-call, so the stream is always 16:9
 * at the chosen quality, whichever way the phone is held.
 */
private fun streamSize(frame: Size) =
    if (maxOf(frame.width, frame.height) > 1280) Size(1920, 1080) else Size(1280, 720)

/** A DNS question for PhoneCam laptops, the same one the laptop's mDNS answers. */
private fun mdnsQuery(): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    out.write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
    for (label in "$SERVICE.local".split('.')) {
        out.write(label.length)
        out.write(label.toByteArray())
    }
    out.write(byteArrayOf(0, 0, 12, 0, 1))
    return out.toByteArray()
}

/** A `key=value` text entry from a DNS reply; each entry is prefixed by its length. */
internal fun txt(reply: ByteArray, key: String): String? {
    val needle = "$key=".toByteArray()
    for (i in 1..reply.size - needle.size) {
        if (!needle.indices.all { reply[i + it] == needle[it] }) continue
        val end = i + (reply[i - 1].toInt() and 0xFF)
        if (end > reply.size || end < i + needle.size) continue
        return String(reply, i + needle.size, end - i - needle.size)
    }
    return null
}

private fun send(out: OutputStream, type: Int, payload: ByteArray) {
    out.write(ByteBuffer.allocate(5).put(type.toByte()).putInt(payload.size).array())
    out.write(payload)
    out.flush()
}

private fun writeLine(out: OutputStream, line: String) {
    out.write("$line\n".toByteArray())
    out.flush()
}

private fun readLine(input: InputStream): String {
    val line = java.io.ByteArrayOutputStream()
    while (line.size() < 256) {
        val b = input.read()
        if (b < 0) throw IOException("laptop closed the link")
        if (b == '\n'.code) return line.toString(Charsets.UTF_8)
        line.write(b)
    }
    throw IOException("line too long")
}
