package com.securevault.app.sync

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.securevault.app.crypto.CryptoManager
import com.securevault.app.data.ShareItem
import com.securevault.app.data.SyncStats
import com.securevault.app.data.VaultRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.security.GeneralSecurityException

/**
 * Device-to-device sync over the local Wi-Fi network. Same protocol as the Windows app
 * (desktop/raksha_sync.py) – see docs/SYNC.md.
 *
 * The host shows a QR code:  raksha-sync://v1?h=<LAN IP>&p=<port>&k=<one-time key>&n=<name>
 * Every message is a frame: 4-byte big-endian length + IV || AES-256-GCM(ciphertext+tag),
 * encrypted with the one-time key from the QR code, so nobody else on the network can read
 * or fake the data.
 */
object SyncProtocol {
    const val SCHEME = "raksha-sync://v1"
    private val AAD_CLIENT = "raksha-sync-v1|C".toByteArray(Charsets.US_ASCII)
    private val AAD_HOST = "raksha-sync-v1|S".toByteArray(Charsets.US_ASCII)
    private const val MAX_FRAME = 32 * 1024 * 1024
    private const val B64_URL = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

    data class Target(val host: String, val port: Int, val key: ByteArray, val name: String, val user: String)

    fun buildUri(host: String, port: Int, key: ByteArray, name: String, user: String): String =
        "$SCHEME?h=$host&p=$port&k=${Base64.encodeToString(key, B64_URL)}" +
            "&n=${URLEncoder.encode(name, "UTF-8")}&u=${URLEncoder.encode(user, "UTF-8")}"

    /** Only the same account (user ID) may sync. */
    fun accountMismatch(qrUser: String, myUser: String) =
        "This QR code is for account \"$qrUser\", but you are signed in as \"$myUser\". " +
            "Sign in to the same account on both devices."

    fun parseUri(text: String): Target {
        val t = text.trim()
        require(t.startsWith("$SCHEME?")) { "This is not a Raksha sync QR code" }
        val uri = Uri.parse(t)
        val key = Base64.decode(uri.getQueryParameter("k") ?: "", B64_URL)
        require(key.size == 32) { "Invalid sync code" }
        return Target(
            host = uri.getQueryParameter("h") ?: throw IllegalArgumentException("Invalid sync code"),
            port = uri.getQueryParameter("p")?.toIntOrNull() ?: throw IllegalArgumentException("Invalid sync code"),
            key = key,
            name = uri.getQueryParameter("n") ?: "device",
            user = uri.getQueryParameter("u") ?: "",
        )
    }

    private fun send(out: DataOutputStream, key: ByteArray, aad: ByteArray, message: JSONObject) {
        val blob = CryptoManager.encrypt(key, message.toString().toByteArray(Charsets.UTF_8), aad)
        out.writeInt(blob.size) // big-endian
        out.write(blob)
        out.flush()
    }

    private fun receive(input: DataInputStream, key: ByteArray, aad: ByteArray): JSONObject {
        val size = input.readInt()
        if (size <= 12 || size > MAX_FRAME) throw IOException("Bad frame")
        val blob = ByteArray(size)
        input.readFully(blob)
        return JSONObject(String(CryptoManager.decrypt(key, blob, aad), Charsets.UTF_8))
    }

    /** This device scanned a QR code: connect, send our entries, merge what comes back. */
    suspend fun syncAsClient(repo: VaultRepository, qrText: String, deviceName: String, user: String): Pair<SyncStats, String> =
        withContext(Dispatchers.IO) {
            val target = parseUri(qrText)
            require(target.user == user) { accountMismatch(target.user, user) }
            Socket().use { socket ->
                socket.connect(InetSocketAddress(target.host, target.port), 10_000)
                socket.soTimeout = 60_000
                val out = DataOutputStream(socket.getOutputStream().buffered())
                val input = DataInputStream(socket.getInputStream().buffered())
                send(out, target.key, AAD_CLIENT, JSONObject()
                    .put("type", "push")
                    .put("device", deviceName)
                    .put("user", user)
                    .put("records", repo.exportPlain()))
                val reply = receive(input, target.key, AAD_HOST)
                if (reply.optString("type") == "error") throw IllegalArgumentException(reply.optString("message", "Sync refused"))
                if (reply.optString("type") != "merged") throw IOException("Unexpected reply")
                repo.mergePlain(reply.getJSONArray("records")) to reply.optString("device", target.name)
            }
        }

