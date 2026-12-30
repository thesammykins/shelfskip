package com.sammykins.player.feature.onboarding

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import com.sammykins.player.plex.HomeUser
import com.sammykins.player.plex.PlexAccount
import com.sammykins.player.plex.PlexScope
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/** Only the first Home administrator inherits the installation's original, unqualified keys. */
internal class OfflineHome(
    context: Context,
) {
    private val store = context.getSharedPreferences("plex-home", Context.MODE_PRIVATE)

    var askAtLaunch: Boolean
        get() = store.getBoolean("ask", false)
        set(value) = store.edit { putBoolean("ask", value) }

    /** The servers each viewer turned off. A storage ID names both the machine and the viewer. */
    var off: Set<String>
        get() = store.getStringSet("off", null).orEmpty().toSet()
        set(value) = store.edit { putStringSet("off", value) }

    // Older builds set "connected" even when the installation had never shown the reveal.
    var welcomeShown: Boolean
        get() = store.getBoolean("welcomeShown", false)
        set(value) = store.edit { putBoolean("welcomeShown", value) }

    fun wall(
        storageId: String,
        fresh: Boolean = false,
    ) = store.wall(storageId, fresh)

    fun switchUser() =
        store.edit {
            putString("last", "")
            remove("member")
        }

    fun last(): HomeUser? {
        if (askAtLaunch) return null
        val last = store.getString("last", store.getString("linked", null))
        return users().singleOrNull { it.uuid == last }
    }

    /** Only a previously connected viewer can see shelves before the household refresh. */
    fun launchViewer(): HomeUser? {
        val user = last() ?: return null
        if (user.uuid != store.getString("last", null)) return null
        if (user.uuid == store.getString("linked", null)) return user
        val sealed = store.getString("member", null) ?: return null
        return user.takeIf {
            runCatching {
                PlexAccount.canRestoreMember(
                    memberKey(),
                    user,
                    sealed,
                )
            }.getOrDefault(false)
        }
    }

    fun load(account: PlexAccount): List<HomeUser> {
        val linked = store.getString("linked", null) ?: account.userId()
        val members = account.homeUsers()
        require(members.any { it.uuid == linked })
        remember(members, linked)
        return members
    }

    fun save(
        user: HomeUser,
        account: PlexAccount,
    ) {
        val sealed = if (user.uuid == store.getString("linked", null)) null else account.sealMember(memberKey(), user)
        store.edit {
            putString("last", user.uuid)
            putString("member", sealed)
        }
    }

    fun restore(
        user: HomeUser,
        owner: PlexAccount,
    ): PlexAccount? {
        if (user.uuid == store.getString("linked", null)) return owner
        if (user.uuid != store.getString("last", null)) return null
        val sealed = store.getString("member", null) ?: return null
        return runCatching { owner.restoreMember(memberKey(), user, sealed) }.getOrNull()
    }

    private fun memberKey() = profileKey("plex-home-member")

    fun memberId(user: HomeUser): String? = user.uuid.takeUnless { it == store.getString("owner", null) }

    fun storageId(
        server: String,
        user: HomeUser,
    ): String = PlexScope(server, memberId(user)).storageId

    private fun remember(
        users: List<HomeUser>,
        linked: String,
    ) {
        val list = JSONArray()
        for (user in users) {
            list.put(
                JSONObject().apply {
                    put("uuid", user.uuid)
                    put("name", user.title)
                    put("admin", user.admin)
                    put("locked", user.requiresPin)
                    put("updated", user.updatedAt)
                },
            )
        }
        store.edit {
            putString("linked", linked)
            if (!store.contains("owner")) putString("owner", linked)
            for (key in store.all.keys) {
                if (key.startsWith("pin:") && users.none { it.requiresPin && key == it.pinKey }) remove(key)
            }
            putString("users", list.toString())
        }
    }

    private val HomeUser.pinKey get() = "pin:$uuid:$updatedAt"

    fun users(): List<HomeUser> =
        runCatching {
            val list = JSONArray(store.getString("users", "[]"))
            List(list.length()) { index ->
                val row = list.getJSONObject(index)
                HomeUser(
                    row.getString("uuid"),
                    row.getString("name"),
                    row.getBoolean("admin"),
                    row.getBoolean("locked"),
                    row.getLong("updated"),
                )
            }
        }.getOrDefault(emptyList())

    fun forget() {
        store.edit {
            remove("users")
            remove("linked")
            remove("last")
            remove("member")
            remove("off")
            store.all.keys
                .filter { it.startsWith("pin:") }
                .forEach { remove(it) }
        }
    }

    fun record(
        user: HomeUser,
        pin: String?,
    ) {
        val proof = pin?.let { Base64.getEncoder().encodeToString(proof(user, it)) }
        store.edit { putString(user.pinKey, proof) }
    }

    fun accepts(
        user: HomeUser,
        pin: String?,
    ): Boolean {
        if (!user.requiresPin) return true
        val saved = store.getString(user.pinKey, null) ?: return false
        return pin != null && MessageDigest.isEqual(Base64.getDecoder().decode(saved), proof(user, pin))
    }

    /** A copied preferences file alone must not let anyone try all 10,000 PINs. */
    private fun proof(
        user: HomeUser,
        pin: String,
    ): ByteArray {
        val alias = "plex-home-pin"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key =
            keys.getKey(alias, null)
                ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").run {
                    init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).build())
                    generateKey()
                }
        return Mac.getInstance("HmacSHA256").run {
            init(key)
            doFinal("${user.uuid}:$pin".toByteArray())
        }
    }
}

/** Records that this viewer has seen this server's poster wall. Null if they already have, unless nothing is saved yet. */
internal fun SharedPreferences.wall(
    storageId: String,
    fresh: Boolean,
): (() -> Unit)? {
    val key = "wall:$storageId"
    return { edit { putBoolean(key, true) } }.takeIf { fresh || !getBoolean(key, false) }
}

internal fun profileKey(alias: String): SecretKey {
    val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    return keys.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
        val purpose = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        init(
            KeyGenParameterSpec
                .Builder(alias, purpose)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        generateKey()
    }
}
