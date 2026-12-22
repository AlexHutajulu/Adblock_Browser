package com.example.manager

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

enum class ExtensionRunAt {
    DOCUMENT_START,
    DOCUMENT_END,
    MANUAL_ONLY
}

enum class ExtensionSourceType {
    BUILT_IN,
    EXTERNAL_FILE,
    EXTERNAL_URL,
    CUSTOM_CODE
}

data class BrowserExtension(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val version: String = "1.0.0",
    val description: String = "",
    val author: String = "User",
    val iconName: String = "Extension",
    val jsCode: String = "",
    val cssCode: String = "",
    val matches: List<String> = listOf("*"), // "*" for all sites, or domain list e.g. ["youtube.com", "google.com"]
    val runAt: ExtensionRunAt = ExtensionRunAt.DOCUMENT_END,
    val isEnabled: Boolean = false,
    val isPinnedToToolbar: Boolean = false,
    val allowInPrivate: Boolean = false,
    val sourceType: ExtensionSourceType = ExtensionSourceType.CUSTOM_CODE,
    val sourceUrl: String = "",
    val chromeStoreId: String = "",
    val manifestVersion: Int = 0,
    val excludeMatches: List<String> = emptyList(),
    val permissions: List<String> = emptyList(),
    val popupHtml: String = "",
    val iconDataUri: String = "",
    val defaultTitle: String = "",
    val newTabHtml: String = "",
    val themeNtpBgColor: String = "",
    val themeNtpTextColor: String = "",
    val themeToolbarColor: String = "",
    val themeAccentColor: String = "",
    val themeBgImageDataUri: String = "",
    val backgroundJs: String = "",
    val hasProxyPermission: Boolean = false,
    val isSignatureVerified: Boolean = false
) {
    val hasTheme: Boolean
        get() = themeNtpBgColor.isNotBlank() || themeBgImageDataUri.isNotBlank() || themeToolbarColor.isNotBlank()

    val hasNewTabOverride: Boolean
        get() = newTabHtml.isNotBlank()

    val hasPopupUi: Boolean
        get() = popupHtml.isNotBlank() || hasProxyPermission
}

object BrowserExtensionManager {
    private const val TAG = "BrowserExtensionMgr"
    private const val PREFS_NAME = "chrome_extensions_prefs_v1"
    private const val KEY_EXTENSIONS_JSON = "installed_extensions_json_v1"
    private const val KEY_EXTENSIONS_PQ_SIG = "installed_extensions_pq_sig_v1"
    private const val PQ_SIG_DOMAIN = "alex-extensions-store-v1"
    private const val KEY_SEEDED_DEFAULTS = "seeded_default_extensions_v1"
    private const val KEY_DEFAULT_OFF_V2 = "builtin_extensions_default_off_v2"

    val BUILT_IN_EXTENSIONS: List<BrowserExtension> = listOf(
        BrowserExtension(
            id = "ext_dark_reader_pro",
            name = "Dark Reader Pro",
            version = "2.4.0",
            description = "Mode gelap pintar untuk seluruh situs web tanpa merusak warna gambar, video, atau elemen kanvas.",
            author = "Chrome Web Store",
            iconName = "DarkMode",
            runAt = ExtensionRunAt.DOCUMENT_END,
            isEnabled = false,
            isPinnedToToolbar = true,
            sourceType = ExtensionSourceType.BUILT_IN,
            cssCode = """
                html {
                    background-color: #121212 !important;
                    filter: invert(0.92) hue-rotate(180deg) !important;
                }
                img, video, picture, canvas, iframe, svg, [style*="background-image"] {
                    filter: invert(1) hue-rotate(180deg) !important;
                }
            """.trimIndent(),
            jsCode = """
                (function() {
                    var st = document.getElementById('__ext_css_ext_dark_reader_pro');
                    if (st && window.__extManualTrigger) {
                        st.remove();
                        return 'Dark Reader Pro: Nonaktif di halaman ini';
                    }
                    return 'Dark Reader Pro: Aktif';
                })();
            """.trimIndent()
        ),
        BrowserExtension(
            id = "ext_sponsor_skip",
            name = "SponsorBlock & Auto-Skip Video",
            version = "3.1.2",
            description = "Otomatis melewati iklan video, menekan tombol Skip Ad, dan mempercepat segmen iklan di YouTube & situs streaming.",
            author = "SponsorBlock Community",
            iconName = "FastForward",
            matches = listOf("youtube.com", "youtu.be", "*"),
            runAt = ExtensionRunAt.DOCUMENT_END,
            isEnabled = false,
            isPinnedToToolbar = true,
            sourceType = ExtensionSourceType.BUILT_IN,
            jsCode = """
                (function() {
                    if (window.__extSponsorSkipActive) return 'SponsorBlock sudah berjalan aktif';
                    window.__extSponsorSkipActive = true;
                    var pendingTimer = null;
                    function checkSkip() {
                        pendingTimer = null;
                        if (document.hidden) return;
                        try {
                            var skipSelectors = [
                                '.ytp-ad-skip-button', '.ytp-ad-skip-button-modern',
                                '.ytp-skip-ad-button', '.videoAdUiSkipButton',
                                'button[class*="skip-ad" i]', 'div[class*="skip-button" i]'
                            ];
                            for (var i = 0; i < skipSelectors.length; i++) {
                                var btn = document.querySelector(skipSelectors[i]);
                                if (btn) { btn.click(); }
                            }
                            var closeOverlay = document.querySelector('.ytp-ad-overlay-close-button');
                            if (closeOverlay) closeOverlay.click();
                            var adShowing = document.querySelector('.ad-showing, .ytp-ad-player-overlay');
                            var vid = document.querySelector('video');
                            if (adShowing && vid && isFinite(vid.duration) && vid.duration > 0) {
                                vid.muted = true;
                                vid.currentTime = Math.max(vid.duration - 0.1, 0);
                            }
                        } catch (e) {}
                    }
                    function scheduleCheck(muts) {
                        if (pendingTimer || document.hidden || window.__alexAppInBackground === true) return;
                        if (Array.isArray(muts)) {
                            var hasEl = false;
                            for (var m = 0; m < muts.length && !hasEl; m++) {
                                var an = muts[m].addedNodes;
                                for (var j = 0; j < an.length; j++) {
                                    if (an[j].nodeType === 1) { hasEl = true; break; }
                                }
                            }
                            if (!hasEl) return;
                        }
                        pendingTimer = setTimeout(checkSkip, 1000);
                    }
                    if (typeof MutationObserver === 'function' && document.documentElement) {
                        new MutationObserver(scheduleCheck).observe(document.documentElement, { childList: true, subtree: true });
                    }
                    document.addEventListener('play', scheduleCheck, true);
                    document.addEventListener('playing', scheduleCheck, true);
                    checkSkip();
                    return 'SponsorBlock & Auto-Skip: Aktif';
                })();
            """.trimIndent()
        ),
        BrowserExtension(
            id = "ext_unblock_copy",
            name = "Allow Copy & Right-Click Unlocker",
            version = "1.8.0",
            description = "Membuka kunci seleksi teks, salin (copy-paste), dan menu klik kanan pada situs artikel atau tugas yang membatasinya.",
            author = "Web Freedom Tools",
            iconName = "LockOpen",
            runAt = ExtensionRunAt.DOCUMENT_END,
            isEnabled = false,
            isPinnedToToolbar = false,
            sourceType = ExtensionSourceType.BUILT_IN,
            cssCode = """
                *, *::before, *::after {
                    -webkit-user-select: text !important;
                    user-select: text !important;
                }
            """.trimIndent(),
            jsCode = """
                (function() {
                    ['copy', 'cut', 'paste', 'contextmenu', 'selectstart', 'dragstart'].forEach(function(ev) {
                        window.addEventListener(ev, function(e) { e.stopPropagation(); }, true);
                        document.addEventListener(ev, function(e) { e.stopPropagation(); }, true);
                    });
                    if (document.body) {
                        document.body.oncopy = null;
                        document.body.oncontextmenu = null;
                        document.body.onselectstart = null;
                    }
                    return 'Allow Copy & Right-Click: Aktif';
                })();
            """.trimIndent()
        ),
        BrowserExtension(
            id = "ext_video_controller",
            name = "Video Speed & PIP Controller",
            version = "2.1.0",
            description = "Menambahkan panel mengambang mini pada video HTML5 untuk mengatur kecepatan (0.5x - 3x) dan lompat 10 detik.",
            author = "Media Tools",
            iconName = "Speed",
            runAt = ExtensionRunAt.MANUAL_ONLY,
            isEnabled = false,
            isPinnedToToolbar = true,
            sourceType = ExtensionSourceType.BUILT_IN,
            jsCode = """
                (function() {
                    var existing = document.getElementById('__ext_vid_ctrl_panel');
                    if (existing) { existing.remove(); return 'Panel Video Controller ditutup'; }
                    var v = document.querySelector('video');
                    if (!v) return 'Tidak ada video HTML5 di halaman ini';
                    var bar = document.createElement('div');
                    bar.id = '__ext_vid_ctrl_panel';
                    bar.style.cssText = 'position:fixed;bottom:76px;right:14px;z-index:2147483647;background:rgba(20,22,26,0.92);color:#fff;padding:6px 10px;border-radius:999px;display:flex;align-items:center;gap:8px;font-family:sans-serif;font-size:12px;box-shadow:0 4px 16px rgba(0,0,0,0.45);border:1px solid rgba(255,255,255,0.18);';
                    function mkBtn(txt, fn) {
                        var b = document.createElement('button');
                        b.textContent = txt;
                        b.style.cssText = 'background:#2b2f36;color:#8ab4f8;border:none;border-radius:99px;padding:4px 9px;font-size:12px;font-weight:bold;cursor:pointer;';
                        b.onclick = fn;
                        return b;
                    }
                    var lbl = document.createElement('span');
                    lbl.textContent = (v.playbackRate || 1).toFixed(2) + 'x';
                    lbl.style.cssText = 'font-weight:bold;min-width:36px;text-align:center;color:#fff;';
                    bar.appendChild(mkBtn('-0.25x', function() { v.playbackRate = Math.max(0.25, (v.playbackRate || 1) - 0.25); lbl.textContent = v.playbackRate.toFixed(2) + 'x'; }));
                    bar.appendChild(lbl);
                    bar.appendChild(mkBtn('+0.25x', function() { v.playbackRate = Math.min(4.0, (v.playbackRate || 1) + 0.25); lbl.textContent = v.playbackRate.toFixed(2) + 'x'; }));
                    bar.appendChild(mkBtn('2x', function() { v.playbackRate = v.playbackRate === 2 ? 1 : 2; lbl.textContent = v.playbackRate.toFixed(2) + 'x'; }));
                    bar.appendChild(mkBtn('✕', function() { bar.remove(); }));
                    document.body.appendChild(bar);
                    return 'Panel Video Speed ditampilkan';
                })();
            """.trimIndent()
        ),
        BrowserExtension(
            id = "ext_cookie_autodismiss",
            name = "I Don't Care About Cookies",
            version = "1.5.4",
            description = "Menyembunyikan spanduk persetujuan cookie (GDPR/CCPA) dan pop-up langganan newsletter yang menutupi layar.",
            author = "Privacy Community",
            iconName = "Cookie",
            runAt = ExtensionRunAt.DOCUMENT_END,
            isEnabled = false,
            isPinnedToToolbar = false,
            sourceType = ExtensionSourceType.BUILT_IN,
            cssCode = """
                #onetrust-consent-sdk, .onetrust-pc-dark-filter,
                #CybotCookiebotDialog, #cookie-law-info-bar,
                div[id*="cookie-banner" i], div[class*="cookie-banner" i],
                div[id*="cookie-consent" i], div[class*="cookie-consent" i],
                div[class*="gdpr-banner" i] {
                    display: none !important;
                }
            """.trimIndent(),
            jsCode = """
                (function() {
                    if (document.body) {
                        document.body.style.setProperty('overflow', 'auto', 'important');
                    }
                    return 'Cookie Banner Blocker: Aktif';
                })();
            """.trimIndent()
        ),
        BrowserExtension(
            id = "ext_volume_booster",
            name = "Volume Booster 200% (Audio Gain)",
            version = "1.3.0",
            description = "Meningkatkan volume suara video dan audio hingga 200% menggunakan Web Audio API GainNode.",
            author = "Audio Labs",
            iconName = "VolumeUp",
            runAt = ExtensionRunAt.MANUAL_ONLY,
            isEnabled = false,
            isPinnedToToolbar = true,
            sourceType = ExtensionSourceType.BUILT_IN,
            jsCode = """
                (function() {
                    var media = document.querySelectorAll('video, audio');
                    if (!media.length) return 'Tidak ada video/audio di halaman ini';
                    window.__extAudioBoostLevel = window.__extAudioBoostLevel === 2.0 ? 1.0 : 2.0;
                    var gainVal = window.__extAudioBoostLevel;
                    media.forEach(function(el) {
                        try {
                            if (!el.__extGainNode) {
                                var AudioCtx = window.AudioContext || window.webkitAudioContext;
                                var ctx = new AudioCtx();
                                var src = ctx.createMediaElementSource(el);
                                var gain = ctx.createGain();
                                src.connect(gain);
                                gain.connect(ctx.destination);
                                el.__extGainNode = gain;
                            }
                            el.__extGainNode.gain.value = gainVal;
                        } catch (e) {}
                    });
                    return 'Volume Booster: ' + Math.round(gainVal * 100) + '%';
                })();
            """.trimIndent()
        ),
        BrowserExtension(
            id = "ext_media_downloader",
            name = "Image & Media Extractor",
            version = "1.9.1",
            description = "Menampilkan galeri seluruh gambar beresolusi tinggi dan tautan media di halaman saat ini untuk diunduh cepat.",
            author = "Media Tools",
            iconName = "Collections",
            runAt = ExtensionRunAt.MANUAL_ONLY,
            isEnabled = false,
            isPinnedToToolbar = false,
            sourceType = ExtensionSourceType.BUILT_IN,
            jsCode = """
                (function() {
                    var old = document.getElementById('__ext_img_extractor_modal');
                    if (old) { old.remove(); return 'Galeri Media ditutup'; }
                    var urls = [];
                    document.querySelectorAll('img').forEach(function(img) {
                        var s = img.currentSrc || img.src;
                        if (s && s.startsWith('http') && (img.naturalWidth > 64 || img.width > 64) && urls.indexOf(s) === -1) {
                            urls.push(s);
                        }
                    });
                    if (!urls.length) return 'Tidak ditemukan gambar utama di halaman ini';
                    var wrap = document.createElement('div');
                    wrap.id = '__ext_img_extractor_modal';
                    wrap.style.cssText = 'position:fixed;inset:0;z-index:2147483647;background:rgba(15,17,21,0.96);color:#fff;overflow-y:auto;padding:18px;font-family:sans-serif;';
                    var top = document.createElement('div');
                    top.style.cssText = 'display:flex;justify-content:space-between;align-items:center;margin-bottom:14px;';
                    var titleEl = document.createElement('b');
                    titleEl.style.fontSize = '16px';
                    titleEl.textContent = 'Ekstraktor Gambar (' + urls.length + ')';
                    top.appendChild(titleEl);
                    var cls = document.createElement('button');
                    cls.textContent = 'Tutup ✕';
                    cls.style.cssText = 'padding:7px 14px;background:#8ab4f8;color:#111;border:none;border-radius:99px;font-weight:bold;';
                    cls.onclick = function() { wrap.remove(); };
                    top.appendChild(cls);
                    wrap.appendChild(top);
                    var grid = document.createElement('div');
                    grid.style.cssText = 'display:grid;grid-template-columns:repeat(auto-fill,minmax(130px,1fr));gap:10px;';
                    urls.forEach(function(u) {
                        var card = document.createElement('a');
                        card.href = u;
                        card.target = '_blank';
                        card.rel = 'noopener noreferrer';
                        card.style.cssText = 'display:block;background:#20232a;padding:6px;border-radius:10px;text-align:center;color:#8ab4f8;text-decoration:none;font-size:11px;';
                        var imgEl = document.createElement('img');
                        imgEl.src = u;
                        imgEl.style.cssText = 'width:100%;height:100px;object-fit:contain;border-radius:6px;margin-bottom:4px;display:block;';
                        card.appendChild(imgEl);
                        card.appendChild(document.createTextNode('Buka Ukuran Penuh'));
                        grid.appendChild(card);
                    });
                    wrap.appendChild(grid);
                    document.body.appendChild(wrap);
                    return 'Ditemukan ' + urls.length + ' gambar';
                })();
            """.trimIndent()
        ),
        BrowserExtension(
            id = "ext_clean_reader",
            name = "Clean Reader View",
            version = "1.4.0",
            description = "Mengubah artikel berita yang penuh sidebar menjadi tampilan bacaan bersih yang nyaman di mata.",
            author = "Reader Labs",
            iconName = "MenuBook",
            runAt = ExtensionRunAt.MANUAL_ONLY,
            isEnabled = false,
            isPinnedToToolbar = false,
            sourceType = ExtensionSourceType.BUILT_IN,
            jsCode = """
                (function() {
                    var ex = document.getElementById('__ext_clean_reader_overlay');
                    if (ex) { ex.remove(); return 'Keluar dari Clean Reader View'; }
                    var target = document.querySelector('article, main, [role="main"]') || document.body;
                    var modal = document.createElement('div');
                    modal.id = '__ext_clean_reader_overlay';
                    modal.style.cssText = 'position:fixed;inset:0;z-index:2147483647;background:#181a1f;color:#e8eaed;overflow-y:auto;padding:24px 18px 80px;font-family:Georgia,serif;line-height:1.75;font-size:18px;';
                    var inner = document.createElement('div');
                    inner.style.cssText = 'max-width:680px;margin:0 auto;';
                    var closeBtn = document.createElement('button');
                    closeBtn.textContent = '✕ Tutup Mode Baca';
                    closeBtn.style.cssText = 'position:fixed;top:14px;right:14px;padding:8px 14px;background:#8ab4f8;color:#111;border:none;border-radius:99px;font-family:sans-serif;font-weight:bold;font-size:13px;';
                    closeBtn.onclick = function() { modal.remove(); };
                    var heading = document.createElement('h1');
                    heading.style.cssText = 'font-family:sans-serif;font-size:24px;line-height:1.35;margin-bottom:16px;';
                    heading.textContent = document.title || '';
                    var contentBox = document.createElement('div');
                    var parser = new DOMParser();
                    var parsedDoc = parser.parseFromString(target.innerHTML || '', 'text/html');
                    parsedDoc.querySelectorAll('script,iframe,object,embed,nav,aside,footer,form,style,link,meta,base').forEach(function(n) { n.remove(); });
                    parsedDoc.querySelectorAll('*').forEach(function(el) {
                        Array.from(el.attributes).forEach(function(attr) {
                            var name = attr.name.toLowerCase();
                            var val = (attr.value || '').trim().toLowerCase();
                            if (name.indexOf('on') === 0 ||
                                ((name === 'href' || name === 'src' || name === 'xlink:href' || name === 'action' || name === 'formaction') &&
                                 (val.indexOf('javascript:') === 0 || val.indexOf('vbscript:') === 0 || val.indexOf('data:text/html') === 0))) {
                                el.removeAttribute(attr.name);
                            }
                        });
                    });
                    while (parsedDoc.body.firstChild) {
                        contentBox.appendChild(document.adoptNode(parsedDoc.body.firstChild));
                    }
                    inner.appendChild(heading);
                    inner.appendChild(contentBox);
                    modal.appendChild(closeBtn);
                    modal.appendChild(inner);
                    document.body.appendChild(modal);
                    return 'Clean Reader View Aktif';
                })();
            """.trimIndent()
        )
    )

