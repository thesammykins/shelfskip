package com.sammykins.player.core.downloads

import android.util.Log
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.SaveActions
import com.sammykins.player.model.SaveState
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val TAG = "TitleSaver"

/** What a server gives for saving its titles. Called off the main thread. */
interface SaveSource {
    /** [title]'s details now and the files this viewer may save from it, or null when the server no longer has it. */
    fun find(title: Title): Pair<TitleDetails, List<MediaPart>>?

    /** What this viewer may save: the original files, smaller copies too, or nothing. */
    fun qualities(): List<DownloadQuality>

    /**
     * What Downloads and the player need offline. [details] and the episode after it, [next], are read when not given.
     * A failed lookup saves the title without that detail rather than refusing it.
     */
    fun snapshot(
        title: Title,
        part: MediaPart,
        details: TitleDetails?,
        next: Title?,
    ): OfflineSnapshot

    /** Which of these shows the server holds more than once, so Downloads keeps their episodes together. */
    val seriesLinks: ((Set<String>) -> Map<String, List<String>>)? get() = null
}

/** Which titles to save together. */
class SaveList(
    val name: String,
    /** What it holds: "episode", "film" or "title". */
    val noun: String,
    /** Whether these are a show's episodes in order, so each one leads to the next offline. */
    val episodes: Boolean,
    /** Reads the titles, in viewing order. Called off the main thread. */
    val read: () -> List<Title>,
    /** The whole show, when this is one of its seasons. */
    val wider: SaveList? = null,
    /** The file to save among [TitleDetails.versions], or null when none fits. */
    val pick: (Title, TitleDetails) -> MediaPart?,
)

/** Saves titles for offline from one page: one at once, or several after showing what they would take. */
class TitleSaver(
    private val scope: CoroutineScope,
    private val downloads: Downloads,
    private val source: SaveSource,
) : SaveActions {
    private val mutableState = MutableStateFlow<SaveState?>(null)

    /** What the open check would queue, or null when none is open. */
    val state = mutableState.asStateFlow()

    private val mutableFailed = MutableStateFlow(false)

    /** Whether the last download couldn't start. */
    val failed = mutableFailed.asStateFlow()

    private var starting = false
    private var checking: Job? = null
    private var list: SaveList? = null
    private var quality = DownloadQuality.Original
    private var plans = emptyMap<Pair<DownloadVolume, DownloadQuality>, SavePlan>()

    /** The checked titles' details and the episode after each, so saving them reads nothing again. */
    private var known = emptyMap<String, Pair<TitleDetails, Title?>>()

    fun save(
        title: Title,
        part: MediaPart,
        quality: DownloadQuality,
        details: TitleDetails? = null,
    ) {
        val volume = downloads.target.value.volume
        start {
            val snapshot = withContext(Dispatchers.IO) { source.snapshot(title, part, details, null) }
            downloads.start(title.saved(downloads.storageId, part, quality), snapshot, volume)
        }
    }

    /** Works out which titles of [list] are missing and the space they need, in [quality] where the server offers it. */
    fun check(
        list: SaveList,
        quality: DownloadQuality,
    ) {
        this.list = list
        this.quality = quality
        mutableState.value = SaveState.Checking(list.name, list.noun)
        checking?.cancel()
        checking =
            scope.launch {
                try {
                    val found = find(list)
                    val qualities = withContext(Dispatchers.IO) { source.qualities() }
                    if (quality !in qualities) this@TitleSaver.quality = DownloadQuality.Original
                    val titles = found.map { (details, part) -> details.title to part }
                    plan(list, titles, qualities)
                    known =
                        found.indices.associate { index ->
                            val details = found[index].first
                            details.title.id to (details to if (list.episodes) titles.following(index) else null)
                        }
                    show()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Couldn't check the titles to save", e)
                    mutableState.value = SaveState.Failed(list.name, list.noun)
                }
            }
    }

    override val widen get() = list?.wider?.let { { check(it, quality) } }

    override fun retry() {
        list?.let { check(it, quality) }
    }

    /** The same details and version policy Play uses, a few titles at a time. */
    private suspend fun find(list: SaveList): List<Pair<TitleDetails, MediaPart?>> {
        val titles = withContext(Dispatchers.IO) { list.read() }
        var checked = 0
        mutableState.value = SaveState.Checking(list.name, list.noun, 0, titles.size)
        val calls = Semaphore(4)
        return coroutineScope {
            titles
                .map { title ->
                    async {
                        val found = calls.withPermit { withContext(Dispatchers.IO) { source.find(title) } }
                        mutableState.value = SaveState.Checking(list.name, list.noun, ++checked, titles.size)
                        val (details, files) = found ?: (TitleDetails(title, emptyList()) to emptyList())
                        val offered = details.versions.filter { version -> version.parts.all { it in files } }
                        details to list.pick(title, details.copy(versions = offered))
                    }
                }.awaitAll()
        }
    }

    private suspend fun plan(
        list: SaveList,
        titles: List<Pair<Title, MediaPart?>>,
        qualities: List<DownloadQuality>,
    ) {
        val rows = downloads.all.first()
        downloads.refreshPlaces()
        val target = downloads.target.value
        val allowance = downloads.allowance()
        plans =
            withContext(Dispatchers.IO) {
                val outputs = target.places.flatMap { place -> qualities.map { place to it } }
                outputs.associate { (place, output) ->
                    val plan =
                        savePlan(
                            list.name,
                            list.noun,
                            titles,
                            downloads.storageId,
                            rows,
                            place.freeBytes,
                            output,
                            place.volume,
                            allowance,
                        )
                    val state = plan.state.copy(converts = qualities.size > 1)
                    (place.volume to output) to SavePlan(state, plan.missing)
                }
            }
    }

    /** The plan for where the viewer now wants it, at the quality they chose. A card that has since returned needs one. */
    private fun show() {
        val target = downloads.target.value
        val plan = plans[target.volume to quality] ?: return retry()
        mutableState.value = plan.state.copy(storage = target.choice)
    }

    override fun select(quality: DownloadQuality) {
        this.quality = quality
        show()
    }

    override fun selectPlace(index: Int) {
        downloads.choosePlace(index)
        show()
    }

    override fun close() {
        checking?.cancel()
        list = null
        plans = emptyMap()
        known = emptyMap()
        mutableState.value = null
    }

    /** Queues the titles that fit, in order, as one batch. Repeating it adds nothing already queued or saved. */
    override fun start() {
        val plan = plans[downloads.target.value.volume to quality] ?: return retry()
        val titles = plan.missing.take(plan.state.fitting)
        if (starting || titles.isEmpty()) return
        val volume = downloads.target.value.volume
        val output = quality
        val details = known
        close()
        start {
            val items =
                withContext(Dispatchers.IO) {
                    titles.map { (title, part) ->
                        val (found, next) = details[title.id] ?: (null to null)
                        title.saved(downloads.storageId, part, output) to source.snapshot(title, part, found, next)
                    }
                }
            downloads.startAll(items, volume)
        }
    }

    private fun start(queue: suspend () -> Unit) {
        if (starting) return
        starting = true
        mutableFailed.value = false
        scope.launch {
            try {
                queue()
                source.seriesLinks?.let { downloads.refreshSeries(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't start the download", e)
                mutableFailed.value = true
            } finally {
                starting = false
            }
        }
    }
}
