package com.sammykins.player.feature.details

import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind

/** Keep the viewer's selection across reloads. On first entry the route carries a number, not a list index. */
internal fun List<Title>.selectedSeason(
    previousId: String?,
    requested: Int?,
): Int? =
    when {
        previousId != null -> indexOfFirst { it.id == previousId }
        requested != null -> indexOfFirst { (it.kind as? TitleKind.Season)?.index == requested }
        else -> -1
    }.takeIf { it >= 0 }