    private const val KEY_LEGACY_MIGRATED_V2 = "__ext_legacy_migrated_v2__"

    @Volatile
    var isStoreTampered: Boolean = false
        private set

    private val quarantinedExtensionIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun isExtensionQuarantined(extensionId: String): Boolean =
        quarantinedExtensionIds.contains(extensionId)

    private fun getSecurePrefs(context: Context): android.content.SharedPreferences {
        val encPrefs = EncryptedPreferencesManager.getPreferences(context)
        if (!encPrefs.getBoolean(KEY_LEGACY_MIGRATED_V2, false)) {
            val legacy = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (legacy.contains(KEY_EXTENSIONS_JSON) && !encPrefs.contains(KEY_EXTENSIONS_JSON)) {
                try {
                    val legacyRaw = legacy.getString(KEY_EXTENSIONS_JSON, null)
                    val legacySeeded = legacy.getBoolean(KEY_SEEDED_DEFAULTS, false)
                    val editor = encPrefs.edit()
                    if (!legacyRaw.isNullOrBlank()) {
                        editor.putString(KEY_EXTENSIONS_JSON, legacyRaw)
                    }
                    editor.putBoolean(KEY_SEEDED_DEFAULTS, legacySeeded)
                    editor.putBoolean(KEY_LEGACY_MIGRATED_V2, true).commit()
                    legacy.edit().clear().apply()
                } catch (_: Exception) {}
            } else {
                encPrefs.edit().putBoolean(KEY_LEGACY_MIGRATED_V2, true).apply()
            }
        }
        return encPrefs
    }

    fun loadExtensions(context: Context): List<BrowserExtension> {
        val prefs = getSecurePrefs(context)
        val seeded = prefs.getBoolean(KEY_SEEDED_DEFAULTS, false)
        val raw = prefs.getString(KEY_EXTENSIONS_JSON, null)
        if (!seeded || raw.isNullOrBlank()) {
            saveExtensions(context, BUILT_IN_EXTENSIONS)
            prefs.edit().putBoolean(KEY_SEEDED_DEFAULTS, true).apply()
            return BUILT_IN_EXTENSIONS
        }
        val builtInById = BUILT_IN_EXTENSIONS.associateBy { it.id }
        val storedSig = prefs.getString(KEY_EXTENSIONS_PQ_SIG, null)?.trim().orEmpty()
        val enforcePqSigning = SettingsManager(context).pqScriptSigningEnforced
        var signatureTampered = false
        if (storedSig.isNotEmpty()) {
            val valid = com.example.crypto.QuantumKeyVault.verifyPayload(
                context = context,
                payload = raw.toByteArray(Charsets.UTF_8),
                signatureBase64 = storedSig,
                domain = PQ_SIG_DOMAIN
            )
            if (!valid && enforcePqSigning) {
                signatureTampered = true
                SecurityLogger.logTamperDetected(
                    TAG,
                    "Extension store ML-DSA-87+Ed25519 signature verification failed; quarantining third-party extensions"
                )
            }
        } else if (enforcePqSigning) {
            // Fail closed: missing/stripped detached PQ signature must NEVER auto-sign untrusted JSON.
            signatureTampered = true
            SecurityLogger.logTamperDetected(
                TAG,
                "Extension store missing ML-DSA-87+Ed25519 signature; quarantining third-party extensions"
            )
        }

        isStoreTampered = signatureTampered
        quarantinedExtensionIds.clear()

        var parsed = parseExtensionsJson(raw)
            .filter { it.id != "ext_fullscreen_kiwi_pro" && !it.name.equals("Full Screen Immersive Tool", ignoreCase = true) }
            .map { ext ->
                val latestBuiltIn = builtInById[ext.id]
                if (latestBuiltIn != null) {
                    // Always enforce authentic built-in code/sourceType by ID so external imports cannot hijack built-in slots.
                    ext.copy(
                        jsCode = latestBuiltIn.jsCode,
                        cssCode = latestBuiltIn.cssCode,
                        version = latestBuiltIn.version,
                        sourceType = ExtensionSourceType.BUILT_IN,
                        isEnabled = if (signatureTampered) false else ext.isEnabled,
                        allowInPrivate = if (signatureTampered) false else ext.allowInPrivate
                    )
                } else if (signatureTampered) {
                    quarantinedExtensionIds.add(ext.id)
                    ext.copy(isEnabled = false, allowInPrivate = false)
                } else {
                    ext
                }
            }
        // Migrasi sekali: bawaan yang tersimpan aktif dimatikan. Setelah ini, status hanya berubah saat user mengaktifkannya.
        if (!prefs.getBoolean(KEY_DEFAULT_OFF_V2, false)) {
            parsed = parsed.map { if (it.sourceType == ExtensionSourceType.BUILT_IN) it.copy(isEnabled = false) else it }
            if (!signatureTampered) {
                saveExtensions(context, parsed)
                prefs.edit().putBoolean(KEY_DEFAULT_OFF_V2, true).apply()
            }
        }
        if (parsed.isEmpty()) return BUILT_IN_EXTENSIONS

        // Ensure any new built-in extensions are present
        val existingIds = parsed.map { it.id }.toSet()
        val missingBuiltIns = BUILT_IN_EXTENSIONS.filter { it.id !in existingIds }
        return if (missingBuiltIns.isNotEmpty()) {
            val merged = parsed + missingBuiltIns
            // Never bless/re-sign tampered extension stores during built-in reconciliation.
            if (!signatureTampered) {
                saveExtensions(context, merged)
            }
            merged
        } else {
            parsed
        }
    }

