package com.sammykins.player.party

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

/** 24 symbols carry 120 random bits. The relay never receives this secret. */
internal const val INVITE_LENGTH = 24

internal fun newInvite(): String {
    val random = SecureRandom()
    return String(CharArray(INVITE_LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })
}

internal fun readInvite(text: String): String? =
    text
        .filterNot { it.isWhitespace() || it == '-' }
        .uppercase()
        .takeIf { code -> code.length == INVITE_LENGTH && code.all { it in ALPHABET } }

/**
 * Every room key comes from the invite secret through HKDF-SHA256 (RFC 5869). Messages use AES-256-GCM with a
 * random 96-bit nonce and the seat as associated data, so the relay can neither read nor redirect them.
 */
internal class RoomKeys(
    secret: ByteArray,
) {
    private val prk = hmac("shelfskip party v1".toByteArray(), secret)

    private fun expand(info: String): ByteArray = hmac(prk, info.toByteArray() + 1.toByte())

    /** One-way, so the relay can route the room without learning the secret. */
    val locator = expand("locator").copyOf(16).toHexString()
    private val toGuest = SecretKeySpec(expand("host to guest"), "AES")
    private val toHost = SecretKeySpec(expand("guest to host"), "AES")
    private val titles = expand("title")

    /** Room-scoped, so the same title has an unrelated identity in every other room. */
    fun identity(guid: String) = hmac(titles, guid.toByteArray()).toHexString()

    fun seal(
        fromHost: Boolean,
        seat: Int,
        message: String,
    ): String {
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val body = message.toByteArray()
        // Pad to 256-byte steps so the length doesn't reveal the length of a title.
        val padded = body.copyOf((body.size / 256 + 1) * 256)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, if (fromHost) toGuest else toHost, GCMParameterSpec(128, nonce))
        cipher.updateAAD("seat:$seat".toByteArray())
        return Base64.getEncoder().encodeToString(nonce + cipher.doFinal(padded))
    }

    /** Throws GeneralSecurityException for anything the room key didn't seal for this seat. */
    fun open(
        fromHost: Boolean,
        seat: Int,
        box: String,
    ): String {
        val bytes = Base64.getDecoder().decode(box)
        require(bytes.size > 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, if (fromHost) toGuest else toHost, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD("seat:$seat".toByteArray())
        val padded = cipher.doFinal(bytes, 12, bytes.size - 12)
        return String(padded, 0, padded.indexOfFirst { it == 0.toByte() }.takeIf { it >= 0 } ?: padded.size)
    }

    private companion object {
        fun hmac(
            key: ByteArray,
            data: ByteArray,
        ): ByteArray =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(key, "HmacSHA256"))
                doFinal(data)
            }
    }
}
