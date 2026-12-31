package org.wikipedia.downloads

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.wikipedia.R
import org.wikipedia.activity.BaseActivity
import org.wikipedia.compose.components.AppButton
import org.wikipedia.compose.components.AppTextButton
import org.wikipedia.compose.components.HtmlText
import org.wikipedia.compose.components.WikiTopAppBar
import org.wikipedia.compose.components.WikipediaAlertDialog
import org.wikipedia.compose.theme.BaseTheme
import org.wikipedia.compose.theme.WikipediaTheme
import org.wikipedia.dataclient.WikiSite
import org.wikipedia.history.HistoryEntry
import org.wikipedia.narration.NarrationControls
import org.wikipedia.narration.NarrationPlayer
import org.wikipedia.narration.NarrationState
import org.wikipedia.narration.NarrationStatus
import org.wikipedia.page.PageActivity
import org.wikipedia.page.PageTitle
import org.wikipedia.theme.Theme

/** Articles kept for reading and listening offline: how much room they take, and a way to clear them. */
class DownloadsActivity : BaseActivity() {
    private val viewModel: DownloadsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NarrationPlayer.warmUp(this)
        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val narrationState by NarrationPlayer.state.collectAsState()
            BaseTheme {
                DownloadsScreen(
                    uiState = uiState,
                    narrationState = narrationState,
                    onBack = { finish() },
                    onOpen = { article ->
                        val entry = HistoryEntry(article.title, HistoryEntry.SOURCE_READING_LIST)
                        startActivity(PageActivity.newIntentForNewTab(this, entry, article.title))
                    },
                    onListen = { article -> DownloadedArticles.narrate(this, viewModel.narrationQueue(article)) },
                    onListenToAll = { DownloadedArticles.narrate(this, viewModel.narrationQueue()) },
                    onRemove = viewModel::remove,
                    onRemoveAll = viewModel::removeAll
                )
            }
        }
    }

    companion object {
        fun newIntent(context: Context): Intent {
            return Intent(context, DownloadsActivity::class.java)
        }
    }
}

@Composable
fun DownloadsScreen(
    uiState: DownloadsUiState,
    narrationState: NarrationState,
    onBack: () -> Unit,
    onOpen: (DownloadedArticle) -> Unit,
    onListen: (DownloadedArticle) -> Unit,
    onListenToAll: () -> Unit,
    onRemove: (DownloadedArticle) -> Unit,
    onRemoveAll: () -> Unit
) {
    var confirmRemoveAll by remember { mutableStateOf(false) }
    val narrationActive = narrationState.status != NarrationStatus.IDLE && narrationState.status != NarrationStatus.ERROR

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
        topBar = {
            WikiTopAppBar(
                title = stringResource(R.string.downloads_title),
                onNavigationClick = onBack
            )
        },
        bottomBar = {
            if (narrationActive) {
                val sleepTimer by NarrationPlayer.sleepTimer.collectAsState()
                NarrationControls(
                    state = narrationState,
                    articleKey = narrationState.articleKey,
                    onPlay = onListenToAll,
                    onTogglePause = NarrationPlayer::togglePause,
                    onPrevious = { NarrationPlayer.skipSection(-1) },
                    onNext = { NarrationPlayer.skipSection(1) },
                    onCycleSpeed = NarrationPlayer::cycleSpeed,
                    onStop = NarrationPlayer::stop,
                    onCycleVoice = NarrationPlayer::cycleVoice,
                    sleepTimer = sleepTimer,
                    onSkipBack = { NarrationPlayer.skipBy(-NarrationPlayer.SKIP_BACK_SECONDS) },
                    onSkipForward = { NarrationPlayer.skipBy(NarrationPlayer.SKIP_FORWARD_SECONDS) },
                    onSetSleepTimer = NarrationPlayer::setSleepTimer,
                    onSleepAtEndOfArticle = NarrationPlayer::sleepAtEndOfArticle
                )
            }
        },
        containerColor = WikipediaTheme.colors.paperColor
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            when {
                uiState.isLoading -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = WikipediaTheme.colors.progressiveColor
                )
                uiState.articles.isEmpty() -> EmptyDownloads(modifier = Modifier.align(Alignment.Center))
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                    item {
                        DownloadsSummary(
                            uiState = uiState,
                            onListenToAll = onListenToAll,
                            onRemoveAll = { confirmRemoveAll = true }
                        )
                    }
                    items(uiState.articles, key = { it.title.prefixedText + "|" + it.title.wikiSite.languageCode }) { article ->
                        DownloadedArticleRow(
                            article = article,
                            isBeingRead = narrationActive && narrationState.articleKey == article.title.prefixedText,
                            onOpen = { onOpen(article) },
                            onListen = { onListen(article) },
                            onRemove = { onRemove(article) }
                        )
                        HorizontalDivider(color = WikipediaTheme.colors.borderColor)
                    }
                }
            }
        }
    }

    if (confirmRemoveAll) {
        WikipediaAlertDialog(
            title = stringResource(R.string.downloads_remove_all_title),
            message = stringResource(R.string.downloads_remove_all_message),
            confirmButtonText = stringResource(R.string.downloads_remove_all_confirm),
            confirmButtonColor = WikipediaTheme.colors.destructiveColor,
            dismissButtonText = stringResource(android.R.string.cancel),
            onDismissRequest = { confirmRemoveAll = false },
            onConfirmButtonClick = {
                confirmRemoveAll = false
                onRemoveAll()
            }
        )
    }
}

