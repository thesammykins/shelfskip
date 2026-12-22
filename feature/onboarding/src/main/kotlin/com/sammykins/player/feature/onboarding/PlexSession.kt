package com.sammykins.player.feature.onboarding

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.HomeUser
import com.sammykins.player.plex.PlexAccount
import com.sammykins.player.plex.PlexDevice
import com.sammykins.player.plex.PlexDirectory
import com.sammykins.player.plex.PlexScope
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.PlexSignInRequired
import com.sammykins.player.plex.ServerChoice
import java.io.File
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.util.UUID

/** The server picked at sign-in, by Plex's identifier and its name for showing while connecting. */
internal data class SavedServer(
    val identifier: String,
    val name: String,
)

/**
 * The device signing key restores the linked account. Only a switched member needs a sealed
 * credential, protected by a separate key in Android Keystore.
 */
class PlexSession(
    context: Context,
    private val onSignOut: () -> Unit = {},
) {
    // Both activities construct the session on Main. Open the directories on the first I/O call.
    private val folder by lazy { File(context.filesDir, "plex").apply { mkdirs() } }
    private val server by lazy { File(folder, "server") }
    private val linked by lazy { File(folder, "linked") }
    private val homeSnapshots by lazy { File(context.noBackupFilesDir, "home-shelves") }

    internal val device: PlexDevice by lazy {
        val identity = File(folder, "device")
        val id = if (identity.exists()) identity.readText() else UUID.randomUUID().toString().also(identity::writeText)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val keys =
            (
                store.getEntry(
                    id,
                    null,
                ) as? KeyStore.PrivateKeyEntry
            )?.let { KeyPair(it.certificate.publicKey, it.privateKey) }
                ?: KeyPairGenerator
                    .getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
                    .apply {
                        initialize(
                            KeyGenParameterSpec
                                .Builder(id, KeyProperties.PURPOSE_SIGN)
                                .setKeySize(2048)
                                .setDigests(KeyProperties.DIGEST_SHA256)
                                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                                .build(),
                        )
                    }.generateKeyPair()
        PlexDevice(id, keys)
    }

    internal val home = OfflineHome(context)
    var askAtLaunch by home::askAtLaunch

    fun switchUser() {
        replaceDirectory(null)
        home.switchUser()
    }

    internal fun hasAccount() = linked.exists() || server.exists()

    @Volatile
    var directory: PlexDirectory? = null
        private set

    internal fun replaceDirectory(next: PlexDirectory?) {
        directory?.close()
        directory = next
    }

    private var account: PlexAccount? = null

    private fun homeFile(storageId: String) =
        File(homeSnapshots, UUID.nameUUIDFromBytes(storageId.toByteArray()).toString())

    // Account and download reconnection hold the session monitor across network calls.
    private val cacheLock = Any()
    private var recent: HomeSnapshot? = null

    /** Decode alongside Activity setup. Only onboarding can publish, after checking the credential. */
    fun preloadHome() {
        val machine =
            try {
                saved() ?: return
            } catch (_: IOException) {
                return
            }
        val viewer = home.last() ?: return
        cachedHome(home.storageId(machine.identifier, viewer))
    }

    internal fun launchHome(machine: SavedServer): HomeSnapshot? {
        val viewer = home.launchViewer() ?: return null
        return cachedHome(home.storageId(machine.identifier, viewer))
    }

    internal fun forgetHome(storageId: String) {
        synchronized(cacheLock) {
            if (recent?.storageId == storageId) recent = null
            homeFile(storageId).delete()
        }
    }

    internal fun cachedHome(storageId: String): HomeSnapshot? =
        synchronized(cacheLock) {
            recent?.takeIf { it.storageId == storageId && it.usable }?.let { return it }
            val file = homeFile(storageId)
            val snapshot = HomeSnapshot.read(file, storageId)?.takeIf { it.hubs.isNotEmpty() }
            if (Log.isLoggable("PlayerMonitor", Log.DEBUG)) {
                val modified = file.lastModified()
                if (snapshot == null || modified <= 0) {
                    Log.d("PlayerMonitor", "home-snapshot-miss")
                } else {
                    val age = (System.currentTimeMillis() - modified).coerceAtLeast(0) / 1000
                    Log.d("PlayerMonitor", "home-snapshot-hit $age")
                }
            }
            recent = snapshot
            snapshot
        }

    @Synchronized
    fun saveHome(
        connected: PlexServer,
        snapshot: HomeSnapshot,
    ) {
        val scope = PlexScope.read(connected.storageId) ?: return
        if (directory?.server(scope) === connected && snapshot.storageId == connected.storageId) {
            homeSnapshots.mkdirs()
            snapshot.save(homeFile(connected.storageId))
            synchronized(cacheLock) { recent = snapshot.takeIf { it.hubs.isNotEmpty() } }
        }
    }

    @Synchronized
    internal fun account(): PlexAccount? {
        if (!hasAccount()) return null
        return account ?: device.refresh().also { account = it }
    }

    @Synchronized
    internal fun remember(account: PlexAccount) {
        linked.createNewFile()
        this.account = account
    }

    /** Background jobs may restore a different viewer. Never use this for navigation or external links. */
    @Synchronized
    fun server(identifier: String): PlexServer {
        val scope = PlexScope.read(identifier) ?: throw PlexSignInRequired()
        val preferred = saved() ?: throw PlexSignInRequired()
        val owner = account() ?: throw PlexSignInRequired()
        val users = home.users()
        val account =
            if (!home.hasLinkedViewer && users.isEmpty() && preferred.identifier == identifier) {
                // Installations predating Home have only one known machine and no member list.
                owner
            } else {
                val member =
                    users.singleOrNull { home.memberId(it) == scope.member }
                        ?: throw PlexSignInRequired()
                directory?.server(scope)?.let { return it }
                home.restore(member, owner)
                    ?: if (member.requiresPin) {
                        throw PlexSignInRequired()
                    } else {
                        owner.switchUser(member, null)
                            ?: throw PlexSignInRequired()
                    }
            }
        val choice =
            account.servers().singleOrNull { it.identifier == scope.machine }
                ?: throw PlexSignInRequired()
        return choice.connect(identifier)
    }

    internal fun saved(): SavedServer? =
        server
            .takeIf { it.exists() }
            ?.readLines()
            ?.takeIf { it.size == 2 && PlexScope.read(it[0])?.machine == it[0] }
            ?.let { SavedServer(it[0], it[1]) }

    @Synchronized
    internal fun save(
        choice: ServerChoice,
        connected: PlexServer,
        selected: HomeUser,
        viewer: PlexAccount,
    ) {
        val scope = PlexScope.read(connected.storageId) ?: throw PlexSignInRequired()
        if (scope != PlexScope(choice.identifier, home.memberId(selected)) || directory?.server(scope) !== connected) {
            throw PlexSignInRequired()
        }
        home.save(selected, viewer)
        server.writeText("${choice.identifier}\n${choice.name}")
    }

    /** Forgets the account and server. The device keeps its identity and offline files. */
    @Synchronized
    fun signOut() {
        linked.delete()
        server.delete()
        account = null
        replaceDirectory(null)
        home.forget()
        homeSnapshots.deleteRecursively()
        synchronized(cacheLock) { recent = null }
        onSignOut()
    }
}
