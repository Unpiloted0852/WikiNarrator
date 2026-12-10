package org.wikipedia.downloads

import android.os.StatFs
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.wikipedia.WikipediaApp
import org.wikipedia.database.AppDatabase
import org.wikipedia.page.PageTitle
import org.wikipedia.readinglist.database.ReadingListPage

/** One downloaded article. An article saved to several reading lists is shown, and removed, once. */
data class DownloadedArticle(
    val title: PageTitle,
    val displayTitle: String,
    val description: String?,
    val sizeBytes: Long,
    val isReady: Boolean,
    val pages: List<ReadingListPage>
) {
    val canNarrate get() = DownloadedArticles.canNarrate(title)
}

data class DownloadsUiState(
    val isLoading: Boolean = true,
    val articles: List<DownloadedArticle> = emptyList(),
    val usedBytes: Long = 0,
    val freeBytes: Long = 0
) {
    val waitingCount get() = articles.count { !it.isReady }
}

class DownloadsViewModel : ViewModel() {

    val uiState: StateFlow<DownloadsUiState> = AppDatabase.instance.readingListPageDao()
        .observeOfflinePages(ReadingListPage.STATUS_QUEUE_FOR_DELETE)
        .map { pages ->
            val articles = pages
                .groupBy { Triple(it.lang, it.namespace, it.apiTitle) }
                .values
                .map { occurrences ->
                    val first = occurrences.first()
                    DownloadedArticle(
                        title = ReadingListPage.toPageTitle(first),
                        displayTitle = first.displayTitle,
                        description = first.description,
                        // The offline files are shared, so the largest occurrence is the article's size.
                        sizeBytes = occurrences.maxOf { it.sizeBytes },
                        isReady = occurrences.any { it.status == ReadingListPage.STATUS_SAVED },
                        pages = occurrences
                    )
                }
            DownloadsUiState(
                isLoading = false,
                articles = articles,
                usedBytes = articles.sumOf { it.sizeBytes },
                freeBytes = StatFs(WikipediaApp.instance.filesDir.absolutePath).availableBytes
            )
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DownloadsUiState())

    fun remove(article: DownloadedArticle) {
        viewModelScope.launch {
            DownloadedArticles.removeDownloads(article.pages)
        }
    }

    fun removeAll() {
        viewModelScope.launch {
            DownloadedArticles.removeDownloads(uiState.value.articles.flatMap { it.pages })
        }
    }

    /** Ready articles from [start] on, in the order shown. */
    fun narrationQueue(start: DownloadedArticle? = null): List<PageTitle> {
        val ready = uiState.value.articles.filter { it.isReady && it.canNarrate }
        val from = start?.let { ready.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        return ready.drop(from).map { it.title }
    }
}
