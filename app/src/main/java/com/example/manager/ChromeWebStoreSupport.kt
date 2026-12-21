package com.example.manager

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale

/**
 * Chrome Web Store & Manifest V2/V3 package compatibility layer:
 * - Unpacks CRX2 & CRX3 binary headers into standard ZIP payloads with strict bounds validation.
 * - Extracts 32-char Chrome Web Store extension IDs from store URLs or direct IDs.
 * - Resolves WebExtension `__MSG_<key>__` i18n placeholders from `_locales/<lang>/messages.json`.
 * - Bundles relative CSS/JS assets into a self-contained popup HTML snapshot for `action.default_popup`.
 * - Builds an isolated `chrome.*` / `browser.*` WebExtension runtime shim using closure-private
 *   storage (never touching host page `localStorage`).
 */
object ChromeWebStoreSupport {

    const val CHROME_WEB_STORE_HOME_URL = "https://chromewebstore.google.com/"
    const val MAX_BINARY_PACKAGE_BYTES = 12 * 1024 * 1024 // 12 MiB cap
    const val MAX_CRX_HEADER_BYTES = 1 * 1024 * 1024      // 1 MiB header cap
    const val MAX_POPUP_HTML_BYTES = 256 * 1024           // 256 KiB inline popup cap

    private val CHROME_EXT_ID_REGEX = Regex("^[a-p]{32}$")
    private val MSG_PLACEHOLDER_REGEX = Regex("__MSG_([A-Za-z0-9_@]+)__")
    private val SCRIPT_SRC_REGEX = Regex(
        """<script\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>\s*</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val LINK_CSS_REGEX = Regex(
        """<link\b[^>]*\brel\s*=\s*["']stylesheet["'][^>]*\bhref\s*=\s*["']([^"']+)["'][^>]*>|<link\b[^>]*\bhref\s*=\s*["']([^"']+)["'][^>]*\brel\s*=\s*["']stylesheet["'][^>]*>""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Extracts a valid 32-character Chrome Web Store extension ID (`[a-p]{32}`) from:
     * - Raw extension ID (e.g. `eimadpbcbfnmbkopoojfekhnkhdbieeh`)
     * - `https://chromewebstore.google.com/detail/<slug>/<id>`
     * - `https://chromewebstore.google.com/detail/<id>`
     * - `https://chrome.google.com/webstore/detail/<slug>/<id>`
     */
    fun extractChromeExtensionId(rawInput: String?): String? {
        val trimmed = rawInput?.trim().orEmpty()
        if (trimmed.isEmpty()) return null

        val lowerDirect = trimmed.lowercase(Locale.US)
        if (CHROME_EXT_ID_REGEX.matches(lowerDirect)) {
            return lowerDirect
        }

        if (!trimmed.startsWith("https://", ignoreCase = true) &&
            !trimmed.startsWith("http://", ignoreCase = true)
        ) {
            return null
        }

        return try {
            val uri = Uri.parse(trimmed)
            val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return null
            val isWebStoreHost = host == "chromewebstore.google.com" || host == "chrome.google.com"
            if (!isWebStoreHost) return null

            val segments = uri.pathSegments?.filter { it.isNotBlank() }.orEmpty()
            val detailIdx = segments.indexOfFirst { it.equals("detail", ignoreCase = true) }
            if (detailIdx < 0) return null

            // Check segments after "detail" for a valid 32-char Chrome extension ID.
            for (i in (detailIdx + 1) until segments.size) {
                val candidate = segments[i].lowercase(Locale.US)
                if (CHROME_EXT_ID_REGEX.matches(candidate)) {
                    return candidate
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Builds the official HTTPS Chrome Web Store CRX3 download URL for a validated extension ID.
     */
    fun buildChromeWebStoreCrxUrl(extensionId: String): String? {
        val cleanId = extensionId.trim().lowercase(Locale.US)
        if (!CHROME_EXT_ID_REGEX.matches(cleanId)) return null
        return "https://clients2.google.com/service/update2/crx" +
            "?response=redirect&prodversion=135.0.7049.111&acceptformat=crx2,crx3" +
            "&x=id%3D$cleanId%26installsource%3Dondemand%26uc"
    }

    fun isZipMagic(bytes: ByteArray, offset: Int = 0): Boolean {
        if (offset < 0 || bytes.size - offset < 4) return false
        return bytes[offset] == 0x50.toByte() &&
            bytes[offset + 1] == 0x4B.toByte() &&
            (bytes[offset + 2] == 0x03.toByte() || bytes[offset + 2] == 0x05.toByte()) &&
            (bytes[offset + 3] == 0x04.toByte() || bytes[offset + 3] == 0x06.toByte())
    }

    fun isCrxMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        return bytes[0] == 0x43.toByte() && // 'C'
            bytes[1] == 0x72.toByte() &&    // 'r'
            bytes[2] == 0x32.toByte() &&    // '2'
            bytes[3] == 0x34.toByte()       // '4'
    }

    fun isBinaryExtensionArchive(bytes: ByteArray): Boolean =
        isCrxMagic(bytes) || isZipMagic(bytes)

    private fun readUint32LE(bytes: ByteArray, offset: Int): Long {
        return (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
    }

    /**
     * Strips CRX2 or CRX3 binary headers and returns the embedded ZIP bytes.
     * If [rawBytes] is already a ZIP/XPI archive, returns it as-is.
     * Returns null if the header is malformed, truncated, or exceeds safe bounds.
     */
    fun extractZipBytesFromPackage(rawBytes: ByteArray): ByteArray? {
        if (rawBytes.size < 4 || rawBytes.size > MAX_BINARY_PACKAGE_BYTES) return null

        if (isZipMagic(rawBytes, 0)) {
            return rawBytes
        }

        if (!isCrxMagic(rawBytes)) {
            return null
        }

        val version = readUint32LE(rawBytes, 4)
        val zipOffsetLong = when (version) {
            3L -> {
                if (rawBytes.size < 12) return null
                val headerSize = readUint32LE(rawBytes, 8)
                if (headerSize < 0 || headerSize > MAX_CRX_HEADER_BYTES) return null
                12L + headerSize
            }
            2L -> {
                if (rawBytes.size < 16) return null
                val pubKeyLen = readUint32LE(rawBytes, 8)
                val sigLen = readUint32LE(rawBytes, 12)
                if (pubKeyLen < 0 || sigLen < 0 || pubKeyLen + sigLen > MAX_CRX_HEADER_BYTES) return null
                16L + pubKeyLen + sigLen
            }
            else -> return null
        }

        if (zipOffsetLong >= rawBytes.size.toLong() || zipOffsetLong > Int.MAX_VALUE.toLong()) {
            return null
        }
        val zipOffset = zipOffsetLong.toInt()
        if (!isZipMagic(rawBytes, zipOffset)) {
            return null
        }
        return rawBytes.copyOfRange(zipOffset, rawBytes.size)
    }

    fun readBoundedBytes(stream: InputStream, maxBytes: Int = MAX_BINARY_PACKAGE_BYTES): ByteArray {
        val baos = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        var count: Int
        while (stream.read(buffer).also { count = it } != -1) {
            total += count
            if (total > maxBytes) {
                throw SecurityException("Ukuran paket ekstensi melebihi batas aman (${maxBytes / (1024 * 1024)} MB)")
            }
            baos.write(buffer, 0, count)
        }
        return baos.toByteArray()
    }

    /**
     * Loads localized key->message strings from `_locales/<locale>/messages.json` inside the archive.
     */
    fun loadLocaleMessages(
        bundledFiles: Map<String, String>,
        defaultLocale: String?
    ): Map<String, String> {
        val candidates = LinkedHashSet<String>()
        val cleanDefault = defaultLocale?.trim()?.replace('-', '_').orEmpty()
        if (cleanDefault.isNotEmpty()) {
            candidates.add("_locales/$cleanDefault/messages.json")
            if (cleanDefault.contains('_')) {
                candidates.add("_locales/${cleanDefault.substringBefore('_')}/messages.json")
            }
        }
        candidates.add("_locales/id/messages.json")
        candidates.add("_locales/en/messages.json")
        candidates.add("_locales/en_US/messages.json")
        candidates.add("_locales/en_GB/messages.json")

        val messagesJson = candidates.firstNotNullOfOrNull { path ->
            bundledFiles.entries.firstOrNull { (k, _) ->
                k.equals(path, ignoreCase = true) || k.endsWith("/$path", ignoreCase = true)
            }?.value
        } ?: bundledFiles.entries.firstOrNull { (k, _) ->
            k.lowercase(Locale.US).contains("_locales/") && k.endsWith("/messages.json", ignoreCase = true)
        }?.value ?: return emptyMap()

        return try {
            val root = JSONObject(messagesJson)
            val result = HashMap<String, String>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val msg = root.optJSONObject(k)?.optString("message", "").orEmpty().trim()
                if (msg.isNotEmpty()) {
                    result[k.lowercase(Locale.US)] = msg
                }
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun resolveManifestMessage(raw: String, localeMessages: Map<String, String>): String {
        if (raw.isEmpty() || !raw.contains("__MSG_") || localeMessages.isEmpty()) return raw
        return MSG_PLACEHOLDER_REGEX.replace(raw) { match ->
            val key = match.groupValues[1].lowercase(Locale.US)
            localeMessages[key] ?: match.value
        }
    }

    /**
     * Builds a self-contained HTML popup snapshot by inlining local relative CSS and JS references
     * present inside [bundledFiles], bounded to [MAX_POPUP_HTML_BYTES].
     */
    fun buildSelfContainedPopupHtml(
        popupPath: String,
        bundledFiles: Map<String, String>
    ): String {
        val cleanPath = BrowserExtensionManager.sanitizeZipEntryName(popupPath) ?: return ""
        val rawHtml = findInBundle(bundledFiles, cleanPath) ?: return ""
        val baseDir = cleanPath.substringBeforeLast('/', "")

        var inlined = LINK_CSS_REGEX.replace(rawHtml) { m ->
            val href = (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim()
            if (href.startsWith("http://", true) || href.startsWith("https://", true) || href.startsWith("//")) {
                ""
            } else {
                val resolved = resolveRelativeBundlePath(baseDir, href)
                val css = resolved?.let { findInBundle(bundledFiles, it) }
                if (css != null) "<style>\n$css\n</style>" else ""
            }
        }

        inlined = SCRIPT_SRC_REGEX.replace(inlined) { m ->
            val src = m.groupValues[1].trim()
            if (src.startsWith("http://", true) || src.startsWith("https://", true) || src.startsWith("//")) {
                ""
            } else {
                val resolved = resolveRelativeBundlePath(baseDir, src)
                val js = resolved?.let { findInBundle(bundledFiles, it) }
                if (js != null) {
                    val safeJs = js.replace("</script", "<\\/script", ignoreCase = true)
                    "<script>\n$safeJs\n</script>"
                } else {
                    ""
                }
            }
        }

        return if (inlined.toByteArray(Charsets.UTF_8).size <= MAX_POPUP_HTML_BYTES) inlined else ""
    }

    private fun resolveRelativeBundlePath(baseDir: String, rawRef: String): String? {
        val cleanRef = rawRef.substringBefore('?').substringBefore('#').trim()
        if (cleanRef.isEmpty()) return null
        val combined = if (cleanRef.startsWith("/") || baseDir.isEmpty()) {
            cleanRef.trimStart('/')
        } else {
            "$baseDir/$cleanRef"
        }
        return BrowserExtensionManager.sanitizeZipEntryName(combined)
    }

    private fun findInBundle(bundledFiles: Map<String, String>, cleanPath: String): String? {
        bundledFiles[cleanPath]?.let { return it }
        return bundledFiles.entries.firstOrNull { (k, _) ->
            k.equals(cleanPath, ignoreCase = true) || k.endsWith("/$cleanPath", ignoreCase = true)
        }?.value
    }

    /**
     * Generates an isolated `chrome.*` & `browser.*` WebExtension API shim for content scripts and
     * popup pages. All storage lives inside a closure-private `Object.create(null)` map so host
     * page `localStorage` is never touched or polluted.
     */
    fun buildWebExtensionApiShim(
        extension: BrowserExtension,
        localeMessages: Map<String, String> = emptyMap()
    ): String {
        val extId = extension.chromeStoreId.ifBlank { extension.id }
        val manifestObj = JSONObject().apply {
            put("manifest_version", if (extension.manifestVersion > 0) extension.manifestVersion else 3)
            put("name", extension.name)
            put("version", extension.version)
            put("description", extension.description)
            put("permissions", JSONArray(extension.permissions))
        }
        val localeObj = JSONObject()
        localeMessages.entries.take(256).forEach { (k, v) ->
            localeObj.put(k, v)
        }
        val quotedId = JSONObject.quote(extId)
        val manifestJson = manifestObj.toString()
        val localeJson = localeObj.toString()

        return """
            var chrome = (function() {
                var __extId = $quotedId;
                var __manifest = $manifestJson;
                var __messages = $localeJson;
                var __msgListeners = [];
                function createStorageArea() {
                    var __areaStore = Object.create(null);
                    var __changeListeners = [];
                    function getImpl(keys, cb) {
                        var res = {};
                        try {
                            if (keys === null || keys === undefined) {
                                Object.keys(__areaStore).forEach(function(k) { res[k] = __areaStore[k]; });
                            } else if (typeof keys === 'string') {
                                if (Object.prototype.hasOwnProperty.call(__areaStore, keys)) res[keys] = __areaStore[keys];
                            } else if (Array.isArray(keys)) {
                                keys.forEach(function(k) {
                                    if (Object.prototype.hasOwnProperty.call(__areaStore, k)) res[k] = __areaStore[k];
                                });
                            } else if (typeof keys === 'object') {
                                Object.keys(keys).forEach(function(k) {
                                    res[k] = Object.prototype.hasOwnProperty.call(__areaStore, k) ? __areaStore[k] : keys[k];
                                });
                            }
                        } catch (e) {}
                        if (typeof cb === 'function') { try { cb(res); } catch (e) {} return; }
                        return Promise.resolve(res);
                    }
                    function setImpl(items, cb) {
                        var changes = {};
                        try {
                            if (items && typeof items === 'object') {
                                Object.keys(items).forEach(function(k) {
                                    var oldVal = __areaStore[k];
                                    __areaStore[k] = items[k];
                                    changes[k] = { oldValue: oldVal, newValue: items[k] };
                                });
                            }
                        } catch (e) {}
                        __changeListeners.forEach(function(fn) { try { fn(changes, 'local'); } catch (e) {} });
                        if (typeof cb === 'function') { try { cb(); } catch (e) {} return; }
                        return Promise.resolve();
                    }
                    function removeImpl(keys, cb) {
                        var list = Array.isArray(keys) ? keys : [keys];
                        list.forEach(function(k) { delete __areaStore[String(k)]; });
                        if (typeof cb === 'function') { try { cb(); } catch (e) {} return; }
                        return Promise.resolve();
                    }
                    function clearImpl(cb) {
                        Object.keys(__areaStore).forEach(function(k) { delete __areaStore[k]; });
                        if (typeof cb === 'function') { try { cb(); } catch (e) {} return; }
                        return Promise.resolve();
                    }
                    return {
                        get: getImpl,
                        set: setImpl,
                        remove: removeImpl,
                        clear: clearImpl,
                        onChanged: {
                            addListener: function(fn) { if (typeof fn === 'function') __changeListeners.push(fn); },
                            removeListener: function(fn) { __changeListeners = __changeListeners.filter(function(x) { return x !== fn; }); }
                        }
                    };
                }
                var __localArea = createStorageArea();
                var __syncArea = createStorageArea();
                return {
                    runtime: {
                        id: __extId,
                        lastError: null,
                        getManifest: function() { return __manifest; },
                        getURL: function(path) {
                            var clean = String(path || '').replace(/^\/+/, '');
                            return 'chrome-extension://' + __extId + '/' + clean;
                        },
                        sendMessage: function(message, cb) {
                            var handled = false;
                            var respValue;
                            __msgListeners.forEach(function(fn) {
                                try {
                                    fn(message, { id: __extId, url: window.location ? window.location.href : '' }, function(r) {
                                        handled = true;
                                        respValue = r;
                                        if (typeof cb === 'function') { try { cb(r); } catch (e) {} }
                                    });
                                } catch (e) {}
                            });
                            if (typeof cb === 'function') {
                                if (!handled) { try { cb(undefined); } catch (e) {} }
                                return;
                            }
                            return Promise.resolve(respValue);
                        },
                        onMessage: {
                            addListener: function(fn) { if (typeof fn === 'function') __msgListeners.push(fn); },
                            removeListener: function(fn) { __msgListeners = __msgListeners.filter(function(x) { return x !== fn; }); }
                        }
                    },
                    storage: {
                        local: __localArea,
                        sync: __syncArea,
                        session: __localArea,
                        onChanged: __localArea.onChanged
                    },
                    i18n: {
                        getMessage: function(key, subs) {
                            var lk = String(key || '').toLowerCase();
                            var msg = Object.prototype.hasOwnProperty.call(__messages, lk) ? __messages[lk] : '';
                            if (msg && subs !== undefined && subs !== null) {
                                var arr = Array.isArray(subs) ? subs : [subs];
                                arr.forEach(function(s, idx) {
                                    msg = msg.replace('$' + (idx + 1), String(s));
                                });
                            }
                            return msg;
                        },
                        getUILanguage: function() {
                            return (navigator && navigator.language) ? navigator.language : 'en';
                        }
                    },
                    tabs: {
                        query: function(_q, cb) {
                            var tabs = [{
                                id: 1,
                                active: true,
                                currentWindow: true,
                                url: (window.location && window.location.href) ? window.location.href : '',
                                title: (document && document.title) ? document.title : ''
                            }];
                            if (typeof cb === 'function') { try { cb(tabs); } catch (e) {} return; }
                            return Promise.resolve(tabs);
                        }
                    }
                };
            })();
            var browser = chrome;
        """.trimIndent()
    }
}
