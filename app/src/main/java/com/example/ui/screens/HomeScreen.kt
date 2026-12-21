package com.example.ui.screens

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.manager.AdBlockMode
import com.example.ui.components.DeveloperAiAttributionSection
import com.example.ui.components.ExtensionLogoIcon
import com.example.ui.components.ExtensionNewTabPageView
import com.example.ui.components.decodeDataUriToImageBitmap
import com.example.ui.components.parseHexColorOrNull
import com.example.ui.theme.*
import com.example.ui.viewmodel.BrowserViewModel

private data class SpeedDialShortcut(
    val title: String,
    val url: String,
    val monogram: String
)

private val defaultSpeedDialShortcuts = listOf(
    SpeedDialShortcut("Google", "https://www.google.com", "G"),
    SpeedDialShortcut("YouTube", "https://m.youtube.com", "YT"),
    SpeedDialShortcut("Wikipedia", "https://www.wikipedia.org", "W"),
    SpeedDialShortcut("GitHub", "https://github.com", "GH"),
    SpeedDialShortcut("Reddit", "https://www.reddit.com", "R"),
    SpeedDialShortcut("DuckDuckGo", "https://duckduckgo.com", "DD"),
    SpeedDialShortcut("Berita", "https://news.google.com", "N"),
    SpeedDialShortcut("Translate", "https://translate.google.com", "TR")
)

