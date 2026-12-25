package com.sammykins.player.core.designsystem

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri

/** Opens [url] in a browser. False when nothing but Android TV's placeholder could open it. */
fun openInBrowser(
    context: Context,
    url: String,
): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    return try {
        // Android TV's placeholder accepts HTTPS but only shows a missing-app toast.
        when (intent.resolveActivity(context.packageManager)?.packageName) {
            null, "com.android.tv.frameworkpackagestubs" -> {
                false
            }

            else -> {
                context.startActivity(intent)
                true
            }
        }
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
