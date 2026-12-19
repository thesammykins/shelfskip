package com.sammykins.player.feature.player

import android.content.Context
import com.sammykins.player.model.TitleKind
import com.sammykins.player.party.Alignment
import com.sammykins.player.party.Connection
import com.sammykins.player.party.LocalOriginal
import com.sammykins.player.party.Participation
import com.sammykins.player.party.PartySession
import com.sammykins.player.playback.LanguagePreferences
import com.sammykins.player.playback.OriginalPlayback
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackSpeed
import com.sammykins.player.playback.PlaybackState
import com.sammykins.player.playback.ShowTrackPreferences
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.TogetherSession
import com.sammykins.player.plex.TogetherState
import kotlinx.coroutines.delay
import kotlin.math.abs

/** One decoder per matched item. The room outlives it. Run follow on the playback thread. */
internal class PartyPlayback(
    context: Context,
    server: PlexServer,
    output: PlaybackOutput,
    private val original: LocalOriginal,
    private val index: Int,
) : AutoCloseable {
    private val part = original.part
    private val show = (original.details.title.kind as? TitleKind.Episode)?.showId
    val engine =
        OriginalPlayback(
            context,
            server.stream(part),
            output = output.copy(speed = PlaybackSpeed.Normal),
            languages = LanguagePreferences(context, server.storageId).defaults,
            showTracks = show?.let { ShowTrackPreferences(context, server.storageId, it) },
            autoplay = false,
        )

    suspend fun follow(session: TogetherSession) {
        var lastSeek = 0L
        try {
            while (true) {
                val state = session.state.value
                val playback = engine.state.value
                if (state == TogetherState.Disconnected || playback == PlaybackState.Ended ||
                    playback is PlaybackState.Failed || playback == PlaybackState.CannotShowHdrCorrectly
                ) {
                    return
                }
                if (state !is TogetherState.Playback || playback == PlaybackState.Loading) {
                    session.ready(false)
                    engine.pause()
                } else {
                    val target = state.positionMs
                    val now = System.nanoTime() / 1_000_000
                    val drift = abs(target - engine.positionMs)
                    // Let a decoder finish catching up before seeking again.
                    if (drift > (if (state.paused) 80 else 500) && now - lastSeek > 1000) {
                        session.ready(false)
                        engine.seekTo(target)
                        lastSeek = now
                    } else {
                        session.ready(true)
                        if (state.paused && playback == PlaybackState.Playing) engine.pause()
                        if (!state.paused && playback == PlaybackState.Paused) engine.play()
                    }
                }
                delay(40)
            }
        } finally {
            session.ready(false)
            engine.pause()
        }
    }

    suspend fun follow(
        room: PartySession,
        onEnd: (Int) -> Unit,
        onProblem: (Participation) -> Unit,
    ) {
        val item = original.item(room)
        val alignment = Alignment()
        var sent: Pair<Int, Participation>? = null
        try {
            while (true) {
                val joined = room.connection.value as? Connection.Joined
                if (joined == null) {
                    engine.pause()
                    sent = null
                    delay(100)
                    continue
                }
                val state = joined.state
                val description = state.item ?: return
                if (state.index != index || !description.matches(item)) return
                val playback = engine.state.value
                val status =
                    when {
                        playback is PlaybackState.Failed || playback == PlaybackState.CannotShowHdrCorrectly -> {
                            Participation.Missing
                        }

                        playback == PlaybackState.Loading -> {
                            Participation.Buffering
                        }

                        engine.durationMs?.let(description::sameLength) != true -> {
                            Participation.Different
                        }

                        playback == PlaybackState.Ended && room.host && joined.playing -> {
                            onEnd(state.sequence)
                            return
                        }

                        else -> {
                            val seek = alignment.seekTarget(joined, engine.positionMs)
                            if (seek != null) {
                                engine.seekTo(seek)
                                Participation.Buffering
                            } else {
                                Participation.Ready
                            }
                        }
                    }
                val update = state.sequence to status
                if (update != sent) {
                    room.status(state.sequence, status)
                    sent = update
                }
                if (status == Participation.Different || status == Participation.Missing) {
                    onProblem(status)
                    return
                }
                if (joined.playing && status == Participation.Ready) {
                    if (playback == PlaybackState.Paused) engine.play()
                } else {
                    engine.pause()
                }
                delay(40)
            }
        } finally {
            engine.pause()
        }
    }

    override fun close() = engine.close()
}
