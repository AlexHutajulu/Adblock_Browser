package com.example

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.manager.PageExportManager
import com.example.manager.SettingsManager
import com.example.ui.viewmodel.BrowserTab
import com.example.ui.viewmodel.BrowserViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TabAndPageExportTest {

    @After
    fun tearDown() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        PageExportManager.clearAll(ctx)
        SettingsManager(ctx).clearPersistedTabs()
    }

    @Test
    fun testTabSearchGroupingAndPinOrdering() {
        val tabs = listOf(
            BrowserTab(id = "t1", url = "https://news.example.com", title = "Daily News", isPinned = false, groupName = "Research"),
            BrowserTab(id = "t2", url = "https://docs.kotlinlang.org", title = "Kotlin Docs", isPinned = true, groupName = "Work"),
            BrowserTab(id = "t3", url = "https://shop.example.org", title = "Gadget Store", isPinned = false, groupName = "Shopping"),
            BrowserTab(id = "t4", url = "https://secret.example.org", title = "Private Page", isPrivate = true, isPinned = true)
        )

        // Pinned tabs always come first inside their privacy scope.
        val regular = BrowserViewModel.filterAndOrderTabs(tabs, isIncognito = false)
        assertEquals(listOf("t2", "t1", "t3"), regular.map { it.id })

        // Pinned-only filter returns only pinned regular tabs.
        val pinnedOnly = BrowserViewModel.filterAndOrderTabs(tabs, isIncognito = false, pinnedOnly = true)
        assertEquals(listOf("t2"), pinnedOnly.map { it.id })

        // Group filter matches exact group.
        val research = BrowserViewModel.filterAndOrderTabs(tabs, isIncognito = false, selectedGroup = "Research")
        assertEquals(listOf("t1"), research.map { it.id })

        // Search matches title, URL, or group name case-insensitively.
        assertEquals(listOf("t2"), BrowserViewModel.filterAndOrderTabs(tabs, isIncognito = false, query = "kotlin").map { it.id })
        assertEquals(listOf("t3"), BrowserViewModel.filterAndOrderTabs(tabs, isIncognito = false, query = "shopping").map { it.id })

        // Group name normalization trims, collapses spaces, caps length, and converts blanks to null.
        assertEquals("Work Notes", BrowserViewModel.normalizeTabGroupName("   Work   Notes  "))
        assertNull(BrowserViewModel.normalizeTabGroupName("   "))
        assertEquals(24, BrowserViewModel.normalizeTabGroupName("A".repeat(40))?.length)
    }

    @Test
    fun testTabPersistencePreservesPinnedAndGroupMetadataAndSkipsIncognito() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager(ctx)

        settings.saveTabs(
            listOf(
                BrowserTab(id = "r1", url = "https://example.com", title = "Pinned Work", isPrivate = false, isPinned = true, groupName = "Work"),
                BrowserTab(id = "r2", url = "https://news.example.org", title = "Normal", isPrivate = false, isPinned = false, groupName = null),
                BrowserTab(id = "p1", url = "https://private.example.org", title = "Secret", isPrivate = true, isPinned = true, groupName = "Secret")
            ),
            activeTabId = "r1"
        )

        val restored = settings.loadTabs()
        assertNotNull(restored)
        assertEquals(2, restored!!.size)
        assertEquals("r1", restored[0].id)
        assertTrue(restored[0].isPinned)
        assertEquals("Work", restored[0].groupName)
        assertEquals("r2", restored[1].id)
        assertFalse(restored[1].isPinned)
        assertNull(restored[1].groupName)
    }

    @Test
    fun testViewModelPinDuplicateAndCloseUnpinnedProtectsPinnedTabs() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = BrowserViewModel(app)

        vm.closeAllTabs(isIncognito = false)
        val firstId = vm.tabs.value.first { !it.isPrivate }.id
        vm.updateTabUrl(firstId, "https://pinned.example.com")
        vm.updateTabTitle(firstId, "Pinned Tab")
        vm.togglePinTab(firstId)
        vm.setTabGroup(firstId, "Work")

        vm.addNewTab(url = "https://other1.example.com", isPrivate = false)
        vm.addNewTab(url = "https://other2.example.com", isPrivate = false)
        assertEquals(3, vm.tabs.value.count { !it.isPrivate })

        // Duplicate preserves URL & group, starts unpinned.
        vm.duplicateTab(firstId)
        val duplicated = vm.tabs.value.find { it.id != firstId && it.url == "https://pinned.example.com" }
        assertNotNull(duplicated)
        assertFalse(duplicated!!.isPinned)
        assertEquals("Work", duplicated.groupName)

        // Close all unpinned tabs keeps the pinned tab intact!
        vm.closeAllUnpinnedTabs(isIncognito = false)
        val remainingRegular = vm.tabs.value.filter { !it.isPrivate }
        assertEquals(1, remainingRegular.size)
        assertEquals(firstId, remainingRegular.first().id)
        assertTrue(remainingRegular.first().isPinned)
    }

    @Test
    fun testPageExportPrintSanitizationAndOfflineReadingListLifecycle() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()

        assertEquals("AdBlockBrowser_Page", PageExportManager.sanitizePrintJobName("   ///   "))
        assertEquals("Post-Quantum Guide 2026", PageExportManager.sanitizePrintJobName("Post-Quantum\nGuide: 2026"))

        // Incognito and non-http(s) URLs must be rejected for offline saving.
        assertTrue(PageExportManager.canSaveForReadingList("https://example.com/article", isPrivate = false))
        assertFalse(PageExportManager.canSaveForReadingList("https://example.com/article", isPrivate = true))
        assertFalse(PageExportManager.canSaveForReadingList("file:///etc/passwd", isPrivate = false))
        assertFalse(PageExportManager.canSaveForReadingList("javascript:alert(1)", isPrivate = false))
        assertFalse(PageExportManager.canSaveForReadingList("about:blank", isPrivate = false))

        // JS double-encoded JSON parsing.
        val rawJs = "\"{\\\"title\\\":\\\"PQ Browser\\\",\\\"excerpt\\\":\\\"Short summary\\\",\\\"body\\\":\\\"Full offline article body.\\\"}\""
        val extracted = PageExportManager.parseExtractedArticleJson(rawJs, "Fallback")
        assertEquals("PQ Browser", extracted.title)
        assertEquals("Short summary", extracted.excerpt)
        assertEquals("Full offline article body.", extracted.body)

        // Incognito save returns null.
        assertNull(
            PageExportManager.saveReadingListItem(
                context = ctx,
                url = "https://secret.example.com",
                title = "Secret",
                excerpt = "Hidden",
                bodyText = "Private content",
                isPrivate = true
            )
        )

        // Regular save, read body, toggle read state, mark archive, deduplicate, and delete.
        val saved = PageExportManager.saveReadingListItem(
            context = ctx,
            url = "https://example.com/pq-guide",
            title = "PQ Guide",
            excerpt = "Quantum safety",
            bodyText = "Line 1\n\nLine 2 offline content."
        )
        assertNotNull(saved)
        assertEquals("Line 1\n\nLine 2 offline content.", PageExportManager.readOfflineBody(ctx, saved!!.id))

        // Path traversal ID must never read files.
        assertEquals("", PageExportManager.readOfflineBody(ctx, "../../etc/passwd"))
        assertNull(PageExportManager.getArchiveTargetFile(ctx, "../evil"))

        val toggled = PageExportManager.toggleReadState(ctx, saved.id)
        assertTrue(toggled.first { it.id == saved.id }.isRead)

        val archived = PageExportManager.markArchiveSaved(ctx, saved.id)
        assertTrue(archived.first { it.id == saved.id }.hasArchive)

        // Re-saving same URL deduplicates instead of creating duplicates.
        val resaved = PageExportManager.saveReadingListItem(
            context = ctx,
            url = "https://example.com/pq-guide",
            title = "PQ Guide Updated",
            excerpt = "Updated",
            bodyText = "Updated offline body."
        )
        assertEquals(saved.id, resaved!!.id)
        assertEquals(1, PageExportManager.loadReadingList(ctx).size)

        val afterDelete = PageExportManager.deleteItem(ctx, saved.id)
        assertTrue(afterDelete.isEmpty())
        assertEquals("", PageExportManager.readOfflineBody(ctx, saved.id))
    }

    @Test
    fun testPasteAndGoSanitizationAndQuickSearchEngineResolution() {
        assertEquals(
            "https://example.com/news",
            com.example.manager.SearchEngineManager.sanitizeClipboardForPasteAndGo("  https://example.com/news\n\r ")
        )
        assertEquals(
            "post quantum browser",
            com.example.manager.SearchEngineManager.sanitizeClipboardForPasteAndGo("post\nquantum\u0000  browser")
        )
        assertNull(com.example.manager.SearchEngineManager.sanitizeClipboardForPasteAndGo("   "))
        assertNull(com.example.manager.SearchEngineManager.sanitizeClipboardForPasteAndGo("javascript:alert(1)"))
        assertNull(com.example.manager.SearchEngineManager.sanitizeClipboardForPasteAndGo("file:///etc/passwd"))
        assertNull(com.example.manager.SearchEngineManager.sanitizeClipboardForPasteAndGo("data:text/html,<script>alert(1)</script>"))
        assertNull(com.example.manager.SearchEngineManager.sanitizeClipboardForPasteAndGo("intent://scan/#Intent;end"))

        assertTrue(com.example.manager.SearchEngineManager.isLikelyDirectUrl("https://example.com"))
        assertTrue(com.example.manager.SearchEngineManager.isLikelyDirectUrl("example.org/docs"))
        assertFalse(com.example.manager.SearchEngineManager.isLikelyDirectUrl("post quantum cryptography"))

        val ddgUrl = com.example.manager.SearchEngineManager.parseUrlOrQuery(
            "post quantum browser",
            com.example.manager.SearchEngine.DUCKDUCKGO
        )
        assertTrue(ddgUrl.startsWith("https://duckduckgo.com/?q="))
        val braveUrl = com.example.manager.SearchEngineManager.parseUrlOrQuery(
            "post quantum browser",
            com.example.manager.SearchEngine.BRAVE
        )
        assertTrue(braveUrl.startsWith("https://search.brave.com/search?q="))
    }
}
