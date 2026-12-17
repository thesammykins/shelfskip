package com.sammykins.quest

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent

internal fun Activity.openPanel(panel: Class<out Activity>) {
    val intent = Intent(this, panel).setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val pending =
        PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    home.component = home.resolveActivity(packageManager)
    startActivity(home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("extra_launch_in_home_pending_intent", pending))
    finish()
}