@Composable
fun HomeScreen(
    viewModel: BrowserViewModel,
    onNavigate: (String) -> Unit,
    onSearchSubmit: (String) -> Unit,
    onFocusOmnibox: (() -> Unit)? = null,
    onOpenShield: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var searchInput by remember { mutableStateOf("") }
    var isSearchFocused by remember { mutableStateOf(false) }

    val activeTabId by viewModel.activeTabId.collectAsState()
    val tabs by viewModel.tabs.collectAsState()
    val activeTab = tabs.find { it.id == activeTabId }
    val isIncognito = activeTab?.isPrivate == true

    val selectedEngine by viewModel.selectedSearchEngine.collectAsState()
    val adBlockEnabled by viewModel.adBlockEnabled.collectAsState()
    val adBlockMode by viewModel.adBlockMode.collectAsState()
    val trackersBlockedCount by viewModel.trackerCookiesBlockedCount.collectAsState()
    val bookmarks by viewModel.bookmarksState.collectAsState()
    val recentHistory by viewModel.historyState.collectAsState()
    val extensions by viewModel.extensions.collectAsState()

    if (isIncognito) {
        MinimalIncognitoHomePage(
            searchInput = searchInput,
            onSearchInputChange = { searchInput = it },
            onSearchSubmit = onSearchSubmit,
            onExitIncognito = {
                val normalTab = tabs.firstOrNull { !it.isPrivate }
                if (normalTab != null) {
                    viewModel.selectTab(normalTab.id)
                } else {
                    viewModel.addNewTab(isPrivate = false)
                }
            }
        )
        return
    }

    val activeNewTabExtension = remember(extensions) {
        extensions.firstOrNull { it.isEnabled && it.hasNewTabOverride }
    }
    if (activeNewTabExtension != null) {
        ExtensionNewTabPageView(
            extension = activeNewTabExtension,
            viewModel = viewModel,
            onExitToDefaultHome = {
                viewModel.toggleExtensionEnabled(activeNewTabExtension.id)
            }
        )
        return
    }

    val activeThemeExtension = remember(extensions) {
        extensions.firstOrNull { it.isEnabled && it.hasTheme }
    }
    val themeBgColor = remember(activeThemeExtension) {
        activeThemeExtension?.themeNtpBgColor?.let { parseHexColorOrNull(it) }
    }
    val themeTextColor = remember(activeThemeExtension) {
        activeThemeExtension?.themeNtpTextColor?.let { parseHexColorOrNull(it) }
    }
    val themeBgBitmap = remember(activeThemeExtension?.themeBgImageDataUri) {
        activeThemeExtension?.themeBgImageDataUri
            ?.takeIf { it.isNotBlank() }
            ?.let { decodeDataUriToImageBitmap(it) }
    }
    val resolvedBgColor = themeBgColor ?: MaterialTheme.colorScheme.background
    val resolvedHeaderColor = when {
        themeTextColor != null -> themeTextColor
        themeBgBitmap != null -> Color.White
        themeBgColor != null -> if (themeBgColor.luminance() < 0.45f) Color.White else Color(0xFF111827)
        else -> MaterialTheme.colorScheme.onSurface
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(resolvedBgColor),
        contentAlignment = Alignment.TopCenter
    ) {
        if (themeBgBitmap != null) {
            Image(
                bitmap = themeBgBitmap,
                contentDescription = activeThemeExtension?.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.34f))
            )
        }
        val layoutProfile = WindowLayoutProfile(maxWidth, maxHeight)
        val isWide = layoutProfile.isTabletOrWide
        val isCompactHeight = maxHeight < 520.dp
        val contentMaxWidth = when {
            layoutProfile.isExpandedWidth -> 780.dp
            layoutProfile.isMediumSplit -> 640.dp
            else -> maxWidth
        }

        Column(
            modifier = Modifier
                .widthIn(max = contentMaxWidth)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(
                    horizontal = layoutProfile.horizontalPadding,
                    vertical = if (isCompactHeight) 10.dp else 16.dp
                ),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // ── Minimal Top Header: Brand + Incognito + Settings ─────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_alex_singularity),
                        contentDescription = stringResource(R.string.app_name),
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = SpaceGroteskFontFamily,
                            fontWeight = FontWeight.Bold
                        ),
                        color = resolvedHeaderColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (activeThemeExtension != null) {
                    Surface(
                        onClick = { viewModel.openExtensionPopup(activeThemeExtension) },
                        shape = RoundedCornerShape(99.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ExtensionLogoIcon(extension = activeThemeExtension, size = 14.dp)
                            Text(
                                text = activeThemeExtension.name.take(12),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.addNewTab(isPrivate = true)
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("home_incognito_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.VisibilityOff,
                            contentDescription = stringResource(R.string.menu_new_incognito_tab),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (onOpenSettings != null) {
                                onOpenSettings()
                            } else {
                                viewModel.setSettingsVisible(true)
                            }
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("home_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = stringResource(R.string.menu_settings),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(if (isCompactHeight) 14.dp else 28.dp))

            // ── Primary Focal Point: Clean Search Bar ────────────────────────
            var showSearchEngineMenu by remember { mutableStateOf(false) }
            val searchBorderColor by animateColorAsState(
                targetValue = if (isSearchFocused) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                animationSpec = tween(160),
                label = "home_search_border"
            )

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(if (isSearchFocused) 1.5.dp else 1.dp, searchBorderColor),
                shadowElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { showSearchEngineMenu = true }
                                .padding(horizontal = 10.dp)
                                .testTag("home_search_engine_button"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = stringResource(R.string.omnibox_quick_search_label),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(19.dp)
                            )
                            if (!layoutProfile.isCompactWidth) {
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = selectedEngine.take(10),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        DropdownMenu(
                            expanded = showSearchEngineMenu,
                            onDismissRequest = { showSearchEngineMenu = false },
                            properties = com.example.manager.rememberScreenCapturePopupProperties(),
                            modifier = Modifier.widthIn(min = 216.dp)
                        ) {
                            com.example.manager.SearchEngine.getAllEngines().forEach { engine ->
                                val isSelected = selectedEngine.equals(engine.engineName, ignoreCase = true)
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = engine.engineName,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                        )
                                    },
                                    trailingIcon = {
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    },
                                    onClick = {
                                        viewModel.setSearchEngine(engine.engineName)
                                        showSearchEngineMenu = false
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.omnibox_search_engine_switched, engine.engineName),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 6.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (searchInput.isEmpty()) {
                            Text(
                                text = stringResource(R.string.home_search_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = searchInput,
                            onValueChange = { searchInput = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { isSearchFocused = it.isFocused }
                                .testTag("home_search_input"),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    if (searchInput.isNotBlank()) {
                                        onSearchSubmit(searchInput.trim())
                                    }
                                }
                            )
                        )
                    }

                    if (searchInput.isNotEmpty()) {
                        IconButton(
                            onClick = { searchInput = "" },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Clear,
                                contentDescription = stringResource(R.string.tab_search_clear),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = { onSearchSubmit(searchInput.trim()) },
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primary)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                contentDescription = stringResource(R.string.home_search_go),
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    } else if (onFocusOmnibox != null) {
                        IconButton(
                            onClick = onFocusOmnibox,
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                contentDescription = stringResource(R.string.home_search_go),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // ── Single Quiet AdShield Status Strip ───────────────────────────
            val openShieldAction: () -> Unit = onOpenShield ?: onOpenSettings ?: { viewModel.setSettingsVisible(true) }
            val adBlockModeLabel = when (adBlockMode) {
                AdBlockMode.OFF -> stringResource(R.string.adblock_off)
                AdBlockMode.BALANCED -> stringResource(R.string.adblock_balanced)
                AdBlockMode.AGGRESSIVE -> stringResource(R.string.adblock_aggressive)
            }
            val shieldStatusText = when {
                !adBlockEnabled -> stringResource(R.string.home_shield_status_off)
                trackersBlockedCount > 0 -> stringResource(
                    R.string.home_shield_status_active_count,
                    adBlockModeLabel,
                    trackersBlockedCount
                )
                else -> stringResource(R.string.home_shield_status_active, adBlockModeLabel)
            }

            Surface(
                onClick = openShieldAction,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (adBlockEnabled) Icons.Filled.Shield else Icons.Outlined.Shield,
                        contentDescription = null,
                        tint = if (adBlockEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = shieldStatusText,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Outlined.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(if (isCompactHeight) 16.dp else 22.dp))

            // ── Frameless Minimal Speed Dial Grid ────────────────────────────
            val cols = layoutProfile.speedDialColumns
            val rows = defaultSpeedDialShortcuts.chunked(cols)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                rows.forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowItems.forEach { item ->
                            MinimalSpeedDialItem(
                                site = item,
                                modifier = Modifier.weight(1f),
                                onClick = { onNavigate(item.url) }
                            )
                        }
                        repeat(cols - rowItems.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(if (isCompactHeight) 16.dp else 22.dp))

            // ── Compact Quick Access Row (2x2 on <360dp, 4x1 on >=360dp) ────
            val quickLinks = listOf(
                Triple(Icons.Outlined.Bookmarks, stringResource(R.string.menu_bookmarks)) { viewModel.setBookmarksVisible(true) },
                Triple(Icons.Outlined.History, stringResource(R.string.menu_history)) { viewModel.setHistoryVisible(true) },
                Triple(Icons.AutoMirrored.Outlined.MenuBook, stringResource(R.string.home_quick_reading)) { viewModel.setReadingListVisible(true) },
                Triple(Icons.Outlined.FileDownload, stringResource(R.string.menu_downloads)) { viewModel.setDownloadsVisible(true) }
            )
            val quickColumns = if (layoutProfile.isCompactWidth) 2 else 4
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                quickLinks.chunked(quickColumns).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowItems.forEach { (icon, label, action) ->
                            MinimalQuickLinkButton(
                                icon = icon,
                                label = label,
                                modifier = Modifier.weight(1f),
                                onClick = action
                            )
                        }
                    }
                }
            }

            // ── Optional Recent Bookmarks & History (only when non-empty) ────
            val uniqueRecentBookmarks = remember(bookmarks) {
                bookmarks
                    .distinctBy { it.url.trim().trimEnd('/').lowercase() }
                    .take(3)
                    .map { it.title.ifBlank { it.url } to it.url }
            }
            val uniqueRecentHistory = remember(recentHistory) {
                recentHistory
                    .filterNot { it.url.contains("chromewebstore.google.com/unsupported", ignoreCase = true) }
                    .distinctBy { it.url.trim().trimEnd('/').lowercase() }
                    .take(3)
                    .map { it.title.ifBlank { it.url } to it.url }
            }
            if (uniqueRecentBookmarks.isNotEmpty() || uniqueRecentHistory.isNotEmpty()) {
                Spacer(modifier = Modifier.height(20.dp))
                if (isWide && uniqueRecentBookmarks.isNotEmpty() && uniqueRecentHistory.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        MinimalLinkListSection(
                            title = stringResource(R.string.menu_bookmarks),
                            items = uniqueRecentBookmarks,
                            onNavigate = onNavigate,
                            onViewAll = { viewModel.setBookmarksVisible(true) },
                            modifier = Modifier.weight(1f)
                        )
                        MinimalLinkListSection(
                            title = stringResource(R.string.menu_history),
                            items = uniqueRecentHistory,
                            onNavigate = onNavigate,
                            onViewAll = { viewModel.setHistoryVisible(true) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    if (uniqueRecentBookmarks.isNotEmpty()) {
                        MinimalLinkListSection(
                            title = stringResource(R.string.menu_bookmarks),
                            items = uniqueRecentBookmarks,
                            onNavigate = onNavigate,
                            onViewAll = { viewModel.setBookmarksVisible(true) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (uniqueRecentBookmarks.isNotEmpty() && uniqueRecentHistory.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                    }
                    if (uniqueRecentHistory.isNotEmpty()) {
                        MinimalLinkListSection(
                            title = stringResource(R.string.menu_history),
                            items = uniqueRecentHistory,
                            onNavigate = onNavigate,
                            onViewAll = { viewModel.setHistoryVisible(true) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            DeveloperAiAttributionSection(
                isCompact = true,
                showCardContainer = false
            )

            Spacer(modifier = Modifier.height(28.dp))
        }
    }
}

@Composable
private fun MinimalSpeedDialItem(
    site: SpeedDialShortcut,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = site.monogram,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = SpaceGroteskFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = site.title,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun MinimalQuickLinkButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MinimalLinkListSection(
    title: String,
    items: List<Pair<String, String>>,
    onNavigate: (String) -> Unit,
    onViewAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(
                onClick = onViewAll,
                modifier = Modifier.heightIn(min = 44.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(stringResource(R.string.tab_filter_all), style = MaterialTheme.typography.labelMedium)
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                items.forEachIndexed { idx, (label, url) ->
                    if (idx > 0) {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            modifier = Modifier.padding(horizontal = 14.dp)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { onNavigate(url) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        com.example.manager.SiteIcon(host = url, sizeDp = 18)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = url,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MinimalIncognitoHomePage(
    searchInput: String,
    onSearchInputChange: (String) -> Unit,
    onSearchSubmit: (String) -> Unit,
    onExitIncognito: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ChromeIncognitoBg),
        contentAlignment = Alignment.TopCenter
    ) {
        val layoutProfile = WindowLayoutProfile(maxWidth, maxHeight)
        val isCompactHeight = maxHeight < 520.dp
        val contentMaxWidth = if (layoutProfile.isTabletOrWide) 580.dp else maxWidth

        Column(
            modifier = Modifier
                .widthIn(max = contentMaxWidth)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(
                    horizontal = layoutProfile.horizontalPadding,
                    vertical = if (isCompactHeight) 10.dp else 18.dp
                ),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.VisibilityOff,
                        contentDescription = null,
                        tint = ChromeIncognitoAccent,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.home_incognito_title),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = SpaceGroteskFontFamily,
                            fontWeight = FontWeight.Bold
                        ),
                        color = ChromeIncognitoText
                    )
                }

                TextButton(
                    onClick = onExitIncognito,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = stringResource(R.string.home_regular_tab),
                        color = ChromeIncognitoAccent,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(if (isCompactHeight) 18.dp else 36.dp))

            Text(
                text = stringResource(R.string.home_incognito_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = ChromeIncognitoSubtext,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(18.dp))

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp),
                shape = RoundedCornerShape(16.dp),
                color = ChromeIncognitoOmnibox,
                border = BorderStroke(
                    width = if (isFocused) 1.5.dp else 1.dp,
                    color = if (isFocused) ChromeIncognitoAccent else ChromeIncognitoAccent.copy(alpha = 0.3f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        tint = ChromeIncognitoAccent,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (searchInput.isEmpty()) {
                            Text(
                                text = stringResource(R.string.home_incognito_search_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = ChromeIncognitoSubtext,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = searchInput,
                            onValueChange = onSearchInputChange,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { isFocused = it.isFocused },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = ChromeIncognitoText
                            ),
                            cursorBrush = SolidColor(ChromeIncognitoAccent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    if (searchInput.isNotBlank()) {
                                        onSearchSubmit(searchInput.trim())
                                    }
                                }
                            )
                        )
                    }
                    if (searchInput.isNotEmpty()) {
                        IconButton(
                            onClick = { onSearchSubmit(searchInput.trim()) },
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ChromeIncognitoAccent)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                contentDescription = stringResource(R.string.home_search_go),
                                tint = ChromeIncognitoBg,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(ChromeIncognitoSurface)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.home_incognito_note_1),
                    style = MaterialTheme.typography.bodySmall,
                    color = ChromeIncognitoSubtext
                )
                Text(
                    text = stringResource(R.string.home_incognito_note_2),
                    style = MaterialTheme.typography.bodySmall,
                    color = ChromeIncognitoSubtext
                )
                Text(
                    text = stringResource(R.string.home_incognito_note_3),
                    style = MaterialTheme.typography.bodySmall,
                    color = ChromeIncognitoSubtext
                )
            }
        }
    }
}
