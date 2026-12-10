package org.wikipedia.downloads

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.wikipedia.WikipediaApp
import org.wikipedia.database.AppDatabase
import org.wikipedia.dataclient.RestService
import org.wikipedia.dataclient.ServiceFactory
import org.wikipedia.dataclient.okhttp.OfflineCacheInterceptor
import org.wikipedia.dataclient.okhttp.OkHttpConnectionFactory
import org.wikipedia.narration.NarrationPlayer
import org.wikipedia.narration.NarrationService
import org.wikipedia.page.PageTitle
import org.wikipedia.readinglist.database.ReadingListPage
import org.wikipedia.util.StringUtil
import org.wikipedia.util.UriUtil
import java.io.File
import java.io.IOException

/**
 * Downloaded articles are the reading-list pages kept for offline reading. This reads them back
 * from the offline store, so that they can be read aloud without opening them, with no connection.
 */
object DownloadedArticles {

    /** English articles only, like narration itself. */
    fun canNarrate(title: PageTitle) = title.wikiSite.languageCode == "en"

    fun narrate(context: Context, titles: List<PageTitle>) {
        val queue = titles.filter(::canNarrate).map { title ->
            NarrationPlayer.QueuedArticle(
                key = title.prefixedText,
                title = StringUtil.fromHtml(title.displayText).toString(),
                loadHtml = { mobileHtml(title) }
            )
        }
        if (queue.isEmpty()) return
        NarrationPlayer.startQueue(context, queue)
        NarrationService.start(context)
    }

    /** Removes the offline copy of every occurrence of these articles, keeping them in their reading lists. */
    suspend fun removeDownloads(pages: List<ReadingListPage>) {
        if (pages.isEmpty()) return
        AppDatabase.instance.readingListPageDao().markPagesForOffline(pages, offline = false, forcedSave = false)
    }

    /**
     * The article's mobile-html, as saved when it was downloaded. It's read from the offline store
     * first, so that a captive Wi-Fi portal on a plane can't stand in for the article.
     */
    suspend fun mobileHtml(title: PageTitle): String = withContext(Dispatchers.IO) {
        val url = UriUtil.resolveProtocolRelativeUrl(title.wikiSite,
            ServiceFactory.getRestBasePath(title.wikiSite) + RestService.PAGE_HTML_ENDPOINT + UriUtil.encodeURL(title.prefixedText))
        val saved = AppDatabase.instance.offlineObjectDao().findObject(url, title.wikiSite.languageCode)
            ?.let { File(it.path + ".1") }
            ?.takeIf { it.exists() }
        if (saved != null) {
            return@withContext saved.readText()
        }
        val request = Request.Builder().url(url)
            .addHeader("Accept-Language", WikipediaApp.instance.getAcceptLanguage(title.wikiSite))
            .addHeader(OfflineCacheInterceptor.LANG_HEADER, title.wikiSite.languageCode)
            .addHeader(OfflineCacheInterceptor.TITLE_HEADER, UriUtil.encodeURL(title.prefixedText))
            .build()
        OkHttpConnectionFactory.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Article not available: ${response.code}")
            response.body.string()
        }
    }
}