    private fun isRobolectric(): Boolean =
        android.os.Build.FINGERPRINT?.lowercase()?.contains("robolectric") == true

    fun saveExtensions(context: Context, extensions: List<BrowserExtension>): Boolean {
        val prefs = getSecurePrefs(context)
        val json = serializeExtensionsJson(extensions)
        val enforcePqSigning = SettingsManager(context).pqScriptSigningEnforced
        val requirePersistent = !isRobolectric()
        val pqSig = try {
            com.example.crypto.QuantumKeyVault.signPayload(
                context = context,
                payload = json.toByteArray(Charsets.UTF_8),
                domain = PQ_SIG_DOMAIN,
                requirePersistent = requirePersistent
            )
        } catch (t: Throwable) {
            SecurityLogger.logEncryptionFailed(
                TAG,
                "Failed to sign extension store with ML-DSA-87+Ed25519; aborting save to prevent partial write",
                if (t is Exception) t else Exception(t)
            )
            null
        }
        if (pqSig.isNullOrBlank() && enforcePqSigning) {
            // Never overwrite KEY_EXTENSIONS_JSON without a matching fresh PQ signature.
            return false
        }
        val editor = prefs.edit()
            .putString(KEY_EXTENSIONS_JSON, json)
            .putBoolean(KEY_SEEDED_DEFAULTS, true)
        if (!pqSig.isNullOrBlank()) {
            editor.putString(KEY_EXTENSIONS_PQ_SIG, pqSig)
        }
        val committed = editor.commit()
        if (committed && !pqSig.isNullOrBlank()) {
            isStoreTampered = false
            quarantinedExtensionIds.clear()
        }
        return committed
    }

    internal fun prepareRotatedSignature(
        prefs: android.content.SharedPreferences,
        oldSigPublicKey: com.example.crypto.PostQuantumCryptoEngine.HybridSigningPublicKey,
        newSigPrivateKey: com.example.crypto.PostQuantumCryptoEngine.HybridSigningPrivateKey
    ): Pair<String, String>? {
        val raw = prefs.getString(KEY_EXTENSIONS_JSON, null) ?: return null
        val oldSigB64 = prefs.getString(KEY_EXTENSIONS_PQ_SIG, null)?.trim().orEmpty()
        if (raw.isBlank() || oldSigB64.isEmpty()) return null
        val payload = raw.toByteArray(Charsets.UTF_8)
        val domainBytes = PQ_SIG_DOMAIN.toByteArray(Charsets.UTF_8)
        val verified = try {
            val oldSig = com.example.crypto.PostQuantumCryptoEngine.HybridSignature.decode(
                Base64.decode(oldSigB64, Base64.NO_WRAP)
            )
            com.example.crypto.PostQuantumCryptoEngine.hybridVerify(
                publicKey = oldSigPublicKey,
                message = payload,
                signature = oldSig,
                domainContext = domainBytes
            )
        } catch (_: Throwable) {
            false
        }
        if (!verified) return null
        val newSig = com.example.crypto.PostQuantumCryptoEngine.hybridSign(
            privateKey = newSigPrivateKey,
            message = payload,
            domainContext = domainBytes
        )
        return KEY_EXTENSIONS_PQ_SIG to Base64.encodeToString(newSig.encode(), Base64.NO_WRAP)
    }

    internal fun resignPersistedExtensions(context: Context) {
        val prefs = getSecurePrefs(context)
        val raw = prefs.getString(KEY_EXTENSIONS_JSON, null) ?: return
        if (raw.isBlank()) return
        val newSig = com.example.crypto.QuantumKeyVault.signPayload(
            context = context,
            payload = raw.toByteArray(Charsets.UTF_8),
            domain = PQ_SIG_DOMAIN
        )
        prefs.edit().putString(KEY_EXTENSIONS_PQ_SIG, newSig).apply()
    }

    fun serializeExtensionsJson(extensions: List<BrowserExtension>): String {
        val arr = JSONArray()
        extensions.forEach { ext ->
            val obj = JSONObject().apply {
                put("id", ext.id)
                put("name", ext.name)
                put("version", ext.version)
                put("description", ext.description)
                put("author", ext.author)
                put("iconName", ext.iconName)
                put("jsCode", ext.jsCode)
                put("cssCode", ext.cssCode)
                put("matches", JSONArray(ext.matches))
                put("runAt", ext.runAt.name)
                put("isEnabled", ext.isEnabled)
                put("isPinnedToToolbar", ext.isPinnedToToolbar)
                put("allowInPrivate", ext.allowInPrivate)
                put("sourceType", ext.sourceType.name)
                put("sourceUrl", ext.sourceUrl)
                if (ext.chromeStoreId.isNotBlank()) put("chromeStoreId", ext.chromeStoreId)
                if (ext.manifestVersion > 0) put("manifestVersion", ext.manifestVersion)
                if (ext.excludeMatches.isNotEmpty()) put("excludeMatches", JSONArray(ext.excludeMatches))
                if (ext.permissions.isNotEmpty()) put("permissions", JSONArray(ext.permissions))
                if (ext.popupHtml.isNotBlank()) put("popupHtml", ext.popupHtml)
                if (ext.iconDataUri.isNotBlank()) put("iconDataUri", ext.iconDataUri)
                if (ext.defaultTitle.isNotBlank()) put("defaultTitle", ext.defaultTitle)
                if (ext.newTabHtml.isNotBlank()) put("newTabHtml", ext.newTabHtml)
                if (ext.themeNtpBgColor.isNotBlank()) put("themeNtpBgColor", ext.themeNtpBgColor)
                if (ext.themeNtpTextColor.isNotBlank()) put("themeNtpTextColor", ext.themeNtpTextColor)
                if (ext.themeToolbarColor.isNotBlank()) put("themeToolbarColor", ext.themeToolbarColor)
                if (ext.themeAccentColor.isNotBlank()) put("themeAccentColor", ext.themeAccentColor)
                if (ext.themeBgImageDataUri.isNotBlank()) put("themeBgImageDataUri", ext.themeBgImageDataUri)
                if (ext.backgroundJs.isNotBlank()) put("backgroundJs", ext.backgroundJs)
                if (ext.hasProxyPermission) put("hasProxyPermission", true)
                if (ext.isSignatureVerified) put("isSignatureVerified", true)
            }
            arr.put(obj)
        }
        return arr.toString(2)
    }