@Composable
private fun DownloadsSummary(
    uiState: DownloadsUiState,
    onListenToAll: () -> Unit,
    onRemoveAll: () -> Unit
) {
    val context = LocalContext.current
    val colors = WikipediaTheme.colors
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        Text(
            text = context.resources.getQuantityString(R.plurals.downloads_summary, uiState.articles.size, uiState.articles.size,
                Formatter.formatShortFileSize(context, uiState.usedBytes)),
            style = MaterialTheme.typography.titleMedium,
            color = colors.primaryColor
        )
        Text(
            text = stringResource(R.string.downloads_free_space, Formatter.formatShortFileSize(context, uiState.freeBytes)),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.secondaryColor
        )
        if (uiState.waitingCount > 0) {
            Text(
                modifier = Modifier.padding(top = 8.dp),
                text = context.resources.getQuantityString(R.plurals.downloads_waiting, uiState.waitingCount, uiState.waitingCount),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.secondaryColor
            )
        }
        Row(
            modifier = Modifier.padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppButton(
                onClick = onListenToAll,
                enabled = uiState.articles.any { it.isReady && it.canNarrate }
            ) {
                Icon(
                    modifier = Modifier.size(20.dp),
                    painter = painterResource(R.drawable.ic_narration_play),
                    contentDescription = null
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(stringResource(R.string.downloads_listen_to_all))
            }
            AppTextButton(onClick = onRemoveAll, contentColor = colors.destructiveColor) {
                Text(stringResource(R.string.downloads_remove_all))
            }
        }
    }
    HorizontalDivider(color = colors.borderColor)
}

@Composable
private fun DownloadedArticleRow(
    article: DownloadedArticle,
    isBeingRead: Boolean,
    onOpen: () -> Unit,
    onListen: () -> Unit,
    onRemove: () -> Unit
) {
    val context = LocalContext.current
    val colors = WikipediaTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            HtmlText(
                text = article.displayTitle,
                style = MaterialTheme.typography.titleMedium.copy(
                    color = if (isBeingRead) colors.progressiveColor else colors.primaryColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                ),
                maxLines = 2
            )
            if (!article.description.isNullOrEmpty()) {
                Text(
                    text = article.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.secondaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = when {
                    !article.isReady -> stringResource(R.string.downloads_waiting_one)
                    !article.canNarrate -> stringResource(R.string.downloads_size_read_only, Formatter.formatShortFileSize(context, article.sizeBytes))
                    else -> Formatter.formatShortFileSize(context, article.sizeBytes)
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondaryColor
            )
        }
        if (article.isReady && article.canNarrate) {
            IconButton(onClick = onListen) {
                Icon(
                    painter = painterResource(R.drawable.ic_narration_play),
                    contentDescription = stringResource(R.string.downloads_listen_from_here),
                    tint = colors.progressiveColor
                )
            }
        }
        IconButton(onClick = onRemove) {
            Icon(
                painter = painterResource(R.drawable.ic_delete_white_24dp),
                contentDescription = stringResource(R.string.downloads_remove),
                tint = colors.secondaryColor
            )
        }
    }
}

@Composable
private fun EmptyDownloads(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            modifier = Modifier.size(48.dp),
            painter = painterResource(R.drawable.ic_download_24px),
            contentDescription = null,
            tint = WikipediaTheme.colors.secondaryColor
        )
        Text(
            modifier = Modifier.padding(top = 16.dp),
            text = stringResource(R.string.downloads_empty_title),
            style = MaterialTheme.typography.titleMedium,
            color = WikipediaTheme.colors.primaryColor
        )
        Text(
            modifier = Modifier.padding(top = 8.dp),
            text = stringResource(R.string.downloads_empty_message),
            style = MaterialTheme.typography.bodyMedium,
            color = WikipediaTheme.colors.secondaryColor
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun DownloadsScreenPreview() {
    val wiki = WikiSite.forLanguageCode("en")
    val articles = listOf(
        DownloadedArticle(PageTitle("Concorde", wiki), "Concorde", "Supersonic airliner", 2_400_000, true, emptyList()),
        DownloadedArticle(PageTitle("Jet_stream", wiki), "Jet stream", "Fast flowing air currents", 900_000, false, emptyList())
    )
    BaseTheme(currentTheme = Theme.LIGHT) {
        DownloadsScreen(
            uiState = DownloadsUiState(isLoading = false, articles = articles, usedBytes = 3_300_000, freeBytes = 12_000_000_000),
            narrationState = NarrationState(),
            onBack = {},
            onOpen = {},
            onListen = {},
            onListenToAll = {},
            onRemove = {},
            onRemoveAll = {}
        )
    }
}
