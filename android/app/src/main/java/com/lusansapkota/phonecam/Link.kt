package com.lusansapkota.phonecam

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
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
    data class Live(val laptop: String) : LinkState
    data class Denied(val laptop: String) : LinkState
    /** The laptop is showing another phone; Phone Cam is one camera. */
    data class Busy(val laptop: String) : LinkState
}

data class Laptop(val fingerprint: String, val name: String)

object Link {
    var state by mutableStateOf<LinkState?>(null)
        internal set
    @Volatile internal var pendingConfirm: CompletableFuture<Boolean>? = null

    /** The user saw the same code on both screens. */
    fun confirm(same: Boolean) {
        pendingConfirm?.complete(same)
    }

    fun laptops(context: Context): List<Laptop> =
        settings(context).getStringSet("laptops", emptySet())!!.mapNotNull {
            val (fp, name) = it.split('|', limit = 2).takeIf { p -> p.size == 2 } ?: return@mapNotNull null
            Laptop(fp, name)
        }.sortedBy { it.name }

    fun forget(context: Context, laptop: Laptop) = saveLaptops(context, laptops(context) - laptop)

    internal fun remember(context: Context, laptop: Laptop) =
        saveLaptops(context, laptops(context).filter { it.fingerprint != laptop.fingerprint } + laptop)

    private fun saveLaptops(context: Context, list: List<Laptop>) {
        settings(context).edit().putStringSet("laptops", list.map { "${it.fingerprint}|${it.name}" }.toSet()).apply()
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

private class Target(val host: InetAddress, val port: Int, val fpPrefix: String?)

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
        var target: Target? = null
        while (running) {
            Link.state = LinkState.Searching
            var wait = 3000L
            try {
                val t = target ?: if (wifi) discover() else Target(InetAddress.getLoopbackAddress(), PORT, null)
                target = null
                if (t != null && session(t, tls, myFp)) {
                    target = t
                    wait = 0
                }
            } catch (e: Exception) {
                if (running) Log.i(TAG, "Link dropped: $e")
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
        Link.state = null
    }

    /** Laptops nearby, a paired one first. Null if none answered. */
    private fun discover(): Target? {
        val nsd = context.getSystemService(NsdManager::class.java)
        val found = LinkedBlockingQueue<NsdServiceInfo>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                found.add(info)
            }
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) {}
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
        }
        nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            val known = Link.laptops(context).map { it.fingerprint }
            val deadline = System.currentTimeMillis() + 4000
            var first: Target? = null
            while (running) {
                val info = found.poll(deadline - System.currentTimeMillis(), TimeUnit.MILLISECONDS) ?: break
                val t = resolve(nsd, info) ?: continue
                if (t.fpPrefix != null && known.any { it.startsWith(t.fpPrefix) }) return t
                if (first == null) first = t
            }
            return first
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolve(nsd: NsdManager, info: NsdServiceInfo): Target? {
        val result = CompletableFuture<NsdServiceInfo?>()
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, code: Int) {
                result.complete(null)
            }
            override fun onServiceResolved(i: NsdServiceInfo) {
                result.complete(i)
            }
        })
        val r = runCatching { result.get(3, TimeUnit.SECONDS) }.getOrNull() ?: return null
        return Target(r.host ?: return null, r.port, r.attributes["fp"]?.decodeToString())
    }

    /** True when it ended only because the picture size changed, so the same laptop is tried again at once. */
    private fun session(t: Target, tls: SSLContext, myFp: String): Boolean {
        val raw = Socket().also { socket = it }
        raw.connect(InetSocketAddress(t.host, t.port), 3000)
        raw.tcpNoDelay = true
        val s = tls.socketFactory.createSocket(raw, t.host.hostAddress, t.port, true) as SSLSocket
        socket = s
        s.soTimeout = 10_000
        s.startHandshake()
        val laptopFp = fingerprint(s.session.peerCertificates[0].encoded)
        val known = Link.laptops(context).any { it.fingerprint == laptopFp }
        val input = s.inputStream
        val out = s.outputStream.buffered()
        writeLine(out, "HELLO 1 ${if (known) "known" else "new"} ${deviceName()}")
        var reply = readLine(input)
        if (reply.startsWith("BUSY ")) {
            Link.state = LinkState.Busy(reply.removePrefix("BUSY "))
            return false
        }
        if (reply.startsWith("PAIR ")) {
            val confirm = CompletableFuture<Boolean>()
            Link.pendingConfirm = confirm
            Link.state = LinkState.Pairing(reply.removePrefix("PAIR "), pairingCode(myFp, laptopFp))
            s.soTimeout = 70_000
            val same = runCatching { confirm.get(60, TimeUnit.SECONDS) }.getOrDefault(false)
            Link.pendingConfirm = null
            if (!same || !running) return false
            writeLine(out, "CONFIRM")
            reply = readLine(input)
            s.soTimeout = 10_000
        }
        if (reply.startsWith("DENIED")) {
            Link.state = LinkState.Denied((Link.state as? LinkState.Pairing)?.laptop ?: "")
            return false
        }
        if (!reply.startsWith("OK ")) throw IOException("unexpected reply")
        val laptop = Laptop(laptopFp, reply.removePrefix("OK "))
        Link.remember(context, laptop)
        Link.state = LinkState.Live(laptop.name)
        CameraService.laptopConnected = true
        return encode(out)
    }

    private fun encode(out: OutputStream): Boolean {
        var size: Size? = processor.frameSize
        while (size == null && running) {
            Thread.sleep(100)
            size = processor.frameSize
        }
        if (size == null) return false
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
        try {
            var front = CameraService.isFront
            send(out, 2, cameraLabel(front))
            val info = MediaCodec.BufferInfo()
            while (running) {
                if (processor.frameSize != size) return true
                if (CameraService.isFront != front) {
                    front = !front
                    send(out, 2, cameraLabel(front))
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
            processor.clearEncoder(surface)
            runCatching { codec.stop() }
            codec.release()
            surface.release()
        }
    }

    private fun cameraLabel(front: Boolean) =
        context.getString(if (front) R.string.camera_front else R.string.camera_back).toByteArray()

    private fun deviceName(): String =
        (Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL)
            .replace('\n', ' ')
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
