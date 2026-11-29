package dev.remotepad.net

import dev.remotepad.protocol.DiscoveryReply
import dev.remotepad.protocol.Protocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** A RemotePad server that answered a discovery query. */
data class FoundServer(
    val serverId: String,
    val name: String,
    val host: String,
    val port: Int,
    val version: Int,
    val seenAt: Long,
)

/**
 * Finds servers by broadcasting a small query on every network interface
 * (home Wi-Fi, the phone's own hotspot...) and to remembered addresses
 * (in case the network blocks broadcasts). Servers answer with their id.
 */
object Discovery {
    /** IPv4 broadcast addresses of the phone's active interfaces. */
    fun broadcastAddresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }
            .filter { it.address is Inet4Address }
            .mapNotNull { it.broadcast }
            .distinct()
    }.getOrDefault(emptyList())

    /**
     * Emits every answer until cancelled, asking again every [intervalMs].
     * [extraHosts] is read before each round (remembered addresses).
     */
    fun search(
        port: Int = Protocol.DEFAULT_PORT,
        extraHosts: () -> List<String> = { emptyList() },
        intervalMs: Long = 2000,
    ): Flow<FoundServer> = channelFlow {
        val socket = withContext(Dispatchers.IO) {
            DatagramSocket().apply {
                broadcast = true
                soTimeout = 500
            }
        }
        try {
            launch(Dispatchers.IO) {
                val query = Protocol.DISCOVERY_QUERY
                while (isActive) {
                    val targets = broadcastAddresses() +
                        listOfNotNull(runCatching { InetAddress.getByName("255.255.255.255") }.getOrNull()) +
                        extraHosts().mapNotNull { h -> runCatching { InetAddress.getByName(h) }.getOrNull() }
                    for (t in targets.distinct()) {
                        runCatching { socket.send(DatagramPacket(query, query.size, t, port)) }
                    }
                    delay(intervalMs)
                }
            }
            withContext(Dispatchers.IO) {
                val buf = ByteArray(512)
                while (isActive) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (e: SocketTimeoutException) {
                        continue
                    }
                    val reply = DiscoveryReply.decode(buf, packet.length) ?: continue
                    val host = packet.address?.hostAddress ?: continue
                    send(FoundServer(reply.serverId, reply.name, host, reply.tcpPort, reply.version, System.currentTimeMillis()))
                }
            }
        } finally {
            socket.close()
        }
    }
}
