package com.sammykins.player.probe

import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.DownloadVolume
import com.sammykins.player.core.downloads.OfflineSnapshot
import com.sammykins.player.core.downloads.OriginalPart
import com.sammykins.player.core.downloads.scheduleDownload
import com.sammykins.player.core.downloads.subtitles
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.OriginalPlayback
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.PlaybackState
import com.sammykins.player.playback.RemoteProgress
import com.sammykins.player.playback.Unsent
import com.sammykins.player.plex.PlayState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class PlayOriginalActivity : ComponentActivity() {
    private var playback: OriginalPlayback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lifecycleScope.launch {
            try {
                lateinit var serverId: String
                lateinit var titleId: String
                val original =
                    withContext(Dispatchers.IO) {
                        if (intent.getBooleanExtra("fixture", false)) {
                            require(!intent.getBooleanExtra("checkpoint", false)) { "A fixture has no Plex progress" }
                            return@withContext Original.Download(File(filesDir, "fixture.mp4"))
                        }
                        val downloads = (application as ProbeApplication).downloadEngine
                        if (intent.hasExtra("downloadId")) {
                            val row = requireNotNull(downloads.get(intent.getIntExtra("downloadId", 0)))
                            serverId = row.part.serverId
                            titleId = org.json.JSONObject(row.snapshot.metadataJson).getString("titleId")
                            val ready = row.state as DownloadState.Ready
                            return@withContext Original.Download(ready.file.toFile(), subtitles = ready.subtitles())
                        }
                        val name = intent.getStringExtra("server")
                        val choice = probeDevice().refresh().servers().single { it.name == name }
                        val server = choice.connect()
                        val details = server.details(requireNotNull(intent.getStringExtra("title")))
                        serverId = choice.identifier
                        titleId = details.title.id
                        val version = details.versions.single { it.id == intent.getLongExtra("version", -1) }
                        val part = version.parts.single()
                        if (intent.getBooleanExtra("download", false)) {
                            if (Build.VERSION.SDK_INT < 34) error("Original download jobs need Android 14")
                            val item =
                                OriginalPart(
                                    choice.identifier,
                                    "${details.title.id}:${part.id}",
                                    requireNotNull(part.size),
                                )
                            val snapshot =
                                OfflineSnapshot(
                                    details.title.name,
                                    org.json
                                        .JSONObject()
                                        .put(
                                            "titleId",
                                            details.title.id,
                                        ).put("offset", details.title.offsetMs)
                                        .toString(),
                                    null,
                                )
                            val id =
                                downloads.list().singleOrNull { it.part == item }?.id
                                    ?: downloads.enqueue(item, DownloadVolume.Internal, snapshot)
                            check(
                                scheduleDownload(this@PlayOriginalActivity, id, item.size) ==
                                    android.app.job.JobScheduler.RESULT_SUCCESS,
                            )
                            Log.i("Probe", "Scheduled download $id")
                        }
                        Original.Stream(server.partUrl(part), server.calls, part.roles, server.subtitles(part))
                    }
                val player =
                    OriginalPlayback(
                        this@PlayOriginalActivity,
                        original,
                        intent.getLongExtra("start", 0),
                        PlaybackOutput(
                            matchFrameRate = intent.getBooleanExtra("matchFrameRate", true),
                            audioPassthrough = intent.getBooleanExtra("audioPassthrough", true),
                        ),
                    )
                playback = player
                setContent { player.Video() }
                val output = File(filesDir, "playback.txt")
                var sought = false
                var switched = false
                while (true) {
                    delay(1000)
                    val state = player.state.value
                    output.writeText(
                        "$state position=${player.positionMs} drops=${player.droppedFrames}\n${player.tracks}",
                    )
                    if (state is PlaybackState.Failed || state == PlaybackState.Ended) break
                    if (!sought && state == PlaybackState.Playing && intent.hasExtra("seek")) {
                        delay(5000)
                        player.seekTo(intent.getLongExtra("seek", 0))
                        sought = true
                    }
                    if (state == PlaybackState.Playing && intent.getBooleanExtra("checkpoint", false)) {
                        if (!switched) {
                            val audio = player.tracks.first { it.mime?.startsWith("audio/") == true && !it.selected }
                            player.select(audio)
                            val text =
                                player.tracks.first {
                                    it.mime?.startsWith("audio/") == false && !it.selected &&
                                        it.language == "en"
                                }
                            player.select(text)
                            switched = true
                            delay(6000)
                        } else {
                            player.pause()
                            val position = player.positionMs
                            val session =
                                java.util.UUID
                                    .randomUUID()
                                    .toString()
                            val journal = PlaybackProgress(this@PlayOriginalActivity, serverId)
                            withContext(Dispatchers.IO) { journal.checkpoint(titleId, position, Long.MAX_VALUE) }
                            output.appendText(
                                "\npaused=$position network=${getSystemService(
                                    android.net.ConnectivityManager::class.java,
                                ).activeNetwork != null}",
                            )
                            while (true) {
                                try {
                                    withContext(Dispatchers.IO) {
                                        val server =
                                            probeDevice()
                                                .refresh()
                                                .servers()
                                                .single {
                                                    it.identifier ==
                                                        serverId
                                                }.connect()
                                        val title = server.details(titleId).title
                                        val sent =
                                            journal.sync(
                                                titleId,
                                                {
                                                    server.details(titleId).title.let {
                                                        RemoteProgress(it.offsetMs, it.lastViewedAtMs)
                                                    }
                                                },
                                            ) {
                                                server.report(
                                                    title,
                                                    (it as Unsent.Position).ms,
                                                    PlayState.PAUSED,
                                                    session,
                                                )
                                            }
                                        output.appendText("\nsent=$sent plex=${server.details(titleId).title.offsetMs}")
                                    }
                                    break
                                } catch (_: java.io.IOException) {
                                    delay(5000)
                                }
                            }
                            break
                        }
                    }
                }
            } catch (error: Exception) {
                Log.e("Probe", "Original playback: ${error.javaClass.simpleName}")
            }
        }
    }

    override fun onDestroy() {
        playback?.close()
        super.onDestroy()
    }
}
