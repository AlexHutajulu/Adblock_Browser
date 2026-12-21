package com.example.manager

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

object DocumentStartCosmetics {

    private const val SCRIPT = """
(function() {
    try {
        // Async via NativeMessageBridge (audit H2); native side uses the verified origin host.
        if (!window.AlexBrowserNative || !window.AlexBrowserNative.getCosmeticCssAsync) return;
        var host = location.hostname;
        window.AlexBrowserNative.getCosmeticCssAsync(host, function(css) {
        if (css && css.length > 0) {
            var inject = function() {
                var target = document.head || document.documentElement;
                if (!target) return false;
                var style = document.createElement('style');
                style.type = 'text/css';
                style.setAttribute('data-alex-cosmetics', 'doc-start');
                style.appendChild(document.createTextNode(css));
                target.appendChild(style);
                return true;
            };
            if (!inject()) {
                document.addEventListener('DOMContentLoaded', inject, { once: true });
            }
        }
        });
    } catch(e) {}
})();
    """

    private val scriptHandlers = java.util.WeakHashMap<WebView, androidx.webkit.ScriptHandler>()

    fun install(webView: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                synchronized(scriptHandlers) {
                    scriptHandlers.remove(webView)?.remove()
                    val handler = WebViewCompat.addDocumentStartJavaScript(
                        webView,
                        SCRIPT,
                        setOf("*")
                    )
                    scriptHandlers[webView] = handler
                }
            } catch (_: Exception) {}
        }
    }

    fun remove(webView: WebView) {
        try {
            synchronized(scriptHandlers) {
                scriptHandlers.remove(webView)?.remove()
            }
        } catch (_: Exception) {}
    }

    fun buildCosmeticCssForHost(host: String): String {
        val clean = host.trim().lowercase().removePrefix("www.")
        if (clean.isNotEmpty() && com.yourbrowser.adblock.AdBlockWebViewClient.CRITICAL_BYPASS_DOMAINS.any { clean == it || clean.endsWith(".$it") }) {
            return ""
        }
        val rules = FilterListManager.getCachedRules() ?: return ""
        // Filter before taking so unsafe selectors never consume the per-host quota.
        val selectors = rules.ruleSet.cosmetic.selectorsFor(clean)
            .asSequence()
            .filter { AbpRuleEngine.isSafeCosmeticSelector(it) }
            .filter { CosmeticFilterInjector.isSafeCssSelector(it) }
            .take(AbpRuleEngine.MAX_COSMETIC_SELECTORS_PER_HOST)
            .toList()

        if (selectors.isEmpty()) return ""

        // Emit one rule per selector so a malformed rule cannot invalidate the others.
        return selectors.joinToString("\n") { sel ->
            "$sel { opacity: 0 !important; pointer-events: none !important; " +
                "max-height: 1px !important; overflow: hidden !important; }"
        }
    }
}
