package com.example.manager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.util.LruCache
import android.webkit.WebView
import com.example.MainActivity
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Bridges the active HTML5 media WebView with [TabPersistenceService] for MediaStyle, HyperIsland, and One UI media controls. */
object BackgroundMediaController {
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    // Bounded daemon pool with idle timeout so background artwork threads terminate when unused.
    private val artworkExecutor = ThreadPoolExecutor(
        0,
        2,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(8),
        { r -> Thread(r, "AlexMediaArtwork").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy()
    )
    private val inFlightUrls = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lastArtworkFetchTimestamp = 0L

    private const val ARTWORK_TARGET_SIZE = 256
    private const val MAX_ARTWORK_URL_LENGTH = 2048
    private const val MAX_ARTWORK_BYTES = 2 * 1024 * 1024
    private const val MAX_ARTWORK_DIMENSION = 8192
    private const val MAX_ARTWORK_REDIRECTS = 3
    private const val MAX_IN_FLIGHT_ARTWORK = 4
    private const val MIN_ARTWORK_FETCH_INTERVAL_MS = 500L
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    private val YOUTUBE_PATH_ID_REGEX = Regex("/(?:shorts|embed|live|v)/([a-zA-Z0-9_-]{11})")

    private val artworkCache by lazy { object : LruCache<String, Bitmap>(24) {} }

    @Volatile private var activeMediaWebViewRef: WeakReference<WebView>? = null
    @Volatile var currentTitle: String = "AdBlock Browser Media"
        private set
    @Volatile var currentArtist: String = "Pemutaran Latar Belakang Aktif"
        private set
    @Volatile var currentArtworkUrl: String = ""
        private set
    @Volatile var isPlaying: Boolean = false
        private set
    @Volatile var lastPlayingTimestampMs: Long = 0L
        private set
    @Volatile var explicitUserPause: Boolean = false
        private set
    @Volatile var positionMs: Long = 0L
        private set
    @Volatile var durationMs: Long = 0L
        private set

    fun getActiveMediaWebView(): WebView? = activeMediaWebViewRef?.get()

    /**
     * Returns true when media is actively playing OR within a short grace window after a track
     * ends/buffers (excluding explicit user pauses), preventing track-switch kills in background.
     */
    fun isPlayingOrInTransitionGrace(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (isPlaying) return true
        if (explicitUserPause) return false
        val last = lastPlayingTimestampMs
        return last > 0L && (nowMs - last) <= MEDIA_TRANSITION_GRACE_MS
    }

    private const val MEDIA_TRANSITION_GRACE_MS = 12_000L

    fun attachMediaWebView(webView: WebView) {
        val currentActive = activeMediaWebViewRef?.get()
        if (currentActive == null || !isPlaying || currentActive === webView) {
            activeMediaWebViewRef = WeakReference(webView)
        }
    }

    fun getCachedArtwork(url: String): Bitmap? {
        if (url.isBlank()) return null
        return synchronized(artworkCache) {
            artworkCache.get(url)
        }
    }

    fun trimMemory() {
        synchronized(artworkCache) {
            artworkCache.evictAll()
        }
    }

    fun fetchArtworkAsync(
        context: Context,
        artworkUrl: String,
        onLoaded: (Bitmap) -> Unit
    ) {
        val trimmed = artworkUrl.trim()
        // Reject untrusted page-supplied artwork URLs that are non-HTTPS or point to local/private hosts.
        if (!isAcceptableArtworkUrl(trimmed)) return
        getCachedArtwork(trimmed)?.let {
            onLoaded(it)
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastArtworkFetchTimestamp < MIN_ARTWORK_FETCH_INTERVAL_MS) return
        if (inFlightUrls.size >= MAX_IN_FLIGHT_ARTWORK) return
        if (!inFlightUrls.add(trimmed)) return
        lastArtworkFetchTimestamp = now

        val appCtx = context.applicationContext
        artworkExecutor.execute {
            try {
                val bytes = downloadArtworkBytes(appCtx, trimmed) ?: return@execute
                val rawBitmap = decodeBoundedArtwork(bytes, ARTWORK_TARGET_SIZE) ?: return@execute
                if (rawBitmap.width <= 0 || rawBitmap.height <= 0) return@execute
                val framed = createRoundedCenterCropArtwork(rawBitmap, ARTWORK_TARGET_SIZE)
                if (framed !== rawBitmap) {
                    rawBitmap.recycle()
                }
                synchronized(artworkCache) {
                    artworkCache.put(trimmed, framed)
                }
                mainHandler.post {
                    onLoaded(framed)
                }
            } catch (e: Exception) {
                Log.d("BackgroundMediaCtrl", "Artwork download skipped: ${e.javaClass.simpleName}")
            } catch (oom: OutOfMemoryError) {
                Log.w("BackgroundMediaCtrl", "Artwork decode aborted: out of memory")
            } finally {
                inFlightUrls.remove(trimmed)
            }
        }
    }

    internal fun isAcceptableArtworkUrl(url: String): Boolean {
        if (url.isBlank() || url.length > MAX_ARTWORK_URL_LENGTH) return false
        if (!url.startsWith("https://", ignoreCase = true)) return false
        // Static check only (no DNS) so this is safe to call on the main thread.
        return AppDownloadManager.isSafeDownloadUrl(url, resolveDns = false)
    }

    private val balancedArtworkClient: okhttp3.OkHttpClient by lazy {
        com.example.crypto.QuantumTlsHardening.applyHardenedTls(
            okhttp3.OkHttpClient.Builder()
                .dns(FilterListManager.SAFE_PUBLIC_DNS)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(12, java.util.concurrent.TimeUnit.SECONDS),
            forceStrictTls13 = false
        ).build()
    }

    private val strictTls13ArtworkClient: okhttp3.OkHttpClient by lazy {
        balancedArtworkClient.newBuilder()
            .connectionSpecs(listOf(com.example.crypto.QuantumTlsHardening.STRICT_POST_QUANTUM_TLS13_SPEC))
            .build()
    }

    private val safeArtworkClient: okhttp3.OkHttpClient
        get() = if (com.example.crypto.QuantumTlsHardening.isStrictTls13Mode()) {
            strictTls13ArtworkClient
        } else {
            balancedArtworkClient
        }

    /** Fetches artwork with [FilterListManager.SAFE_PUBLIC_DNS], manual redirect checks, and a hard byte cap. */
    private fun downloadArtworkBytes(appContext: Context, initialUrl: String): ByteArray? {
        var currentUrl = initialUrl
        var redirects = 0
        val runtimeUa = try {
            android.webkit.WebSettings.getDefaultUserAgent(appContext)
                .replace("; wv", "")
                .ifBlank { null }
        } catch (_: Throwable) {
            null
        } ?: "Mozilla/5.0 (Linux; Android 16; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Mobile Safari/537.36"
        while (true) {
            if (!AppDownloadManager.isSafeDownloadUrl(currentUrl, resolveDns = true)) return null
            if (!currentUrl.startsWith("https://", ignoreCase = true)) return null
            val url = URL(currentUrl)
            val request = okhttp3.Request.Builder()
                .url(currentUrl)
                .cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
                .header("User-Agent", runtimeUa)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                .get()
                .build()

            val redirectTarget: String? = safeArtworkClient.newCall(request).execute().use { response ->
                val code = response.code
                if (code in REDIRECT_CODES) {
                    val location = response.header("Location")
                    if (location.isNullOrBlank() || ++redirects > MAX_ARTWORK_REDIRECTS) return null
                    val nextUrl = URL(url, location).toString()
                    if (!AppDownloadManager.isSafeRedirectHop(currentUrl, nextUrl, resolveDns = true)) return null
                    nextUrl
                } else {
                    if (code !in 200..299) return null
                    val declaredLength = response.body?.contentLength() ?: -1L
                    if (declaredLength > MAX_ARTWORK_BYTES) return null
                    val contentType = response.header("Content-Type")?.lowercase().orEmpty()
                    if (contentType.isNotEmpty() && !contentType.startsWith("image/") &&
                        !contentType.startsWith("application/octet-stream")
                    ) {
                        return null
                    }
                    val stream = response.body?.byteStream() ?: return null
                    return stream.use { readBounded(it, MAX_ARTWORK_BYTES) }
                }
            }
            if (redirectTarget != null) {
                currentUrl = redirectTarget
                continue
            }
            return null
        }
    }

    private fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /** Reads image bounds first to reject decompression bombs before subsampling to [targetSize]. */
    internal fun decodeBoundedArtwork(bytes: ByteArray, targetSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        if (w > MAX_ARTWORK_DIMENSION || h > MAX_ARTWORK_DIMENSION) return null
        var sample = 1
        while (w / (sample * 2) >= targetSize && h / (sample * 2) >= targetSize) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun createRoundedCenterCropArtwork(src: Bitmap, targetSize: Int): Bitmap {
        val out = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale: Float
        val dx: Float
        val dy: Float
        if (src.width * targetSize > targetSize * src.height) {
            scale = targetSize.toFloat() / src.height.toFloat()
            dx = (targetSize - src.width * scale) * 0.5f
            dy = 0f
        } else {
            scale = targetSize.toFloat() / src.width.toFloat()
            dx = 0f
            dy = (targetSize - src.height * scale) * 0.5f
        }
        val shaderMatrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        val bitmapShader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(shaderMatrix)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = bitmapShader
        }
        val radius = targetSize * 0.14f
        canvas.drawRoundRect(
            RectF(0f, 0f, targetSize.toFloat(), targetSize.toFloat()),
            radius,
            radius,
            paint
        )
        return out
    }

    @Volatile
    private var lastSyncedPositionMs: Long = 0L

    @Volatile
    private var lastSyncTimeMs: Long = 0L

    @Volatile
    var isPrivateSession: Boolean = false
        private set

    fun clearSession(
        context: Context,
        onlyIfPrivate: Boolean = false,
        matchingWebView: WebView? = null
    ) {
        val activeWv = activeMediaWebViewRef?.get()
        if (onlyIfPrivate && !isPrivateSession) return
        if (matchingWebView != null && activeWv != null && activeWv !== matchingWebView) return
        isPlaying = false
        lastPlayingTimestampMs = 0L
        explicitUserPause = true
        isPrivateSession = false
        currentTitle = "AdBlock Browser Media"
        currentArtist = "AdBlock Browser"
        currentArtworkUrl = ""
        positionMs = 0L
        durationMs = 0L
        lastSyncedPositionMs = 0L
        lastSyncTimeMs = 0L
        activeMediaWebViewRef = null
        try {
            val stopIntent = Intent(context, TabPersistenceService::class.java).apply {
                action = TabPersistenceService.ACTION_STOP_MEDIA
            }
            context.startService(stopIntent)
        } catch (_: Exception) {
        }
    }

    fun updateMediaMetadata(
        context: Context,
        webView: WebView?,
        playing: Boolean,
        title: String,
        artist: String,
        positionSec: Double = 0.0,
        durationSec: Double = 0.0,
        artworkUrl: String = "",
        isPrivate: Boolean = false
    ) {
        val existingActiveWv = activeMediaWebViewRef?.get()
        // Ignore idle/paused updates from another tab so switching tabs never overwrites an active MediaSession.
        if (!playing && this.isPlaying && webView != null && existingActiveWv != null && webView !== existingActiveWv) {
            return
        }

        if (webView != null && (playing || existingActiveWv == null || webView === existingActiveWv)) {
            activeMediaWebViewRef = WeakReference(webView)
        }

        val cleanTitle = if (isPrivate) "Private media" else title.trim().ifBlank { "AdBlock Browser Media" }
        val cleanArtist = if (isPrivate) "AdBlock Browser" else artist.trim().ifBlank { "AdBlock Browser" }
        val resolvedArtworkUrl = if (isPrivate) "" else resolveBestArtworkUrl(artworkUrl, webView?.url, cleanArtist)
        val posMs = (positionSec.coerceAtLeast(0.0) * 1000.0).toLong()
        val durMs = (durationSec.coerceAtLeast(0.0) * 1000.0).toLong()

        val finalArtworkUrl = if (isPrivate) {
            ""
        } else if (resolvedArtworkUrl.isNotBlank()) {
            resolvedArtworkUrl
        } else if (this.currentTitle == cleanTitle && this.currentArtworkUrl.isNotBlank()) {
            this.currentArtworkUrl
        } else {
            ""
        }

        val nowMs = System.currentTimeMillis()
        val expectedPosMs = if (this.isPlaying && lastSyncTimeMs > 0L) {
            lastSyncedPositionMs + (nowMs - lastSyncTimeMs)
        } else {
            lastSyncedPositionMs
        }
        val seekDetected = kotlin.math.abs(posMs - expectedPosMs) > 6000L && (nowMs - lastSyncTimeMs) > 1500L
        val durationChanged = durMs > 0L && kotlin.math.abs(durMs - this.durationMs) > 2000L

        val stateChanged = (this.isPlaying != playing) ||
            (this.isPrivateSession != isPrivate) ||
            (this.currentTitle != cleanTitle) ||
            (this.currentArtist != cleanArtist) ||
            (this.currentArtworkUrl != finalArtworkUrl) ||
            durationChanged

        this.isPlaying = playing
        if (playing) {
            this.lastPlayingTimestampMs = nowMs
            this.explicitUserPause = false
        }
        this.isPrivateSession = isPrivate
        this.currentTitle = cleanTitle
        this.currentArtist = cleanArtist
        this.currentArtworkUrl = finalArtworkUrl
        this.positionMs = posMs
        this.durationMs = durMs

        if (stateChanged || seekDetected) {
            lastSyncedPositionMs = posMs
            lastSyncTimeMs = nowMs
            TabPersistenceService.syncMediaSession(
                context = context,
                isPlaying = playing,
                title = cleanTitle,
                artist = cleanArtist,
                positionMs = posMs,
                durationMs = durMs,
                artworkUrl = finalArtworkUrl,
                isPrivate = isPrivate
            )
        }
    }

    private fun resolveBestArtworkUrl(rawArtworkUrl: String, pageUrl: String?, artistHost: String): String {
        val cleanArt = rawArtworkUrl.trim()
        if (cleanArt.startsWith("https://", ignoreCase = true) || cleanArt.startsWith("http://", ignoreCase = true)) {
            if (isAcceptableArtworkUrl(cleanArt)) return cleanArt
        }
        val candidatePage = pageUrl?.trim().orEmpty()
        if (candidatePage.contains("youtube.com", ignoreCase = true) || candidatePage.contains("youtu.be", ignoreCase = true)) {
            val ytId = extractYouTubeVideoId(candidatePage)
            if (ytId != null) {
                return "https://i.ytimg.com/vi/$ytId/hqdefault.jpg"
            }
        }
        return ""
    }

    private fun extractYouTubeVideoId(url: String): String? {
        return try {
            val uri = android.net.Uri.parse(url)
            val vParam = uri.getQueryParameter("v")
            if (!vParam.isNullOrBlank() && vParam.length >= 10) {
                return vParam
            }
            val path = uri.path.orEmpty()
            val match = YOUTUBE_PATH_ID_REGEX.find(path)
            if (match != null) {
                return match.groupValues[1]
            }
            if (uri.host?.contains("youtu.be", ignoreCase = true) == true) {
                val seg = path.trim('/').takeIf { it.length == 11 }
                if (seg != null) return seg
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private const val COLLECT_MEDIA_JS = """
        function collectMedia(root, out, wins) {
            if (!root) return;
            try {
                if (root.defaultView) wins.push(root.defaultView);
                var nodes = root.querySelectorAll('video, audio');
                for (var i = 0; i < nodes.length; i++) out.push(nodes[i]);
                var all = root.querySelectorAll('*');
                for (var j = 0; j < all.length; j++) {
                    var el = all[j];
                    if (el.shadowRoot) collectMedia(el.shadowRoot, out, wins);
                    if (el.tagName === 'IFRAME') {
                        try {
                            if (el.contentDocument) collectMedia(el.contentDocument, out, wins);
                        } catch (e) {}
                    }
                }
            } catch (e) {}
        }
    """

    fun togglePlayPause(context: Context) {
        if (isPlaying) {
            explicitUserPause = true
        } else {
            explicitUserPause = false
            lastPlayingTimestampMs = System.currentTimeMillis()
        }
        mainHandler.post {
            val wv = activeMediaWebViewRef?.get() ?: return@post
            wv.onResume()
            wv.resumeTimers()
            wv.evaluateJavascript(
                """
                (function() {
                    $COLLECT_MEDIA_JS
                    var mediaList = [];
                    var wins = [window];
                    collectMedia(document, mediaList, wins);
                    var active = mediaList.find(function(m) { return !m.paused && !m.ended; }) || mediaList[0];
                    if (!active) return;
                    if (active.paused) {
                        wins.forEach(function(w) { try { w.__alexExplicitMediaPause = false; } catch (e) {} });
                        active.__alexKeepPlaying = true;
                        var p = active.play();
                        if (p && typeof p.catch === 'function') p.catch(function(){});
                    } else {
                        wins.forEach(function(w) { try { w.__alexExplicitMediaPause = true; w.__alexBgTransitionUntil = 0; } catch (e) {} });
                        active.__alexKeepPlaying = false;
                        active.pause();
                    }
                })();
                """.trimIndent(),
                null
            )
        }
    }

    fun play(context: Context) {
        explicitUserPause = false
        lastPlayingTimestampMs = System.currentTimeMillis()
        mainHandler.post {
            val wv = activeMediaWebViewRef?.get() ?: return@post
            wv.onResume()
            wv.resumeTimers()
            wv.evaluateJavascript(
                """
                (function() {
                    $COLLECT_MEDIA_JS
                    var mediaList = [];
                    var wins = [window];
                    collectMedia(document, mediaList, wins);
                    var active = mediaList[0];
                    if (active && active.paused) {
                        wins.forEach(function(w) { try { w.__alexExplicitMediaPause = false; } catch (e) {} });
                        active.__alexKeepPlaying = true;
                        var p = active.play();
                        if (p && typeof p.catch === 'function') p.catch(function(){});
                    }
                })();
                """.trimIndent(),
                null
            )
        }
    }

    fun pause(context: Context) {
        explicitUserPause = true
        isPlaying = false
        mainHandler.post {
            val wv = activeMediaWebViewRef?.get() ?: return@post
            wv.evaluateJavascript(
                """
                (function() {
                    $COLLECT_MEDIA_JS
                    var mediaList = [];
                    var wins = [window];
                    collectMedia(document, mediaList, wins);
                    wins.forEach(function(w) { try { w.__alexExplicitMediaPause = true; w.__alexBgTransitionUntil = 0; } catch (e) {} });
                    mediaList.forEach(function(m) {
                        m.__alexKeepPlaying = false;
                        if (!m.paused) m.pause();
                    });
                })();
                """.trimIndent(),
                null
            )
        }
    }

    fun seekBySeconds(deltaSeconds: Int) {
        mainHandler.post {
            val wv = activeMediaWebViewRef?.get() ?: return@post
            wv.evaluateJavascript(
                """
                (function() {
                    $COLLECT_MEDIA_JS
                    var mediaList = [];
                    var wins = [window];
                    collectMedia(document, mediaList, wins);
                    var active = mediaList.find(function(m) { return !m.paused && !m.ended; }) || mediaList[0];
                    if (active && isFinite(active.currentTime)) {
                        active.currentTime = Math.max(0, active.currentTime + ($deltaSeconds));
                    }
                })();
                """.trimIndent(),
                null
            )
        }
    }

    fun seekToMs(targetMs: Long) {
        val targetSec = (targetMs.coerceAtLeast(0L) / 1000.0)
        mainHandler.post {
            val wv = activeMediaWebViewRef?.get() ?: return@post
            wv.evaluateJavascript(
                """
                (function() {
                    $COLLECT_MEDIA_JS
                    var mediaList = [];
                    var wins = [window];
                    collectMedia(document, mediaList, wins);
                    var active = mediaList.find(function(m) { return !m.paused && !m.ended; }) || mediaList[0];
                    if (active) {
                        active.currentTime = $targetSec;
                    }
                })();
                """.trimIndent(),
                null
            )
        }
    }
}

class TabPersistenceService : Service() {

    companion object {
        private const val TAG = "TabPersistenceService"
        private const val CHANNEL_ID = "alexbrowser_hyperisland_media_channel"
        private const val NOTIFICATION_ID = 4088

        const val ACTION_SYNC_MEDIA = "com.example.action.SYNC_MEDIA"
        const val ACTION_TOGGLE_PLAY = "com.example.action.TOGGLE_PLAY"
        const val ACTION_REWIND_10S = "com.example.action.REWIND_10S"
        const val ACTION_FORWARD_10S = "com.example.action.FORWARD_10S"
        const val ACTION_STOP_MEDIA = "com.example.action.STOP_MEDIA"

        private const val EXTRA_IS_PLAYING = "extra_is_playing"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_ARTIST = "extra_artist"
        private const val EXTRA_POSITION_MS = "extra_position_ms"
        private const val EXTRA_DURATION_MS = "extra_duration_ms"
        private const val EXTRA_ARTWORK_URL = "extra_artwork_url"
        private const val EXTRA_IS_PRIVATE = "extra_is_private"

        fun syncMediaSession(
            context: Context,
            isPlaying: Boolean,
            title: String,
            artist: String,
            positionMs: Long = 0L,
            durationMs: Long = 0L,
            artworkUrl: String = BackgroundMediaController.currentArtworkUrl,
            isPrivate: Boolean = BackgroundMediaController.isPrivateSession
        ) {
            try {
                val intent = Intent(context, TabPersistenceService::class.java).apply {
                    action = ACTION_SYNC_MEDIA
                    putExtra(EXTRA_IS_PLAYING, isPlaying)
                    putExtra(EXTRA_TITLE, if (isPrivate) "Private media" else title)
                    putExtra(EXTRA_ARTIST, if (isPrivate) "AdBlock Browser" else artist)
                    putExtra(EXTRA_POSITION_MS, positionMs)
                    putExtra(EXTRA_DURATION_MS, durationMs)
                    putExtra(EXTRA_ARTWORK_URL, if (isPrivate) "" else artworkUrl)
                    putExtra(EXTRA_IS_PRIVATE, isPrivate)
                }
                if (isPlaying && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        context.startForegroundService(intent)
                    } catch (_: Exception) {
                        context.startService(intent)
                    }
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to sync media session: ${e.message}")
            }
        }
    }

    private var mediaSession: MediaSession? = null
    private var cachedFallbackArtwork: Bitmap? = null
    private var isForegroundActive = false
    private var isNotificationShown = false
    private var lastNotifiedPlaying: Boolean? = null
    private var lastNotifiedTitle: String = ""
    private var lastNotifiedArtist: String = ""
    private var lastNotifiedArtworkUrl: String = ""
    private var lastNotifiedArtworkBitmap: Bitmap? = null
    private var lastNotifiedDurationMs: Long = -1L
    private var playbackWakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private val serviceHandler by lazy { Handler(Looper.getMainLooper()) }
    private var delayedForegroundDemoteTask: Runnable? = null

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                BackgroundMediaController.pause(applicationContext)
                updateMediaSessionAndNotification(
                    isPlaying = false,
                    title = BackgroundMediaController.currentTitle,
                    artist = BackgroundMediaController.currentArtist,
                    positionMs = BackgroundMediaController.positionMs,
                    durationMs = BackgroundMediaController.durationMs,
                    artworkUrl = BackgroundMediaController.currentArtworkUrl
                )
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                BackgroundMediaController.pause(applicationContext)
            }
            else -> Unit
        }
    }

    private fun acquirePlaybackKeepAlive() {
        delayedForegroundDemoteTask?.let { serviceHandler.removeCallbacks(it) }
        delayedForegroundDemoteTask = null
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                val wl = playbackWakeLock ?: pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "AdBlockBrowser:MediaPlaybackWakeLock"
                ).apply { setReferenceCounted(false) }.also { playbackWakeLock = it }
                if (!wl.isHeld) {
                    // Bounded 4-hour safety timeout so a crash can never leak a permanent wake lock.
                    wl.acquire(4 * 60 * 60 * 1000L)
                }
            }
        } catch (_: Throwable) {}

        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(true)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(audioFocusListener)
                    .build()
                    .also { audioFocusRequest = it }
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    audioFocusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN
                )
            }
        } catch (_: Throwable) {}
    }

    private fun releasePlaybackKeepAlive(abandonAudioFocus: Boolean = false) {
        try {
            playbackWakeLock?.let { wl ->
                if (wl.isHeld) wl.release()
            }
        } catch (_: Throwable) {}
        if (abandonAudioFocus) {
            try {
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (am != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                    } else {
                        @Suppress("DEPRECATION")
                        am.abandonAudioFocus(audioFocusListener)
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    private fun promoteToForegroundMedia(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundActive = true
        } catch (e: Throwable) {
            Log.w(TAG, "Foreground media promotion fallback: ${e.message}")
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun demoteForegroundMedia(removeNotification: Boolean) {
        delayedForegroundDemoteTask?.let { serviceHandler.removeCallbacks(it) }
        delayedForegroundDemoteTask = null
        releasePlaybackKeepAlive(abandonAudioFocus = removeNotification)
        if (isForegroundActive) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(if (removeNotification) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(removeNotification)
                }
            } catch (_: Throwable) {}
            isForegroundActive = false
        }
        if (removeNotification) {
            cancelMediaNotification()
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        initMediaSession()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_PLAY -> {
                val nextPlaying = !BackgroundMediaController.isPlaying
                BackgroundMediaController.togglePlayPause(applicationContext)
                updateMediaSessionAndNotification(
                    isPlaying = nextPlaying,
                    title = BackgroundMediaController.currentTitle,
                    artist = BackgroundMediaController.currentArtist,
                    positionMs = BackgroundMediaController.positionMs,
                    durationMs = BackgroundMediaController.durationMs,
                    artworkUrl = BackgroundMediaController.currentArtworkUrl
                )
            }
            ACTION_REWIND_10S -> {
                BackgroundMediaController.seekBySeconds(-10)
            }
            ACTION_FORWARD_10S -> {
                BackgroundMediaController.seekBySeconds(10)
            }
            ACTION_STOP_MEDIA -> {
                BackgroundMediaController.pause(applicationContext)
                demoteForegroundMedia(removeNotification = true)
                mediaSession?.setMetadata(null)
                mediaSession?.isActive = false
                lastNotifiedTitle = ""
                lastNotifiedArtist = ""
                lastNotifiedArtworkUrl = ""
                lastNotifiedArtworkBitmap = null
            }
            ACTION_SYNC_MEDIA -> {
                val playing = intent.getBooleanExtra(EXTRA_IS_PLAYING, BackgroundMediaController.isPlaying)
                val isPrivate = intent.getBooleanExtra(EXTRA_IS_PRIVATE, BackgroundMediaController.isPrivateSession)
                val title = if (isPrivate) "Private media" else (intent.getStringExtra(EXTRA_TITLE) ?: BackgroundMediaController.currentTitle)
                val artist = if (isPrivate) "AdBlock Browser" else (intent.getStringExtra(EXTRA_ARTIST) ?: BackgroundMediaController.currentArtist)
                val posMs = intent.getLongExtra(EXTRA_POSITION_MS, BackgroundMediaController.positionMs)
                val durMs = intent.getLongExtra(EXTRA_DURATION_MS, BackgroundMediaController.durationMs)
                val artworkUrl = if (isPrivate) "" else (intent.getStringExtra(EXTRA_ARTWORK_URL) ?: BackgroundMediaController.currentArtworkUrl)
                updateMediaSessionAndNotification(
                    isPlaying = playing,
                    title = title,
                    artist = artist,
                    positionMs = posMs,
                    durationMs = durMs,
                    artworkUrl = artworkUrl,
                    isPrivate = isPrivate
                )
            }
            else -> {
                Log.d(TAG, "Persistent lightweight background service active (START_STICKY)")
            }
        }
        // START_STICKY ensures Android keeps the browser alive in background until user clears RAM / swipes from Recents
        return START_STICKY
    }

    private fun initMediaSession() {
        if (mediaSession != null) return
        try {
            val session = MediaSession(this, "AlexBrowserHyperIslandSession")
            val launchIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val sessionActivityPendingIntent = PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            session.setSessionActivity(sessionActivityPendingIntent)
            session.setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    BackgroundMediaController.play(applicationContext)
                    updateMediaSessionAndNotification(
                        isPlaying = true,
                        title = BackgroundMediaController.currentTitle,
                        artist = BackgroundMediaController.currentArtist,
                        positionMs = BackgroundMediaController.positionMs,
                        durationMs = BackgroundMediaController.durationMs,
                        artworkUrl = BackgroundMediaController.currentArtworkUrl
                    )
                }

                override fun onPause() {
                    BackgroundMediaController.pause(applicationContext)
                    updateMediaSessionAndNotification(
                        isPlaying = false,
                        title = BackgroundMediaController.currentTitle,
                        artist = BackgroundMediaController.currentArtist,
                        positionMs = BackgroundMediaController.positionMs,
                        durationMs = BackgroundMediaController.durationMs,
                        artworkUrl = BackgroundMediaController.currentArtworkUrl
                    )
                }

                override fun onFastForward() {
                    BackgroundMediaController.seekBySeconds(10)
                }

                override fun onRewind() {
                    BackgroundMediaController.seekBySeconds(-10)
                }

                override fun onSeekTo(pos: Long) {
                    BackgroundMediaController.seekToMs(pos)
                }

                override fun onStop() {
                    BackgroundMediaController.pause(applicationContext)
                    demoteForegroundMedia(removeNotification = true)
                    session.isActive = false
                }
            })
            mediaSession = session
        } catch (e: Exception) {
            Log.w(TAG, "Failed to initialize MediaSession: ${e.message}")
        }
    }

    private fun updateMediaSessionAndNotification(
        isPlaying: Boolean,
        title: String,
        artist: String,
        positionMs: Long,
        durationMs: Long,
        artworkUrl: String = "",
        isPrivate: Boolean = BackgroundMediaController.isPrivateSession
    ) {
        initMediaSession()
        val session = mediaSession ?: return

        try {
            session.isActive = true
            val effectiveTitle = if (isPrivate) "Private media" else title
            val effectiveArtist = if (isPrivate) "AdBlock Browser" else artist
            val effectiveArtworkUrl = if (isPrivate) "" else artworkUrl
            val resolvedArtwork = if (isPrivate) getOrCreateMediaDiscArtwork() else resolveMediaArtwork(effectiveArtist, effectiveArtworkUrl)
            if (!isPrivate && effectiveArtworkUrl.isNotBlank() && BackgroundMediaController.getCachedArtwork(effectiveArtworkUrl) == null) {
                BackgroundMediaController.fetchArtworkAsync(applicationContext, effectiveArtworkUrl) {
                    if (!BackgroundMediaController.isPrivateSession) {
                        updateMediaSessionAndNotification(
                            isPlaying = BackgroundMediaController.isPlaying,
                            title = BackgroundMediaController.currentTitle,
                            artist = BackgroundMediaController.currentArtist,
                            positionMs = BackgroundMediaController.positionMs,
                            durationMs = BackgroundMediaController.durationMs,
                            artworkUrl = BackgroundMediaController.currentArtworkUrl,
                            isPrivate = false
                        )
                    }
                }
            }

            val metadataChanged = (lastNotifiedTitle != effectiveTitle) ||
                (lastNotifiedArtist != effectiveArtist) ||
                (lastNotifiedArtworkUrl != effectiveArtworkUrl) ||
                (lastNotifiedArtworkBitmap !== resolvedArtwork) ||
                (lastNotifiedDurationMs != durationMs)

            if (metadataChanged) {
                val metadataBuilder = MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, effectiveTitle)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, effectiveArtist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, effectiveArtist)
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, resolvedArtwork)
                    .putBitmap(MediaMetadata.METADATA_KEY_ART, resolvedArtwork)
                    .putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, resolvedArtwork)
                if (durationMs > 0L) {
                    metadataBuilder.putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                }
                if (!isPrivate && effectiveArtworkUrl.isNotBlank()) {
                    metadataBuilder.putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, effectiveArtworkUrl)
                    metadataBuilder.putString(MediaMetadata.METADATA_KEY_ART_URI, effectiveArtworkUrl)
                    metadataBuilder.putString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI, effectiveArtworkUrl)
                }
                session.setMetadata(metadataBuilder.build())
                lastNotifiedTitle = effectiveTitle
                lastNotifiedArtist = effectiveArtist
                lastNotifiedArtworkUrl = effectiveArtworkUrl
                lastNotifiedArtworkBitmap = resolvedArtwork
                lastNotifiedDurationMs = durationMs
            }

            val playbackState = PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_REWIND or
                        PlaybackState.ACTION_FAST_FORWARD or
                        PlaybackState.ACTION_SEEK_TO or
                        PlaybackState.ACTION_STOP
                )
                .setState(
                    if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    positionMs.coerceAtLeast(0L),
                    if (isPlaying) 1.0f else 0.0f
                )
                .build()
            session.setPlaybackState(playbackState)

            val shouldNotify = metadataChanged || (lastNotifiedPlaying != isPlaying) || !isNotificationShown
            if (isPlaying) {
                // Promote to a real mediaPlayback Foreground Service + acquire bounded WakeLock & AudioFocus
                // so Android App Freezer / Xiaomi HyperOS never kills background music or HyperIsland.
                acquirePlaybackKeepAlive()
                val notification = buildHyperIslandMediaNotification(
                    session = session,
                    isPlaying = true,
                    title = effectiveTitle,
                    artist = effectiveArtist,
                    artwork = resolvedArtwork,
                    isPrivate = isPrivate
                )
                if (!isForegroundActive) {
                    promoteToForegroundMedia(notification)
                } else if (shouldNotify) {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    nm?.notify(NOTIFICATION_ID, notification)
                }
                isNotificationShown = true
                lastNotifiedPlaying = true
            } else if (shouldNotify && isNotificationShown) {
                val notification = buildHyperIslandMediaNotification(
                    session = session,
                    isPlaying = false,
                    title = effectiveTitle,
                    artist = effectiveArtist,
                    artwork = resolvedArtwork,
                    isPrivate = isPrivate
                )
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.notify(NOTIFICATION_ID, notification)
                lastNotifiedPlaying = false

                // If paused explicitly by user, demote FGS immediately (keep paused HyperIsland notification).
                // If paused transiently (e.g. YouTube switching to next song / buffering), hold FGS for 12s grace.
                delayedForegroundDemoteTask?.let { serviceHandler.removeCallbacks(it) }
                if (BackgroundMediaController.explicitUserPause) {
                    demoteForegroundMedia(removeNotification = false)
                } else {
                    val demoteTask = Runnable {
                        if (!BackgroundMediaController.isPlaying) {
                            demoteForegroundMedia(removeNotification = false)
                        }
                    }
                    delayedForegroundDemoteTask = demoteTask
                    serviceHandler.postDelayed(demoteTask, 12_000L)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to update HyperIsland / One UI media notification: ${e.message}")
        }
    }

    private fun resolveMediaArtwork(artistHost: String, artworkUrl: String): Bitmap {
        BackgroundMediaController.getCachedArtwork(artworkUrl)?.let { return it }

        val favicon = try {
            FaviconStore.get(artistHost) ?: FaviconStore.get(FaviconStore.hostOf("https://$artistHost"))
        } catch (_: Exception) {
            null
        }
        if (favicon != null && !favicon.isRecycled && favicon.width > 0 && favicon.height > 0) {
            return createFaviconCoverCard(favicon)
        }

        return getOrCreateMediaDiscArtwork()
    }

    private fun createFaviconCoverCard(favicon: Bitmap): Bitmap {
        val size = 256
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                0xFF1E293B.toInt(),
                0xFF0F172A.toInt(),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), 36f, 36f, bgPaint)
        val iconSize = 148f
        val left = (size - iconSize) / 2f
        val top = (size - iconSize) / 2f
        val destRect = RectF(left, top, left + iconSize, top + iconSize)
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(favicon, null, destRect, bmpPaint)
        return bmp
    }

    private fun buildHyperIslandMediaNotification(
        session: MediaSession,
        isPlaying: Boolean,
        title: String,
        artist: String,
        artwork: Bitmap,
        isPrivate: Boolean = false
    ): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            100,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val rewindPendingIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, TabPersistenceService::class.java).setAction(ACTION_REWIND_10S),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val togglePendingIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, TabPersistenceService::class.java).setAction(ACTION_TOGGLE_PLAY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val forwardPendingIntent = PendingIntent.getService(
            this,
            103,
            Intent(this, TabPersistenceService::class.java).setAction(ACTION_FORWARD_10S),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPendingIntent = PendingIntent.getService(
            this,
            104,
            Intent(this, TabPersistenceService::class.java).setAction(ACTION_STOP_MEDIA),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val rewindAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_rew),
            "-10s",
            rewindPendingIntent
        ).build()

        val playPauseAction = Notification.Action.Builder(
            Icon.createWithResource(
                this,
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            ),
            if (isPlaying) "Pause" else "Play",
            togglePendingIntent
        ).build()

        val forwardAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_ff),
            "+10s",
            forwardPendingIntent
        ).build()

        val mediaStyle = Notification.MediaStyle()
            .setMediaSession(session.sessionToken)
            .setShowActionsInCompactView(0, 1, 2)

        // Xiaomi HyperOS HyperIsland & Samsung One UI Live Media Capsule extras
        val cleanTicker = title.replace("\"", "'")
        val hyperOsExtras = Bundle().apply {
            putBoolean("miui.showAction", true)
            putString(
                "miui.focus.param",
                "{\"protocol\":1,\"scene\":\"media\",\"ticker\":\"$cleanTicker\",\"enableFloat\":false,\"updatable\":true}"
            )
            putInt("android.ongoingActivityNoti.style", 1)
        }

        builder
            .setSmallIcon(
                if (isPlaying) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
            )
            .setLargeIcon(artwork)
            .setContentTitle(title)
            .setContentText(artist)
            .setSubText(artist)
            .setContentIntent(contentPendingIntent)
            .setDeleteIntent(stopPendingIntent)
            .setVisibility(if (isPrivate) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setStyle(mediaStyle)
            .apply {
                if (!isPrivate) addExtras(hyperOsExtras)
            }
            .addAction(rewindAction)
            .addAction(playPauseAction)
            .addAction(forwardAction)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setColorized(true)
            builder.setColor(0xFF0F172A.toInt())
        }

        return builder.build()
    }

    private fun cancelMediaNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(NOTIFICATION_ID)
        } catch (_: Exception) {
        } finally {
            isNotificationShown = false
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "HyperIsland & Pemutaran Latar Belakang",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Kontrol musik & video untuk HyperOS HyperIsland, One UI Media Capsule, dan Layar Kunci"
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun getOrCreateMediaDiscArtwork(): Bitmap {
        cachedFallbackArtwork?.let { return it }
        val size = 256
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val center = size / 2f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                0xFF1E293B.toInt(),
                0xFF0F172A.toInt(),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), 36f, 36f, bgPaint)

        val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF334155.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawCircle(center, center, 86f, discPaint)

        val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x4494A3B8
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawCircle(center, center, 68f, groovePaint)
        canvas.drawCircle(center, center, 50f, groovePaint)

        val playBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF38BDF8.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawCircle(center, center, 32f, playBgPaint)

        val trianglePath = Path().apply {
            moveTo(center - 9f, center - 14f)
            lineTo(center + 15f, center)
            lineTo(center - 9f, center + 14f)
            close()
        }
        val playIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawPath(trianglePath, playIconPaint)

        cachedFallbackArtwork = bmp
        return bmp
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.d(TAG, "onTaskRemoved: App explicitly swiped away from recent apps / RAM cleaner")
        try {
            demoteForegroundMedia(removeNotification = true)
            mediaSession?.isActive = false
            mediaSession?.release()
            mediaSession = null

            // Always purge disk-backed incognito WebView profile on task removal regardless of clearCookiesOnExit.
            try {
                SecurityGuardEngine.purgeIncognitoWebViewProfile()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to purge incognito WebView profile on task removal: ${e.message}")
            }

            val settings = SettingsManager(applicationContext)
            if (settings.clearCookiesOnExit) {
                settings.clearPersistedTabs()
                try {
                    android.webkit.WebStorage.getInstance().deleteAllData()
                    val cookieManager = android.webkit.CookieManager.getInstance()
                    cookieManager.removeAllCookies(null)
                    cookieManager.flush()
                    Log.d(TAG, "Cleared cookies, web storage, and persisted tabs on exit as configured")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to clear cookies on exit: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle task removal cleanup", e)
        }
        stopSelf()
    }

    override fun onDestroy() {
        try {
            demoteForegroundMedia(removeNotification = true)
            mediaSession?.isActive = false
            mediaSession?.release()
            mediaSession = null
            lastNotifiedArtworkBitmap = null
            cachedFallbackArtwork?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            cachedFallbackArtwork = null
        } catch (_: Exception) {}
        super.onDestroy()
    }
}
