package com.example.manager

import android.content.Context
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Handles native Android WebView printing / Save-as-PDF (via [PrintManager]) and the private
 * Offline Reading List (sanitized offline text reader snapshot + optional .mht web archive).
 *
 * Security guarantees:
 * - Zero external dependencies (uses Android PrintManager + WebView.saveWebArchive).
 * - Saving to Reading List is strictly disabled for Incognito tabs and non-http(s) URLs.
 * - Offline reading view renders sanitized plain-text snapshots inside native Compose UI so
 *   WebView `allowFileAccess = false` never has to be relaxed.
 * - All local files use strict UUID filenames with canonical directory confinement.
 */
object PageExportManager {

    private const val PREF_KEY_READING_LIST = "reading_list_index_v1"
    private const val READING_LIST_DIR = "reading_list"
    private const val ARTICLES_SUBDIR = "articles"
    private const val ARCHIVES_SUBDIR = "archives"

    const val MAX_READING_LIST_ITEMS = 100
    const val MAX_TITLE_LENGTH = 200
    const val MAX_EXCERPT_LENGTH = 320
    const val MAX_ARTICLE_BODY_CHARS = 120_000

    private val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val JOB_NAME_SANITIZE_REGEX = Regex("[^a-zA-Z0-9._ -]")

    data class ReadingListItem(
        val id: String,
        val url: String,
        val title: String,
        val host: String,
        val excerpt: String,
        val savedAt: Long,
        val isRead: Boolean = false,
        val hasArchive: Boolean = false
    )

    data class ExtractedArticle(
        val title: String,
        val excerpt: String,
        val body: String
    )

    /**
     * Read-only JavaScript snippet evaluated inside the active WebView to capture a clean
     * offline text snapshot from the main article content without mutating the page DOM.
     */
    const val ARTICLE_EXTRACT_JS: String =
        "(function(){try{" +
            "var root=document.querySelector('article')||document.querySelector('main')||document.body;" +
            "var title=(document.title||'').trim();" +
            "var text=root?(root.innerText||root.textContent||''):'';" +
            "text=text.replace(/\\r\\n/g,'\\n').replace(/\\n{3,}/g,'\\n\\n').trim().slice(0,120000);" +
            "var meta=document.querySelector('meta[name=\"description\"]');" +
            "var desc=(meta&&meta.content)?meta.content.trim():'';" +
            "var excerpt=(desc||text.replace(/\\s+/g,' ')).slice(0,300);" +
            "return JSON.stringify({title:title,excerpt:excerpt,body:text});" +
            "}catch(e){return JSON.stringify({title:document.title||'',excerpt:'',body:''});}})();"

