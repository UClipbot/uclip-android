package uclip.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URI
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.*

private const val SERVER_KEY = "uclip-sync-identity"
private const val PROTOCOL = "uclip-recent-1"

internal data class ClipInfo(val id: String, val at: Long, val hash: String, val sensitive: Boolean) {
    fun json() = JSONObject().put("id", id).put("at", at).put("hash", hash).put("sensitive", sensitive)

    companion object {
        fun of(clip: Clip) = ClipInfo(clip.id, clip.savedAt, digest(clip.text.toByteArray()), clip.sensitive)

        fun parse(json: JSONObject): ClipInfo {
            val id = json.getString("id")
            require(java.util.UUID.fromString(id).toString() == id)
            val at = json.getLong("at")
            require(at in 1..8_640_000_000_000_000L)
            val hash = json.getString("hash")
            require(hash.matches(Regex("[0-9a-f]{64}")))
            return ClipInfo(id, at, hash, json.getBoolean("sensitive"))
        }
    }
}

internal fun selectWindow(items: List<ClipInfo>): List<ClipInfo> {
    for (versions in items.groupBy { it.id }.values) require(versions.distinct().size == 1)
    return items.sortedWith(compareByDescending<ClipInfo> { it.at }.thenBy { it.id })
        .distinctBy { it.hash }.take(HISTORY_LIMIT)
}

private class Channel(socket: SSLSocket) {
    private val input = DataInputStream(socket.inputStream.buffered())
    private val output = DataOutputStream(socket.outputStream.buffered())

    fun send(data: ByteArray) {
        output.writeInt(data.size)
        output.write(data)
        output.flush()
    }

    fun receive(limit: Int): ByteArray {
        val size = input.readInt()
        require(size in 1..limit)
        return ByteArray(size).also { input.readFully(it) }
    }

    fun sendInfo(items: List<ClipInfo>) {
        send(JSONArray(items.map { it.json() }).toString().toByteArray())
    }

    fun readInfo(): List<ClipInfo> {
        val array = JSONArray(String(receive(48 * 1024), Charsets.UTF_8))
        require(array.length() <= HISTORY_LIMIT)
        return (0 until array.length()).map { ClipInfo.parse(array.getJSONObject(it)) }.also {
            require(it.map { info -> info.id }.distinct().size == it.size)
        }
    }

    fun readBody(info: ClipInfo): Clip {
        val data = receive(MAX_TEXT_BYTES)
        require(digest(data) == info.hash)
        val text = data.toString(Charsets.UTF_8)
        require(text.toByteArray().contentEquals(data))
        return Clip(info.id, text, info.at, info.sensitive)
    }
}

private data class Invite(val host: String, val port: Int, val pin: String, val token: String) {
    override fun toString() = "uclip://$host:$port/#$pin.$token"

    companion object {
        fun parse(raw: String): Invite {
            val uri = URI(raw.trim())
            require(uri.scheme == "uclip" && uri.host != null && uri.port in 1..65535)
            val auth = uri.fragment.orEmpty().split('.')
            require(auth.size == 2 && auth[0].matches(Regex("[0-9a-f]{64}")))
            require(auth[1].matches(Regex("[A-Za-z0-9_-]{32}")))
            return Invite(uri.host, uri.port, auth[0], auth[1])
        }
    }
}

private fun serverContext(): Pair<SSLContext, String> {
    val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val existing = keys.getKey(SERVER_KEY, null)
    val canSignTlsDigest = existing != null && java.security.KeyFactory.getInstance("EC", "AndroidKeyStore")
        .getKeySpec(existing, android.security.keystore.KeyInfo::class.java).digests.contains(KeyProperties.DIGEST_NONE)
    if (!canSignTlsDigest) {
        val spec = KeyGenParameterSpec.Builder(SERVER_KEY, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            // Conscrypt supplies the precomputed TLS transcript digest to the keystore.
            .setKeySize(256).setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384,
                KeyProperties.DIGEST_SHA512).setCertificateSubject(javax.security.auth.x500.X500Principal("CN=UClip"))
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(spec)
            generateKeyPair()
        }
    }
    val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, null) }
    val context = SSLContext.getInstance("TLS").apply { init(km.keyManagers, null, null) }
    return context to digest(keys.getCertificate(SERVER_KEY).encoded)
}

private fun clientContext(pin: String): SSLContext {
    val pinned = object : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            if (chain.isEmpty() || digest(chain[0].encoded) != pin) throw CertificateException("设备身份不匹配")
            chain[0].checkValidity()
        }
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            throw CertificateException("仅用于连接接收设备")
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
    return SSLContext.getInstance("TLS").apply { init(null, arrayOf(pinned), null) }
}

private fun lanAddress(): String {
    val addresses = NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
    return (addresses.firstOrNull { it.isSiteLocalAddress } ?: addresses.firstOrNull())?.hostAddress
        ?: error("请连接局域网后重试")
}

