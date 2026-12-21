package com.example

import com.example.manager.LinkBlacklistMatcher
import com.example.manager.LinkBlacklistValidationError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkBlacklistTest {

    @Test
    fun normalizeWholeDomain_stripsSchemeWwwPathAndQuery() {
        val normalized = LinkBlacklistMatcher.normalizeEntry(
            rawInput = "  https://www.Ads.Example.com/promo/click?id=123#top  ",
            blockWholeDomain = true
        ).getOrThrow()
        assertEquals("ads.example.com", normalized)
        assertTrue(LinkBlacklistMatcher.isDomainOnlyRule(normalized))
    }

    @Test
    fun normalizeSpecificLink_keepsHostAndPathAndDropsVolatileQuery() {
        val normalized = LinkBlacklistMatcher.normalizeEntry(
            rawInput = "https://www.promo-net.io/go/ad-banner/?cid=9988&t=123#section",
            blockWholeDomain = false
        ).getOrThrow()
        assertEquals("promo-net.io/go/ad-banner", normalized)
        assertFalse(LinkBlacklistMatcher.isDomainOnlyRule(normalized))
    }

    @Test
    fun normalizeRootPathWithQuery_preservesQueryToAvoidBlockingWholeSite() {
        val normalized = LinkBlacklistMatcher.normalizeEntry(
            rawInput = "https://example.com/?offer=ad123",
            blockWholeDomain = false
        ).getOrThrow()
        assertEquals("example.com/?offer=ad123", normalized)
    }

    @Test
    fun extractUrlEmbeddedInCopiedShareText() {
        val normalized = LinkBlacklistMatcher.normalizeEntry(
            rawInput = "Promo menarik klik https://ads.tracker.net/jump?ref=abc sekarang!",
            blockWholeDomain = false
        ).getOrThrow()
        assertEquals("ads.tracker.net/jump", normalized)
    }

    @Test
    fun domainRule_blocksExactAndSubdomains_butNotLookalikes() {
        val rules = LinkBlacklistMatcher.compileAll(listOf("ads.example.com"))

        assertTrue(LinkBlacklistMatcher.isBlocked("https://ads.example.com", rules))
        assertTrue(LinkBlacklistMatcher.isBlocked("http://www.ads.example.com/click?id=1", rules))
        assertTrue(LinkBlacklistMatcher.isBlocked("https://sub.ads.example.com/banner.js", rules))

        assertFalse(LinkBlacklistMatcher.isBlocked("https://notads.example.com/", rules))
        assertFalse(LinkBlacklistMatcher.isBlocked("https://example.com/", rules))
        assertFalse(LinkBlacklistMatcher.isBlocked("https://ads.example.com.evil.org/", rules))
    }

    @Test
    fun pathRule_blocksExactSubpathsAndAnyQuery_butNotSiblingPaths() {
        val rules = LinkBlacklistMatcher.compileAll(listOf("example.com/ads/promo"))

        assertTrue(LinkBlacklistMatcher.isBlocked("https://example.com/ads/promo", rules))
        assertTrue(LinkBlacklistMatcher.isBlocked("https://www.example.com/ads/promo/", rules))
        assertTrue(LinkBlacklistMatcher.isBlocked("https://example.com/ads/promo/popup?click_id=999", rules))
        assertTrue(LinkBlacklistMatcher.isBlocked("http://m.example.com/ads/promo?x=1", rules))

        assertFalse(LinkBlacklistMatcher.isBlocked("https://example.com/ads/promo-article", rules))
        assertFalse(LinkBlacklistMatcher.isBlocked("https://example.com/ads", rules))
        assertFalse(LinkBlacklistMatcher.isBlocked("https://example.com/", rules))
    }

    @Test
    fun rootQueryRule_matchesOnlyWhenRequiredQueryPresent() {
        val rules = LinkBlacklistMatcher.compileAll(listOf("example.com/?offer=ad123"))

        assertTrue(LinkBlacklistMatcher.isBlocked("https://example.com/?offer=ad123", rules))
        assertTrue(LinkBlacklistMatcher.isBlocked("https://www.example.com/?utm=1&offer=ad123", rules))
        assertFalse(LinkBlacklistMatcher.isBlocked("https://example.com/", rules))
        assertFalse(LinkBlacklistMatcher.isBlocked("https://example.com/?offer=other", rules))
    }

    @Test
    fun rejectsEmptyInvalidAndForbiddenSchemes() {
        val emptyErr = LinkBlacklistMatcher.normalizeEntry("   ").exceptionOrNull()
        assertNotNull(emptyErr)
        assertEquals(
            LinkBlacklistValidationError.EMPTY,
            (emptyErr as LinkBlacklistMatcher.ValidationException).error
        )

        val jsErr = LinkBlacklistMatcher.normalizeEntry("javascript:alert(1)").exceptionOrNull()
        assertNotNull(jsErr)
        assertEquals(
            LinkBlacklistValidationError.UNSUPPORTED_SCHEME,
            (jsErr as LinkBlacklistMatcher.ValidationException).error
        )

        val invalidErr = LinkBlacklistMatcher.normalizeEntry("not-a-valid-host").exceptionOrNull()
        assertNotNull(invalidErr)
        assertEquals(
            LinkBlacklistValidationError.INVALID_URL,
            (invalidErr as LinkBlacklistMatcher.ValidationException).error
        )
    }

    @Test
    fun findMatchingRule_returnsCanonicalRuleString() {
        val rules = LinkBlacklistMatcher.compileAll(listOf("ads.test.net/click"))
        val matched = LinkBlacklistMatcher.findMatchingRule("https://ads.test.net/click?a=1", rules)
        assertEquals("ads.test.net/click", matched?.rawRule)
        assertNull(LinkBlacklistMatcher.findMatchingRule("https://safe.test.net/", rules))
    }
}