    /** This device shows the QR code and waits for another device to connect. */
    class Host private constructor(
        private val server: ServerSocket,
        val uri: String,
        private val key: ByteArray,
        private val user: String,
    ) {

        val address: String = uri.substringAfter("h=").substringBefore("&") + ":" + server.localPort

        /** Blocks (on IO) until a device with the right key syncs. Returns stats and the peer's name. */
        suspend fun awaitSync(repo: VaultRepository, deviceName: String): Pair<SyncStats, String> =
            withContext(Dispatchers.IO) {
                try {
                    while (true) {
                        val socket = try {
                            server.accept()
                        } catch (e: SocketTimeoutException) {
                            throw IOException("No device connected in 3 minutes. Please try again.")
                        }
                        socket.use { s ->
                            s.soTimeout = 30_000
                            val input = DataInputStream(s.getInputStream().buffered())
                            val out = DataOutputStream(s.getOutputStream().buffered())
                            val message = try {
                                receive(input, key, AAD_CLIENT)
                            } catch (e: GeneralSecurityException) {
                                null // wrong key: not our device – keep waiting
                            } catch (e: IOException) {
                                null
                            }
                            if (message != null && message.optString("type") == "push") {
                                val theirUser = message.optString("user", "")
                                if (theirUser != user) {
                                    send(out, key, AAD_HOST, JSONObject()
                                        .put("type", "error")
                                        .put("reason", "account")
                                        .put("message", accountMismatch(user, theirUser)))
                                    throw IOException(
                                        "${message.optString("device", "The other device")} is signed in as " +
                                            "\"$theirUser\", not \"$user\". Nothing was synced."
                                    )
                                }
                                val stats = repo.mergePlain(message.getJSONArray("records"))
                                send(out, key, AAD_HOST, JSONObject()
                                    .put("type", "merged")
                                    .put("device", deviceName)
                                    .put("records", repo.exportPlain()))
                                return@withContext stats to message.optString("device", "device")
                            }
                        }
                    }
                    throw IllegalStateException("unreachable")
                } finally {
                    close()
                }
            }

        fun close() {
            try {
                server.close()
            } catch (e: IOException) {
                // already closed
            }
        }

        companion object {
            /** Opens a port on the Wi-Fi network. Call from a background thread. */
            fun open(deviceName: String, user: String): Host {
                val ip = localIpv4() ?: throw IOException("Connect to Wi-Fi first")
                val server = ServerSocket(0).apply { soTimeout = 180_000 }
                val key = CryptoManager.randomBytes(32)
                return Host(server, buildUri(ip, server.localPort, key, deviceName, user), key, user)
            }
        }
    }

    // ======================================================================= sharing between people
    // Like sync, but between DIFFERENT users and only for entries each person picks. Both sides send
    // their chosen items in one exchange (either list may be empty). Same protocol as desktop/raksha_sync.py.

    const val SHARE_SCHEME = "raksha-share://v1"
    private val AAD_SHARE_CLIENT = "raksha-share-v1|C".toByteArray(Charsets.US_ASCII)
    private val AAD_SHARE_HOST = "raksha-share-v1|S".toByteArray(Charsets.US_ASCII)

    /** What came back from the other person. Nothing is saved until the user accepts it. */
    data class ShareResult(val received: List<ShareItem>, val peerUser: String, val peerDevice: String, val sent: Int)

    private fun itemsToJson(items: List<ShareItem>) = JSONArray().apply {
        items.forEach {
            put(JSONObject().put("site", it.site).put("username", it.username)
                .put("password", it.password).put("description", it.description))
        }
    }

