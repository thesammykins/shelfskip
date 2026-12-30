package com.sammykins.player.feature.livetv

import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinChannelId
import com.sammykins.player.jellyfin.JellyfinRecording
import com.sammykins.player.jellyfin.JellyfinTimer
import com.sammykins.player.jellyfin.canManageRecordings
import com.sammykins.player.jellyfin.canRecordSeries
import com.sammykins.player.jellyfin.cancel
import com.sammykins.player.jellyfin.record
import com.sammykins.player.jellyfin.recordings
import com.sammykins.player.jellyfin.timers
import com.sammykins.player.model.Booking
import com.sammykins.player.model.Programme
import com.sammykins.player.model.RecordingRule
import com.sammykins.player.plex.PlexBooking
import com.sammykins.player.plex.PlexChannelId
import com.sammykins.player.plex.PlexSource
import com.sammykins.player.plex.bookings
import com.sammykins.player.plex.canRecordSeries
import com.sammykins.player.plex.cancel
import com.sammykins.player.plex.record

/** One server's recordings. The programmes and bookings it is given came from it, and it rechecks them. */
internal interface Dvr {
    /** Names the server when the guide covers several. */
    val server: String?

    /** Null when this viewer can't record. */
    fun bookings(): List<Booking>?

    /** Null when finished recordings are in the library instead. */
    fun recordings(): List<JellyfinRecording>?

    fun canRecordSeries(show: Programme<*>): Boolean

    /** Returns the bookings in the way, or none once [show] is booked. */
    fun record(
        show: Programme<*>,
        rule: RecordingRule,
        replace: Booking?,
    ): List<Booking>

    fun cancel(booking: Booking)
}

internal class JellyfinDvr(
    private val jellyfin: Jellyfin,
) : Dvr {
    override val server = null

    private fun Programme<*>.own() = Programme(channel as JellyfinChannelId, id, title, start, end)

    override fun bookings() =
        if (jellyfin.canManageRecordings()) {
            jellyfin.timers(RecordingRule.Series) + jellyfin.timers(RecordingRule.Once)
        } else {
            null
        }

    override fun recordings() = jellyfin.recordings()

    override fun canRecordSeries(show: Programme<*>) = jellyfin.canRecordSeries(show.own())

    override fun record(
        show: Programme<*>,
        rule: RecordingRule,
        replace: Booking?,
    ) = jellyfin.record(show.own(), rule, replace as JellyfinTimer?)

    override fun cancel(booking: Booking) = jellyfin.cancel(booking as JellyfinTimer)
}

internal class PlexDvr(
    source: PlexSource,
    override val server: String?,
) : Dvr {
    private val tv = source.server.liveTv

    private fun Programme<*>.own() = Programme(channel as PlexChannelId, id, title, start, end)

    override fun bookings() = tv.bookings()

    override fun recordings() = null

    override fun canRecordSeries(show: Programme<*>) = tv.canRecordSeries(show.own())

    override fun record(
        show: Programme<*>,
        rule: RecordingRule,
        replace: Booking?,
    ) = tv.record(show.own(), rule, replace as PlexBooking?)

    override fun cancel(booking: Booking) = tv.cancel(booking as PlexBooking)
}
