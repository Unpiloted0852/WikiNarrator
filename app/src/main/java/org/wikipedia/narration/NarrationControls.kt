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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    sleepTimer: SleepTimer?,
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit,
    onSetSleepTimer: (minutes: Int) -> Unit,
    onSleepAtEndOfArticle: () -> Unit,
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
            SleepTimerButton(sleepTimer, onSetSleepTimer, onSleepAtEndOfArticle)
            IconButton(onClick = onStop, modifier = Modifier.size(40.dp)) {
                Icon(painterResource(R.drawable.ic_narration_close), stringResource(R.string.narration_stop), tint = colors.primaryColor)
            }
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
            SkipButton(R.drawable.ic_narration_skip_back, NarrationPlayer.SKIP_BACK_SECONDS,
                stringResource(R.string.narration_skip_back, NarrationPlayer.SKIP_BACK_SECONDS), onSkipBack)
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
            SkipButton(R.drawable.ic_narration_skip_forward, NarrationPlayer.SKIP_FORWARD_SECONDS,
                stringResource(R.string.narration_skip_forward, NarrationPlayer.SKIP_FORWARD_SECONDS), onSkipForward)
            IconButton(onClick = onNext) {
                Icon(painterResource(R.drawable.ic_narration_next), stringResource(R.string.narration_next_section), tint = colors.primaryColor)
            }
        }
    }
}

/** A round arrow with the number of seconds it skips written inside. */
@Composable
private fun SkipButton(icon: Int, seconds: Int, description: String, onClick: () -> Unit) {
    val colors = WikipediaTheme.colors
    IconButton(onClick = onClick) {
        Box(contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), description, tint = colors.primaryColor)
            Text(
                // The arrow's circle sits a little below the middle of the icon.
                modifier = Modifier.padding(top = 2.dp),
                text = seconds.toString(),
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold,
                color = colors.primaryColor
            )
        }
    }
}

@Composable
private fun SleepTimerButton(sleepTimer: SleepTimer?, onSetSleepTimer: (Int) -> Unit, onSleepAtEndOfArticle: () -> Unit) {
    val colors = WikipediaTheme.colors
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { menuOpen = true }
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val tint = if (sleepTimer == null) colors.primaryColor else colors.progressiveColor
            Icon(
                modifier = Modifier.size(20.dp),
                painter = painterResource(R.drawable.ic_narration_sleep_timer),
                contentDescription = stringResource(R.string.narration_sleep_timer),
                tint = tint
            )
            val label = when (sleepTimer) {
                is SleepTimer.Countdown -> {
                    val seconds = (sleepTimer.remainingMillis + 999) / 1000
                    stringResource(R.string.narration_sleep_timer_remaining, (seconds / 60).toInt(), (seconds % 60).toInt())
                }
                SleepTimer.EndOfArticle -> stringResource(R.string.narration_sleep_timer_end_of_article)
                null -> null
            }
            if (label != null) {
                Text(
                    modifier = Modifier.padding(start = 4.dp),
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = tint
                )
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            NarrationPlayer.SLEEP_TIMER_MINUTES.forEach { minutes ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.narration_sleep_timer_minutes, minutes)) },
                    onClick = {
                        menuOpen = false
                        onSetSleepTimer(minutes)
                    }
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.narration_sleep_timer_end_of_article)) },
                onClick = {
                    menuOpen = false
                    onSleepAtEndOfArticle()
                }
            )
            if (sleepTimer != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.narration_sleep_timer_off)) },
                    onClick = {
                        menuOpen = false
                        onSetSleepTimer(0)
                    }
                )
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
            articleKey = "a", onPlay = {}, onTogglePause = {}, onPrevious = {}, onNext = {}, onCycleSpeed = {}, onStop = {}, onCycleVoice = {},
            sleepTimer = null, onSkipBack = {}, onSkipForward = {}, onSetSleepTimer = {}, onSleepAtEndOfArticle = {}
        )
    }
}

@Preview
@Composable
private fun NarrationControlsIdlePreview() {
    BaseTheme(currentTheme = Theme.DARK) {
        NarrationControls(
            state = NarrationState(),
            articleKey = "a", onPlay = {}, onTogglePause = {}, onPrevious = {}, onNext = {}, onCycleSpeed = {}, onStop = {}, onCycleVoice = {},
            sleepTimer = null, onSkipBack = {}, onSkipForward = {}, onSetSleepTimer = {}, onSleepAtEndOfArticle = {}
        )
    }
}
