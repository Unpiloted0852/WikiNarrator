package org.wikipedia.narration

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import org.wikipedia.R
import org.wikipedia.compose.theme.BaseTheme
import org.wikipedia.compose.theme.WikipediaTheme
import org.wikipedia.theme.Theme

/** The floating play button on an article, which grows into a mini player while that article is being read. */
@Composable
fun NarrationControls(
    state: NarrationState,
    articleKey: String?,
    onPlay: () -> Unit,
    onTogglePause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onCycleSpeed: () -> Unit,
    onStop: () -> Unit,
    onCycleVoice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = WikipediaTheme.colors
    if (state.status == NarrationStatus.IDLE || state.status == NarrationStatus.ERROR || state.articleKey != articleKey) {
        Box(
            modifier = modifier
                .padding(16.dp)
                .size(56.dp)
                .shadow(6.dp, CircleShape)
                .clip(CircleShape)
                .background(colors.progressiveColor)
                .clickable(onClick = onPlay),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_narration_play),
                contentDescription = stringResource(R.string.narration_play_article),
                tint = colors.paperColor
            )
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .shadow(6.dp, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .background(colors.paperColor)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 2.dp),
                text = if (state.status == NarrationStatus.PREPARING) stringResource(R.string.narration_preparing) else state.sectionTitle,
                style = MaterialTheme.typography.labelLarge,
                color = colors.primaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = state.status != NarrationStatus.PREPARING, onClick = onCycleVoice)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                text = stringResource(R.string.narration_voice_format, state.voice.label),
                style = MaterialTheme.typography.labelMedium,
                color = colors.progressiveColor
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onCycleSpeed) {
                Text(
                    text = stringResource(R.string.narration_speed_format, state.speed),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.progressiveColor
                )
            }
            IconButton(onClick = onPrevious) {
                Icon(painterResource(R.drawable.ic_narration_previous), stringResource(R.string.narration_previous_section), tint = colors.primaryColor)
            }
            Box(contentAlignment = Alignment.Center) {
                if (state.status == NarrationStatus.PREPARING || state.status == NarrationStatus.BUFFERING) {
                    CircularProgressIndicator(modifier = Modifier.size(44.dp), color = colors.progressiveColor, strokeWidth = 2.dp)
                }
                IconButton(onClick = onTogglePause, enabled = state.status != NarrationStatus.PREPARING) {
                    val isPaused = state.status == NarrationStatus.PAUSED
                    Icon(
                        painterResource(if (isPaused) R.drawable.ic_narration_play else R.drawable.ic_narration_pause),
                        stringResource(if (isPaused) R.string.narration_play else R.string.narration_pause),
                        tint = colors.progressiveColor
                    )
                }
            }
            IconButton(onClick = onNext) {
                Icon(painterResource(R.drawable.ic_narration_next), stringResource(R.string.narration_next_section), tint = colors.primaryColor)
            }
            IconButton(onClick = onStop) {
                Icon(painterResource(R.drawable.ic_narration_close), stringResource(R.string.narration_stop), tint = colors.primaryColor)
            }
        }
    }
}

@Preview
@Composable
private fun NarrationControlsPlayingPreview() {
    BaseTheme(currentTheme = Theme.LIGHT) {
        NarrationControls(
            state = NarrationState(NarrationStatus.PLAYING, "a", "Ada Lovelace", "Biography"),
            articleKey = "a", onPlay = {}, onTogglePause = {}, onPrevious = {}, onNext = {}, onCycleSpeed = {}, onStop = {}, onCycleVoice = {}
        )
    }
}

@Preview
@Composable
private fun NarrationControlsIdlePreview() {
    BaseTheme(currentTheme = Theme.DARK) {
        NarrationControls(
            state = NarrationState(),
            articleKey = "a", onPlay = {}, onTogglePause = {}, onPrevious = {}, onNext = {}, onCycleSpeed = {}, onStop = {}, onCycleVoice = {}
        )
    }
}
