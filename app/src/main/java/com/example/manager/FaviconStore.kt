package com.example.manager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

object FaviconStore {
    private const val MAX_MEMORY_BYTES = 6 * 1024 * 1024
    private const val MAX_PRIVATE_MEMORY_BYTES = 2 * 1024 * 1024
    private const val SIZE_PX = 64
    private var dir: File? = null

    private val diskExecutor = ThreadPoolExecutor(
        0,
        1,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(64),
        { r -> Thread(r, "AlexFaviconDisk").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy()
    )

    private val cache = object : LruCache<String, Bitmap>(MAX_MEMORY_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val privateCache = object : LruCache<String, Bitmap>(MAX_PRIVATE_MEMORY_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun init(context: Context) {
        dir = File(context.filesDir, "favicons").apply { mkdirs() }
    }

    fun hostOf(url: String): String =
        try { URI(url).host?.lowercase()?.removePrefix("www.") ?: "" } catch (_: Exception) { "" }

    private fun fileFor(host: String): File? {
        val d = dir ?: return null
        val hash = MessageDigest.getInstance("SHA-256").digest(host.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)
        return File(d, "$hash.png")
    }

    fun put(url: String?, icon: Bitmap?, isPrivate: Boolean = false) {
        if (url.isNullOrBlank() || icon == null) return
        val host = hostOf(url); if (host.isEmpty()) return
        val scaled = Bitmap.createScaledBitmap(icon, SIZE_PX, SIZE_PX, true)
        if (isPrivate) {
            privateCache.put(host, scaled)
        } else {
            cache.put(host, scaled)
        }
        // Never persist private tab favicons to disk; write non-private favicons off the UI thread.
        if (!isPrivate) {
            val targetFile = fileFor(host)
            if (targetFile != null) {
                try {
                    diskExecutor.execute {
                        try {
                            if (!scaled.isRecycled) {
                                targetFile.outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 90, it) }
                            }
                        } catch (_: Exception) {}
                    }
                } catch (_: Exception) {}
            }
        }
    }

    fun trimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            privateCache.evictAll()
            cache.trimToSize(MAX_MEMORY_BYTES / 4)
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            cache.trimToSize(MAX_MEMORY_BYTES / 2)
        }
    }

    fun clearPrivateSessionFavicons(hosts: Set<String>) {
        privateCache.evictAll()
        if (hosts.isEmpty()) return
        for (host in hosts) {
            val h = host.lowercase().removePrefix("www.")
            if (h.isNotEmpty()) {
                cache.remove(h)
            }
        }
    }

    /** Pure in-memory lookup safe to call synchronously on the UI thread during Compose layout/scroll. */
    fun getMemoryCached(host: String): Bitmap? {
        val h = host.lowercase().removePrefix("www.")
        if (h.isEmpty()) return null
        privateCache.get(h)?.let { return it }
        cache.get(h)?.let { return it }
        return null
    }

    fun get(host: String): Bitmap? {
        val h = host.lowercase().removePrefix("www.")
        if (h.isEmpty()) return null
        privateCache.get(h)?.let { return it }
        cache.get(h)?.let { return it }
        val f = fileFor(h) ?: return null
        if (!f.exists()) return null
        val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: return null
        cache.put(h, bmp)
        return bmp
    }
}

/** Maps known hosts to optional brand_* drawables, falling back to FaviconStore and a globe icon when absent. */
object BrandIcons {
    private val BRAND_DRAWABLE_NAMES = mapOf(
        "google.com" to "brand_google",
        "youtube.com" to "brand_youtube",
        "wikipedia.org" to "brand_wikipedia",
        "github.com" to "brand_github"
    )

    // Populated once brand_*.png drawables are added so the project compiles without them.
    private val MAP: Map<String, Int> = emptyMap()
    private val resolvedIdCache = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun resIdFor(host: String, context: Context? = null): Int? {
        val h = host.lowercase().removePrefix("www.")
        MAP.entries.firstOrNull { h == it.key || h.endsWith("." + it.key) }?.value?.let { return it }
        if (context != null) {
            val drawableName = BRAND_DRAWABLE_NAMES.entries
                .firstOrNull { h == it.key || h.endsWith("." + it.key) }?.value
            if (drawableName != null) {
                val cached = resolvedIdCache[drawableName]
                if (cached != null) return cached.takeIf { it != 0 }
                val id = context.resources.getIdentifier(drawableName, "drawable", context.packageName)
                resolvedIdCache[drawableName] = id
                if (id != 0) return id
            }
        }
        return null
    }
}

@Composable
fun SiteIcon(host: String, sizeDp: Int = 20) {
    val context = LocalContext.current
    val cleanHost = remember(host) {
        if (host.contains("://")) FaviconStore.hostOf(host) else host.lowercase().removePrefix("www.")
    }
    val res = remember(cleanHost) { BrandIcons.resIdFor(cleanHost, context) }
    var bmp by remember(cleanHost) {
        mutableStateOf(if (res == null) FaviconStore.getMemoryCached(cleanHost) else null)
    }
    LaunchedEffect(cleanHost, res) {
        if (res == null && bmp == null && cleanHost.isNotEmpty()) {
            val loaded = withContext(Dispatchers.IO) { FaviconStore.get(cleanHost) }
            if (loaded != null) {
                bmp = loaded
            }
        }
    }
    val activeBmp = bmp
    when {
        res != null -> Image(painterResource(res), null, Modifier.size(sizeDp.dp))
        activeBmp != null && !activeBmp.isRecycled -> Image(activeBmp.asImageBitmap(), null, Modifier.size(sizeDp.dp))
        else -> Icon(
            imageVector = Icons.Default.Language,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(sizeDp.dp)
        )
    }
}
