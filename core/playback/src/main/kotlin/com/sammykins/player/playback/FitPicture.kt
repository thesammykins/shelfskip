package com.sammykins.player.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class Projection(
    val surface: Surface,
    val aspect: Float,
)

/** Sample the video surface itself: docks and rendered subtitles aren't encoded borders. */
@OptIn(UnstableApi::class)
@android.annotation.SuppressLint("ViewConstructor") // Created by Compose with the current player, never inflated.
internal class FitPicture(
    context: Context,
    private val engine: Player,
    private val filmRate: FilmRate?,
    private val onFrame: ((Rect) -> Unit)? = null,
) : FrameLayout(context),
    Player.Listener,
    SurfaceHolder.Callback {
    private val view = SurfaceView(context)
    private val frameLocation = IntArray(2)
    private val frameBounds = onFrame?.let { Rect() }
    private val subtitles = SubtitleView(context)
    private var applied = SubtitleStyle()
    private var subtitleRight = Int.MAX_VALUE

    fun showSubtitles(
        style: SubtitleStyle,
        cues: List<Cue>,
        rightInWindow: Int,
    ) {
        if (subtitleRight != rightInWindow) {
            subtitleRight = rightInWindow
            requestLayout()
        }
        if (applied != style) {
            subtitles.applyStyle(style)
            applied = style
        }
        subtitles.setCues(style.place(cues))
    }

    private val sample = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(sample.width * sample.height)
    private var borders = Borders(0, 0)
    private var candidate = borders
    private var confirmations = 0
    private var released = false
    private val inspect = Runnable { sampleBorders() }
    private var lightingCopy = false
    private val lightingSample by lazy { Bitmap.createBitmap(12, 6, Bitmap.Config.ARGB_8888) }

    fun sampleLight(receive: (Int, Int) -> Unit) {
        val surface = projection?.surface ?: view.holder.surface
        if (released || lightingCopy || !surface.isValid) return
        lightingCopy = true
        try {
            PixelCopy.request(surface, lightingSample, { result ->
                lightingCopy = false
                if (!released) {
                    if (result == PixelCopy.SUCCESS) {
                        receive(averageLight(0), averageLight(6))
                    } else {
                        receive(Color.BLACK, Color.BLACK)
                    }
                }
            }, handler)
        } catch (_: IllegalArgumentException) {
            lightingCopy = false
            receive(Color.BLACK, Color.BLACK)
        }
    }

    private fun averageLight(start: Int): Int {
        var red = 0
        var green = 0
        var blue = 0
        for (y in 1..4) {
            for (x in start until start + 6) {
                val pixel = lightingSample.getPixel(x, y)
                red += Color.red(pixel)
                green += Color.green(pixel)
                blue += Color.blue(pixel)
            }
        }
        return Color.rgb(red / 24, green / 24, blue / 24)
    }

    init {
        setBackgroundColor(Color.BLACK)
        addView(view)
        addView(subtitles)
        view.holder.addCallback(this)
        engine.setVideoSurfaceView(view)
        engine.addListener(this)
        keepScreenOn = engine.isPlaying
        postDelayed(inspect, 1000)
    }

    var fit = PictureFit.Fit
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    var projection: Projection? = null
        set(value) {
            if (field == value) return
            field = value
            if (value == null) {
                view.visibility = VISIBLE
                engine.setVideoSurfaceView(view)
            } else {
                engine.setVideoSurface(value.surface)
                view.visibility = GONE
            }
            borders = Borders(0, 0)
            confirmations = 0
            requestLayout()
            invalidate()
        }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        if (projection != null) {
            // Only punch through the picture. Captions and the player UI stay monoscopic.
            canvas.save()
            canvas.clipRect(subtitles.left, subtitles.top, subtitles.right, subtitles.bottom)
            canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            canvas.restore()
        }
        super.dispatchDraw(canvas)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = requestFilmRate()

    override fun surfaceChanged(
        holder: SurfaceHolder,
        format: Int,
        width: Int,
        height: Int,
    ) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) {
        if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) keepScreenOn = player.isPlaying
        if (events.containsAny(Player.EVENT_TRACKS_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) requestFilmRate()
    }

    /** Keep the rate through a pause or a stall. Each change can blank a TV. */
    private fun requestFilmRate() {
        val rates = filmRate ?: return
        val video = engine.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
        val index = video?.let { (0 until it.length).firstOrNull(it::isTrackSelected) }
        val rate =
            when {
                engine.playbackState == Player.STATE_ENDED -> 0f
                index == null -> return
                else -> video.getTrackFormat(index).frameRate.coerceAtLeast(0f)
            }
        rates.request(rate, view.holder.surface, display)
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        borders = Borders(0, 0)
        confirmations = 0
        requestLayout()
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val size = engine.videoSize
        if (size.width == 0 || size.height == 0) return
        val h = size.height.toFloat()
        val w = projection?.let { it.aspect * h } ?: (size.width * size.pixelWidthHeightRatio)
        val activeWidth = w * (1 - 2f * borders.x / sample.width)
        val activeHeight = h * (1 - 2f * borders.y / sample.height)
        val across = measuredWidth / activeWidth
        val down = measuredHeight / activeHeight
        // A headset's screen already has the picture's shape.
        val fit = if (projection == null) fit else PictureFit.Fit
        val scaleX =
            when (fit) {
                PictureFit.Fit -> min(across, down)
                PictureFit.Fill -> max(across, down)
                PictureFit.Stretch -> across
            }
        val scaleY = if (fit == PictureFit.Stretch) down else scaleX

        fun exactly(value: Float) = MeasureSpec.makeMeasureSpec(value.roundToInt(), MeasureSpec.EXACTLY)
        view.measure(exactly(w * scaleX), exactly(h * scaleY))
        // SubtitleView measures its cue canvas inside the padding. Changing it after layout
        // leaves even the current cue at the previous width until the next measure pass.
        val pictureSpec = exactly((activeWidth * scaleX).coerceAtMost(measuredWidth.toFloat()))
        val pictureWidth = MeasureSpec.getSize(pictureSpec)
        val inset =
            if (subtitleRight == Int.MAX_VALUE) {
                0
            } else {
                getLocationInWindow(frameLocation)
                val pictureLeft = frameLocation[0] + (measuredWidth - pictureWidth) / 2
                val available = subtitleRight - pictureLeft
                if (available >= pictureWidth / 3) (pictureWidth - available).coerceAtLeast(0) else 0
            }
        if (subtitles.paddingRight != inset) subtitles.setPadding(0, 0, inset, 0)
        subtitles.measure(pictureSpec, exactly((activeHeight * scaleY).coerceAtMost(measuredHeight.toFloat())))
    }

    override fun onLayout(
        changed: Boolean,
        l: Int,
        t: Int,
        r: Int,
        b: Int,
    ) {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val x = (width - child.measuredWidth) / 2
            val y = (height - child.measuredHeight) / 2
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
        if (frameBounds != null && engine.videoSize.width > 0 &&
            subtitles.width > 0 && subtitles.height > 0
        ) {
            // The subtitle view covers the active picture, excluding the letterbox we detected.
            subtitles.getLocationInWindow(frameLocation)
            val (x, y) = frameLocation
            frameBounds.set(x, y, x + subtitles.width, y + subtitles.height)
            onFrame?.invoke(frameBounds)
        }
    }

    private fun sampleBorders() {
        if (engine.isPlaying && view.holder.surface.isValid) {
            try {
                PixelCopy.request(view, sample, { result ->
                    if (!released) {
                        if (result == PixelCopy.SUCCESS) applySample()
                        postDelayed(inspect, 1000)
                    }
                }, handler)
                return
            } catch (_: IllegalArgumentException) {
                // The surface can be destroyed between checking it and submitting the copy.
            }
        }
        postDelayed(inspect, 1000)
    }

    private fun applySample() {
        val w = sample.width
        val h = sample.height
        sample.getPixels(pixels, 0, w, 0, 0, w, h)

        fun lit(
            x: Int,
            y: Int,
        ): Boolean {
            val pixel = pixels[y * w + x]
            return maxOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) > 8
        }

        fun edge(
            depth: Int,
            span: Int,
            pixel: (Int, Int) -> Boolean,
        ): Int {
            for (d in 0 until depth / 4) {
                if ((0 until span).any { pixel(d, it) || pixel(depth - 1 - d, it) }) {
                    // Both sides must have a visible edge; a single bright object isn't a border.
                    val near = (0 until span).count { pixel(d + 1, it) }
                    val far = (0 until span).count { pixel(depth - 2 - d, it) }
                    return if (min(near, far) > span / 8) d else 0
                }
            }
            return 0
        }
        val next = Borders(edge(w, h, ::lit), edge(h, w) { y, x -> lit(x, y) })
        confirmations = if (next == candidate) confirmations + 1 else 1
        candidate = next
        // Reveal picture immediately. Require three samples before hiding more of it.
        val safe = if (confirmations >= 3) next else Borders(min(borders.x, next.x), min(borders.y, next.y))
        if (safe != borders) {
            borders = safe
            requestLayout()
        }
    }

    fun release() {
        released = true
        removeCallbacks(inspect)
        view.holder.removeCallback(this)
        engine.removeListener(this)
        filmRate?.release()
        projection?.let { engine.clearVideoSurface(it.surface) } ?: engine.clearVideoSurfaceView(view)
    }

    private data class Borders(
        val x: Int,
        val y: Int,
    )
}
