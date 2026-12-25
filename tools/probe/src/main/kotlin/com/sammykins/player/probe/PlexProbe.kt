package com.sammykins.player.probe

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.sammykins.player.plex.PlexDevice
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.ServerChoice
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.time.Instant
import java.util.UUID

internal fun Context.probeDevice(): PlexDevice {
    val identity = File(filesDir, "plex-device")
    val id = if (identity.exists()) identity.readText() else UUID.randomUUID().toString().also(identity::writeText)
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val entry = store.getEntry(id, null) as? KeyStore.PrivateKeyEntry
    val keys =
        entry?.let { KeyPair(it.certificate.publicKey, it.privateKey) } ?: KeyPairGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            .apply {
                initialize(
                    KeyGenParameterSpec
                        .Builder(id, KeyProperties.PURPOSE_SIGN)
                        .setDigests(
                            KeyProperties.DIGEST_SHA256,
                        ).setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                        .build(),
                )
            }.generateKeyPair()
    return PlexDevice(id, keys)
}

internal fun Context.probeServer(match: (ServerChoice) -> Boolean): PlexServer =
    probeDevice()
        .refresh()
        .servers()
        .single(match)
        .connect()

internal fun Context.linkProbe() {
    val device = probeDevice()
    val link = device.beginLink()
    val pending = File(filesDir, "plex-link")
    pending.writeText(link.code)
    try {
        while (Instant.now().isBefore(link.expiresAt)) {
            Thread.sleep(3000)
            if (device.poll(link) != null) return
        }
        error("Plex link expired")
    } finally {
        pending.delete()
    }
}
