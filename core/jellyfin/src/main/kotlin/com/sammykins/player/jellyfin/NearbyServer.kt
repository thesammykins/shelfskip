package com.sammykins.player.jellyfin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

data class NearbyServer(
    val name: String,
    val address: ServerAddress,
)

internal fun nearbyServer(
    message: String,
    sender: InetAddress,
): NearbyServer? =
    try {
        val reply = Json.parseToJsonElement(message).jsonObject
        val address = ServerAddress(reply.required("Address"))
        val name = reply.required("Name").take(64)
        require(name.isNotBlank() && name.none { it.isISOControl() || it.category == CharCategory.FORMAT })
        require(address.privateIp == sender)
        NearbyServer(name, address)
    } catch (_: IllegalArgumentException) {
        null
    }

fun discoverJellyfin(): List<NearbyServer> =
    DatagramSocket().use { socket ->
        socket.broadcast = true
        val question = "Who is JellyfinServer?".encodeToByteArray()
        socket.send(DatagramPacket(question, question.size, InetAddress.getByName("255.255.255.255"), 7359))
        val found = mutableMapOf<String, NearbyServer>()
        val start = System.nanoTime()
        val buffer = ByteArray(4096)
        while (found.size < 16) {
            val remaining = 1500 - (System.nanoTime() - start) / 1_000_000
            if (remaining <= 0) break
            socket.soTimeout = remaining.toInt()
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                break
            }
            val server = nearbyServer(buffer.decodeToString(endIndex = packet.length), packet.address) ?: continue
            found[server.address.display] = server
        }
        found.values.toList()
    }
