package com.sammykins.player.probe

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.sammykins.player.model.Track
import com.sammykins.player.probe.blur.showBlurCheck
import com.sammykins.player.probe.report.deviceReport
import java.io.File

/**
 * Runs one command given over adb, then reports where its output went in logcat under [TAG].
 *
 * `report` (the default) writes the device report to `files/report.json` and finishes.
 * `blur` shows the platform blur check until Back is pressed.
 */
class ProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (val command = intent.getStringExtra(EXTRA_COMMAND) ?: "report") {
            "inventory" -> {
                Thread {
                    try {
                        val server =
                            probeDevice()
                                .refresh()
                                .servers()
                                .single {
                                    it.name ==
                                        intent.getStringExtra(
                                            "server",
                                        )
                                }.connect()
                        File(filesDir, "inventory").bufferedWriter().use { out ->
                            val offset = intent.getIntExtra("offset", 0)
                            for (title in server.movieSections().flatMap { server.movies(it, offset, 50) }) {
                                for (version in server.details(title.id).versions) {
                                    for (part in version.parts) {
                                        val video = part.tracks.filterIsInstance<Track.Video>().firstOrNull()
                                        val audio = part.tracks.filterIsInstance<Track.Audio>().map { it.format.codec }
                                        out.appendLine("${title.id} ${version.id} ${part.size} ${video?.format} $audio")
                                        out.flush()
                                    }
                                }
                            }
                        }
                    } catch (error: Exception) {
                        Log.e(TAG, "Inventory failed: ${error.javaClass.simpleName}")
                    } finally {
                        runOnUiThread { finish() }
                    }
                }.start()
            }

            "link" -> {
                Thread {
                    runCatching { linkProbe() }.onFailure { Log.e(TAG, "Plex link failed", it) }
                    runOnUiThread { finish() }
                }.start()
            }

            "report" -> {
                writeReport()
            }

            "blur" -> {
                showBlurCheck(this)
            }

            else -> {
                Log.e(TAG, "Unknown command '$command'. Use report or blur.")
                finish()
            }
        }
    }

    private fun writeReport() {
        Thread {
            val file = File(filesDir, "report.json")
            runCatching { file.writeText(deviceReport(this).toString(2)) }
                .onSuccess { Log.i(TAG, "report written to ${file.path}") }
                .onFailure { Log.e(TAG, "report failed", it) }
            runOnUiThread { finish() }
        }.start()
    }

    private companion object {
        const val TAG = "Probe"
        const val EXTRA_COMMAND = "command"
    }
}
