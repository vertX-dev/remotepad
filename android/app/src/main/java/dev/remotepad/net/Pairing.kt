package dev.remotepad.net

import dev.remotepad.protocol.Crypto
import dev.remotepad.protocol.Protocol
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URI
import java.net.URLDecoder

/**
 * What the server's QR code holds:
 * `remotepad://pair?v=4&c=CODE&s=SERVERID&p=PORT&h=IP1,IP2&n=NAME`
 */
data class PairingLink(
    val code: String,
    val serverId: String?,
    val port: Int,
    val hosts: List<String>,
    val name: String,
) {
    companion object {
        fun parse(text: String): PairingLink? {
            val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
            if (uri.scheme != "remotepad" || uri.host != "pair") return null
            val params = uri.rawQuery.orEmpty().split('&').mapNotNull { part ->
                val kv = part.split('=', limit = 2)
                if (kv.size == 2) kv[0] to URLDecoder.decode(kv[1], "UTF-8") else null
            }.toMap()
            val code = Crypto.normalizePairingCode(params["c"] ?: return null) ?: return null
            return PairingLink(
                code = code,
                serverId = params["s"]?.takeIf { Crypto.fromHex(it)?.size == Crypto.ID_LEN },
                port = params["p"]?.toIntOrNull() ?: Protocol.DEFAULT_PORT,
                hosts = params["h"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
                name = params["n"].orEmpty(),
            )
        }
    }
}

/** A PC this phone has paired with. The secret never leaves the phone. */
@Serializable
data class PairedServer(
    val serverId: String,
    val name: String,
    val deviceId: String,
    val secret: String,
    val port: Int = Protocol.DEFAULT_PORT,
    /** Addresses that worked, most recent first. */
    val hosts: List<String> = emptyList(),
    val lastUsed: Long = 0,
) {
    fun auth() = RemoteClient.Auth.Device(
        deviceId = Crypto.fromHex(deviceId)!!,
        secret = Crypto.fromHex(secret)!!,
        serverId = Crypto.fromHex(serverId)!!,
    )

    /** Remembers [host] as the latest working address. */
    fun usedAt(host: String, now: Long) =
        copy(hosts = (listOf(host) + hosts).distinct().take(4), lastUsed = now)
}

/** Paired PCs, as JSON in app-private storage. */
class ServerStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<PairedServer> =
        runCatching { json.decodeFromString<List<PairedServer>>(file.readText()) }.getOrDefault(emptyList())

    fun save(servers: List<PairedServer>) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(servers))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}
