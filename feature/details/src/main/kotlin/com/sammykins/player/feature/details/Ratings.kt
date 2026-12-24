package com.sammykins.player.feature.details

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.QrCode
import com.sammykins.player.core.designsystem.RatingButton
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.model.ReviewPage
import com.sammykins.player.model.TitleRating
import com.sammykins.player.plex.reviewUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun TitleFacts(
    facts: String,
    ratings: List<TitleRating>,
) {
    if (facts.isEmpty() && ratings.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (facts.isNotEmpty()) PlayerText(facts, color = PlayerTheme.colors.onSurfaceVariant)
        // Wrap the scores together when the year and runtime take the first line.
        if (ratings.isNotEmpty()) Ratings(ratings)
    }
}

private fun TitleRating.site() =
    when (source) {
        "imdb" -> "IMDb"
        "rottentomatoes" -> "Rotten Tomatoes"
        "tmdb", "themoviedb" -> "TMDB"
        else -> source.replaceFirstChar { it.uppercase() }
    }

private fun TitleRating.score() = if (source == "imdb") "%.1f".format(value) else "${(value * 10).roundToInt()}%"

internal fun TitleRating.label() = "${site()} ${score()}"

@Composable
private fun Ratings(ratings: List<TitleRating>) {
    val context = LocalContext.current
    var selected by remember(ratings) { mutableStateOf<TitleRating?>(null) }
    var scan by remember(ratings) { mutableStateOf<String?>(null) }
    FlowRow {
        ratings.forEach { rating ->
            val site = rating.site()
            val score = rating.score()
            val logo =
                when (site) {
                    "IMDb" -> R.drawable.imdb
                    "Rotten Tomatoes" -> R.drawable.rottentomatoes
                    "TMDB" -> R.drawable.themoviedatabase
                    else -> null
                }
            // Jellyfin says neither whose score it is nor where to read about it.
            if (logo == null && rating.reviews == null) {
                PlayerText(rating.label(), Modifier.padding(end = 12.dp), color = PlayerTheme.colors.onSurfaceVariant)
                return@forEach
            }
            val label =
                when {
                    logo == null -> rating.label()
                    rating.source == "rottentomatoes" && rating.audience -> "Fans $score"
                    else -> score
                }
            val source =
                when {
                    rating.source != "rottentomatoes" -> site
                    rating.audience -> "$site audience"
                    else -> "$site critics"
                }
            RatingButton(
                ButtonAction(
                    label,
                    { selected = rating },
                    logo?.let { ImageVector.vectorResource(it) },
                    cue = Cue.Open,
                ),
                Modifier.semantics { contentDescription = "$source $score, reviews" },
            )
        }
    }
    selected?.let { rating ->
        if (rating.reviews is ReviewPage.RottenTomatoes) {
            PlayerDialog({ selected = null }) { Panel { Loading(Modifier.padding(24.dp)) } }
        }
        LaunchedEffect(rating) {
            val url = withContext(Dispatchers.IO) { rating.reviewUrl() }
            selected = null
            if (url == null) {
                Toast.makeText(context, "No review link available for this title", Toast.LENGTH_SHORT).show()
            } else {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, url.toUri())
                    // Android TV's placeholder accepts HTTPS but only shows a missing-app toast.
                    when (intent.resolveActivity(context.packageManager)?.packageName) {
                        null, "com.android.tv.frameworkpackagestubs" -> scan = url
                        else -> context.startActivity(intent)
                    }
                } catch (_: ActivityNotFoundException) {
                    scan = url
                } catch (_: SecurityException) {
                    scan = url
                }
            }
        }
    }
    scan?.let { url ->
        PlayerDialog({ scan = null }) { ReviewCode(url) { scan = null } }
    }
}

@Composable
private fun ReviewCode(
    url: String,
    close: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    Panel {
        Column(
            Modifier.panelScroll().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            PlayerText("Scan to read reviews", style = PlayerTheme.type.title)
            QrCode(url, Modifier.size(200.dp).semantics { contentDescription = url })
            PlayerButton(ButtonAction("Done", close, cue = Cue.Back), Modifier.focusRequester(focus))
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Preview(widthDp = 360, heightDp = 380)
@Composable
private fun NoBrowser() =
    DialogPreview(profile = DisplayProfile.Tv) {
        ReviewCode("https://www.imdb.com/title/tt0133093/reviews/") {}
    }
