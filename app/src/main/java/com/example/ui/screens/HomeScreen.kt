package com.example.ui.screens

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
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
import com.example.manager.AppAccentPreset
import com.example.manager.DisplayMode
import com.example.ui.components.DeveloperAiAttributionSection
import com.example.ui.components.DolbyAnimatedWaveBadge
import com.example.ui.theme.*
import com.example.ui.viewmodel.BrowserViewModel

private data class BentoSpeedDialSite(
    val title: String,
    val subtitle: String,
    val url: String,
    val letter: String,
    val accentColor: Color
)

private val defaultSpeedDialSites = listOf(
    BentoSpeedDialSite("Google", "Pencarian", "https://www.google.com", "G", GoogleBlue),
    BentoSpeedDialSite("YouTube", "Video & Musik", "https://m.youtube.com", "YT", GoogleRed),
    BentoSpeedDialSite("Wikipedia", "Ensiklopedia", "https://www.wikipedia.org", "W", Color(0xFF475569)),
    BentoSpeedDialSite("GitHub", "Kode & Repo", "https://github.com", "GH", Color(0xFF1E293B)),
    BentoSpeedDialSite("Reddit", "Komunitas", "https://www.reddit.com", "R", Color(0xFFFF4500)),
    BentoSpeedDialSite("DuckDuckGo", "Privasi", "https://duckduckgo.com", "DD", Color(0xFFDE5833)),
    BentoSpeedDialSite("Berita", "Headline", "https://news.google.com", "N", GoogleGreen),
    BentoSpeedDialSite("Translate", "Terjemahan", "https://translate.google.com", "TR", Color(0xFF2563EB))
)