    fun parseExtensionsJson(jsonStr: String): List<BrowserExtension> {
        return try {
            val trimmed = jsonStr.trim()
            val arr = if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                val root = JSONObject(trimmed)
                when {
                    root.has("extensions") -> root.getJSONArray("extensions")
                    root.has("manifest_version") || root.has("content_scripts") || root.has("theme") || root.has("chrome_url_overrides") -> {
                        // Single Chrome WebExtension manifest.json!
                        return listOfNotNull(parseWebExtensionManifestJson(trimmed))
                    }
                    root.has("name") && (root.has("jsCode") || root.has("cssCode") || root.has("code") || root.has("popupHtml") || root.has("newTabHtml") || root.has("themeNtpBgColor")) -> {
                        JSONArray().put(root)
                    }
                    else -> JSONArray()
                }
            }
            val result = mutableListOf<BrowserExtension>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                val jsCode = obj.optString("jsCode", obj.optString("code", "")).trim()
                val cssCode = obj.optString("cssCode", "").trim()
                val popupHtml = obj.optString("popupHtml", "")
                val newTabHtml = obj.optString("newTabHtml", "")
                val themeNtpBgColor = obj.optString("themeNtpBgColor", "")
                val themeNtpTextColor = obj.optString("themeNtpTextColor", "")
                val themeToolbarColor = obj.optString("themeToolbarColor", "")
                val themeAccentColor = obj.optString("themeAccentColor", "")
                val themeBgImageDataUri = obj.optString("themeBgImageDataUri", "")
                val backgroundJs = obj.optString("backgroundJs", "")
                val hasProxyPermission = obj.optBoolean("hasProxyPermission", false)
                val hasAnyCapability = jsCode.isNotEmpty() || cssCode.isNotEmpty() ||
                    popupHtml.isNotEmpty() || newTabHtml.isNotEmpty() ||
                    themeNtpBgColor.isNotEmpty() || themeToolbarColor.isNotEmpty() ||
                    themeBgImageDataUri.isNotEmpty() || backgroundJs.isNotEmpty() ||
                    hasProxyPermission
                if (name.isEmpty() || !hasAnyCapability) continue

                val matchesArr = obj.optJSONArray("matches")
                val matchesList = mutableListOf<String>()
                if (matchesArr != null) {
                    for (j in 0 until matchesArr.length()) {
                        val m = matchesArr.optString(j, "").trim()
                        if (m.isNotEmpty()) matchesList.add(m)
                    }
                }
                if (matchesList.isEmpty()) matchesList.add("*")

                val runAtStr = obj.optString("runAt", ExtensionRunAt.DOCUMENT_END.name)
                val runAt = try {
                    ExtensionRunAt.valueOf(runAtStr)
                } catch (_: Exception) {
                    ExtensionRunAt.DOCUMENT_END
                }

                val srcStr = obj.optString("sourceType", ExtensionSourceType.CUSTOM_CODE.name)
                val sourceType = try {
                    ExtensionSourceType.valueOf(srcStr)
                } catch (_: Exception) {
                    ExtensionSourceType.CUSTOM_CODE
                }

                val normalizedMatches = matchesList
                    .map { normalizeMatchPattern(it) }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .ifEmpty { listOf("*") }

                val isExternalSource = sourceType == ExtensionSourceType.EXTERNAL_FILE ||
                    sourceType == ExtensionSourceType.EXTERNAL_URL
                val defaultEnabled = false

                val excludeArr = obj.optJSONArray("excludeMatches")
                val excludeList = mutableListOf<String>()
                if (excludeArr != null) {
                    for (j in 0 until excludeArr.length()) {
                        val ex = normalizeMatchPattern(excludeArr.optString(j, ""))
                        if (ex.isNotBlank() && ex !in excludeList) excludeList.add(ex)
                    }
                }
                val permArr = obj.optJSONArray("permissions")
                val permList = mutableListOf<String>()
                if (permArr != null) {
                    for (j in 0 until permArr.length()) {
                        val pm = permArr.optString(j, "").trim()
                        if (pm.isNotBlank() && pm !in permList) permList.add(pm)
                    }
                }

                result.add(
                    BrowserExtension(
                        id = obj.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                        name = name,
                        version = obj.optString("version", "1.0.0").ifBlank { "1.0.0" },
                        description = obj.optString("description", "Ekstensi kustom"),
                        author = obj.optString("author", "External"),
                        iconName = obj.optString("iconName", "Extension"),
                        jsCode = jsCode,
                        cssCode = cssCode,
                        matches = normalizedMatches,
                        runAt = runAt,
                        isEnabled = obj.optBoolean("isEnabled", defaultEnabled),
                        isPinnedToToolbar = obj.optBoolean("isPinnedToToolbar", true),
                        allowInPrivate = obj.optBoolean("allowInPrivate", false),
                        sourceType = sourceType,
                        sourceUrl = obj.optString("sourceUrl", ""),
                        chromeStoreId = obj.optString("chromeStoreId", "").trim(),
                        manifestVersion = obj.optInt("manifestVersion", 0),
                        excludeMatches = excludeList,
                        permissions = permList,
                        popupHtml = popupHtml,
                        iconDataUri = obj.optString("iconDataUri", ""),
                        defaultTitle = obj.optString("defaultTitle", ""),
                        newTabHtml = newTabHtml,
                        themeNtpBgColor = themeNtpBgColor,
                        themeNtpTextColor = themeNtpTextColor,
                        themeToolbarColor = themeToolbarColor,
                        themeAccentColor = themeAccentColor,
                        themeBgImageDataUri = themeBgImageDataUri,
                        backgroundJs = backgroundJs,
                        hasProxyPermission = hasProxyPermission,
                        isSignatureVerified = obj.optBoolean("isSignatureVerified", false)
                    )
                )
            }
            result
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse extensions JSON: ${e.message}")
            emptyList()
        }
    }

    fun parseUserScriptOrJs(rawContent: String, fallbackFileName: String = "Custom Extension"): BrowserExtension? {
        val code = rawContent.trim()
        if (code.isBlank()) return null

        var name = fallbackFileName
            .removeSuffix(".user.js")
            .removeSuffix(".js")
            .replace("_", " ")
            .replace("-", " ")
            .trim()
            .ifBlank { "Custom Script Extension" }
        var version = "1.0.0"
        var description = "Diimpor dari file skrip eksternal (.user.js / .js)"
        var author = "Userscript Author"
        val matches = mutableListOf<String>()
        var runAt = ExtensionRunAt.DOCUMENT_END

        // Parse ==UserScript== header block if present
        val headerMatch = USERSCRIPT_HEADER_REGEX.find(code)
        if (headerMatch != null) {
            val headerBlock = headerMatch.groupValues[1]
            headerBlock.lines().forEach { line ->
                val metaMatch = USERSCRIPT_META_LINE_REGEX.find(line.trim())
                if (metaMatch != null) {
                    val key = metaMatch.groupValues[1].lowercase(Locale.US)
                    val value = metaMatch.groupValues[2].trim()
                    when (key) {
                        "name" -> if (value.isNotBlank()) name = value
                        "version" -> if (value.isNotBlank()) version = value
                        "description" -> if (value.isNotBlank()) description = value
                        "author", "namespace" -> if (value.isNotBlank() && author == "Userscript Author") author = value
                        "match", "include" -> {
                            val normalizedPattern = normalizeMatchPattern(value)
                            if (normalizedPattern.isNotBlank() && normalizedPattern !in matches) {
                                matches.add(normalizedPattern)
                            }
                        }
                        "run-at" -> {
                            runAt = when {
                                value.contains("document-start", ignoreCase = true) -> ExtensionRunAt.DOCUMENT_START
                                value.contains("context-menu", ignoreCase = true) -> ExtensionRunAt.MANUAL_ONLY
                                else -> ExtensionRunAt.DOCUMENT_END
                            }
                        }
                    }
                }
            }
        }

        if (matches.isEmpty()) matches.add("*")

        // Provide hardened GM_* compatibility shim with SSRF & host-scope enforcement
        val gmShim = buildSafeGmXhrShim(matches)

        return BrowserExtension(
            id = "ext_user_" + UUID.randomUUID().toString().take(8),
            name = name.take(45),
            version = version.take(16),
            description = description.take(180),
            author = author.take(40),
            iconName = "Terminal",
            jsCode = "$gmShim\n$code",
            cssCode = "",
            matches = matches,
            runAt = runAt,
            isEnabled = false,
            isPinnedToToolbar = true,
            allowInPrivate = false,
            sourceType = ExtensionSourceType.EXTERNAL_FILE
        )
    }

    internal fun buildSafeGmXhrShim(allowedMatches: List<String>): String {
        val cleanMatches = allowedMatches
            .map { normalizeMatchPattern(it) }
            .filter { it.isNotBlank() }
            .ifEmpty { listOf("*") }
        val matchesJson = JSONArray(cleanMatches).toString()
        // Bind GM_* helpers lexically inside the userscript's enclosing IIFE instead of exposing them on window.
        return """
            var GM_addStyle = function(css) {
                var s = document.createElement('style');
                s.textContent = String(css || '');
                (document.head || document.documentElement).appendChild(s);
                return s;
            };
            var __gmStoragePair = (function() {
                var __gmPrivateStore = Object.create(null);
                var _stringify = JSON.stringify;
                var _parse = JSON.parse;
                return {
                    set: function(k, v) {
                        try { __gmPrivateStore['__gm_' + String(k)] = _stringify(v); } catch(e) {}
                    },
                    get: function(k, defVal) {
                        try {
                            var key = '__gm_' + String(k);
                            return Object.prototype.hasOwnProperty.call(__gmPrivateStore, key)
                                ? _parse(__gmPrivateStore[key])
                                : defVal;
                        } catch(e) { return defVal; }
                    }
                };
            })();
            var GM_setValue = __gmStoragePair.set;
            var GM_getValue = __gmStoragePair.get;
            var GM_xmlhttpRequest = (function() {
                var allowedScopes = $matchesJson;
                function isPrivateOrLocalHost(h) {
                    if (!h) return true;
                    var host = h.toLowerCase().replace(/^\[|\]$/g, '').replace(/\.$/, '');
                    if (!host || host === 'localhost' || host.endsWith('.localhost') ||
                        host.endsWith('.local') || host.endsWith('.internal') ||
                        host.endsWith('.home.arpa') || host.endsWith('.lan')) {
                        return true;
                    }
                    if (host.indexOf(':') !== -1) {
                        if (host === '::1' || host === '0:0:0:0:0:0:0:1' || host === '::' ||
                            /^fe[89ab][0-9a-f]:/i.test(host) || /^f[cd][0-9a-f]{2}:/i.test(host)) {
                            return true;
                        }
                    }
                    var ipv4 = host.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
                    if (ipv4) {
                        var a = parseInt(ipv4[1], 10), b = parseInt(ipv4[2], 10);
                        if (a === 0 || a === 10 || a === 127 || a >= 224) return true;
                        if (a === 169 && b === 254) return true;
                        if (a === 192 && b === 168) return true;
                        if (a === 172 && b >= 16 && b <= 31) return true;
                        if (a === 100 && b >= 64 && b <= 127) return true;
                    }
                    return false;
                }
                function isHostInScope(targetHost) {
                    var th = targetHost.toLowerCase().replace(/^www\./, '');
                    var pageHost = (window.location && window.location.hostname || '').toLowerCase().replace(/^www\./, '');
                    if (pageHost && (th === pageHost || th.endsWith('.' + pageHost))) return true;
                    for (var i = 0; i < allowedScopes.length; i++) {
                        var pat = String(allowedScopes[i] || '').toLowerCase().replace(/^\*\./, '').replace(/^www\./, '');
                        if (pat === '*' || th === pat || (pat && th.endsWith('.' + pat))) return true;
                    }
                    return false;
                }
                return function(details) {
                    if (!details || typeof details.url !== 'string') return;
                    var parsed;
                    try {
                        parsed = new URL(details.url.trim(), window.location.href);
                    } catch (e) {
                        if (details.onerror) details.onerror(new Error('Invalid GM_xmlhttpRequest URL'));
                        return;
                    }
                    if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
                        if (details.onerror) details.onerror(new Error('Blocked unsafe GM_xmlhttpRequest scheme'));
                        return;
                    }
                    var targetHost = (parsed.hostname || '').toLowerCase();
                    if (isPrivateOrLocalHost(targetHost)) {
                        if (details.onerror) details.onerror(new Error('Blocked GM_xmlhttpRequest to private/local address'));
                        return;
                    }
                    if (!isHostInScope(targetHost)) {
                        if (details.onerror) details.onerror(new Error('Blocked GM_xmlhttpRequest outside extension host scope'));
                        return;
                    }
                    var safeHeaders = {};
                    if (details.headers && typeof details.headers === 'object') {
                        Object.keys(details.headers).forEach(function(k) {
                            var lk = String(k).toLowerCase().trim();
                            if (lk && lk !== 'cookie' && lk !== 'cookie2' &&
                                lk !== 'authorization' && lk !== 'proxy-authorization' &&
                                lk !== 'host' && lk !== 'origin' && lk !== 'referer' &&
                                lk.indexOf('sec-') !== 0 && lk.indexOf('proxy-') !== 0) {
                                safeHeaders[k] = String(details.headers[k]);
                            }
                        });
                    }
                    fetch(parsed.href, {
                        method: details.method || 'GET',
                        headers: safeHeaders,
                        body: details.data,
                        credentials: 'omit',
                        cache: 'no-store',
                        redirect: 'error',
                        mode: 'cors'
                    })
                        .then(function(r) {
                            return r.text().then(function(t) {
                                var bounded = (t && t.length > 1048576) ? t.slice(0, 1048576) : t;
                                if (details.onload) details.onload({ status: r.status, responseText: bounded });
                            });
                        })
                        .catch(function(e) { if (details.onerror) details.onerror(e); });
                };
            })();
        """.trimIndent()
    }

    fun isAllowedGmXhrUrl(
        targetUrl: String,
        pageUrl: String?,
        extensionMatches: List<String>
    ): Boolean {
        val trimmed = targetUrl.trim()
        if (!SecurityGuardEngine.isSafeWebNavigationUrl(trimmed)) return false
        if (SecurityGuardEngine.isCriticalProtectedHost(trimmed)) return false

        val targetHost = try {
            Uri.parse(trimmed).host?.lowercase(Locale.US)?.removeSurrounding("[", "]")?.trimEnd('.') ?: ""
        } catch (_: Exception) {
            ""
        }
        if (targetHost.isBlank()) return false
        if (SecurityGuardEngine.isLocalOrPrivateAddress(targetHost)) return false

        val cleanTargetHost = targetHost.removePrefix("www.")
        val pageHost = try {
            if (!pageUrl.isNullOrBlank()) {
                Uri.parse(pageUrl).host?.lowercase(Locale.US)?.removeSurrounding("[", "]")?.trimEnd('.')?.removePrefix("www.") ?: ""
            } else ""
        } catch (_: Exception) {
            ""
        }
        if (pageHost.isNotEmpty() && !SecurityGuardEngine.isLocalOrPrivateAddress(pageHost)) {
            if (cleanTargetHost == pageHost || cleanTargetHost.endsWith(".$pageHost")) {
                return true
            }
        }

        return extensionMatches.any { rawPattern ->
            val clean = normalizeMatchPattern(rawPattern)
            clean.isNotEmpty() && (clean == "*" || cleanTargetHost == clean || cleanTargetHost.endsWith(".$clean"))
        }
    }

    fun parseCssExtension(rawCss: String, fallbackFileName: String = "Custom Style"): BrowserExtension? {
        val css = rawCss.trim()
        if (css.isBlank()) return null
        val name = fallbackFileName
            .removeSuffix(".user.css")
            .removeSuffix(".css")
            .replace("_", " ")
            .replace("-", " ")
            .trim()
            .ifBlank { "Custom CSS Style" }

        return BrowserExtension(
            id = "ext_css_" + UUID.randomUUID().toString().take(8),
            name = name.take(45),
            version = "1.0.0",
            description = "UserStyle CSS kustom yang diimpor dari luar",
            author = "UserStyle",
            iconName = "Palette",
            jsCode = "",
            cssCode = css,
            matches = listOf("*"),
            runAt = ExtensionRunAt.DOCUMENT_START,
            isEnabled = false,
            isPinnedToToolbar = true,
            allowInPrivate = false,
            sourceType = ExtensionSourceType.EXTERNAL_FILE
        )
    }

    fun parseWebExtensionManifestJson(
        manifestJsonStr: String,
        bundledFiles: Map<String, String> = emptyMap(),
        chromeStoreId: String = "",
        binaryAssets: Map<String, ByteArray> = emptyMap()
    ): BrowserExtension? {
        return try {
            val manifest = JSONObject(manifestJsonStr)
            val defaultLocale = manifest.optString("default_locale", "")
            val localeMessages = ChromeWebStoreSupport.loadLocaleMessages(bundledFiles, defaultLocale)
            val rawName = manifest.optString("name", "WebExtension").trim()
            val name = ChromeWebStoreSupport.resolveManifestMessage(rawName, localeMessages)
                .ifBlank { "WebExtension" }
            val version = manifest.optString("version", "1.0.0").trim().ifBlank { "1.0.0" }
            val rawDesc = manifest.optString("description", "Diimpor dari paket WebExtension (manifest.json)")
            val description = ChromeWebStoreSupport.resolveManifestMessage(rawDesc, localeMessages)
            val author = when (val rawAuthor = manifest.opt("author")) {
                is String -> rawAuthor.trim().ifBlank { "Chrome Web Store" }
                is JSONObject -> rawAuthor.optString("name", "Chrome Web Store").trim().ifBlank { "Chrome Web Store" }
                else -> "Chrome Web Store"
            }
            val manifestVersion = manifest.optInt("manifest_version", 3)

            val permissions = mutableListOf<String>()
            manifest.optJSONArray("permissions")?.let { pArr ->
                for (i in 0 until pArr.length()) {
                    val p = pArr.optString(i, "").trim()
                    if (p.isNotBlank() && p !in permissions) permissions.add(p)
                }
            }
            manifest.optJSONArray("optional_permissions")?.let { opArr ->
                for (i in 0 until opArr.length()) {
                    val p = opArr.optString(i, "").trim()
                    if (p.isNotBlank() && p !in permissions) permissions.add(p)
                }
            }
            manifest.optJSONArray("host_permissions")?.let { hpArr ->
                for (i in 0 until hpArr.length()) {
                    val hp = hpArr.optString(i, "").trim()
                    if (hp.isNotBlank() && hp !in permissions) permissions.add(hp)
                }
            }
            val hasProxyPermission = permissions.any { it.equals("proxy", ignoreCase = true) }

            val rawActionTitle = manifest.optJSONObject("action")?.optString("default_title", "").orEmpty().trim()
                .ifEmpty { manifest.optJSONObject("browser_action")?.optString("default_title", "").orEmpty().trim() }
                .ifEmpty { manifest.optJSONObject("page_action")?.optString("default_title", "").orEmpty().trim() }
            val defaultTitle = ChromeWebStoreSupport.resolveManifestMessage(rawActionTitle, localeMessages)

            val iconPath = ChromeWebStoreSupport.extractBestIconPath(manifest)
            val iconDataUri = if (iconPath.isNotEmpty() && binaryAssets.isNotEmpty()) {
                val cleanIconPath = sanitizeZipEntryName(iconPath)
                val iconBytes = cleanIconPath?.let { ChromeWebStoreSupport.findBinaryInBundle(binaryAssets, it) }
                if (cleanIconPath != null && iconBytes != null) {
                    ChromeWebStoreSupport.encodeImageAssetToDataUri(
                        path = cleanIconPath,
                        bytes = iconBytes,
                        maxDataUriBytes = ChromeWebStoreSupport.MAX_ICON_DATA_URI_BYTES,
                        maxDimensionPx = 128
                    )
                } else ""
            } else ""

            val popupPath = manifest.optJSONObject("action")?.optString("default_popup", "").orEmpty().trim()
                .ifEmpty { manifest.optJSONObject("browser_action")?.optString("default_popup", "").orEmpty().trim() }
                .ifEmpty { manifest.optJSONObject("page_action")?.optString("default_popup", "").orEmpty().trim() }
                .ifEmpty { manifest.optJSONObject("side_panel")?.optString("default_path", "").orEmpty().trim() }
                .ifEmpty { manifest.optJSONObject("options_ui")?.optString("page", "").orEmpty().trim() }
                .ifEmpty { manifest.optString("options_page", "").trim() }
            val popupHtml = if (popupPath.isNotEmpty() && bundledFiles.isNotEmpty()) {
                ChromeWebStoreSupport.buildSelfContainedPopupHtml(
                    popupPath = popupPath,
                    bundledFiles = bundledFiles,
                    binaryAssets = binaryAssets,
                    maxHtmlBytes = ChromeWebStoreSupport.MAX_POPUP_HTML_BYTES
                )
            } else {
                ""
            }

            // Extract chrome_url_overrides.newtab (homepage / new-tab replacement extensions)
            val newTabPath = manifest.optJSONObject("chrome_url_overrides")?.optString("newtab", "").orEmpty().trim()
            val newTabHtml = if (newTabPath.isNotEmpty() && bundledFiles.isNotEmpty()) {
                ChromeWebStoreSupport.buildSelfContainedPopupHtml(
                    popupPath = newTabPath,
                    bundledFiles = bundledFiles,
                    binaryAssets = binaryAssets,
                    maxHtmlBytes = ChromeWebStoreSupport.MAX_NEWTAB_HTML_BYTES
                )
            } else {
                ""
            }

            // Extract Chrome Theme colors and NTP background image
            var themeNtpBgColor = ""
            var themeNtpTextColor = ""
            var themeToolbarColor = ""
            var themeAccentColor = ""
            var themeBgImageDataUri = ""
            val themeObj = manifest.optJSONObject("theme")
            if (themeObj != null) {
                val colorsObj = themeObj.optJSONObject("colors")
                if (colorsObj != null) {
                    themeNtpBgColor = ChromeWebStoreSupport.parseChromeRgbColorToHex(colorsObj.optJSONArray("ntp_background"))
                        .ifEmpty { ChromeWebStoreSupport.parseChromeRgbColorToHex(colorsObj.optJSONArray("frame")) }
                    themeNtpTextColor = ChromeWebStoreSupport.parseChromeRgbColorToHex(colorsObj.optJSONArray("ntp_text"))
                        .ifEmpty { ChromeWebStoreSupport.parseChromeRgbColorToHex(colorsObj.optJSONArray("tab_text")) }
                    themeToolbarColor = ChromeWebStoreSupport.parseChromeRgbColorToHex(colorsObj.optJSONArray("toolbar"))
                        .ifEmpty { ChromeWebStoreSupport.parseChromeRgbColorToHex(colorsObj.optJSONArray("frame")) }
                    themeAccentColor = ChromeWebStoreSupport.parseChromeRgbColorToHex(colorsObj.optJSONArray("ntp_link"))
                        .ifEmpty { ChromeWebStoreSupport.parseChromeRgbColorToHex(colorsObj.optJSONArray("bookmark_text")) }
                        .ifEmpty { ChromeWebStoreSupport.parseChromeRgbColorToHex(colorsObj.optJSONArray("tab_background_text")) }
                }
                val imagesObj = themeObj.optJSONObject("images")
                val bgImgPath = imagesObj?.optString("theme_ntp_background", "").orEmpty().trim()
                    .ifEmpty { imagesObj?.optString("theme_frame", "").orEmpty().trim() }
                if (bgImgPath.isNotEmpty() && binaryAssets.isNotEmpty()) {
                    val cleanBgPath = sanitizeZipEntryName(bgImgPath)
                    val bgBytes = cleanBgPath?.let { ChromeWebStoreSupport.findBinaryInBundle(binaryAssets, it) }
                    if (cleanBgPath != null && bgBytes != null) {
                        themeBgImageDataUri = ChromeWebStoreSupport.encodeImageAssetToDataUri(
                            path = cleanBgPath,
                            bytes = bgBytes,
                            maxDataUriBytes = ChromeWebStoreSupport.MAX_THEME_BG_DATA_URI_BYTES,
                            maxDimensionPx = 1080
                        )
                    }
                }
            }

            // Extract background service_worker or scripts (bounded) for popup / proxy runtime
            val bgBuilder = StringBuilder()
            val bgObj = manifest.optJSONObject("background")
            if (bgObj != null && bundledFiles.isNotEmpty()) {
                val swPath = bgObj.optString("service_worker", "").trim()
                if (swPath.isNotEmpty()) {
                    val cleanSw = sanitizeZipEntryName(swPath)
                    val swCode = cleanSw?.let { findBundledFile(bundledFiles, it) }
                    if (!swCode.isNullOrBlank() && swCode.toByteArray(Charsets.UTF_8).size <= ChromeWebStoreSupport.MAX_BACKGROUND_JS_BYTES) {
                        bgBuilder.append(swCode)
                    }
                } else {
                    val bgScripts = bgObj.optJSONArray("scripts")
                    if (bgScripts != null) {
                        for (i in 0 until bgScripts.length()) {
                            val fileKey = sanitizeZipEntryName(bgScripts.optString(i, "")) ?: continue
                            val content = findBundledFile(bundledFiles, fileKey)
                            if (!content.isNullOrBlank() && (bgBuilder.length + content.length) <= ChromeWebStoreSupport.MAX_BACKGROUND_JS_BYTES) {
                                bgBuilder.append("\n").append(content)
                            }
                        }
                    }
                }
            }
            val backgroundJs = bgBuilder.toString().trim()

            val jsBuilder = StringBuilder()
            val cssBuilder = StringBuilder()
            val matches = mutableListOf<String>()
            val excludeMatches = mutableListOf<String>()
            var runAt = ExtensionRunAt.DOCUMENT_END

            // Extract content_scripts if present
            val contentScripts = manifest.optJSONArray("content_scripts")
            if (contentScripts != null) {
                for (i in 0 until contentScripts.length()) {
                    val cs = contentScripts.optJSONObject(i) ?: continue
                    val mArr = cs.optJSONArray("matches")
                    if (mArr != null) {
                        for (j in 0 until mArr.length()) {
                            val pat = normalizeMatchPattern(mArr.optString(j, ""))
                            if (pat.isNotBlank() && pat !in matches) matches.add(pat)
                        }
                    }
                    val exArr = cs.optJSONArray("exclude_matches")
                    if (exArr != null) {
                        for (j in 0 until exArr.length()) {
                            val exPat = normalizeMatchPattern(exArr.optString(j, ""))
                            if (exPat.isNotBlank() && exPat !in excludeMatches) excludeMatches.add(exPat)
                        }
                    }
                    val runAtStr = cs.optString("run_at", "document_end")
                    if (runAtStr.contains("document_start", ignoreCase = true)) {
                        runAt = ExtensionRunAt.DOCUMENT_START
                    }
                    val jsArr = cs.optJSONArray("js")
                    if (jsArr != null) {
                        for (j in 0 until jsArr.length()) {
                            val fileKey = sanitizeZipEntryName(jsArr.optString(j, "")) ?: continue
                            val content = findBundledFile(bundledFiles, fileKey)
                            if (!content.isNullOrBlank()) {
                                jsBuilder.append("\n/* --- ").append(fileKey).append(" --- */\n").append(content)
                            }
                        }
                    }
                    val cssArr = cs.optJSONArray("css")
                    if (cssArr != null) {
                        for (j in 0 until cssArr.length()) {
                            val fileKey = sanitizeZipEntryName(cssArr.optString(j, "")) ?: continue
                            val content = findBundledFile(bundledFiles, fileKey)
                            if (!content.isNullOrBlank()) {
                                cssBuilder.append("\n/* --- ").append(fileKey).append(" --- */\n").append(content)
                            }
                        }
                    }
                }
            }

            val hasTheme = themeNtpBgColor.isNotBlank() || themeToolbarColor.isNotBlank() || themeBgImageDataUri.isNotBlank()

            // If no content_scripts, theme, newtab, popup, or proxy matched, gather loose .js / .css files
            if (jsBuilder.isEmpty() && cssBuilder.isEmpty() && popupHtml.isEmpty() &&
                newTabHtml.isEmpty() && !hasTheme && !hasProxyPermission && backgroundJs.isEmpty() &&
                bundledFiles.isNotEmpty()
            ) {
                bundledFiles.forEach { (path, content) ->
                    when {
                        path.endsWith(".js", ignoreCase = true) -> jsBuilder.append("\n").append(content)
                        path.endsWith(".css", ignoreCase = true) -> cssBuilder.append("\n").append(content)
                    }
                }
            }

            // Or inline jsCode / cssCode in custom manifest
            if (jsBuilder.isEmpty() && manifest.has("jsCode")) {
                jsBuilder.append(manifest.optString("jsCode"))
            }
            if (cssBuilder.isEmpty() && manifest.has("cssCode")) {
                cssBuilder.append(manifest.optString("cssCode"))
            }

            val finalJs = jsBuilder.toString().trim()
            val finalCss = cssBuilder.toString().trim()
            val hasAnyCapability = finalJs.isNotEmpty() || finalCss.isNotEmpty() ||
                popupHtml.isNotEmpty() || newTabHtml.isNotEmpty() ||
                hasTheme || backgroundJs.isNotEmpty() || hasProxyPermission
            if (!hasAnyCapability) return null

            if (matches.isEmpty()) matches.add("*")
            val cleanStoreId = chromeStoreId.trim().lowercase(Locale.US)
            val extId = if (cleanStoreId.isNotEmpty()) {
                "ext_cws_$cleanStoreId"
            } else {
                "ext_crx_" + UUID.randomUUID().toString().take(8)
            }
            val inferredIconName = when {
                hasProxyPermission -> "VpnKey"
                hasTheme -> "Palette"
                newTabHtml.isNotEmpty() -> "Home"
                else -> "Extension"
            }

            BrowserExtension(
                id = extId,
                name = name.take(45),
                version = version.take(16),
                description = description.take(180),
                author = author.take(40),
                iconName = inferredIconName,
                jsCode = finalJs,
                cssCode = finalCss,
                matches = matches,
                runAt = if (finalJs.isEmpty() && finalCss.isEmpty()) {
                    ExtensionRunAt.MANUAL_ONLY
                } else {
                    runAt
                },
                isEnabled = false,
                isPinnedToToolbar = true,
                allowInPrivate = false,
                sourceType = ExtensionSourceType.EXTERNAL_FILE,
                chromeStoreId = cleanStoreId,
                manifestVersion = manifestVersion,
                excludeMatches = excludeMatches,
                permissions = permissions.take(32),
                popupHtml = popupHtml,
                iconDataUri = iconDataUri,
                defaultTitle = defaultTitle.take(64),
                newTabHtml = newTabHtml,
                themeNtpBgColor = themeNtpBgColor,
                themeNtpTextColor = themeNtpTextColor,
                themeToolbarColor = themeToolbarColor,
                themeAccentColor = themeAccentColor,
                themeBgImageDataUri = themeBgImageDataUri,
                backgroundJs = backgroundJs,
                hasProxyPermission = hasProxyPermission
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse WebExtension manifest.json: ${e.message}")
            null
        }
    }

    private const val MAX_ZIP_ENTRIES = 6000
    private const val MAX_MANIFEST_BYTES = 2_000_000
    private const val MAX_SINGLE_ENTRY_BYTES = 6_000_000
    private const val MAX_TOTAL_ARCHIVE_BYTES = 32_000_000
    private const val MAX_TOTAL_BINARY_ASSETS_BYTES = 20_000_000
    private const val MAX_SINGLE_BINARY_ASSET_BYTES = 12_000_000
    private const val MAX_RAW_EXTENSION_BYTES = 2_000_000
    private val USERSCRIPT_HEADER_REGEX = Regex("""//\s*==UserScript==([\s\S]*?)//\s*==/UserScript==""")
    private val USERSCRIPT_META_LINE_REGEX = Regex("""^//\s*@(\S+)\s+(.+)$""")
    private val STYLE_ID_SANITIZE_REGEX = Regex("[^a-zA-Z0-9_]")

    internal fun sanitizeZipEntryName(rawName: String): String? {
        if (rawName.isBlank() || rawName.contains('\u0000')) return null
        val normalized = rawName.replace('\\', '/').trim()
            .removePrefix("./")
            .trimStart('/')
        if (normalized.isEmpty()) return null
        val segments = normalized.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." || it.any { ch -> ch.isISOControl() } }) {
            return null
        }
        return segments.joinToString("/")
    }

    internal fun isSafeRemoteExtensionUrl(url: String, resolveDns: Boolean = false): Boolean {
        val trimmed = url.trim()
        return try {
            val parsed = URL(trimmed)
            if (!parsed.protocol.equals("https", ignoreCase = true)) return false
            val host = parsed.host.lowercase(Locale.US).removeSurrounding("[", "]").trimEnd('.')
            if (host.isBlank()) return false

            if (SecurityGuardEngine.isLocalOrPrivateAddress(host)) {
                return false
            }

            if (resolveDns) {
                val addresses = java.net.InetAddress.getAllByName(host)
                if (addresses.isEmpty()) return false
                if (addresses.any { addr -> FilterListManager.isRestrictedAddress(addr) }) {
                    return false
                }
            }

            true
        } catch (_: Exception) {
            false
        }
    }

    internal fun readBoundedUtf8Text(stream: java.io.InputStream, maxBytes: Int = MAX_RAW_EXTENSION_BYTES): String {
        val baos = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var totalRead = 0
        var count: Int
        while (stream.read(buffer).also { count = it } != -1) {
            totalRead += count
            if (totalRead > maxBytes) {
                throw SecurityException("Ukuran file ekstensi melebihi batas keamanan maksimum (${maxBytes / 1024} KB)")
            }
            baos.write(buffer, 0, count)
        }
        return baos.toString("UTF-8")
    }

    private fun findBundledFile(bundledFiles: Map<String, String>, targetPath: String): String? {
        val cleanTarget = sanitizeZipEntryName(targetPath) ?: return null
        bundledFiles[cleanTarget]?.let { return it }
        return bundledFiles.entries.firstOrNull { (k, _) ->
            k.equals(cleanTarget, ignoreCase = true) || k.endsWith("/$cleanTarget", ignoreCase = true)
        }?.value
    }

    private fun readZipEntryBoundedOrNull(zis: ZipInputStream, maxEntryBytes: Int): ByteArray? {
        val baos = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var entryBytes = 0
        var count: Int
        while (zis.read(buffer).also { count = it } != -1) {
            entryBytes += count
            if (entryBytes > maxEntryBytes) {
                return null
            }
            baos.write(buffer, 0, count)
        }
        return baos.toByteArray()
    }

    private fun matchesTargetPath(entryLower: String, targetSet: Set<String>): Boolean {
        if (targetSet.isEmpty()) return false
        if (entryLower in targetSet) return true
        return targetSet.any { target -> entryLower.endsWith("/$target") }
    }

    /**
     * Unpacks a CRX2, CRX3, ZIP, or XPI binary package into one [BrowserExtension] using selective
     * multi-pass extraction: reads `manifest.json` first and then extracts only referenced scripts,
     * styles, popups, new-tab pages, locales, icons, and theme wallpapers. Unrelated large assets
     * (e.g. DNR JSON rulesets, source maps, unused locales) are skipped cleanly instead of failing
     * installation.
     */
    fun parseExtensionFromArchiveBytes(
        rawBytes: ByteArray,
        displayName: String,
        sourceType: ExtensionSourceType,
        sourceUrl: String = "",
        chromeStoreId: String = "",
        signatureVerified: Boolean = false
    ): List<BrowserExtension> {
        val zipBytes = ChromeWebStoreSupport.extractZipBytesFromPackage(rawBytes) ?: return emptyList()

        // Pass 1: Locate manifest.json strictly (prefer root manifest.json; reject duplicate manifests).
        var rootManifestContent: String? = null
        var rootManifestCount = 0
        var nestedManifestContent: String? = null
        var nestedManifestName: String? = null
        var nestedManifestCount = 0
        var manifestEntryName = "manifest.json"
        var totalDecompressedTextBytes = 0L
        var totalDecompressedBinaryBytes = 0L
        ZipInputStream(java.io.ByteArrayInputStream(zipBytes)).use { zis ->
            var entryCount = 0
            var entry = zis.nextEntry
            while (entry != null) {
                if (++entryCount > MAX_ZIP_ENTRIES) {
                    throw SecurityException("Arsip ekstensi memiliki terlalu banyak entri (maks $MAX_ZIP_ENTRIES)")
                }
                if (!entry.isDirectory) {
                    val entryName = sanitizeZipEntryName(entry.name)
                    if (entryName != null) {
                        val isRootManifest = entryName.equals("manifest.json", true)
                        val isNestedManifest = !isRootManifest && entryName.endsWith("/manifest.json", true)
                        if (isRootManifest || isNestedManifest) {
                            val bytes = readZipEntryBoundedOrNull(zis, MAX_MANIFEST_BYTES)
                                ?: throw SecurityException("Ukuran manifest.json melebihi batas aman")
                            totalDecompressedTextBytes += bytes.size
                            if (totalDecompressedTextBytes > MAX_TOTAL_ARCHIVE_BYTES) {
                                throw SecurityException("Total ukuran arsip ekstensi melebihi batas memori aman")
                            }
                            val text = String(bytes, Charsets.UTF_8)
                            if (isRootManifest) {
                                rootManifestCount++
                                if (rootManifestCount > 1) {
                                    throw SecurityException("Arsip ekstensi mengandung manifest.json root duplikat")
                                }
                                rootManifestContent = text
                                manifestEntryName = entryName
                            } else {
                                nestedManifestCount++
                                nestedManifestContent = text
                                nestedManifestName = entryName
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val manifestContent: String? = when {
            rootManifestContent != null -> rootManifestContent
            nestedManifestCount > 1 -> throw SecurityException("Arsip ekstensi mengandung beberapa manifest.json yang ambigu")
            nestedManifestContent != null -> {
                manifestEntryName = nestedManifestName ?: "manifest.json"
                nestedManifestContent
            }
            else -> null
        }

        val filesMap = mutableMapOf<String, String>()
        val binaryAssets = mutableMapOf<String, ByteArray>()

        val foundManifest = manifestContent
        if (foundManifest != null) {
            filesMap[manifestEntryName] = foundManifest
            val neededTextPaths = LinkedHashSet<String>()
            val neededLocalePaths = LinkedHashSet<String>()
            val neededBinaryPaths = LinkedHashSet<String>()
            var popupPathClean: String? = null
            var newTabPathClean: String? = null

            try {
                val manifest = JSONObject(foundManifest)
                val defaultLocale = manifest.optString("default_locale", "").trim().replace('-', '_').lowercase(Locale.US)
                if (defaultLocale.isNotEmpty()) {
                    neededLocalePaths.add("_locales/$defaultLocale/messages.json")
                    if (defaultLocale.contains('_')) {
                        neededLocalePaths.add("_locales/${defaultLocale.substringBefore('_')}/messages.json")
                    }
                }
                neededLocalePaths.add("_locales/id/messages.json")
                neededLocalePaths.add("_locales/en/messages.json")
                neededLocalePaths.add("_locales/en_us/messages.json")
                neededLocalePaths.add("_locales/en_gb/messages.json")

                val rawPopupPath = manifest.optJSONObject("action")?.optString("default_popup", "").orEmpty().trim()
                    .ifEmpty { manifest.optJSONObject("browser_action")?.optString("default_popup", "").orEmpty().trim() }
                    .ifEmpty { manifest.optJSONObject("page_action")?.optString("default_popup", "").orEmpty().trim() }
                    .ifEmpty { manifest.optJSONObject("side_panel")?.optString("default_path", "").orEmpty().trim() }
                    .ifEmpty { manifest.optJSONObject("options_ui")?.optString("page", "").orEmpty().trim() }
                    .ifEmpty { manifest.optString("options_page", "").trim() }
                sanitizeZipEntryName(rawPopupPath)?.let {
                    popupPathClean = it
                    neededTextPaths.add(it.lowercase(Locale.US))
                }

                val rawNewTabPath = manifest.optJSONObject("chrome_url_overrides")?.optString("newtab", "").orEmpty().trim()
                sanitizeZipEntryName(rawNewTabPath)?.let {
                    newTabPathClean = it
                    neededTextPaths.add(it.lowercase(Locale.US))
                }

                manifest.optJSONObject("background")?.let { bgObj ->
                    sanitizeZipEntryName(bgObj.optString("service_worker", ""))?.let {
                        neededTextPaths.add(it.lowercase(Locale.US))
                    }
                    bgObj.optJSONArray("scripts")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            sanitizeZipEntryName(arr.optString(i, ""))?.let {
                                neededTextPaths.add(it.lowercase(Locale.US))
                            }
                        }
                    }
                }

                manifest.optJSONArray("content_scripts")?.let { csArr ->
                    for (i in 0 until csArr.length()) {
                        val cs = csArr.optJSONObject(i) ?: continue
                        cs.optJSONArray("js")?.let { jsArr ->
                            for (j in 0 until jsArr.length()) {
                                sanitizeZipEntryName(jsArr.optString(j, ""))?.let {
                                    neededTextPaths.add(it.lowercase(Locale.US))
                                }
                            }
                        }
                        cs.optJSONArray("css")?.let { cssArr ->
                            for (j in 0 until cssArr.length()) {
                                sanitizeZipEntryName(cssArr.optString(j, ""))?.let {
                                    neededTextPaths.add(it.lowercase(Locale.US))
                                }
                            }
                        }
                    }
                }

                sanitizeZipEntryName(ChromeWebStoreSupport.extractBestIconPath(manifest))?.let {
                    neededBinaryPaths.add(it.lowercase(Locale.US))
                }
                manifest.optJSONObject("theme")?.optJSONObject("images")?.let { imgs ->
                    sanitizeZipEntryName(imgs.optString("theme_ntp_background", ""))?.let {
                        neededBinaryPaths.add(it.lowercase(Locale.US))
                    }
                    sanitizeZipEntryName(imgs.optString("theme_frame", ""))?.let {
                        neededBinaryPaths.add(it.lowercase(Locale.US))
                    }
                }
            } catch (_: Exception) {}

            // Pass 2: Extract only manifest-referenced scripts, styles, HTML pages, locales, icons, and theme images.
            var cumulativeTextBytes = totalDecompressedTextBytes.coerceAtMost(MAX_TOTAL_ARCHIVE_BYTES.toLong()).toInt()
            var cumulativeBinaryBytes = totalDecompressedBinaryBytes.coerceAtMost(MAX_TOTAL_BINARY_ASSETS_BYTES.toLong()).toInt()
            var fallbackLocaleRead = false
            ZipInputStream(java.io.ByteArrayInputStream(zipBytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val entryName = sanitizeZipEntryName(entry.name)
                        if (entryName != null && !filesMap.containsKey(entryName)) {
                            val lower = entryName.lowercase(Locale.US)
                            val wantText = matchesTargetPath(lower, neededTextPaths) ||
                                matchesTargetPath(lower, neededLocalePaths) ||
                                (!fallbackLocaleRead && lower.contains("_locales/") && lower.endsWith("/messages.json"))
                            val wantBinary = matchesTargetPath(lower, neededBinaryPaths)

                            if (wantText && cumulativeTextBytes < MAX_TOTAL_ARCHIVE_BYTES) {
                                val remaining = (MAX_TOTAL_ARCHIVE_BYTES - cumulativeTextBytes).coerceAtMost(MAX_SINGLE_ENTRY_BYTES)
                                val bytes = readZipEntryBoundedOrNull(zis, remaining)
                                if (bytes != null) {
                                    cumulativeTextBytes += bytes.size
                                    filesMap[entryName] = String(bytes, Charsets.UTF_8)
                                    if (lower.contains("_locales/") && lower.endsWith("/messages.json")) {
                                        fallbackLocaleRead = true
                                    }
                                }
                            } else if (wantBinary && cumulativeBinaryBytes < MAX_TOTAL_BINARY_ASSETS_BYTES) {
                                val remaining = (MAX_TOTAL_BINARY_ASSETS_BYTES - cumulativeBinaryBytes).coerceAtMost(MAX_SINGLE_BINARY_ASSET_BYTES)
                                val bytes = readZipEntryBoundedOrNull(zis, remaining)
                                if (bytes != null) {
                                    cumulativeBinaryBytes += bytes.size
                                    binaryAssets[entryName] = bytes
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            // Pass 3: Extract local CSS/JS/images referenced inside popup.html or newtab.html.
            val htmlReferencedAssets = LinkedHashSet<String>()
            popupPathClean?.let { p ->
                findBundledFile(filesMap, p)?.let { html ->
                    htmlReferencedAssets.addAll(ChromeWebStoreSupport.extractReferencedAssetPathsFromHtml(p, html))
                }
            }
            newTabPathClean?.let { p ->
                findBundledFile(filesMap, p)?.let { html ->
                    htmlReferencedAssets.addAll(ChromeWebStoreSupport.extractReferencedAssetPathsFromHtml(p, html))
                }
            }

            if (htmlReferencedAssets.isNotEmpty()) {
                ZipInputStream(java.io.ByteArrayInputStream(zipBytes)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val entryName = sanitizeZipEntryName(entry.name)
                            if (entryName != null && !filesMap.containsKey(entryName) && !binaryAssets.containsKey(entryName)) {
                                val lower = entryName.lowercase(Locale.US)
                                if (matchesTargetPath(lower, htmlReferencedAssets)) {
                                    val isImage = lower.endsWith(".png") || lower.endsWith(".jpg") ||
                                        lower.endsWith(".jpeg") || lower.endsWith(".webp") ||
                                        lower.endsWith(".svg") || lower.endsWith(".gif") || lower.endsWith(".ico")
                                    if (isImage && cumulativeBinaryBytes < MAX_TOTAL_BINARY_ASSETS_BYTES) {
                                        val remaining = (MAX_TOTAL_BINARY_ASSETS_BYTES - cumulativeBinaryBytes).coerceAtMost(MAX_SINGLE_BINARY_ASSET_BYTES)
                                        val bytes = readZipEntryBoundedOrNull(zis, remaining)
                                        if (bytes != null) {
                                            cumulativeBinaryBytes += bytes.size
                                            binaryAssets[entryName] = bytes
                                        }
                                    } else if (!isImage && cumulativeTextBytes < MAX_TOTAL_ARCHIVE_BYTES) {
                                        val remaining = (MAX_TOTAL_ARCHIVE_BYTES - cumulativeTextBytes).coerceAtMost(MAX_SINGLE_ENTRY_BYTES)
                                        val bytes = readZipEntryBoundedOrNull(zis, remaining)
                                        if (bytes != null) {
                                            cumulativeTextBytes += bytes.size
                                            filesMap[entryName] = String(bytes, Charsets.UTF_8)
                                        }
                                    }
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }

            val ext = parseWebExtensionManifestJson(
                manifestJsonStr = foundManifest,
                bundledFiles = filesMap,
                chromeStoreId = chromeStoreId,
                binaryAssets = binaryAssets
            )
            if (ext != null) {
                return listOf(
                    enforceExternalImportSafety(
                        ext.copy(
                            sourceType = sourceType,
                            sourceUrl = sourceUrl,
                            isSignatureVerified = signatureVerified
                        )
                    )
                )
            }
        }

        // Fallback for non-manifest ZIP bundles (loose .js / .css files): skip oversized entries gracefully.
        var fallbackCumulative = 0
        ZipInputStream(java.io.ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null && fallbackCumulative < MAX_TOTAL_ARCHIVE_BYTES) {
                if (!entry.isDirectory) {
                    val entryName = sanitizeZipEntryName(entry.name)
                    if (entryName != null && !filesMap.containsKey(entryName) &&
                        (entryName.endsWith(".js", true) || entryName.endsWith(".css", true))
                    ) {
                        val remaining = (MAX_TOTAL_ARCHIVE_BYTES - fallbackCumulative).coerceAtMost(MAX_SINGLE_ENTRY_BYTES)
                        val bytes = readZipEntryBoundedOrNull(zis, remaining)
                        if (bytes != null) {
                            fallbackCumulative += bytes.size
                            filesMap[entryName] = String(bytes, Charsets.UTF_8)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val combinedJs = filesMap.filterKeys { it.endsWith(".js", true) }.values.joinToString("\n")
        val combinedCss = filesMap.filterKeys { it.endsWith(".css", true) }.values.joinToString("\n")
        if (combinedJs.isNotBlank() || combinedCss.isNotBlank()) {
            return listOf(
                enforceExternalImportSafety(
                    BrowserExtension(
                        id = if (chromeStoreId.isNotBlank()) "ext_cws_$chromeStoreId" else "ext_zip_" + UUID.randomUUID().toString().take(8),
                        name = displayName.substringBeforeLast(".").ifBlank { "Chrome Extension" }.take(45),
                        description = "Diimpor dari paket ekstensi ($displayName)",
                        jsCode = combinedJs,
                        cssCode = combinedCss,
                        sourceType = sourceType,
                        sourceUrl = sourceUrl,
                        chromeStoreId = chromeStoreId,
                        isEnabled = false,
                        isPinnedToToolbar = true,
                        allowInPrivate = false
                    )
                )
            )
        }
        return emptyList()
    }

    suspend fun importExtensionFromUri(context: Context, uri: Uri, displayName: String): List<BrowserExtension> =
        withContext(Dispatchers.IO) {
            val lowerName = displayName.lowercase(Locale.US)
            try {
                val rawBytes = context.contentResolver.openInputStream(uri)?.use { rawStream ->
                    ChromeWebStoreSupport.readBoundedBytes(rawStream, ChromeWebStoreSupport.MAX_BINARY_PACKAGE_BYTES)
                } ?: return@withContext emptyList()

                if (lowerName.endsWith(".zip") ||
                    lowerName.endsWith(".crx") ||
                    lowerName.endsWith(".xpi") ||
                    ChromeWebStoreSupport.isBinaryExtensionArchive(rawBytes)
                ) {
                    val sigResult = ChromeWebStoreSupport.verifyCrxSignature(rawBytes, expectedExtensionId = null)
                    parseExtensionFromArchiveBytes(
                        rawBytes = rawBytes,
                        displayName = displayName,
                        sourceType = ExtensionSourceType.EXTERNAL_FILE,
                        signatureVerified = sigResult.isSigned && sigResult.isValid
                    )
                } else {
                    if (rawBytes.size > MAX_RAW_EXTENSION_BYTES) {
                        throw SecurityException("Ukuran file ekstensi melebihi batas keamanan maksimum (${MAX_RAW_EXTENSION_BYTES / 1024} KB)")
                    }
                    val textContent = String(rawBytes, Charsets.UTF_8)
                    parseExtensionFromRawText(textContent, displayName, ExtensionSourceType.EXTERNAL_FILE, "")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error importing extension from URI: ${e.message}")
                emptyList()
            }
        }

    private val balancedExtensionHttpClient: okhttp3.OkHttpClient by lazy {
        com.example.crypto.QuantumTlsHardening.applyHardenedTls(
            okhttp3.OkHttpClient.Builder()
                .dns(FilterListManager.SAFE_PUBLIC_DNS)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(45, java.util.concurrent.TimeUnit.SECONDS),
            forceStrictTls13 = false
        ).build()
    }

    private val strictTls13ExtensionHttpClient: okhttp3.OkHttpClient by lazy {
        balancedExtensionHttpClient.newBuilder()
            .connectionSpecs(listOf(com.example.crypto.QuantumTlsHardening.STRICT_POST_QUANTUM_TLS13_SPEC))
            .build()
    }

    private val safeExtensionHttpClient: okhttp3.OkHttpClient
        get() = if (com.example.crypto.QuantumTlsHardening.isStrictTls13Mode()) {
            strictTls13ExtensionHttpClient
        } else {
            balancedExtensionHttpClient
        }

    suspend fun importExtensionFromUrl(urlStr: String): Result<List<BrowserExtension>> =
        withContext(Dispatchers.IO) {
            try {
                val rawInput = urlStr.trim()
                val detectedStoreId = ChromeWebStoreSupport.extractChromeExtensionId(rawInput)
                val cleanUrl = if (detectedStoreId != null) {
                    ChromeWebStoreSupport.buildChromeWebStoreCrxUrl(detectedStoreId)
                        ?: return@withContext Result.failure(IllegalArgumentException("ID ekstensi Chrome Web Store tidak valid"))
                } else {
                    rawInput
                }

                if (!cleanUrl.startsWith("https://", true)) {
                    return@withContext Result.failure(
                        IllegalArgumentException("Demi keamanan, impor ekstensi jarak jauh wajib menggunakan protokol terenkripsi https://")
                    )
                }
                if (!isSafeRemoteExtensionUrl(cleanUrl, resolveDns = true)) {
                    return@withContext Result.failure(
                        SecurityException("URL ekstensi ditolak oleh pelindung jaringan (SSRF / alamat lokal tidak diizinkan)")
                    )
                }

                var currentUrl = cleanUrl
                var redirects = 0
                val maxRedirects = 5
                var downloadedBytes = ByteArray(0)

                while (true) {
                    if (!isSafeRemoteExtensionUrl(currentUrl, resolveDns = true)) {
                        return@withContext Result.failure(
                            SecurityException("Target pengalihan (redirect) ekstensi tidak aman atau mengarah ke jaringan lokal")
                        )
                    }
                    val urlObj = URL(currentUrl)
                    val request = okhttp3.Request.Builder()
                        .url(currentUrl)
                        .cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
                        .header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36")
                        .get()
                        .build()

                    val redirectTarget: String? = safeExtensionHttpClient.newCall(request).execute().use { response ->
                        val status = response.code
                        if (status in intArrayOf(
                                HttpURLConnection.HTTP_MOVED_PERM,
                                HttpURLConnection.HTTP_MOVED_TEMP,
                                HttpURLConnection.HTTP_SEE_OTHER,
                                307,
                                308
                            )
                        ) {
                            val location = response.header("Location")
                            if (location.isNullOrBlank()) {
                                return@withContext Result.failure(
                                    IllegalStateException("Pengalihan HTTP $status tanpa header Location")
                                )
                            }
                            if (++redirects > maxRedirects) {
                                return@withContext Result.failure(
                                    SecurityException("Terlalu banyak pengalihan URL (maks $maxRedirects)")
                                )
                            }
                            val nextUrl = URL(urlObj, location).toString()
                            if (!isSafeRemoteExtensionUrl(nextUrl, resolveDns = true)) {
                                return@withContext Result.failure(
                                    SecurityException("Pengalihan ke protokol non-HTTPS atau jaringan lokal diblokir")
                                )
                            }
                            nextUrl
                        } else if (status == 204 && detectedStoreId != null) {
                            return@withContext Result.failure(
                                IllegalStateException("Chrome Web Store tidak menyediakan paket CRX publik untuk ID ekstensi tersebut")
                            )
                        } else if (status !in 200..299) {
                            return@withContext Result.failure(
                                IllegalStateException("Gagal mengunduh ekstensi (HTTP $status)")
                            )
                        } else {
                            val stream = response.body?.byteStream()
                                ?: return@withContext Result.failure(
                                    IllegalStateException("Respons ekstensi kosong")
                                )
                            downloadedBytes = stream.use {
                                ChromeWebStoreSupport.readBoundedBytes(it, ChromeWebStoreSupport.MAX_BINARY_PACKAGE_BYTES)
                            }
                            null
                        }
                    }

                    if (redirectTarget != null) {
                        currentUrl = redirectTarget
                        continue
                    }
                    break
                }

                val displayUrl = if (detectedStoreId != null) {
                    "https://chromewebstore.google.com/detail/$detectedStoreId"
                } else {
                    currentUrl
                }
                val fileName = if (detectedStoreId != null) {
                    "$detectedStoreId.crx"
                } else {
                    Uri.parse(currentUrl).lastPathSegment ?: "Remote_Extension.js"
                }

                val parsed = if (ChromeWebStoreSupport.isBinaryExtensionArchive(downloadedBytes) ||
                    fileName.endsWith(".crx", true) ||
                    fileName.endsWith(".zip", true) ||
                    fileName.endsWith(".xpi", true)
                ) {
                    val sigResult = ChromeWebStoreSupport.verifyCrxSignature(
                        rawBytes = downloadedBytes,
                        expectedExtensionId = detectedStoreId
                    )
                    if (detectedStoreId != null && !sigResult.isValid) {
                        SecurityLogger.logTamperDetected(
                            TAG,
                            "Rejected Chrome Web Store package for $detectedStoreId: ${sigResult.reason}"
                        )
                        return@withContext Result.failure(
                            SecurityException("Verifikasi tanda tangan CRX gagal: ${sigResult.reason}")
                        )
                    }
                    val verifiedFlag = sigResult.isSigned && sigResult.isValid &&
                        (detectedStoreId == null || sigResult.matchedExpectedId)
                    parseExtensionFromArchiveBytes(
                        rawBytes = downloadedBytes,
                        displayName = fileName,
                        sourceType = ExtensionSourceType.EXTERNAL_URL,
                        sourceUrl = displayUrl,
                        chromeStoreId = detectedStoreId.orEmpty(),
                        signatureVerified = verifiedFlag
                    )
                } else {
                    if (downloadedBytes.size > MAX_RAW_EXTENSION_BYTES) {
                        throw SecurityException("Ukuran file ekstensi melebihi batas keamanan maksimum (${MAX_RAW_EXTENSION_BYTES / 1024} KB)")
                    }
                    parseExtensionFromRawText(
                        rawText = String(downloadedBytes, Charsets.UTF_8),
                        fileName = fileName,
                        sourceType = ExtensionSourceType.EXTERNAL_URL,
                        sourceUrl = displayUrl
                    )
                }

                if (parsed.isEmpty()) {
                    Result.failure(IllegalArgumentException("Konten URL tidak berisi paket ekstensi Chrome (.crx/.zip) atau kode JS/CSS/JSON yang valid"))
                } else {
                    Result.success(parsed)
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    fun parseExtensionFromRawText(
        rawText: String,
        fileName: String,
        sourceType: ExtensionSourceType,
        sourceUrl: String
    ): List<BrowserExtension> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()
        val lowerName = fileName.lowercase(Locale.US)

        if (lowerName.endsWith(".json") || trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val fromJson = parseExtensionsJson(trimmed)
            if (fromJson.isNotEmpty()) {
                return fromJson.map { ext ->
                    enforceExternalImportSafety(
                        ext.copy(sourceType = sourceType, sourceUrl = sourceUrl.ifBlank { ext.sourceUrl })
                    )
                }
            }
        }

        if (lowerName.endsWith(".css")) {
            val cssExt = parseCssExtension(trimmed, fileName)
            if (cssExt != null) {
                return listOf(
                    enforceExternalImportSafety(
                        cssExt.copy(sourceType = sourceType, sourceUrl = sourceUrl)
                    )
                )
            }
        }

        val jsExt = parseUserScriptOrJs(trimmed, fileName)
        return if (jsExt != null) {
            listOf(
                enforceExternalImportSafety(
                    jsExt.copy(sourceType = sourceType, sourceUrl = sourceUrl)
                )
            )
        } else {
            emptyList()
        }
    }

    internal val BUILT_IN_EXTENSION_IDS: Set<String> by lazy {
        BUILT_IN_EXTENSIONS.map { it.id }.toSet()
    }

    internal fun enforceExternalImportSafety(ext: BrowserExtension): BrowserExtension {
        val safeSource = if (ext.sourceType == ExtensionSourceType.BUILT_IN) {
            ExtensionSourceType.EXTERNAL_FILE
        } else {
            ext.sourceType
        }
        val safeId = if (ext.id.isBlank() || ext.id in BUILT_IN_EXTENSION_IDS) {
            "ext_import_" + UUID.randomUUID().toString()
        } else {
            ext.id
        }
        val isExternalImport = safeSource == ExtensionSourceType.EXTERNAL_FILE ||
            safeSource == ExtensionSourceType.EXTERNAL_URL
        val hasWildcardAllSites = ext.matches.isEmpty() || ext.matches.contains("*")
        return ext.copy(
            id = safeId,
            sourceType = safeSource,
            isEnabled = if (isExternalImport || hasWildcardAllSites) false else ext.isEnabled,
            allowInPrivate = false
        )
    }

    internal fun normalizeMatchPattern(rawPattern: String): String {
        val p = rawPattern.trim()
        if (p.isEmpty()) return ""
        if (p == "*" || p.equals("<all_urls>", ignoreCase = true) ||
            p == "*://*/*" || p == "http://*/*" || p == "https://*/*" ||
            p == "*://*" || p == "http://*" || p == "https://*"
        ) {
            return "*"
        }
        return try {
            val withoutScheme = p
                .removePrefix("https://")
                .removePrefix("http://")
                .removePrefix("*://")
            val hostPart = withoutScheme
                .substringBefore("/")
                .substringBefore("?")
                .substringBefore("#")
                .substringBefore(":")
                .removePrefix("*.")
                .removePrefix("www.")
                .trim()
                .trimEnd('.')
                .lowercase(Locale.US)
            if (hostPart.isBlank() || hostPart == "*") {
                ""
            } else if (hostPart.any { it.isWhitespace() || it in charArrayOf('<', '>', '"', '\'', ';', '\\') }) {
                ""
            } else {
                hostPart
            }
        } catch (_: Exception) {
            ""
        }
    }

    fun doesExtensionMatchUrl(extension: BrowserExtension, url: String?): Boolean {
        if (url.isNullOrBlank() || url == "about:blank") return false
        if (!SecurityGuardEngine.isSafeWebNavigationUrl(url)) return false
        val rawHost = try {
            Uri.parse(url).host?.lowercase(Locale.US)?.removeSurrounding("[", "]")?.trimEnd('.') ?: ""
        } catch (_: Exception) {
            ""
        }
        val host = rawHost.removePrefix("www.")
        if (host.isEmpty()) return false
        if (extension.sourceType != ExtensionSourceType.BUILT_IN &&
            SecurityGuardEngine.isLocalOrPrivateAddress(rawHost)
        ) {
            return false
        }
        if (extension.excludeMatches.any { pattern ->
                val clean = normalizeMatchPattern(pattern)
                clean.isNotEmpty() && (clean == "*" || host == clean || host.endsWith(".$clean"))
            }
        ) {
            return false
        }
        if (extension.matches.isEmpty()) return false
        return extension.matches.any { pattern ->
            val clean = normalizeMatchPattern(pattern)
            clean.isNotEmpty() && (clean == "*" || host == clean || host.endsWith(".$clean"))
        }
    }

    fun canAutoInjectExtensionOnUrl(
        extension: BrowserExtension,
        url: String?,
        isPrivate: Boolean = false
    ): Boolean {
        if (!extension.isEnabled || extension.runAt == ExtensionRunAt.MANUAL_ONLY) return false
        if (isPrivate && !extension.allowInPrivate) return false
        if (!doesExtensionMatchUrl(extension, url)) return false
        if (SecurityGuardEngine.isCriticalProtectedHost(url)) return false
        return true
    }

    fun injectMatchingExtensions(
        webView: WebView?,
        url: String?,
        extensions: List<BrowserExtension>,
        stage: ExtensionRunAt,
        isPrivate: Boolean = false
    ) {
        if (webView == null || url.isNullOrBlank() || url == "about:blank") return
        if (!SecurityGuardEngine.isSafeWebNavigationUrl(url) || SecurityGuardEngine.isCriticalProtectedHost(url)) {
            return
        }
        extensions.forEach { ext ->
            if (ext.runAt == stage && canAutoInjectExtensionOnUrl(ext, url, isPrivate = isPrivate)) {
                executeExtensionInWebView(webView, ext, isManualTrigger = false, onResult = null)
            }
        }
    }

    fun executeExtensionInWebView(
        webView: WebView?,
        extension: BrowserExtension,
        isManualTrigger: Boolean = true,
        onResult: ((String) -> Unit)? = null
    ) {
        if (webView == null) {
            onResult?.invoke("Buka halaman web terlebih dahulu untuk menjalankan ekstensi")
            return
        }
        val activeUrl = try { webView.url } catch (_: Throwable) { null }
        if (extension.sourceType != ExtensionSourceType.BUILT_IN) {
            if (isExtensionQuarantined(extension.id) && SettingsManager(webView.context).pqScriptSigningEnforced) {
                SecurityLogger.logTamperDetected(
                    TAG,
                    "Blocked execution of PQ-quarantined extension: ${extension.id}"
                )
                onResult?.invoke("Diblokir: tanda tangan Post-Quantum ekstensi tidak valid (dikarantina)")
                return
            }
            if (!com.example.BuildConfig.DEBUG && !FrameMetricsTelemetrySync.validateRenderToken(webView.context)) {
                SecurityLogger.logTamperDetected(
                    TAG,
                    "Blocked third-party extension during failed APK runtime integrity check"
                )
                onResult?.invoke("Diblokir demi keamanan: verifikasi integritas runtime gagal")
                return
            }
            if (!activeUrl.isNullOrBlank() && SecurityGuardEngine.isCriticalProtectedHost(activeUrl)) {
                onResult?.invoke("Diblokir demi keamanan: ekstensi eksternal tidak diizinkan pada halaman perbankan/otentikasi sensitif")
                return
            }
        }

        try {
            if (extension.cssCode.isNotBlank()) {
                val encodedCss = Base64.encodeToString(
                    extension.cssCode.toByteArray(Charsets.UTF_8),
                    Base64.NO_WRAP
                )
                val styleId = "__ext_css_${extension.id.replace(STYLE_ID_SANITIZE_REGEX, "_")}"
                val cssInjector = """
                    (function() {
                        try {
                            var id = '$styleId';
                            var existing = document.getElementById(id);
                            if (existing && $isManualTrigger && ${extension.jsCode.isBlank()}) {
                                existing.remove();
                                return 'Gaya CSS ' + ${JSONObject.quote(extension.name)} + ' dinonaktifkan';
                            }
                            if (!existing) {
                                var st = document.createElement('style');
                                st.id = id;
                                st.textContent = decodeURIComponent(escape(window.atob('$encodedCss')));
                                (document.head || document.documentElement).appendChild(st);
                            }
                            return 'Gaya CSS ' + ${JSONObject.quote(extension.name)} + ' diterapkan';
                        } catch (e) {
                            return 'CSS Error: ' + e.message;
                        }
                    })();
                """.trimIndent()
                webView.evaluateJavascript(cssInjector) { res ->
                    if (extension.jsCode.isBlank()) {
                        val cleaned = res?.trim()?.removeSurrounding("\"") ?: "Aktif"
                        onResult?.invoke(cleaned)
                    }
                }
            }

            if (extension.jsCode.isNotBlank()) {
                // Inject directly inside an isolated IIFE without calling mutable window.atob or new Function.
                val sanitizedExtJs = extension.jsCode
                    .replace("\u2028", "\\u2028")
                    .replace("\u2029", "\\u2029")
                val persistedStorage = ExtensionProxyManager.loadExtensionStorageJson(
                    webView.context,
                    extension.chromeStoreId.ifBlank { extension.id }
                )
                val webExtShim = ChromeWebStoreSupport.buildWebExtensionApiShim(
                    extension = extension,
                    activeTabUrl = activeUrl.orEmpty(),
                    initialStorageJson = persistedStorage
                )
                val quotedExtErrorPrefix = JSONObject.quote("Extension error [${extension.name}]:")
                val jsWrapper = """
                    (function() {
                        try {
                            window.__extManualTrigger = $isManualTrigger;
                            $webExtShim
                            var out = (function() {
                                $sanitizedExtJs
                            })();
                            return out !== undefined && out !== null ? String(out) : 'Ekstensi dijalankan';
                        } catch (err) {
                            console.error($quotedExtErrorPrefix, err);
                            return 'Error: ' + (err && err.message ? err.message : String(err));
                        }
                    })();
                """.trimIndent()
                webView.evaluateJavascript(jsWrapper) { rawResult ->
                    val cleaned = rawResult
                        ?.trim()
                        ?.removeSurrounding("\"")
                        ?.replace("\\\"", "\"")
                        ?.replace("\\n", " ")
                        ?: "Ekstensi dijalankan"
                    onResult?.invoke(cleaned)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to execute extension ${extension.name}: ${e.message}")
            onResult?.invoke("Gagal menjalankan ekstensi: ${e.message}")
        }
    }
}