class RecentSync(context: Context, private val history: History) {
    private val prefs = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
    val lastSuccess = MutableStateFlow(prefs.getLong("last", 0))
    val invitation = MutableStateFlow("")
    val status = MutableStateFlow("")
    @Volatile private var server: SSLServerSocket? = null
    @Volatile private var activeClient: SSLSocket? = null
    @Volatile private var peer: Invite? = null

    @Synchronized
    fun startHosting() {
        if (server != null) return
        val address = lanAddress()
        val (tls, pin) = serverContext()
        val token = Base64.encodeToString(ByteArray(24).also { SecureRandom().nextBytes(it) },
            Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)
        val listener = tls.serverSocketFactory.createServerSocket(0, 3) as SSLServerSocket
        listener.enabledProtocols = arrayOf("TLSv1.2")
        server = listener
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            synchronized(this) {
                if (server === listener) {
                    stopHosting()
                    status.value = "接收已到期，可重新开启"
                }
            }
        }, 10 * 60 * 1000L)
        invitation.value = Invite(address, listener.localPort, pin, token).toString()
        status.value = "等待另一台设备连接"
        Thread({
            while (!listener.isClosed) {
                try {
                    val socket = listener.accept() as SSLSocket
                    synchronized(this) {
                        if (listener.isClosed) socket.close() else activeClient = socket
                    }
                    socket.use {
                        it.soTimeout = 15000
                        it.startHandshake()
                        exchange(Channel(it), hostToken = token)
                    }
                } catch (_: Exception) {
                    if (!listener.isClosed) status.value = "连接中断或邀请无效，可重新同步"
                } finally {
                    synchronized(this) { if (server === listener) activeClient = null }
                }
            }
        }, "uclip-receive").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun stopHosting() {
        if (server != null) status.value = "已停止接收"
        server?.close()
        activeClient?.close()
        server = null
        activeClient = null
        invitation.value = ""
    }

    fun connect(raw: String) {
        val target = if (raw.isBlank()) requireNotNull(peer) { "请先粘贴另一台设备的邀请" }
            else try { Invite.parse(raw) } catch (_: Exception) { throw IllegalArgumentException("邀请格式有误，请粘贴完整邀请") }
        val tls = clientContext(target.pin)
        Socket().use { tcp ->
            tcp.connect(InetSocketAddress(target.host, target.port), 5000)
            (tls.socketFactory.createSocket(tcp, target.host, target.port, true) as SSLSocket).use {
                it.enabledProtocols = arrayOf("TLSv1.2")
                it.soTimeout = 15000
                it.startHandshake()
                exchange(Channel(it), clientToken = target.token)
            }
        }
        peer = target
    }

    // Each side sends its inventory before exchanging only the missing winning bodies.
    // The receiver commits first. A lost acknowledgement is safe to replay.
    private fun exchange(channel: Channel, hostToken: String? = null, clientToken: String? = null) {
        if (hostToken != null) {
            val expected = "$PROTOCOL/$hostToken".toByteArray()
            require(MessageDigest.isEqual(expected, channel.receive(128)))
        } else {
            channel.send("$PROTOCOL/$clientToken".toByteArray())
        }
        val local = history.snapshot()
        val ownInfo = local.map(ClipInfo::of)
        val remote: List<ClipInfo>
        if (hostToken != null) {
            remote = channel.readInfo()
            channel.sendInfo(ownInfo)
        } else {
            channel.sendInfo(ownInfo)
            remote = channel.readInfo()
        }
        val winners = selectWindow(ownInfo + remote)
        val localBodies = ownInfo.zip(local).associate { (key, row) -> key.hash to row.text }
        val remoteHashes = remote.map { it.hash }.toSet()
        val toSend = winners.filter { it.hash !in remoteHashes }
        val toRead = winners.filter { it.hash !in localBodies }
        val received = mutableMapOf<String, String>()
        fun sendBodies() { for (info in toSend) channel.send(localBodies.getValue(info.hash).toByteArray()) }
        fun readBodies() { for (info in toRead) received[info.hash] = channel.readBody(info).text }
        if (hostToken != null) { readBodies(); sendBodies() } else { sendBodies(); readBodies() }
        val merged = winners.map { info ->
            Clip(info.id, localBodies[info.hash] ?: received.getValue(info.hash), info.at, info.sensitive)
        }
        if (hostToken == null) require(channel.receive(2).contentEquals("ok".toByteArray()))
        history.merge(merged)
        if (hostToken != null) channel.send("ok".toByteArray())
        val now = System.currentTimeMillis()
        prefs.edit().putLong("last", now).apply()
        lastSuccess.value = now
        status.value = "已同步 · 发送 ${toSend.size} 条，接收 ${toRead.size} 条"
    }
}
