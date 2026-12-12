package com.sammykins.player.probe.blur

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.drawable.toDrawable

/**
 * Sharp stripes on top, the same stripes through [RenderEffect] below, and a separate window over
 * the top half that asks the compositor to blur what is behind it. The compositor's blur is the
 * one that could reach a `SurfaceView`, so it decides whether the Glass dock can blur video.
 */
internal fun showBlurCheck(activity: Activity) {
    val inAppBlurred = Stripes(activity)
    if (Build.VERSION.SDK_INT >= 31) {
        inAppBlurred.setRenderEffect(RenderEffect.createBlurEffect(BLUR_PX, BLUR_PX, Shader.TileMode.CLAMP))
    }
    val halves =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(Stripes(activity), LinearLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(inAppBlurred, LinearLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    activity.setContentView(halves)
    halves.post { showBlurWindow(activity) }
}

private fun showBlurWindow(activity: Activity) {
    val dialog = Dialog(activity)
    dialog.setContentView(View(activity))
    dialog.setOnDismissListener { activity.finish() }
    val window = requireNotNull(dialog.window)
    window.setBackgroundDrawable(Color.argb(PANEL_ALPHA, 255, 255, 255).toDrawable())
    window.setDimAmount(0f)
    window.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
    val screen = activity.window.decorView
    window.setLayout(screen.width / 2, screen.height / 3)
    window.attributes = window.attributes.apply { y = screen.height / 12 }
    if (Build.VERSION.SDK_INT >= 31) {
        window.setBackgroundBlurRadius(BLUR_PX.toInt())
        val enabled = activity.getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled
        Log.i("Probe", "blur check shown; crossWindowBlurEnabled=$enabled")
    }
    dialog.show()
}

private class Stripes(
    context: Context,
) : View(context) {
    private val paint = Paint()
    private val colors = intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA)

    override fun onDraw(canvas: Canvas) {
        val stripe = width / STRIPES.toFloat()
        for (index in 0 until STRIPES) {
            paint.color = colors[index % colors.size]
            canvas.drawRect(index * stripe, 0f, (index + 1) * stripe, height.toFloat(), paint)
        }
    }
}

private const val BLUR_PX = 40f
private const val PANEL_ALPHA = 40
private const val STRIPES = 24