    private fun itemsFromJson(array: JSONArray?): List<ShareItem> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val site = o.optString("site")
            val password = o.optString("password")
            if (site.isBlank() || password.isEmpty()) null
            else ShareItem(site, o.optString("username"), password, o.optString("description"))
        }
    }

    /** This device scanned the other person's share QR code. */
    suspend fun shareAsClient(qrText: String, items: List<ShareItem>, deviceName: String, user: String): ShareResult =
        withContext(Dispatchers.IO) {
            val t = qrText.trim()
            if (!t.startsWith("$SHARE_SCHEME?")) {
                if (t.startsWith("$SCHEME?")) {
                    throw IllegalArgumentException("That is a Sync code. To share with another person, they should open Share.")
                }
                throw IllegalArgumentException("This is not a Raksha share QR code")
            }
            val target = parseUri(t.replaceFirst(SHARE_SCHEME, SCHEME))
            Socket().use { socket ->
                socket.connect(InetSocketAddress(target.host, target.port), 10_000)
                socket.soTimeout = 60_000
                val out = DataOutputStream(socket.getOutputStream().buffered())
                val input = DataInputStream(socket.getInputStream().buffered())
                send(out, target.key, AAD_SHARE_CLIENT, JSONObject()
                    .put("type", "share").put("device", deviceName).put("user", user)
                    .put("items", itemsToJson(items)))
                val reply = receive(input, target.key, AAD_SHARE_HOST)
                if (reply.optString("type") != "share") throw IOException("Unexpected reply")
                ShareResult(itemsFromJson(reply.optJSONArray("items")), reply.optString("user"),
                    reply.optString("device", target.name), items.size)
            }
        }

    /** This device shows a share QR code and waits for the other person to scan it. */
    class ShareHost private constructor(
        private val server: ServerSocket,
        val uri: String,
        private val key: ByteArray,
    ) {
        suspend fun awaitShare(items: List<ShareItem>, deviceName: String, user: String): ShareResult =
            withContext(Dispatchers.IO) {
                try {
                    while (true) {
                        val socket = try {
                            server.accept()
                        } catch (e: SocketTimeoutException) {
                            throw IOException("Nobody scanned the code in 3 minutes. Please try again.")
                        }
                        socket.use { s ->
                            s.soTimeout = 30_000
                            val input = DataInputStream(s.getInputStream().buffered())
                            val out = DataOutputStream(s.getOutputStream().buffered())
                            val message = try {
                                receive(input, key, AAD_SHARE_CLIENT)
                            } catch (e: GeneralSecurityException) {
                                null
                            } catch (e: IOException) {
                                null
                            }
                            if (message != null && message.optString("type") == "share") {
                                send(out, key, AAD_SHARE_HOST, JSONObject()
                                    .put("type", "share").put("device", deviceName).put("user", user)
                                    .put("items", itemsToJson(items)))
                                return@withContext ShareResult(
                                    itemsFromJson(message.optJSONArray("items")),
                                    message.optString("user"),
                                    message.optString("device", "device"),
                                    items.size,
                                )
                            }
                        }
                    }
                    throw IllegalStateException("unreachable")
                } finally {
                    close()
                }
            }

        fun close() {
            try {
                server.close()
            } catch (e: IOException) {
                // already closed
            }
        }

        companion object {
            fun open(deviceName: String, user: String): ShareHost {
                val ip = localIpv4() ?: throw IOException("Connect to Wi-Fi first")
                val server = ServerSocket(0).apply { soTimeout = 180_000 }
                val key = CryptoManager.randomBytes(32)
                val uri = buildUri(ip, server.localPort, key, deviceName, user).replaceFirst(SCHEME, SHARE_SCHEME)
                return ShareHost(server, uri, key)
            }
        }
    }

    /** The device's IPv4 address on the local network (Wi-Fi / hotspot), if any. */
    fun localIpv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .sortedByDescending { it.isSiteLocalAddress }
            .firstOrNull()?.hostAddress
    } catch (e: SocketException) {
        null
    }

    fun qrBitmap(text: String, size: Int = 720): Bitmap {
        val hints = mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val pixels = IntArray(matrix.width * matrix.height) { i ->
            if (matrix.get(i % matrix.width, i / matrix.width)) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    }
}
