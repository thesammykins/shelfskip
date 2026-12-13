package com.sammykins.player.party

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.json.Json
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

private const val PORT = 48787
private const val TIMEOUT = 4000
private const val LIFETIME = 8 * 3600000L

private fun randomKey() = ByteArray(16).also { SecureRandom().nextBytes(it) }.toHexString()

private fun X509Certificate.pin() =
    MessageDigest
        .getInstance("SHA-256")
        .digest(encoded)
        .toHexString()
        .take(32)

/** Trust only this room's ephemeral certificate, before sending the private half of the invite. */
private class PeerTrust(
    private val pin: String,
) : X509TrustManager {
    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()

    override fun checkClientTrusted(
        chain: Array<X509Certificate>,
        authType: String,
    ): Nothing = throw CertificateException()

    override fun checkServerTrusted(
        chain: Array<X509Certificate>,
        authType: String,
    ) {
        if (chain.firstOrNull()?.pin() != pin) throw CertificateException()
    }
}

/** The Android host owns the clock and the room. The only recurring guest message is its report. */
class DirectParty private constructor(
    scope: CoroutineScope,
    address: String?,
    invite: String?,
) : PartySession {
    override val host = address == null
    private val current = MutableStateFlow<Connection>(Connection.Connecting)
    override val connection = current.asStateFlow()
    private val room = HostRoom(::now)
    private val guest = GuestLink()

    @Volatile
    private var keys = invite?.let { RoomKeys(it.toByteArray()) }
    private var sent = 0L
    private var seat: String? = null
    private var connected = false

    @Volatile
    private var resumeUntil = Long.MAX_VALUE
    private val worker =
        scope.launch(Dispatchers.IO) {
            try {
                if (address == null) listen() else connect(address, requireNotNull(invite))
            } catch (_: IOException) {
                end(0)
            } catch (_: GeneralSecurityException) {
                end(0)
            } catch (_: IllegalArgumentException) {
                end(4004)
            } finally {
                end(4000)
            }
        }

    companion object {
        fun host(scope: CoroutineScope) = DirectParty(scope, null, null)

        fun join(
            scope: CoroutineScope,
            address: String,
            invite: String,
        ): DirectParty {
            val code = invite.filterNot { it.isWhitespace() || it == '-' }.lowercase()
            require(code.matches(Regex("[0-9a-f]{64}")))
            require(address.isNotBlank() && address.length <= 253 && address.matches(Regex("[a-zA-Z0-9.:-]+")))
            return DirectParty(scope, address, code)
        }
    }

    override fun identity(guid: String) = requireNotNull(keys).identity(guid)

    private fun end(code: Int) {
        current.update { if (it is Connection.Ended) it else Connection.Ended(code) }
    }

    override fun close() {
        end(4000)
        worker.cancel()
    }

    private suspend fun listen() =
        coroutineScope {
            val cert =
                HeldCertificate
                    .Builder()
                    .commonName("Shelfskip")
                    .duration(8, TimeUnit.HOURS)
                    .build()
            val tls =
                HandshakeCertificates
                    .Builder()
                    .heldCertificate(cert)
                    .build()
                    .sslContext()
            val code = cert.certificate.pin() + randomKey()
            keys = RoomKeys(code.toByteArray())
            val expiry = now() + LIFETIME
            val slots = Semaphore(3)
            tls.serverSocketFactory.createServerSocket(PORT, 4).use { listener ->
                listener.soTimeout = 500
                if (!current.compareAndSet(Connection.Connecting, Connection.Joined(code, room.state, 0))) return@use
                while (isActive && current.value !is Connection.Ended && now() < expiry && now() < resumeUntil) {
                    val peer =
                        try {
                            listener.accept() as SSLSocket
                        } catch (_: SocketTimeoutException) {
                            continue
                        }
                    if (!slots.tryAcquire()) {
                        peer.close()
                        continue
                    }
                    launch {
                        try {
                            peer.use { serve(it, code) }
                        } catch (_: IOException) {
                            // Only the authenticated peer can change readiness or reserve the seat.
                        } catch (_: IllegalArgumentException) {
                            // Invalid report. Drop this socket without ending the host's room.
                        } finally {
                            slots.release()
                        }
                    }
                }
                end(4000)
            }
        }

    @Synchronized
    private fun admit(key: String): Boolean {
        if (connected || (seat != null && key != seat) || now() >= resumeUntil) return false
        seat = key
        connected = true
        resumeUntil = Long.MAX_VALUE
        return true
    }

    private suspend fun serve(
        socket: SSLSocket,
        code: String,
    ) {
        socket.soTimeout = TIMEOUT
        socket.tcpNoDelay = true
        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)
        val credential = input.readUTF()
        if (credential.length != 64 ||
            !MessageDigest.isEqual(credential.take(32).toByteArray(), code.takeLast(32).toByteArray())
        ) {
            output.writeInt(4001)
            return
        }
        if (!admit(credential.takeLast(32))) {
            output.writeInt(4002)
            return
        }
        try {
            output.writeInt(0)
            while (true) {
                val message = input.readUTF()
                if (message == "leave") {
                    end(4000)
                    return
                }
                if (current.value !is Connection.Joined) return
                val update = Json.decodeFromString<Report>(message)
                val reply =
                    synchronized(this) {
                        if (room.report(1, update)) publish()
                        room.view(1)?.let { Snapshot(now(), it, ++sent, update.sent) }
                    } ?: continue
                output.writeUTF(Json.encodeToString(reply))
                delay(20)
            }
        } finally {
            synchronized(this) {
                connected = false
                resumeUntil = now() + 60000
                room.online(1, false)
                publish()
            }
            if (current.value is Connection.Ended) output.writeUTF("end")
        }
    }

    private suspend fun connect(
        address: String,
        invite: String,
    ) {
        val tls = SSLContext.getInstance("TLS")
        tls.init(null, arrayOf(PeerTrust(invite.take(32))), null)
        val credential = invite.takeLast(32) + randomKey()
        var deadline = now() + 15000
        while (current.value !is Connection.Ended && now() < deadline) {
            try {
                (tls.socketFactory.createSocket() as SSLSocket).use { socket ->
                    socket.soTimeout = TIMEOUT
                    socket.tcpNoDelay = true
                    socket.connect(InetSocketAddress(address, PORT), TIMEOUT)
                    socket.startHandshake()
                    val output = DataOutputStream(socket.outputStream)
                    val input = DataInputStream(socket.inputStream)
                    output.writeUTF(credential)
                    val result = input.readInt()
                    if (result != 0) {
                        if (result == 4002 && current.value == Connection.Reconnecting) throw IOException()
                        return end(result)
                    }
                    try {
                        while (current.value !is Connection.Ended) {
                            output.writeUTF(Json.encodeToString(guest.report()))
                            val message = input.readUTF()
                            if (message == "end") return end(4000)
                            val timeline = guest.receive(Json.decodeFromString<Snapshot>(message))
                            val offset = guest.offset
                            if (timeline != null && offset != null) {
                                current.update {
                                    if (it is Connection.Ended) it else Connection.Joined(invite, timeline, offset)
                                }
                            }
                            delay(100)
                        }
                    } finally {
                        if (current.value is Connection.Ended) output.writeUTF("leave")
                    }
                }
            } catch (_: SSLHandshakeException) {
                return end(4001)
            } catch (_: IOException) {
                val previous = current.value
                if (previous is Connection.Joined && current.compareAndSet(previous, Connection.Reconnecting)) {
                    guest.reset()
                    deadline = now() + 60000
                }
                delay(750)
            }
        }
        end(0)
    }

    /** Call with the lock held. */
    private fun publish() {
        current.update { if (it is Connection.Joined) it.copy(state = room.state) else it }
    }

    private fun change(
        sequence: Int,
        block: HostRoom.() -> Unit,
    ) {
        if (!host) return
        synchronized(this) {
            if ((current.value as? Connection.Joined)?.state?.sequence != sequence) return
            room.block()
            publish()
        }
    }

    override fun status(
        sequence: Int,
        status: Participation,
    ) {
        val ready = status == Participation.Ready
        if (host) change(sequence) { hostReady(sequence, ready) } else guest.status(sequence, ready)
    }

    override fun load(
        sequence: Int,
        item: PartyItem,
        autoplay: Boolean,
        playAnyway: Boolean,
    ) = change(sequence) { load(sequence, item, autoplay, playAnyway) }

    override fun play(
        sequence: Int,
        anyway: Boolean,
    ) = change(sequence) { play(sequence, anyway) }

    override fun pause(sequence: Int) = change(sequence) { pause(sequence) }

    override fun seek(
        sequence: Int,
        ms: Long,
    ) = change(sequence) { seek(sequence, ms) }

    override fun requestPause() {
        if (!host) guest.ask()
    }

    override fun answerPause(accept: Boolean) {
        if (!host) return
        synchronized(this) {
            room.answer(accept)
            publish()
        }
    }
}
