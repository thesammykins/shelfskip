package com.sammykins.player.playback

import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Request
import okio.buffer
import okio.source
import java.io.Closeable
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** One receiver, one stream. Only the sender's call factory authenticates to the media server. */
class CastRelay private constructor(
    private val receiver: Inet4Address,
    private val calls: Call.Factory,
    val contentType: String,
    private val files: Map<String, HttpUrl>,
    private val playlist: ByteArray?,
    private val session: Closeable?,
) : Closeable {
    constructor(receiver: Inet4Address, original: HttpUrl, calls: Call.Factory, container: String?) : this(
        receiver,
        calls,
        contentType(container) ?: throw UnsupportedOperationException("Unsupported Cast container"),
        mapOf("" to original),
        null,
        null,
    )

    companion object {
        fun hls(
            receiver: Inet4Address,
            calls: Call.Factory,
            playlist: String,
            segments: Map<String, HttpUrl>,
            session: Closeable,
        ): CastRelay =
            try {
                CastRelay(receiver, calls, "application/x-mpegURL", segments, playlist.toByteArray(), session)
            } catch (e: Exception) {
                session.close()
                throw e
            }

        fun contentType(container: String?): String? =
            when (container?.lowercase()) {
                "mp4", "m4v" -> "video/mp4"
                "webm" -> "video/webm"
                else -> null
            }
    }

    private val path = "/${UUID.randomUUID()}/"
    private val entry = if (playlist == null) "" else "index.m3u8"
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val requests = ConcurrentHashMap.newKeySet<Call>()
    private val listener: ServerSocket
    val url: String
    val fragmentedMp4 = "init.mp4" in files

    @Volatile var served = false
        private set

    init {
        // Ask the routing table rather than assuming Wi-Fi is the default interface.
        val local =
            DatagramSocket().use {
                it.connect(receiver, 8009)
                it.localAddress
            }
        if (!(receiver.isSiteLocalAddress || receiver.isLinkLocalAddress) ||
            !(local.isSiteLocalAddress || local.isLinkLocalAddress)
        ) {
            throw IOException("No LAN route")
        }
        listener = ServerSocket(0, 4, local)
        url = "http://${local.hostAddress}:${listener.localPort}$path$entry"
        thread(name = "Cast relay") {
            try {
                while (!listener.isClosed) {
                    val client = listener.accept()
                    if (client.inetAddress != receiver || clients.size >= 6) {
                        client.close()
                        continue
                    }
                    clients.add(client)
                    thread(name = "Cast stream") {
                        try {
                            client.use { if (!listener.isClosed) serve(it) }
                        } catch (_: IOException) {
                            // Seeking closes the previous range before opening another.
                        } finally {
                            clients.remove(client)
                        }
                    }
                }
            } catch (_: IOException) {
                close()
            }
        }
    }

    @Synchronized
    override fun close() {
        if (listener.isClosed) return
        listener.close()
        session?.close()
        clients.forEach { it.close() }
        requests.forEach { it.cancel() }
    }

    private fun serve(client: Socket) {
        client.soTimeout = 10_000
        val input = client.getInputStream().source().buffer()
        val output = client.getOutputStream()

        fun respond(
            status: String,
            headers: String = "",
        ) {
            output.write(
                (
                    "HTTP/1.1 $status\r\nConnection: close\r\nCache-Control: no-store\r\n" +
                        "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" +
                        "Access-Control-Allow-Headers: Range\r\n" +
                        "Access-Control-Expose-Headers: Content-Range, Accept-Ranges\r\n" +
                        "$headers\r\n"
                ).toByteArray(),
            )
        }

        val line = input.readUtf8LineStrict(256).split(' ')
        if (line.size != 3 || !line[1].startsWith(path)) return respond("404 Not Found")
        val file = line[1].removePrefix(path)
        if (file != entry && file !in files) return respond("404 Not Found")
        val method = line.first()
        var range: String? = null
        var remaining = 16_384L
        while (true) {
            val header = input.readUtf8LineStrict(remaining)
            if (header.isEmpty()) break
            remaining -= header.length + 2
            if (remaining <= 0) return respond("431 Request Header Fields Too Large")
            if (header.substringBefore(':').equals("Range", ignoreCase = true)) {
                val value = header.substringAfter(':').trim()
                if (range != null || !BYTE_RANGE.matches(value)) return respond("400 Bad Request")
                range = value
            }
        }
        if (method == "OPTIONS") return respond("204 No Content")
        if (method != "GET" && method != "HEAD") return respond("405 Method Not Allowed")

        if (playlist != null && file == entry) {
            respond("200 OK", "Content-Type: $contentType\r\nContent-Length: ${playlist.size}\r\n")
            if (method == "GET") output.write(playlist)
            return
        }
        val type =
            when {
                playlist == null -> contentType
                fragmentedMp4 -> "video/mp4"
                else -> "video/mp2t"
            }
        val request = Request.Builder().url(files.getValue(file)).method(method, null)
        if (range != null) request.header("Range", range)
        val call = calls.newCall(request.build())
        requests.add(call)
        try {
            if (listener.isClosed) return
            val response =
                try {
                    call.execute()
                } catch (_: IOException) {
                    return respond("502 Bad Gateway")
                }
            response.use {
                val status =
                    when (it.code) {
                        200 -> "200 OK"
                        206 -> "206 Partial Content"
                        416 -> "416 Range Not Satisfiable"
                        else -> return respond("502 Bad Gateway")
                    }
                val headers =
                    buildString {
                        append("Accept-Ranges: bytes\r\nContent-Type: $type\r\n")
                        it.header("Content-Range")?.takeIf(CONTENT_RANGE::matches)?.let { value ->
                            append("Content-Range: $value\r\n")
                        }
                        if (it.code != 416) {
                            it.header("Content-Length")?.toLongOrNull()?.let { size ->
                                append("Content-Length: $size\r\n")
                            }
                        }
                    }
                respond(status, headers)
                if (method == "GET" && it.isSuccessful) {
                    served = true
                    it.body.byteStream().copyTo(output, 64 * 1024)
                }
            }
        } finally {
            requests.remove(call)
        }
    }
}

private val BYTE_RANGE = Regex("bytes=([0-9]{1,19}-[0-9]{0,19}|-[0-9]{1,19})")
private val CONTENT_RANGE = Regex("bytes ([0-9]+-[0-9]+|\\*)/([0-9]+|\\*)")