    fun sanitizePrintJobName(rawTitle: String?): String {
        val cleaned = rawTitle.orEmpty()
            .replace(JOB_NAME_SANITIZE_REGEX, " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
        return if (cleaned.isEmpty()) "AdBlockBrowser_Page" else cleaned
    }

    /**
     * Launches Android's native Print / Save-as-PDF dialog for the active WebView.
     */
    fun printWebView(context: Context, webView: WebView, rawTitle: String?): Boolean {
        return try {
            val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return false
            val jobName = sanitizePrintJobName(rawTitle)
            val adapter = webView.createPrintDocumentAdapter(jobName)
            val attrs = PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .build()
            printManager.print(jobName, adapter, attrs)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Returns true only when the URL is a safe web URL and the tab is NOT Incognito.
     */
    fun canSaveForReadingList(url: String?, isPrivate: Boolean): Boolean {
        if (isPrivate) return false
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "about:blank") return false
        return SecurityGuardEngine.isSafeWebNavigationUrl(trimmed)
    }

    /**
     * Parses the JSON string returned by [WebView.evaluateJavascript] for [ARTICLE_EXTRACT_JS].
     */
    fun parseExtractedArticleJson(rawJsResult: String?, fallbackTitle: String): ExtractedArticle {
        val safeFallbackTitle = fallbackTitle.trim().take(MAX_TITLE_LENGTH)
        if (rawJsResult.isNullOrBlank() || rawJsResult == "null") {
            return ExtractedArticle(title = safeFallbackTitle, excerpt = "", body = "")
        }
        return try {
            val unwrapped: Any? = JSONTokener(rawJsResult).nextValue()
            val obj = when (unwrapped) {
                is JSONObject -> unwrapped
                is String -> JSONObject(unwrapped)
                else -> return ExtractedArticle(title = safeFallbackTitle, excerpt = "", body = "")
            }
            val title = obj.optString("title", "").trim().ifBlank { safeFallbackTitle }.take(MAX_TITLE_LENGTH)
            val body = obj.optString("body", "").trim().take(MAX_ARTICLE_BODY_CHARS)
            val excerpt = obj.optString("excerpt", "")
                .trim()
                .ifBlank { body.replace(Regex("\\s+"), " ") }
                .take(MAX_EXCERPT_LENGTH)
            ExtractedArticle(title = title, excerpt = excerpt, body = body)
        } catch (_: Exception) {
            ExtractedArticle(title = safeFallbackTitle, excerpt = "", body = "")
        }
    }

    private fun articlesDir(context: Context): File =
        File(File(context.filesDir, READING_LIST_DIR), ARTICLES_SUBDIR).apply { mkdirs() }

    private fun archivesDir(context: Context): File =
        File(File(context.filesDir, READING_LIST_DIR), ARCHIVES_SUBDIR).apply { mkdirs() }

    private fun safeChildFile(dir: File, id: String, extension: String): File? {
        if (!UUID_REGEX.matches(id)) return null
        val candidate = File(dir, "$id.$extension")
        val dirCanonical = dir.canonicalPath
        val fileCanonical = candidate.canonicalPath
        if (!fileCanonical.startsWith("$dirCanonical${File.separator}")) return null
        return candidate
    }

    fun getArchiveTargetFile(context: Context, id: String): File? =
        safeChildFile(archivesDir(context), id, "mht")

    fun loadReadingList(context: Context): List<ReadingListItem> {
        val prefs = EncryptedPreferencesManager.getPreferences(context)
        val raw = prefs.getString(PREF_KEY_READING_LIST, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<ReadingListItem>(minOf(arr.length(), MAX_READING_LIST_ITEMS))
            for (i in 0 until minOf(arr.length(), MAX_READING_LIST_ITEMS)) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                val url = obj.optString("url", "").trim()
                if (!UUID_REGEX.matches(id) || !SecurityGuardEngine.isSafeWebNavigationUrl(url)) continue
                val title = obj.optString("title", "").trim().ifBlank { url }.take(MAX_TITLE_LENGTH)
                val host = obj.optString("host", "").trim().ifBlank { extractHost(url) }
                val excerpt = obj.optString("excerpt", "").trim().take(MAX_EXCERPT_LENGTH)
                val savedAt = obj.optLong("savedAt", 0L)
                val isRead = obj.optBoolean("isRead", false)
                val hasArchive = obj.optBoolean("hasArchive", false)
                out.add(
                    ReadingListItem(
                        id = id,
                        url = url,
                        title = title,
                        host = host,
                        excerpt = excerpt,
                        savedAt = savedAt,
                        isRead = isRead,
                        hasArchive = hasArchive
                    )
                )
            }
            out.sortedByDescending { it.savedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persistReadingList(context: Context, items: List<ReadingListItem>) {
        val prefs = EncryptedPreferencesManager.getPreferences(context)
        val arr = JSONArray()
        items.take(MAX_READING_LIST_ITEMS).forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("url", item.url)
                    put("title", item.title)
                    put("host", item.host)
                    put("excerpt", item.excerpt)
                    put("savedAt", item.savedAt)
                    put("isRead", item.isRead)
                    put("hasArchive", item.hasArchive)
                }
            )
        }
        prefs.edit().putString(PREF_KEY_READING_LIST, arr.toString()).apply()
    }

    /**
     * Saves or updates an entry in the offline reading list. Deduplicates by normalized URL
     * and evicts the oldest entry if [MAX_READING_LIST_ITEMS] is exceeded.
     */
    fun saveReadingListItem(
        context: Context,
        url: String,
        title: String,
        excerpt: String,
        bodyText: String,
        isPrivate: Boolean = false,
        itemId: String = UUID.randomUUID().toString(),
        hasArchive: Boolean = false
    ): ReadingListItem? {
        if (!canSaveForReadingList(url, isPrivate)) return null
        val safeId = if (UUID_REGEX.matches(itemId)) itemId else UUID.randomUUID().toString()
        val cleanUrl = url.trim()
        val host = extractHost(cleanUrl)
        val cleanTitle = title.trim().ifBlank { host.ifBlank { cleanUrl } }.take(MAX_TITLE_LENGTH)
        val cleanBody = bodyText.trim().take(MAX_ARTICLE_BODY_CHARS)
        val cleanExcerpt = excerpt.trim()
            .ifBlank { cleanBody.replace(Regex("\\s+"), " ") }
            .take(MAX_EXCERPT_LENGTH)

        val current = loadReadingList(context).toMutableList()
        val existingIdx = current.indexOfFirst { it.url.equals(cleanUrl, ignoreCase = true) }
        val finalId = if (existingIdx >= 0) current[existingIdx].id else safeId

        val articleFile = safeChildFile(articlesDir(context), finalId, "txt")
        if (articleFile != null && cleanBody.isNotEmpty()) {
            runCatching { articleFile.writeText(cleanBody, Charsets.UTF_8) }
        }

        val item = ReadingListItem(
            id = finalId,
            url = cleanUrl,
            title = cleanTitle,
            host = host,
            excerpt = cleanExcerpt,
            savedAt = System.currentTimeMillis(),
            isRead = false,
            hasArchive = hasArchive || (safeChildFile(archivesDir(context), finalId, "mht")?.exists() == true)
        )

        if (existingIdx >= 0) {
            current.removeAt(existingIdx)
        }
        current.add(0, item)

        while (current.size > MAX_READING_LIST_ITEMS) {
            val evicted = current.removeAt(current.lastIndex)
            deleteLocalFilesForId(context, evicted.id)
        }
        persistReadingList(context, current)
        return item
    }

    fun markArchiveSaved(context: Context, id: String): List<ReadingListItem> {
        val current = loadReadingList(context).map {
            if (it.id == id) it.copy(hasArchive = true) else it
        }
        persistReadingList(context, current)
        return current
    }

    fun readOfflineBody(context: Context, id: String): String {
        val file = safeChildFile(articlesDir(context), id, "txt") ?: return ""
        if (!file.exists()) return ""
        return runCatching { file.readText(Charsets.UTF_8).take(MAX_ARTICLE_BODY_CHARS) }.getOrDefault("")
    }

    fun toggleReadState(context: Context, id: String): List<ReadingListItem> {
        val updated = loadReadingList(context).map {
            if (it.id == id) it.copy(isRead = !it.isRead) else it
        }
        persistReadingList(context, updated)
        return updated
    }

    fun deleteItem(context: Context, id: String): List<ReadingListItem> {
        val updated = loadReadingList(context).filterNot { it.id == id }
        deleteLocalFilesForId(context, id)
        persistReadingList(context, updated)
        return updated
    }

    fun clearAll(context: Context) {
        val items = loadReadingList(context)
        items.forEach { deleteLocalFilesForId(context, it.id) }
        runCatching {
            articlesDir(context).listFiles()?.forEach { it.delete() }
            archivesDir(context).listFiles()?.forEach { it.delete() }
        }
        EncryptedPreferencesManager.getPreferences(context)
            .edit()
            .remove(PREF_KEY_READING_LIST)
            .apply()
    }

    private fun deleteLocalFilesForId(context: Context, id: String) {
        runCatching { safeChildFile(articlesDir(context), id, "txt")?.delete() }
        runCatching { safeChildFile(archivesDir(context), id, "mht")?.delete() }
    }

    private fun extractHost(url: String): String {
        return try {
            Uri.parse(url).host?.lowercase(Locale.US)?.removePrefix("www.").orEmpty()
        } catch (_: Exception) {
            ""
        }
    }
}
