package com.sammykins.player.shared

import android.net.ConnectivityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageResult
import com.sammykins.player.core.designsystem.AheadOfTime
import com.sammykins.player.core.designsystem.ArtworkLibrary
import com.sammykins.player.core.designsystem.HomeArtwork
import com.sammykins.player.core.designsystem.LibraryArtwork
import com.sammykins.player.core.designsystem.SaveLibraryArtwork
import com.sammykins.player.feature.settings.SavedArtwork
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Title
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.flow.map
import java.io.IOException

/** Keeps files only where the viewer asked for them. An existing file is still used. */
internal class ArtworkSaver(
    private val choice: suspend () -> SavedArtwork,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val saves =
            when (choice()) {
                SavedArtwork.Library -> true
                SavedArtwork.Home -> request.extras[HomeArtwork] ?: false
                SavedArtwork.None -> false
            }
        if (saves) return chain.proceed()
        // Fetching ahead without saving would download the picture twice.
        if (request.extras[AheadOfTime] == true) return ErrorResult(null, request, IOException("Artwork isn’t saved"))
        return chain.withRequest(request.newBuilder().diskCachePolicy(CachePolicy.READ_ONLY).build()).proceed()
    }
}

@Composable
fun MediaApplication.SaveLibraries(servers: List<PlexServer>) {
    for (server in servers) {
        key(server) {
            SaveLibrary(
                server,
                server.storageId,
                server::artworkTitles,
            ) { a, w, h -> server.artworkUrl(a, w, h).toString() }
        }
    }
}

@Composable
fun MediaApplication.SaveLibrary(server: Jellyfin) =
    SaveLibrary(server, server.storageId, server::artworkTitles) { a, w, h -> server.artworkUrl(a, w, h).toString() }

/** The URLs must match the ones cards and Details ask for, or the files go unused. */
@Composable
private fun MediaApplication.SaveLibrary(
    server: Any,
    storageId: String,
    titles: () -> List<Title>,
    url: (Artwork, Int, Int) -> String,
) {
    val choice by remember { settings.values.map { it.savedArtwork } }.collectAsState(null)
    if (choice != SavedArtwork.Library) return
    val library =
        remember(server) {
            val network = getSystemService(ConnectivityManager::class.java)
            object : ArtworkLibrary {
                override val unmetered get() = !network.isActiveNetworkMetered

                override suspend fun due(sizes: String) = libraryDue("$storageId $sizes")

                override fun list(): LibraryArtwork {
                    val all = titles()
                    return LibraryArtwork(
                        all.mapNotNull { it.poster }.map { url(it, 288, 432) },
                        all.mapNotNull { it.logo }.map { url(it, 720, 224) },
                        all.mapNotNull { it.backdrop }.map { url(it, 1920, 1080) },
                    )
                }

                override fun saved(sizes: String) = librarySaved("$storageId $sizes")
            }
        }
    SaveLibraryArtwork(library)
}