@Composable
private fun accentPresetDisplayName(preset: AppAccentPreset): String = when (preset) {
    AppAccentPreset.COBALT -> stringResource(R.string.accent_preset_cobalt)
    AppAccentPreset.EMERALD -> stringResource(R.string.accent_preset_emerald)
    AppAccentPreset.CORAL -> stringResource(R.string.accent_preset_coral)
    AppAccentPreset.VIOLET -> stringResource(R.string.accent_preset_violet)
    AppAccentPreset.AMBER -> stringResource(R.string.accent_preset_amber)
    AppAccentPreset.MONOCHROME -> stringResource(R.string.accent_preset_monochrome)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    viewModel: BrowserViewModel,
    onNavigate: (String) -> Unit,
    onSearchSubmit: (String) -> Unit,
    onFocusOmnibox: (() -> Unit)? = null,
    onOpenShield: (() -> Unit)? = null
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
    val trackerBlockEnabled by viewModel.trackerBlockEnabled.collectAsState()
    val trackersBlockedCount by viewModel.trackerCookiesBlockedCount.collectAsState()
    val bookmarks by viewModel.bookmarksState.collectAsState()
    val recentHistory by viewModel.historyState.collectAsState()
    val currentAccentPreset by viewModel.accentPreset.collectAsState()
    val currentDynamicColor by viewModel.dynamicColorEnabled.collectAsState()

    if (isIncognito) {
        ModernIncognitoNewTabPage(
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

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        val layoutProfile = WindowLayoutProfile(maxWidth, maxHeight)
        val currentDisplayMode by viewModel.displayMode.collectAsState()
        val isDesktopMode = currentDisplayMode == DisplayMode.DESKTOP
        val isWide = layoutProfile.isTabletOrWide
        val isNarrowHeader = maxWidth < 400.dp
        val isCompactDock = maxWidth < 360.dp
        val isTwoColumnStatus = maxWidth >= 560.dp
        val isCompactHeight = maxHeight < 500.dp
        val contentMaxWidth = if (isWide || isDesktopMode) 920.dp else maxWidth

        val extensionsList by viewModel.extensions.collectAsState()
        val enabledExtCount = remember(extensionsList) { extensionsList.count { it.isEnabled } }
        val dolbyAtmosEnabled by viewModel.dolbyAtmosEnabled.collectAsState()
        val dolbyVisionEnabled by viewModel.dolbyVisionEnabled.collectAsState()
        val dolbyCapabilities by viewModel.dolbyDeviceCapabilities.collectAsState()

        Column(
            modifier = Modifier
                .widthIn(max = contentMaxWidth)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = layoutProfile.horizontalPadding,
                    vertical = if (isCompactHeight) 10.dp else 18.dp
                ),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // ── 2026 Expressive Top Brand & Mode Bar ─────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(AdBlockRadius.md),
                        color = Color(0xFF0B111E),
                        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                        modifier = Modifier.size(42.dp)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_alex_singularity),
                            contentDescription = "AlexBrowser Logo",
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "AdBlock Browser",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = SpaceGroteskFontFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (adBlockEnabled) MaterialTheme.colorScheme.secondary
                                        else MaterialTheme.colorScheme.outline
                                    )
                            )
                            Text(
                                text = if (isDesktopMode) "Desktop Workspace" else "Mobile Bento",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Quick Accent Palette Picker button
                    var showAccentMenu by remember { mutableStateOf(false) }
                    Box {
                        Surface(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                showAccentMenu = true
                            },
                            shape = RoundedCornerShape(AdBlockRadius.md),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("home_accent_picker_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary)
                                        .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = showAccentMenu,
                            onDismissRequest = { showAccentMenu = false },
                            modifier = Modifier.widthIn(min = 216.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.pref_accent_color_title),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            )
                            AppAccentPreset.entries.forEach { preset ->
                                val spec = accentPaletteSpecOf(preset)
                                val isSelected = !currentDynamicColor && currentAccentPreset == preset
                                val presetLabel = accentPresetDisplayName(preset)
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(20.dp)
                                                    .clip(CircleShape)
                                                    .background(spec.swatchPrimary)
                                                    .border(
                                                        width = if (isSelected) 2.dp else 1.dp,
                                                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.White.copy(alpha = 0.3f),
                                                        shape = CircleShape
                                                    )
                                            )
                                            Text(
                                                text = presetLabel,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                            )
                                        }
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
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.setDynamicColorEnabled(false)
                                        viewModel.setAccentPreset(preset)
                                        showAccentMenu = false
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.accent_changed_toast, presetLabel),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                )
                            }
                        }
                    }

                    // M3 Expressive Segmented Mode Pill
                    Surface(
                        shape = RoundedCornerShape(AdBlockRadius.md),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier.padding(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            val isMobileSelected = !isDesktopMode
                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.setDisplayMode(DisplayMode.MOBILE)
                                },
                                shape = RoundedCornerShape(AdBlockRadius.sm),
                                color = if (isMobileSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minWidth = 42.dp, minHeight = 42.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PhoneAndroid,
                                        contentDescription = "Mode Mobile",
                                        tint = if (isMobileSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    if (!isNarrowHeader) {
                                        Text(
                                            text = "Mobile",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = if (isMobileSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }

                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.setDisplayMode(DisplayMode.DESKTOP)
                                },
                                shape = RoundedCornerShape(AdBlockRadius.sm),
                                color = if (isDesktopMode) MaterialTheme.colorScheme.primary else Color.Transparent,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minWidth = 42.dp, minHeight = 42.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DesktopWindows,
                                        contentDescription = "Mode Desktop",
                                        tint = if (isDesktopMode) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    if (!isNarrowHeader) {
                                        Text(
                                            text = "Desktop",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = if (isDesktopMode) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Expressive Obsidian-Violet Incognito Shortcut
                    Surface(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.addNewTab(isPrivate = true)
                        },
                        shape = RoundedCornerShape(AdBlockRadius.md),
                        color = ChromeIncognitoAccentContainer,
                        border = BorderStroke(1.dp, ChromeIncognitoAccent.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("home_incognito_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.VisibilityOff,
                                contentDescription = "Tab Samaran Baru",
                                tint = ChromeIncognitoAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(if (isCompactHeight) 14.dp else 20.dp))

            // ── Expressive Pill Command Search Bar ───────────────────────────
            var showSearchEngineMenu by remember { mutableStateOf(false) }
            val searchBorderColor by animateColorAsState(
                targetValue = if (isSearchFocused) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                animationSpec = tween(180),
                label = "home_search_border"
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 58.dp),
                shape = RoundedCornerShape(AdBlockRadius.pill),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(if (isSearchFocused) 2.dp else 1.dp, searchBorderColor),
                shadowElevation = if (isSearchFocused) 4.dp else 2.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 7.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box {
                        Surface(
                            onClick = { showSearchEngineMenu = true },
                            shape = RoundedCornerShape(AdBlockRadius.pill),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier
                                .heightIn(min = 46.dp)
                                .testTag("home_search_engine_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = "Pilih Mesin Pencari",
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(17.dp)
                                )
                                if (!layoutProfile.isCompactWidth) {
                                    Text(
                                        text = selectedEngine.take(10),
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        maxLines = 1
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Default.ArrowDropDown,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = showSearchEngineMenu,
                            onDismissRequest = { showSearchEngineMenu = false },
                            modifier = Modifier.widthIn(min = 220.dp)
                        ) {
                            com.example.manager.SearchEngine.getAllEngines().forEach { engine ->
                                val isSelected = selectedEngine.equals(engine.engineName, ignoreCase = true)
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                text = engine.engineName,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                            )
                                            if (engine.description.isNotBlank()) {
                                                Text(
                                                    text = engine.description,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    },
                                    trailingIcon = {
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Dipilih",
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
                                            "${engine.engineName} disetel sebagai mesin pencari",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (searchInput.isEmpty()) {
                            Text(
                                text = if (isDesktopMode) "Ketik URL atau cari di $selectedEngine"
                                else "Ketik alamat web atau telusuri...",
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
                            onClick = { searchInput = "" }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Clear,
                                contentDescription = "Bersihkan",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Surface(
                            onClick = { onSearchSubmit(searchInput.trim()) },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(46.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                    contentDescription = "Telusuri",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    } else if (onFocusOmnibox != null) {
                        Surface(
                            onClick = onFocusOmnibox,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                            modifier = Modifier.size(46.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                    contentDescription = "Fokus Bilah Alamat",
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // ── Expressive Bento Quick Actions Row ───────────────────────────
            val quickActions = listOf(
                Triple(Icons.Outlined.Bookmarks, "Bookmark", if (bookmarks.isNotEmpty()) "${bookmarks.size}" else null) to { viewModel.setBookmarksVisible(true) },
                Triple(Icons.Outlined.History, "Riwayat", if (recentHistory.isNotEmpty()) "${recentHistory.size}" else null) to { viewModel.setHistoryVisible(true) },
                Triple(Icons.Outlined.FileDownload, "Unduhan", null) to { viewModel.setDownloadsVisible(true) },
                Triple(Icons.Outlined.Extension, "Ekstensi", if (enabledExtCount > 0) "$enabledExtCount" else null) to { viewModel.setExtensionsHubVisible(true) }
            )
            val dockColumns = if (isCompactDock) 2 else 4
            quickActions.chunked(dockColumns).forEachIndexed { rowIdx, rowItems ->
                if (rowIdx > 0) Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowItems.forEach { (meta, action) ->
                        BentoQuickActionPill(
                            icon = meta.first,
                            label = meta.second,
                            badgeText = meta.third,
                            modifier = Modifier.weight(1f),
                            onClick = action
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // ── Expressive Bento Hero Telemetry Row (AdShield + Dolby) ───────
            val openShieldAction: () -> Unit = onOpenShield ?: { viewModel.setSettingsVisible(true) }

            if (isTwoColumnStatus) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    BentoAdShieldCard(
                        adBlockEnabled = adBlockEnabled,
                        adBlockMode = adBlockMode,
                        trackerBlockEnabled = trackerBlockEnabled,
                        trackersBlockedCount = trackersBlockedCount,
                        onSelectMode = { mode ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.setAdBlockMode(mode)
                        },
                        onClick = openShieldAction,
                        modifier = Modifier.weight(1.25f)
                    )
                    BentoDolbyStudioCard(
                        dolbyAtmosEnabled = dolbyAtmosEnabled,
                        dolbyVisionEnabled = dolbyVisionEnabled,
                        canEnableAtmos = dolbyCapabilities.canEnableAtmos,
                        canEnableVision = dolbyCapabilities.canEnableDolbyVision,
                        onClick = { viewModel.setDolbyDialogVisible(true) },
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                BentoAdShieldCard(
                    adBlockEnabled = adBlockEnabled,
                    adBlockMode = adBlockMode,
                    trackerBlockEnabled = trackerBlockEnabled,
                    trackersBlockedCount = trackersBlockedCount,
                    onSelectMode = { mode ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.setAdBlockMode(mode)
                    },
                    onClick = openShieldAction,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(10.dp))
                BentoDolbyStudioCard(
                    dolbyAtmosEnabled = dolbyAtmosEnabled,
                    dolbyVisionEnabled = dolbyVisionEnabled,
                    canEnableAtmos = dolbyCapabilities.canEnableAtmos,
                    canEnableVision = dolbyCapabilities.canEnableDolbyVision,
                    onClick = { viewModel.setDolbyDialogVisible(true) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // ── Speed Dial Bento Grid ────────────────────────────────────────
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(AdBlockRadius.xl),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Pintasan Cepat",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = SpaceGroteskFontFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Surface(
                            shape = RoundedCornerShape(AdBlockRadius.pill),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = "${defaultSpeedDialSites.size} SITUS",
                                style = MonoBadgeTextStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    val cols = layoutProfile.speedDialColumns
                    val rows = defaultSpeedDialSites.chunked(cols)
                    rows.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowItems.forEach { item ->
                                BentoSpeedDialTile(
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
            }

            // ── Bookmarks & History Modular Bento Panels ─────────────────────
            if (bookmarks.isNotEmpty() || recentHistory.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                if (isWide && bookmarks.isNotEmpty() && recentHistory.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        BookmarksBentoPanel(
                            bookmarks = bookmarks,
                            onNavigate = onNavigate,
                            onViewAll = { viewModel.setBookmarksVisible(true) },
                            modifier = Modifier.weight(1f)
                        )
                        HistoryBentoPanel(
                            history = recentHistory,
                            onNavigate = onNavigate,
                            onViewAll = { viewModel.setHistoryVisible(true) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    if (bookmarks.isNotEmpty()) {
                        BookmarksBentoPanel(
                            bookmarks = bookmarks,
                            onNavigate = onNavigate,
                            onViewAll = { viewModel.setBookmarksVisible(true) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (bookmarks.isNotEmpty() && recentHistory.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                    }
                    if (recentHistory.isNotEmpty()) {
                        HistoryBentoPanel(
                            history = recentHistory,
                            onNavigate = onNavigate,
                            onViewAll = { viewModel.setHistoryVisible(true) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            DeveloperAiAttributionSection(
                isCompact = !isWide,
                showCardContainer = true
            )

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun BentoSpeedDialTile(
    site: BentoSpeedDialSite,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 84.dp),
        shape = RoundedCornerShape(AdBlockRadius.lg),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.38f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 11.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(site.accentColor),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = site.letter,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = SpaceGroteskFontFamily,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White,
                        fontSize = 13.sp
                    ),
                    maxLines = 1
                )
            }

            Spacer(modifier = Modifier.height(7.dp))

            Text(
                text = site.title,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Bold
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = site.subtitle,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun BentoQuickActionPill(
    icon: ImageVector,
    label: String,
    badgeText: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 66.dp),
        shape = RoundedCornerShape(AdBlockRadius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (!badgeText.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = badgeText,
                        style = MonoBadgeTextStyle,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
            }
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun BentoAdShieldCard(
    adBlockEnabled: Boolean,
    adBlockMode: AdBlockMode,
    trackerBlockEnabled: Boolean,
    trackersBlockedCount: Long,
    onSelectMode: (AdBlockMode) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 148.dp),
        shape = RoundedCornerShape(AdBlockRadius.xl),
        color = if (adBlockEnabled) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
        else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (adBlockEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Perisai AdShield",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontFamily = SpaceGroteskFontFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (trackerBlockEnabled) "Blokir iklan, pelacak & pop-up" else "Pemblokir iklan & pop-up",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(AdBlockRadius.pill),
                    color = if (adBlockEnabled) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHighest
                ) {
                    Text(
                        text = if (adBlockEnabled) "AKTIF" else "MATI",
                        style = MonoBadgeTextStyle,
                        color = if (adBlockEnabled) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        maxLines = 1
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Column {
                    Text(
                        text = if (trackersBlockedCount > 0) "$trackersBlockedCount" else "Siap",
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                    Text(
                        text = if (trackersBlockedCount > 0) "pelacak & iklan diblokir" else "perlindungan waktu nyata",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                    contentDescription = "Buka Pengaturan Perisai",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }

            // Inline Expressive Mode Selector Pills
            Surface(
                shape = RoundedCornerShape(AdBlockRadius.md),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    val modes = listOf(
                        AdBlockMode.OFF to "Mati",
                        AdBlockMode.BALANCED to "Seimbang+",
                        AdBlockMode.AGGRESSIVE to "Agresif"
                    )
                    modes.forEach { (mode, label) ->
                        val selected = adBlockMode == mode
                        Surface(
                            onClick = { onSelectMode(mode) },
                            shape = RoundedCornerShape(AdBlockRadius.sm),
                            color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 38.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    ),
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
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
}

@Composable
private fun BentoDolbyStudioCard(
    dolbyAtmosEnabled: Boolean,
    dolbyVisionEnabled: Boolean,
    canEnableAtmos: Boolean,
    canEnableVision: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isAnyActive = dolbyAtmosEnabled || dolbyVisionEnabled
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 148.dp),
        shape = RoundedCornerShape(AdBlockRadius.xl),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (isAnyActive) 1.5.dp else 1.dp,
            color = if (isAnyActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                DolbyAnimatedWaveBadge(isActive = isAnyActive)
                Surface(
                    shape = RoundedCornerShape(AdBlockRadius.pill),
                    color = if (isAnyActive) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = if (isAnyActive) "STUDIO ON" else "AUDIO / HDR",
                        style = MonoBadgeTextStyle,
                        color = if (isAnyActive) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "Dolby Atmos & Vision",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = SpaceGroteskFontFamily,
                    fontWeight = FontWeight.Bold
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(AdBlockRadius.sm),
                    color = if (dolbyAtmosEnabled) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Text(
                            text = "ATMOS",
                            style = MonoBadgeTextStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (dolbyAtmosEnabled) "Aktif" else if (canEnableAtmos) "Siap" else "Off",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (dolbyAtmosEnabled) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(AdBlockRadius.sm),
                    color = if (dolbyVisionEnabled) MaterialTheme.colorScheme.tertiaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Text(
                            text = "VISION",
                            style = MonoBadgeTextStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (dolbyVisionEnabled) "Aktif" else if (canEnableVision) "Siap" else "Off",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (dolbyVisionEnabled) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BookmarksBentoPanel(
    bookmarks: List<com.example.data.BookmarkItem>,
    onNavigate: (String) -> Unit,
    onViewAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(AdBlockRadius.xl),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Bookmarks,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Bookmark Tersimpan",
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = SpaceGroteskFontFamily,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                TextButton(
                    onClick = onViewAll,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(stringResource(R.string.tab_filter_all), style = MaterialTheme.typography.labelMedium)
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            bookmarks.take(3).forEach { bmark ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onNavigate(bmark.url) }
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = bmark.title,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = bmark.url,
                            style = MonoUrlTextStyle.copy(fontSize = 11.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryBentoPanel(
    history: List<com.example.data.HistoryItem>,
    onNavigate: (String) -> Unit,
    onViewAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(AdBlockRadius.xl),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Aktivitas Terakhir",
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = SpaceGroteskFontFamily,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                TextButton(
                    onClick = onViewAll,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(stringResource(R.string.tab_filter_all), style = MaterialTheme.typography.labelMedium)
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            history.take(3).forEach { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onNavigate(item.url) }
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Public,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title.ifBlank { item.url },
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = item.url,
                            style = MonoUrlTextStyle.copy(fontSize = 11.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModernIncognitoNewTabPage(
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
        val isWide = layoutProfile.isTabletOrWide
        val isCompactHeight = maxHeight < 500.dp

        Column(
            modifier = Modifier
                .widthIn(max = if (isWide) 680.dp else maxWidth)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (maxWidth < 340.dp) 12.dp else 20.dp, vertical = if (isCompactHeight) 10.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(AdBlockRadius.pill),
                    color = ChromeIncognitoAccentContainer,
                    border = BorderStroke(1.dp, ChromeIncognitoAccent.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VisibilityOff,
                            contentDescription = null,
                            tint = ChromeIncognitoAccent,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "SESI PRIVAT TERISOLASI",
                            style = MonoBadgeTextStyle,
                            color = ChromeIncognitoText
                        )
                    }
                }

                TextButton(
                    onClick = onExitIncognito,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Public,
                        contentDescription = null,
                        tint = ChromeIncognitoAccent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.home_regular_tab), color = ChromeIncognitoAccent, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(modifier = Modifier.height(if (isCompactHeight) 10.dp else 20.dp))

            Surface(
                modifier = Modifier.size(if (isCompactHeight) 60.dp else 76.dp),
                shape = RoundedCornerShape(AdBlockRadius.xl),
                color = ChromeIncognitoAccentContainer,
                border = BorderStroke(1.5.dp, ChromeIncognitoAccent.copy(alpha = 0.5f))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.VisibilityOff,
                        contentDescription = "Mode Penyamaran",
                        tint = ChromeIncognitoAccent,
                        modifier = Modifier.size(if (isCompactHeight) 30.dp else 36.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "Tab Samaran",
                style = MaterialTheme.typography.displaySmall.copy(
                    fontSize = if (isCompactHeight) 22.sp else 26.sp
                ),
                color = ChromeIncognitoText,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "Penjelajahan terisolasi tanpa jejak lokal",
                style = MaterialTheme.typography.bodySmall,
                color = ChromeIncognitoSubtext,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(18.dp))

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
                shape = RoundedCornerShape(AdBlockRadius.pill),
                color = ChromeIncognitoOmnibox,
                border = BorderStroke(
                    width = if (isFocused) 2.dp else 1.dp,
                    color = if (isFocused) ChromeIncognitoAccent else ChromeIncognitoAccent.copy(alpha = 0.35f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Cari",
                        tint = ChromeIncognitoAccent,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (searchInput.isEmpty()) {
                            Text(
                                "Cari atau ketik URL secara privat",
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
                        Surface(
                            onClick = { onSearchSubmit(searchInput.trim()) },
                            shape = CircleShape,
                            color = ChromeIncognitoAccent,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                    contentDescription = "Telusuri Privat",
                                    tint = ChromeIncognitoBg,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            if (layoutProfile.maxWidth >= 520.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    IncognitoBentoBlock(
                        icon = Icons.Outlined.DeleteSweep,
                        title = "Tidak Disimpan ke Disk",
                        bullets = listOf(
                            "Riwayat penjelajahan dan pencarian",
                            "Penyimpanan DOM (localStorage) dan cookie pihak ketiga",
                            "Data formulir dan jejak sesi"
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    IncognitoBentoBlock(
                        icon = Icons.Outlined.VerifiedUser,
                        title = "Perlindungan Aktif",
                        bullets = listOf(
                            "Blokir pop-up tersembunyi dan pengalihan iklan",
                            "Pemblokir iklan, pelacak, dan anti-fingerprinting",
                            "Isolasi sesi penuh dari tab reguler"
                        ),
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                IncognitoBentoBlock(
                    icon = Icons.Outlined.DeleteSweep,
                    title = "Tidak Disimpan ke Disk",
                    bullets = listOf(
                        "Riwayat penjelajahan dan pencarian",
                        "Penyimpanan DOM (localStorage) dan cookie pihak ketiga",
                        "Data formulir dan jejak sesi"
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(10.dp))
                IncognitoBentoBlock(
                    icon = Icons.Outlined.VerifiedUser,
                    title = "Perlindungan Aktif",
                    bullets = listOf(
                        "Blokir pop-up tersembunyi dan pengalihan iklan",
                        "Pemblokir iklan, pelacak, dan anti-fingerprinting",
                        "Isolasi sesi penuh dari tab reguler"
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun IncognitoBentoBlock(
    icon: ImageVector,
    title: String,
    bullets: List<String>,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(AdBlockRadius.xl),
        color = ChromeIncognitoSurface,
        border = BorderStroke(1.dp, ChromeIncognitoAccent.copy(alpha = 0.2f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(ChromeIncognitoAccentContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = ChromeIncognitoAccent,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = SpaceGroteskFontFamily,
                        fontWeight = FontWeight.Bold
                    ),
                    color = ChromeIncognitoText
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            bullets.forEach { item ->
                Text(
                    text = "•  $item",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = ChromeIncognitoSubtext,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }
        }
    }
}
