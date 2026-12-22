package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.R
import com.example.manager.*
import com.example.ui.viewmodel.BrowserViewModel
import org.json.JSONObject
import java.util.UUID

fun resolveExtensionIcon(iconName: String): ImageVector {
    return when (iconName) {
        "Fullscreen" -> Icons.Outlined.Fullscreen
        "DarkMode" -> Icons.Outlined.DarkMode
        "FastForward" -> Icons.Outlined.FastForward
        "LockOpen" -> Icons.Outlined.LockOpen
        "Speed" -> Icons.Outlined.Speed
        "Cookie" -> Icons.Outlined.Cookie
        "VolumeUp" -> Icons.AutoMirrored.Outlined.VolumeUp
        "Collections" -> Icons.Outlined.Collections
        "MenuBook" -> Icons.AutoMirrored.Outlined.MenuBook
        "Palette" -> Icons.Outlined.Palette
        "Terminal" -> Icons.Outlined.Terminal
        "Security" -> Icons.Outlined.Security
        "AutoAwesome" -> Icons.Outlined.AutoAwesome
        "VpnKey" -> Icons.Outlined.VpnKey
        "Home" -> Icons.Outlined.Home
        else -> Icons.Outlined.Extension
    }
}

fun decodeDataUriToImageBitmap(dataUri: String): ImageBitmap? {
    val trimmed = dataUri.trim()
    if (!trimmed.startsWith("data:image/", ignoreCase = true)) return null
    val base64Marker = ";base64,"
    val idx = trimmed.indexOf(base64Marker, ignoreCase = true)
    if (idx < 0) return null
    return try {
        val b64 = trimmed.substring(idx + base64Marker.length)
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    } catch (_: Throwable) {
        null
    }
}

@Composable
fun ExtensionLogoIcon(
    extension: BrowserExtension,
    size: Dp = 20.dp,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier
) {
    val bitmap = remember(extension.iconDataUri) {
        if (extension.iconDataUri.isNotBlank()) decodeDataUriToImageBitmap(extension.iconDataUri) else null
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = extension.name,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(4.dp))
        )
    } else {
        Icon(
            imageVector = resolveExtensionIcon(extension.iconName),
            contentDescription = extension.name,
            tint = tint,
            modifier = modifier.size(size)
        )
    }
}

fun parseHexColorOrNull(hex: String): Color? {
    val clean = hex.trim()
    if (!clean.startsWith("#")) return null
    return try {
        Color(android.graphics.Color.parseColor(clean))
    } catch (_: Exception) {
        null
    }
}

private fun queryDisplayNameFromUri(context: Context, uri: Uri): String {
    return try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIdx >= 0 && cursor.moveToFirst()) {
                cursor.getString(nameIdx)
            } else null
        } ?: (uri.lastPathSegment ?: "custom_extension.js")
    } catch (_: Exception) {
        uri.lastPathSegment ?: "custom_extension.js"
    }
}

@Composable
fun ChromeExtensionsHubDialog(
    viewModel: BrowserViewModel,
    activeWebView: WebView?,
    activeUrl: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val extensions by viewModel.extensions.collectAsState()

    // 0 = Terpasang, 1 = + Tambah dari Luar (File / URL / Manifest), 2 = Buat / Edit Kode
    var selectedTab by remember { mutableIntStateOf(0) }

    var editingExtensionId by remember { mutableStateOf<String?>(null) }
    var extName by remember { mutableStateOf("") }
    var extVersion by remember { mutableStateOf("1.0.0") }
    var extDesc by remember { mutableStateOf("") }
    var extIcon by remember { mutableStateOf("Extension") }
    var extJsCode by remember { mutableStateOf("") }
    var extCssCode by remember { mutableStateOf("") }
    var extMatchesText by remember { mutableStateOf("*") }
    var extRunAt by remember { mutableStateOf(ExtensionRunAt.DOCUMENT_END) }

    var externalUrlInput by remember { mutableStateOf("") }
    var isDownloadingUrl by remember { mutableStateOf(false) }
    var cwsUrlOrIdInput by remember { mutableStateOf("") }
    var isInstallingCws by remember { mutableStateOf(false) }
    var activePopupExtension by remember { mutableStateOf<BrowserExtension?>(null) }
    var rawPasteInput by remember { mutableStateOf("") }
    var rawPasteFileName by remember { mutableStateOf("custom_script.user.js") }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val fileName = queryDisplayNameFromUri(context, uri)
            viewModel.importExtensionsFromUri(uri, fileName) { count ->
                if (count > 0) {
                    Toast.makeText(
                        context,
                        "Berhasil memasang $count ekstensi dari '$fileName'!",
                        Toast.LENGTH_LONG
                    ).show()
                    selectedTab = 0
                } else {
                    Toast.makeText(
                        context,
                        "File '$fileName' tidak berisi format ekstensi (.js/.user.js/.css/.json/.zip) yang valid",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    fun startCreateNewExtension() {
        editingExtensionId = null
        extName = ""
        extVersion = "1.0.0"
        extDesc = ""
        extIcon = "Extension"
        extJsCode = "(function() {\n  // Tulis kode JavaScript ekstensi Anda di sini\n  console.log('Ekstensi berjalan di ' + location.hostname);\n  return 'Ekstensi Kustom Aktif!';\n})();"
        extCssCode = ""
        extMatchesText = "*"
        extRunAt = ExtensionRunAt.DOCUMENT_END
        selectedTab = 2
    }

    fun startEditExtension(ext: BrowserExtension) {
        editingExtensionId = ext.id
        extName = ext.name
        extVersion = ext.version
        extDesc = ext.description
        extIcon = ext.iconName
        extJsCode = ext.jsCode
        extCssCode = ext.cssCode
        extMatchesText = ext.matches.joinToString(", ")
        extRunAt = ext.runAt
        selectedTab = 2
    }

    val extHubAllowCapture by viewModel.allowScreenRecording.collectAsState()
    val extHubSecurePolicy = com.example.manager.ScreenCaptureGuard.resolveSecureFlagPolicy(extHubAllowCapture)

    activePopupExtension?.let { popupExt ->
        ExtensionPopupDialog(
            extension = popupExt,
            viewModel = viewModel,
            activeWebView = activeWebView,
            activeTabUrl = activeUrl,
            activeTabTitle = activeWebView?.title.orEmpty(),
            allowScreenCapture = extHubAllowCapture,
            onDismiss = { activePopupExtension = null }
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = extHubSecurePolicy
        )
    ) {
        com.example.manager.EnforceDialogWindowCapturePolicy(extHubAllowCapture)
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 20.dp)
                .widthIn(max = 760.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.Extension,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Chrome Extensions & Userscripts",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${extensions.count { it.isEnabled }} aktif dari ${extensions.size} ekstensi • Impor .js / .user.js / .css / .zip",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(
                            onClick = { selectedTab = 1 },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = "Impor dari Luar", fontSize = 12.sp)
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Tutup")
                        }
                    }
                }

                ScrollableTabRow(
                    selectedTabIndex = selectedTab,
                    edgePadding = 16.dp,
                    containerColor = MaterialTheme.colorScheme.surface,
                    divider = { HorizontalDivider(thickness = 0.5.dp) }
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text(text = "Terpasang (${extensions.size})") },
                        icon = { Icon(Icons.Outlined.Extension, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("+ Tambah Ekstensi dari Luar") },
                        icon = { Icon(Icons.Outlined.DriveFolderUpload, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 2,
                        onClick = {
                            if (extName.isBlank() && editingExtensionId == null) {
                                startCreateNewExtension()
                            } else {
                                selectedTab = 2
                            }
                        },
                        text = { Text(if (editingExtensionId != null) "Edit Ekstensi" else "Buat Kode Ekstensi") },
                        icon = { Icon(Icons.Outlined.Code, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(16.dp)
                ) {
                    when (selectedTab) {
                        0 -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                item {
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "Punya file ekstensi atau script dari luar?",
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                                )
                                                Text(
                                                    text = "Impor file .js, .user.js (Tampermonkey), .css, .json, atau paket .zip WebExtension.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Button(
                                                onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                                                modifier = Modifier.testTag("btn_pick_external_extension_file")
                                            ) {
                                                Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(text = "Pilih File")
                                            }
                                        }
                                    }
                                }

                                items(extensions, key = { it.id }) { ext ->
                                    val isCustom = ext.sourceType != ExtensionSourceType.BUILT_IN
                                    val sourceBadgeText = when (ext.sourceType) {
                                        ExtensionSourceType.BUILT_IN -> "Bawaan"
                                        ExtensionSourceType.EXTERNAL_FILE -> "File Eksternal"
                                        ExtensionSourceType.EXTERNAL_URL -> "URL Eksternal"
                                        ExtensionSourceType.CUSTOM_CODE -> "Kustom"
                                    }
                                    val runAtLabel = when (ext.runAt) {
                                        ExtensionRunAt.DOCUMENT_START -> "Auto (Start)"
                                        ExtensionRunAt.DOCUMENT_END -> "Auto (Selesai)"
                                        ExtensionRunAt.MANUAL_ONLY -> "Klik Manual"
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = BorderStroke(
                                            1.dp,
                                            if (ext.isEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                                        )
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Surface(
                                                    shape = RoundedCornerShape(12.dp),
                                                    color = if (ext.isEnabled) MaterialTheme.colorScheme.primaryContainer
                                                    else MaterialTheme.colorScheme.surfaceContainerHighest,
                                                    modifier = Modifier.size(42.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        ExtensionLogoIcon(
                                                            extension = ext,
                                                            size = 24.dp,
                                                            tint = if (ext.isEnabled) MaterialTheme.colorScheme.onPrimaryContainer
                                                            else MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(12.dp))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        Text(
                                                            text = ext.name,
                                                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        Surface(
                                                            shape = RoundedCornerShape(6.dp),
                                                            color = MaterialTheme.colorScheme.secondaryContainer
                                                        ) {
                                                            Text(
                                                                text = if (ext.manifestVersion > 0) "v${ext.version} • MV${ext.manifestVersion}" else "v${ext.version}",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }
                                                    val scopeLabel = if (ext.matches.contains("*")) {
                                                        "Semua Situs (*)"
                                                    } else {
                                                        ext.matches.joinToString(", ")
                                                    }
                                                    val privateLabel = if (ext.allowInPrivate) {
                                                        context.getString(R.string.extension_tab_private_active)
                                                    } else {
                                                        context.getString(R.string.extension_tab_private_inactive)
                                                    }
                                                    Text(
                                                        text = "$sourceBadgeText • $runAtLabel • Target: $scopeLabel • $privateLabel",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.primary
                                                    )
                                                    if (ext.sourceType == ExtensionSourceType.EXTERNAL_FILE && !ext.isSignatureVerified) {
                                                        Surface(
                                                            shape = RoundedCornerShape(6.dp),
                                                            color = MaterialTheme.colorScheme.errorContainer
                                                        ) {
                                                            Text(
                                                                text = stringResource(R.string.ext_unverified_badge),
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.onErrorContainer,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                                var pendingCapabilityConfirm by remember(ext.id) { mutableStateOf(false) }
                                                val hasBroadMatches = ext.matches.any { m ->
                                                    m == "*" || m == "<all_urls>" || m == "*://*/*"
                                                }
                                                val hasSensitiveCaps = ext.sourceType == ExtensionSourceType.EXTERNAL_FILE &&
                                                    (ext.hasProxyPermission || ext.backgroundJs.isNotBlank() || hasBroadMatches)
                                                if (pendingCapabilityConfirm) {
                                                    AlertDialog(
                                                        onDismissRequest = { pendingCapabilityConfirm = false },
                                                        properties = DialogProperties(
                                                            securePolicy = com.example.manager.ScreenCaptureGuard.resolveSecureFlagPolicy(extHubAllowCapture)
                                                        ),
                                                        title = { Text(stringResource(R.string.ext_capability_warning_title)) },
                                                        text = {
                                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                                Text(stringResource(R.string.ext_capability_warning_body, ext.name))
                                                                if (ext.hasProxyPermission) {
                                                                    Text(
                                                                        text = "• " + stringResource(R.string.ext_capability_proxy),
                                                                        style = MaterialTheme.typography.bodySmall
                                                                    )
                                                                }
                                                                if (ext.backgroundJs.isNotBlank()) {
                                                                    Text(
                                                                        text = "• " + stringResource(R.string.ext_capability_background),
                                                                        style = MaterialTheme.typography.bodySmall
                                                                    )
                                                                }
                                                                if (hasBroadMatches) {
                                                                    Text(
                                                                        text = "• " + stringResource(R.string.ext_capability_all_sites),
                                                                        style = MaterialTheme.typography.bodySmall
                                                                    )
                                                                }
                                                            }
                                                        },
                                                        confirmButton = {
                                                            Button(onClick = {
                                                                pendingCapabilityConfirm = false
                                                                viewModel.toggleExtensionEnabled(ext.id)
                                                            }) {
                                                                Text(stringResource(R.string.ext_capability_enable))
                                                            }
                                                        },
                                                        dismissButton = {
                                                            TextButton(onClick = { pendingCapabilityConfirm = false }) {
                                                                Text(stringResource(R.string.action_cancel))
                                                            }
                                                        }
                                                    )
                                                }
                                                Switch(
                                                    checked = ext.isEnabled,
                                                    onCheckedChange = { wantEnable ->
                                                        if (wantEnable && hasSensitiveCaps) {
                                                            pendingCapabilityConfirm = true
                                                        } else {
                                                            viewModel.toggleExtensionEnabled(ext.id)
                                                        }
                                                    }
                                                )
                                            }

                                            if (ext.description.isNotBlank()) {
                                                Text(
                                                    text = ext.description,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }

                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    FilledTonalButton(
                                                        onClick = {
                                                            BrowserExtensionManager.executeExtensionInWebView(
                                                                webView = activeWebView,
                                                                extension = ext,
                                                                isManualTrigger = true
                                                            ) { msg ->
                                                                Toast.makeText(context, "${ext.name}: $msg", Toast.LENGTH_SHORT).show()
                                                            }
                                                        },
                                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                                        modifier = Modifier.height(32.dp)
                                                    ) {
                                                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(15.dp))
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text(text = "Jalankan di Situs Ini", fontSize = 11.sp)
                                                    }

                                                    if (ext.hasPopupUi || ext.hasTheme || ext.hasNewTabOverride) {
                                                        OutlinedButton(
                                                            onClick = { activePopupExtension = ext },
                                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                            modifier = Modifier.height(34.dp)
                                                        ) {
                                                            Icon(
                                                                imageVector = when {
                                                                    ext.hasProxyPermission -> Icons.Outlined.VpnKey
                                                                    ext.hasTheme || ext.hasNewTabOverride -> Icons.Outlined.Palette
                                                                    else -> Icons.Outlined.Extension
                                                                },
                                                                contentDescription = null,
                                                                modifier = Modifier.size(14.dp)
                                                            )
                                                            Spacer(modifier = Modifier.width(4.dp))
                                                            Text(
                                                                text = when {
                                                                    ext.hasProxyPermission -> stringResource(R.string.ext_badge_vpn)
                                                                    ext.hasTheme -> stringResource(R.string.ext_badge_theme)
                                                                    ext.hasNewTabOverride -> stringResource(R.string.ext_badge_newtab)
                                                                    else -> stringResource(R.string.ext_action_open_popup)
                                                                },
                                                                fontSize = 11.sp
                                                            )
                                                        }
                                                    }

                                                    OutlinedButton(
                                                        onClick = {
                                                            viewModel.toggleExtensionPinned(ext.id)
                                                            val msg = if (!ext.isPinnedToToolbar) {
                                                                context.getString(R.string.extension_pinned)
                                                            } else {
                                                                context.getString(R.string.extension_unpinned)
                                                            }
                                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                        },
                                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                        modifier = Modifier.height(32.dp)
                                                    ) {
                                                        Icon(
                                                            imageVector = if (ext.isPinnedToToolbar) Icons.Default.PushPin else Icons.Outlined.PushPin,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(14.dp),
                                                            tint = if (ext.isPinnedToToolbar) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text(if (ext.isPinnedToToolbar) "Tersemat" else "Sematkan", fontSize = 11.sp)
                                                    }
                                                }

                                                Row {
                                                    IconButton(
                                                        onClick = { startEditExtension(ext) },
                                                        modifier = Modifier.size(32.dp)
                                                    ) {
                                                        Icon(Icons.Outlined.Edit, contentDescription = "Edit Kode", modifier = Modifier.size(18.dp))
                                                    }
                                                    if (isCustom) {
                                                        IconButton(
                                                            onClick = {
                                                                viewModel.deleteExtension(ext.id)
                                                                Toast.makeText(
                                                                    context,
                                                                    context.getString(R.string.extension_deleted, ext.name),
                                                                    Toast.LENGTH_SHORT
                                                                ).show()
                                                            },
                                                            modifier = Modifier.size(32.dp)
                                                        ) {
                                                            Icon(
                                                                Icons.Outlined.Delete,
                                                                contentDescription = "Hapus",
                                                                tint = MaterialTheme.colorScheme.error,
                                                                modifier = Modifier.size(18.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        1 -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                // Chrome Web Store Direct Installer Card
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = Icons.Outlined.Extension,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column {
                                                Text(
                                                    text = stringResource(R.string.ext_cws_card_title),
                                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Text(
                                                    text = stringResource(R.string.ext_cws_card_subtitle),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }

                                        OutlinedTextField(
                                            value = cwsUrlOrIdInput,
                                            onValueChange = { cwsUrlOrIdInput = it },
                                            label = { Text(stringResource(R.string.ext_cws_input_label)) },
                                            placeholder = { Text(stringResource(R.string.ext_cws_input_placeholder)) },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Button(
                                                onClick = {
                                                    val parsedId = ChromeWebStoreSupport.extractChromeExtensionId(cwsUrlOrIdInput)
                                                    if (parsedId == null) {
                                                        Toast.makeText(
                                                            context,
                                                            context.getString(R.string.ext_cws_invalid_id_toast),
                                                            Toast.LENGTH_LONG
                                                        ).show()
                                                        return@Button
                                                    }
                                                    isInstallingCws = true
                                                    viewModel.installChromeWebStoreExtension(parsedId) { res ->
                                                        isInstallingCws = false
                                                        res.onSuccess { installed ->
                                                            Toast.makeText(
                                                                context,
                                                                context.getString(R.string.ext_cws_installed_toast, installed.name),
                                                                Toast.LENGTH_LONG
                                                            ).show()
                                                            cwsUrlOrIdInput = ""
                                                            selectedTab = 0
                                                        }.onFailure { err ->
                                                            Toast.makeText(
                                                                context,
                                                                context.getString(R.string.ext_cws_install_failed_toast, err.message ?: ""),
                                                                Toast.LENGTH_LONG
                                                            ).show()
                                                        }
                                                    }
                                                },
                                                enabled = !isInstallingCws,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                            ) {
                                                if (isInstallingCws) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(18.dp),
                                                        strokeWidth = 2.dp,
                                                        color = MaterialTheme.colorScheme.onPrimary
                                                    )
                                                    Spacer(modifier = Modifier.width(8.dp))
                                                    Text(stringResource(R.string.ext_cws_installing))
                                                } else {
                                                    Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(stringResource(R.string.ext_cws_install_button))
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = { viewModel.openChromeWebStore() },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Text(stringResource(R.string.ext_cws_open_store_button))
                                            }
                                        }
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = Icons.Outlined.FolderOpen,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column {
                                                Text(
                                                    text = stringResource(R.string.ext_file_import_title),
                                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Text(
                                                    text = stringResource(R.string.ext_file_import_subtitle),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Button(
                                            onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp)
                                        ) {
                                            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(stringResource(R.string.ext_file_import_button))
                                        }
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = Icons.Outlined.Link,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column {
                                                Text(
                                                    text = "2. Pasang dari URL / Link Eksternal",
                                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Text(
                                                    text = "Masukkan tautan langsung ke file .user.js (GreasyFork / GitHub Raw), .js, .css, atau .json",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }

                                        OutlinedTextField(
                                            value = externalUrlInput,
                                            onValueChange = { externalUrlInput = it },
                                            label = { Text(text = "URL Ekstensi (contoh: https://.../script.user.js)") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )

                                        Button(
                                            onClick = {
                                                if (externalUrlInput.isBlank()) {
                                                    Toast.makeText(context, "Masukkan URL ekstensi terlebih dahulu", Toast.LENGTH_SHORT).show()
                                                    return@Button
                                                }
                                                isDownloadingUrl = true
                                                viewModel.importExtensionsFromUrl(externalUrlInput) { res ->
                                                    isDownloadingUrl = false
                                                    res.onSuccess { count ->
                                                        Toast.makeText(context, "Berhasil mengunduh & memasang $count ekstensi!", Toast.LENGTH_LONG).show()
                                                        externalUrlInput = ""
                                                        selectedTab = 0
                                                    }.onFailure { err ->
                                                        Toast.makeText(context, "Gagal mengunduh: ${err.message}", Toast.LENGTH_LONG).show()
                                                    }
                                                }
                                            },
                                            enabled = !isDownloadingUrl,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            if (isDownloadingUrl) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(18.dp),
                                                    strokeWidth = 2.dp,
                                                    color = MaterialTheme.colorScheme.onPrimary
                                                )
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(text = "Mengunduh & Memasang...")
                                            } else {
                                                Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(text = "Unduh & Pasang dari URL")
                                            }
                                        }
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "3. Tempel Kode Userscript / Manifest JSON",
                                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Text(
                                                    text = "Otomatis mengenali header // ==UserScript==, manifest.json, atau cadangan JSON",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    val json = viewModel.exportExtensionsToJson(onlyCustom = false)
                                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                    val clipLabel = "Chrome_Extensions_Backup"
                                                    clipboard.setPrimaryClip(ClipData.newPlainText(clipLabel, json))
                                                    Toast.makeText(context, "Seluruh ekstensi disalin ke Clipboard (JSON)", Toast.LENGTH_SHORT).show()
                                                }
                                            ) {
                                                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(text = "Ekspor JSON", fontSize = 12.sp)
                                            }
                                        }

                                        OutlinedTextField(
                                            value = rawPasteFileName,
                                            onValueChange = { rawPasteFileName = it },
                                            label = { Text(text = "Nama File / Jenis (.user.js / .css / .json)") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )

                                        OutlinedTextField(
                                            value = rawPasteInput,
                                            onValueChange = { rawPasteInput = it },
                                            label = { Text(text = "Tempel kode // ==UserScript==, CSS, atau JSON di sini") },
                                            minLines = 5,
                                            maxLines = 10,
                                            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                                            modifier = Modifier.fillMaxWidth()
                                        )

                                        Button(
                                            onClick = {
                                                val count = viewModel.importExtensionsFromRawText(rawPasteInput, rawPasteFileName)
                                                if (count > 0) {
                                                    Toast.makeText(context, "Berhasil memasang $count ekstensi!", Toast.LENGTH_SHORT).show()
                                                    rawPasteInput = ""
                                                    selectedTab = 0
                                                } else {
                                                    Toast.makeText(context, "Kode tidak valid atau kosong", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Icon(Icons.Default.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(text = "Pasang Ekstensi dari Kode yang Ditempel")
                                        }
                                    }
                                }
                            }
                        }

                        2 -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = extName,
                                        onValueChange = { extName = it },
                                        label = { Text(text = "Nama Ekstensi") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = extVersion,
                                        onValueChange = { extVersion = it },
                                        label = { Text(text = "Versi") },
                                        singleLine = true,
                                        modifier = Modifier.width(100.dp)
                                    )
                                }

                                OutlinedTextField(
                                    value = extDesc,
                                    onValueChange = { extDesc = it },
                                    label = { Text(text = "Deskripsi Singkat") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )

                                OutlinedTextField(
                                    value = extMatchesText,
                                    onValueChange = { extMatchesText = it },
                                    label = { Text(text = "Target Domain (* untuk semua situs, atau pisahkan koma: youtube.com, google.com)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )

                                Text(
                                    text = "Waktu Eksekusi (Run-At):",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilterChip(
                                        selected = extRunAt == ExtensionRunAt.DOCUMENT_START,
                                        onClick = { extRunAt = ExtensionRunAt.DOCUMENT_START },
                                        label = { Text(text = "Otomatis Awal (document_start)") }
                                    )
                                    FilterChip(
                                        selected = extRunAt == ExtensionRunAt.DOCUMENT_END,
                                        onClick = { extRunAt = ExtensionRunAt.DOCUMENT_END },
                                        label = { Text(text = "Otomatis Selesai (document_end)") }
                                    )
                                    FilterChip(
                                        selected = extRunAt == ExtensionRunAt.MANUAL_ONLY,
                                        onClick = { extRunAt = ExtensionRunAt.MANUAL_ONLY },
                                        label = { Text(text = "Manual saat Diklik") }
                                    )
                                }

                                OutlinedTextField(
                                    value = extJsCode,
                                    onValueChange = { extJsCode = it },
                                    label = { Text(text = "Kode JavaScript (content.js)") },
                                    minLines = 5,
                                    maxLines = 10,
                                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                                    modifier = Modifier.fillMaxWidth()
                                )

                                OutlinedTextField(
                                    value = extCssCode,
                                    onValueChange = { extCssCode = it },
                                    label = { Text(text = "Kode CSS Kustom (style.css - Opsional)") },
                                    minLines = 3,
                                    maxLines = 7,
                                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                                    modifier = Modifier.fillMaxWidth()
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            val tempExt = BrowserExtension(
                                                name = extName.ifBlank { "Test Extension" },
                                                jsCode = extJsCode,
                                                cssCode = extCssCode
                                            )
                                            BrowserExtensionManager.executeExtensionInWebView(
                                                webView = activeWebView,
                                                extension = tempExt,
                                                isManualTrigger = true
                                            ) { msg ->
                                                Toast.makeText(context, "Hasil Uji: $msg", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(text = "Uji di Halaman")
                                    }

                                    Button(
                                        onClick = {
                                            if (extName.isBlank() || (extJsCode.isBlank() && extCssCode.isBlank())) {
                                                Toast.makeText(context, "Isi nama ekstensi serta minimal kode JS atau CSS", Toast.LENGTH_SHORT).show()
                                                return@Button
                                            }
                                            val matchesList = extMatchesText.split(",")
                                                .map { it.trim() }
                                                .filter { it.isNotEmpty() }
                                                .ifEmpty { listOf("*") }

                                            val saved = BrowserExtension(
                                                id = editingExtensionId ?: ("ext_custom_" + UUID.randomUUID().toString().take(8)),
                                                name = extName.trim(),
                                                version = extVersion.trim().ifBlank { "1.0.0" },
                                                description = extDesc.trim().ifBlank { "Ekstensi kustom buatan pengguna" },
                                                author = "User",
                                                iconName = extIcon,
                                                jsCode = extJsCode.trim(),
                                                cssCode = extCssCode.trim(),
                                                matches = matchesList,
                                                runAt = extRunAt,
                                                isEnabled = true,
                                                isPinnedToToolbar = true,
                                                sourceType = ExtensionSourceType.CUSTOM_CODE
                                            )
                                            viewModel.saveOrUpdateExtension(saved)
                                            Toast.makeText(context, "Ekstensi '${saved.name}' berhasil disimpan!", Toast.LENGTH_SHORT).show()
                                            selectedTab = 0
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(text = "Simpan Ekstensi")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ChromeWebStoreInstallBanner(
    isInstalled: Boolean,
    isInstalling: Boolean,
    onInstallClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primaryContainer,
        tonalElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Extension,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(
                        if (isInstalled) R.string.ext_cws_banner_installed_title
                        else R.string.ext_cws_banner_detected_title
                    ),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.ext_cws_banner_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = onInstallClick,
                enabled = !isInstalling,
                modifier = Modifier.heightIn(min = 44.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                if (isInstalling) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Text(
                        text = stringResource(
                            if (isInstalled) R.string.ext_cws_banner_manage
                            else R.string.ext_cws_banner_install
                        ),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                }
            }
        }
    }
}

private const val EXT_POPUP_BRIDGE_PORT = "__alexExtPopupPort"

private fun attachExtensionWebMessageBridge(
    webView: WebView,
    extension: BrowserExtension,
    viewModel: BrowserViewModel?,
    activeWebView: WebView?,
    context: Context,
    onProxyChangeRequested: ((org.json.JSONObject, com.example.manager.ParsedProxySettings) -> Unit)? = null
) {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
    val extKey = extension.chromeStoreId.ifBlank { extension.id }
    val appCtx = context.applicationContext ?: context
    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    try {
        WebViewCompat.removeWebMessageListener(webView, EXT_POPUP_BRIDGE_PORT)
        WebViewCompat.addWebMessageListener(
            webView,
            EXT_POPUP_BRIDGE_PORT,
            setOf("https://extension.local")
        ) { _, message, sourceOrigin, isMainFrame, _ ->
            if (!isMainFrame) return@addWebMessageListener
            if (!sourceOrigin.toString().equals("https://extension.local", ignoreCase = true)) {
                return@addWebMessageListener
            }
            val raw = message.data ?: return@addWebMessageListener
            if (raw.length > 256 * 1024) return@addWebMessageListener
            try {
                val obj = JSONObject(raw)
                val cmd = obj.optString("cmd", "")
                val payload = obj.optJSONObject("payload") ?: JSONObject()
                when (cmd) {
                    "storage_save" -> {
                        val data = payload.optString("data", "")
                        if (data.isNotBlank()) {
                            ExtensionProxyManager.saveExtensionStorageJson(appCtx, extKey, data)
                        }
                    }
                    "proxy_set" -> {
                        if (!extension.hasProxyPermission) return@addWebMessageListener
                        val parsedProxy = ExtensionProxyManager.parseChromeProxyConfig(payload)
                            ?: return@addWebMessageListener
                        mainHandler.post {
                            if (parsedProxy.mode == "direct" || parsedProxy.mode == "system" || parsedProxy.mode == "auto_detect") {
                                ExtensionProxyManager.clearProxyOverride(extension.id) {
                                    Toast.makeText(appCtx, "${extension.name}: Proxy diputuskan", Toast.LENGTH_SHORT).show()
                                }
                            } else if (onProxyChangeRequested != null) {
                                // Require explicit user confirmation before routing WebView traffic through an extension proxy.
                                onProxyChangeRequested(payload, parsedProxy)
                            } else {
                                ExtensionProxyManager.clearProxyOverride(extension.id)
                            }
                        }
                    }
                    "proxy_clear" -> {
                        mainHandler.post {
                            ExtensionProxyManager.clearProxyOverride(extension.id) {
                                Toast.makeText(appCtx, "${extension.name}: Proxy diputuskan", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    "tabs_create" -> {
                        val targetUrl = payload.optString("url", "").trim()
                        if (SecurityGuardEngine.isSafeWebNavigationUrl(targetUrl)) {
                            mainHandler.post {
                                viewModel?.addNewTab(targetUrl)
                            }
                        }
                    }
                    "tabs_update" -> {
                        val targetUrl = payload.optString("url", "").trim()
                        if (SecurityGuardEngine.isSafeWebNavigationUrl(targetUrl)) {
                            mainHandler.post {
                                viewModel?.navigateTo(targetUrl)
                            }
                        }
                    }
                    "tabs_reload" -> {
                        mainHandler.post { viewModel?.reload() }
                    }
                    "execute_script" -> {
                        val code = payload.optString("code", "").trim()
                        if (code.isNotBlank() && activeWebView != null) {
                            mainHandler.post {
                                val dynamicExt = extension.copy(jsCode = code, cssCode = "")
                                BrowserExtensionManager.executeExtensionInWebView(
                                    webView = activeWebView,
                                    extension = dynamicExt,
                                    isManualTrigger = true,
                                    onResult = null
                                )
                            }
                        }
                    }
                    "insert_css" -> {
                        val css = payload.optString("css", "").trim()
                        if (css.isNotBlank() && activeWebView != null) {
                            mainHandler.post {
                                val dynamicExt = extension.copy(jsCode = "", cssCode = css)
                                BrowserExtensionManager.executeExtensionInWebView(
                                    webView = activeWebView,
                                    extension = dynamicExt,
                                    isManualTrigger = true,
                                    onResult = null
                                )
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    } catch (_: Throwable) {}
}

@Composable
fun TopToolbarExtensionStrip(
    viewModel: BrowserViewModel,
    activeWebView: WebView?,
    maxPinnedIcons: Int,
    buttonSize: Dp,
    iconTint: Color,
    accentTint: Color,
    isIncognito: Boolean,
    buttonTestTag: String = "toolbar_extensions_button"
) {
    val context = LocalContext.current
    val extensions by viewModel.extensions.collectAsState()
    val activeProxy by viewModel.activeExtensionProxy.collectAsState()
    var showMenu by remember { mutableStateOf(false) }

    val enabledExtensions = remember(extensions) { extensions.filter { it.isEnabled } }
    val pinnedEnabled = remember(enabledExtensions) {
        enabledExtensions.filter { it.isPinnedToToolbar }.take(maxPinnedIcons.coerceAtLeast(0))
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        pinnedEnabled.forEach { ext ->
            val isVpnActive = activeProxy?.extensionId == ext.id
            Box(
                modifier = Modifier
                    .size(buttonSize)
                    .clip(CircleShape)
                    .clickable {
                        if (ext.hasPopupUi || ext.hasTheme || ext.hasNewTabOverride) {
                            viewModel.openExtensionPopup(ext)
                        } else {
                            BrowserExtensionManager.executeExtensionInWebView(
                                webView = activeWebView,
                                extension = ext,
                                isManualTrigger = true
                            ) { msg ->
                                Toast.makeText(context, "${ext.name}: $msg", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .testTag("toolbar_pinned_ext_${ext.id}"),
                contentAlignment = Alignment.Center
            ) {
                Box(contentAlignment = Alignment.Center) {
                    ExtensionLogoIcon(
                        extension = ext,
                        size = 20.dp,
                        tint = if (isVpnActive) Color(0xFF22C55E) else accentTint
                    )
                    if (isVpnActive) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF22C55E))
                        )
                    }
                }
            }
        }

        Box {
            Box(
                modifier = Modifier
                    .size(buttonSize)
                    .clip(CircleShape)
                    .clickable { showMenu = true }
                    .testTag(buttonTestTag),
                contentAlignment = Alignment.Center
            ) {
                BadgedBox(
                    badge = {
                        if (activeProxy != null) {
                            Badge(containerColor = Color(0xFF22C55E)) {
                                Text(stringResource(R.string.ext_vpn_badge), fontSize = 8.sp, color = Color.White)
                            }
                        } else if (enabledExtensions.isNotEmpty()) {
                            Badge { Text(enabledExtensions.size.toString(), fontSize = 9.sp) }
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Extension,
                        contentDescription = stringResource(R.string.menu_extensions),
                        tint = if (activeProxy != null) Color(0xFF22C55E)
                        else if (enabledExtensions.isNotEmpty()) accentTint
                        else iconTint,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
                properties = com.example.manager.rememberScreenCapturePopupProperties(),
                modifier = Modifier.widthIn(min = 250.dp, max = 310.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.ext_toolbar_menu_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    if (activeProxy != null) {
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = Color(0xFF22C55E).copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = "VPN ON",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFF16A34A),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                activeProxy?.let { proxy ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF22C55E).copy(alpha = 0.12f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = proxy.extensionName,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = proxy.primaryEndpointLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(
                                onClick = {
                                    ExtensionProxyManager.clearProxyOverride(proxy.extensionId)
                                    showMenu = false
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(stringResource(R.string.ext_vpn_disconnect), fontSize = 11.sp)
                            }
                        }
                    }
                }

                HorizontalDivider(thickness = 0.5.dp)

                if (enabledExtensions.isEmpty()) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.ext_toolbar_menu_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        onClick = {
                            showMenu = false
                            viewModel.setExtensionsHubVisible(true)
                        }
                    )
                } else {
                    enabledExtensions.take(8).forEach { ext ->
                        val badgeLabel = when {
                            ext.hasProxyPermission -> stringResource(R.string.ext_badge_vpn)
                            ext.hasTheme -> stringResource(R.string.ext_badge_theme)
                            ext.hasNewTabOverride -> stringResource(R.string.ext_badge_newtab)
                            ext.popupHtml.isNotBlank() -> stringResource(R.string.ext_action_open_popup)
                            else -> null
                        }
                        DropdownMenuItem(
                            leadingIcon = {
                                ExtensionLogoIcon(
                                    extension = ext,
                                    size = 20.dp,
                                    tint = if (activeProxy?.extensionId == ext.id) Color(0xFF22C55E) else MaterialTheme.colorScheme.primary
                                )
                            },
                            text = {
                                Column {
                                    Text(
                                        text = ext.name,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (badgeLabel != null) {
                                        Text(
                                            text = badgeLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            },
                            trailingIcon = {
                                Icon(
                                    imageVector = if (ext.hasPopupUi || ext.hasTheme || ext.hasNewTabOverride) {
                                        Icons.Outlined.OpenInNew
                                    } else {
                                        Icons.Default.PlayArrow
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            onClick = {
                                showMenu = false
                                if (ext.hasPopupUi || ext.hasTheme || ext.hasNewTabOverride) {
                                    viewModel.openExtensionPopup(ext)
                                } else {
                                    BrowserExtensionManager.executeExtensionInWebView(
                                        webView = activeWebView,
                                        extension = ext,
                                        isManualTrigger = true
                                    ) { msg ->
                                        Toast.makeText(context, "${ext.name}: $msg", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        )
                    }
                }

                HorizontalDivider(thickness = 0.5.dp)

                DropdownMenuItem(
                    leadingIcon = {
                        Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    },
                    text = { Text(stringResource(R.string.ext_toolbar_manage_all)) },
                    onClick = {
                        showMenu = false
                        viewModel.setExtensionsHubVisible(true)
                    }
                )
                DropdownMenuItem(
                    leadingIcon = {
                        Icon(Icons.Outlined.Storefront, contentDescription = null, modifier = Modifier.size(18.dp))
                    },
                    text = { Text(stringResource(R.string.ext_toolbar_open_store)) },
                    onClick = {
                        showMenu = false
                        viewModel.openChromeWebStore()
                    }
                )
            }
        }
    }
}

@Composable
fun ExtensionNewTabPageView(
    extension: BrowserExtension,
    viewModel: BrowserViewModel,
    onExitToDefaultHome: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var newTabWebView by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(extension.id) {
        onDispose {
            newTabWebView?.let { wv ->
                runCatching {
                    WebViewCompat.removeWebMessageListener(wv, EXT_POPUP_BRIDGE_PORT)
                    wv.stopLoading()
                    wv.removeAllViews()
                    wv.destroy()
                }
            }
            newTabWebView = null
        }
    }

    val fullHtml = remember(extension.id, extension.newTabHtml) {
        val extKey = extension.chromeStoreId.ifBlank { extension.id }
        val stored = ExtensionProxyManager.loadExtensionStorageJson(context, extKey)
        val shim = ChromeWebStoreSupport.buildWebExtensionApiShim(
            extension = extension,
            activeTabUrl = "chrome://newtab",
            activeTabTitle = extension.name,
            initialStorageJson = stored,
            bridgePortName = EXT_POPUP_BRIDGE_PORT
        )
        val safeShim = shim.replace("</script", "<\\/script", ignoreCase = true)
        val bgScriptBlock = if (extension.backgroundJs.isNotBlank()) {
            val safeBg = extension.backgroundJs.replace("</script", "<\\/script", ignoreCase = true)
            "<script>try{(function(){\n$safeBg\n})();}catch(e){}</script>\n"
        } else ""
        "<script>$safeShim</script>\n$bgScriptBlock${extension.newTabHtml}"
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.domStorageEnabled = false
                    settings.databaseEnabled = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    attachExtensionWebMessageBridge(
                        webView = this,
                        extension = extension,
                        viewModel = viewModel,
                        activeWebView = null,
                        context = ctx
                    )
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: android.webkit.WebResourceRequest?
                        ): Boolean {
                            val target = request?.url?.toString().orEmpty()
                            if (target.startsWith("https://extension.local/", ignoreCase = true)) {
                                return false
                            }
                            if (SecurityGuardEngine.isSafeWebNavigationUrl(target)) {
                                viewModel.navigateTo(target)
                            }
                            return true
                        }
                    }
                    loadDataWithBaseURL(
                        "https://extension.local/",
                        fullHtml,
                        "text/html",
                        "UTF-8",
                        null
                    )
                    newTabWebView = this
                }
            }
        )

        Surface(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(14.dp),
            shape = RoundedCornerShape(99.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
            tonalElevation = 4.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExtensionLogoIcon(extension = extension, size = 16.dp)
                Text(
                    text = stringResource(R.string.ext_home_theme_active, extension.name.take(18)),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1
                )
                TextButton(
                    onClick = onExitToDefaultHome,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    modifier = Modifier.height(26.dp)
                ) {
                    Text(stringResource(R.string.ext_home_theme_default), fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
fun ExtensionPopupDialog(
    extension: BrowserExtension,
    viewModel: BrowserViewModel? = null,
    activeWebView: WebView? = null,
    activeTabUrl: String = "",
    activeTabTitle: String = "",
    allowScreenCapture: Boolean = com.example.manager.LocalAllowScreenCapture.current,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var popupWebView by remember { mutableStateOf<WebView?>(null) }
    val activeProxy by ExtensionProxyManager.activeProxy.collectAsState()
    val isThisProxyActive = activeProxy?.extensionId == extension.id
    var showManualProxyForm by remember { mutableStateOf(extension.hasProxyPermission && extension.popupHtml.isBlank()) }
    var proxyServerInput by remember { mutableStateOf(activeProxy?.takeIf { it.extensionId == extension.id }?.primaryEndpointLabel ?: "") }
    var proxyUserInput by remember { mutableStateOf("") }
    var proxyPassInput by remember { mutableStateOf("") }
    var pendingProxyConfirm by remember { mutableStateOf<Pair<org.json.JSONObject, com.example.manager.ParsedProxySettings>?>(null) }

    pendingProxyConfirm?.let { (rawPayload, parsed) ->
        val endpointDesc = parsed.endpoints.joinToString(", ") { it.toProxyRuleUrl() }.ifBlank { parsed.mode }
        val hasHttpCleartext = parsed.endpoints.any { it.scheme.equals("http", ignoreCase = true) }
        AlertDialog(
            onDismissRequest = { pendingProxyConfirm = null },
            properties = DialogProperties(
                securePolicy = com.example.manager.ScreenCaptureGuard.resolveSecureFlagPolicy(allowScreenCapture)
            ),
            title = { Text(stringResource(R.string.ext_proxy_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.ext_proxy_confirm_body, extension.name, endpointDesc))
                    if (hasHttpCleartext) {
                        Text(
                            text = stringResource(R.string.ext_proxy_confirm_http_warning),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    pendingProxyConfirm = null
                    ExtensionProxyManager.applyChromeProxyConfig(
                        extensionId = extension.id,
                        extensionName = extension.name,
                        configObj = rawPayload
                    ) { _, statusMsg ->
                        Toast.makeText(context, "${extension.name}: $statusMsg", Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Text(stringResource(R.string.ext_proxy_confirm_allow))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingProxyConfirm = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    DisposableEffect(extension.id) {
        onDispose {
            popupWebView?.let { wv ->
                runCatching {
                    WebViewCompat.removeWebMessageListener(wv, EXT_POPUP_BRIDGE_PORT)
                    wv.stopLoading()
                    wv.removeAllViews()
                    wv.destroy()
                }
            }
            popupWebView = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = com.example.manager.ScreenCaptureGuard.resolveSecureFlagPolicy(allowScreenCapture)
        )
    ) {
        com.example.manager.EnforceDialogWindowCapturePolicy(allowScreenCapture)
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .then(
                    if (extension.popupHtml.isNotBlank()) Modifier.fillMaxHeight(0.78f)
                    else Modifier.wrapContentHeight()
                )
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ExtensionLogoIcon(
                        extension = extension,
                        size = 24.dp,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = extension.defaultTitle.ifBlank { extension.name },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.ext_popup_sandbox_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.adshield_action_close)
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp)

                // Real VPN / Proxy Routing Strip for VPN extensions (`proxy` permission)
                if (extension.hasProxyPermission) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = if (isThisProxyActive) Color(0xFF22C55E).copy(alpha = 0.14f)
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            if (isThisProxyActive) Color(0xFF22C55E).copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.VpnKey,
                                        contentDescription = null,
                                        tint = if (isThisProxyActive) Color(0xFF16A34A) else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (isThisProxyActive) {
                                            stringResource(R.string.ext_vpn_connected, activeProxy?.primaryEndpointLabel.orEmpty())
                                        } else {
                                            stringResource(R.string.ext_vpn_disconnected)
                                        },
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (isThisProxyActive) {
                                    FilledTonalButton(
                                        onClick = {
                                            ExtensionProxyManager.clearProxyOverride(extension.id) {
                                                Toast.makeText(context, "VPN/Proxy diputuskan", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Text(stringResource(R.string.ext_vpn_disconnect), fontSize = 11.sp)
                                    }
                                } else {
                                    TextButton(
                                        onClick = { showManualProxyForm = !showManualProxyForm },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Text(
                                            text = if (showManualProxyForm) "Sembunyikan" else "Proxy Manual",
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }

                            if (showManualProxyForm && !isThisProxyActive) {
                                Text(
                                    text = stringResource(R.string.ext_vpn_manual_title),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = proxyServerInput,
                                    onValueChange = { proxyServerInput = it },
                                    placeholder = { Text(stringResource(R.string.ext_vpn_server_placeholder), fontSize = 12.sp) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = proxyUserInput,
                                        onValueChange = { proxyUserInput = it },
                                        placeholder = { Text(stringResource(R.string.ext_vpn_username_placeholder), fontSize = 11.sp) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = proxyPassInput,
                                        onValueChange = { proxyPassInput = it },
                                        placeholder = { Text(stringResource(R.string.ext_vpn_password_placeholder), fontSize = 11.sp) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Button(
                                    onClick = {
                                        val ep = ExtensionProxyManager.parseManualProxyEndpoint(proxyServerInput)
                                        if (ep == null) {
                                            Toast.makeText(
                                                context,
                                                "Format server tidak valid (contoh: https://host:443 atau socks5://host:1080)",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        } else {
                                            ExtensionProxyManager.applyEndpoints(
                                                extensionId = extension.id,
                                                extensionName = extension.name,
                                                endpoints = listOf(ep),
                                                username = proxyUserInput.trim(),
                                                password = proxyPassInput
                                            ) { _, msg ->
                                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Outlined.VpnKey, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.ext_vpn_connect))
                                }
                            }
                        }
                    }
                }

                if (extension.popupHtml.isNotBlank()) {
                    val fullHtml = remember(extension.id, extension.popupHtml, activeTabUrl) {
                        val extKey = extension.chromeStoreId.ifBlank { extension.id }
                        val stored = ExtensionProxyManager.loadExtensionStorageJson(context, extKey)
                        val shim = ChromeWebStoreSupport.buildWebExtensionApiShim(
                            extension = extension,
                            activeTabUrl = activeTabUrl,
                            activeTabTitle = activeTabTitle,
                            initialStorageJson = stored,
                            bridgePortName = EXT_POPUP_BRIDGE_PORT
                        )
                        val safeShim = shim.replace("</script", "<\\/script", ignoreCase = true)
                        val bgBlock = if (extension.backgroundJs.isNotBlank()) {
                            val safeBg = extension.backgroundJs.replace("</script", "<\\/script", ignoreCase = true)
                            "<script>try{(function(){\n$safeBg\n})();}catch(e){}</script>\n"
                        } else ""
                        "<script>$safeShim</script>\n$bgBlock${extension.popupHtml}"
                    }

                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.domStorageEnabled = false
                                settings.databaseEnabled = false
                                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                attachExtensionWebMessageBridge(
                                    webView = this,
                                    extension = extension,
                                    viewModel = viewModel,
                                    activeWebView = activeWebView,
                                    context = ctx,
                                    onProxyChangeRequested = { rawPayload, parsed ->
                                        pendingProxyConfirm = rawPayload to parsed
                                    }
                                )
                                webViewClient = object : android.webkit.WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: android.webkit.WebResourceRequest?
                                    ): Boolean {
                                        val target = request?.url?.toString().orEmpty()
                                        if (target.startsWith("https://extension.local/", ignoreCase = true)) {
                                            return false
                                        }
                                        if (SecurityGuardEngine.isSafeWebNavigationUrl(target)) {
                                            viewModel?.addNewTab(target)
                                            onDismiss()
                                        }
                                        return true
                                    }
                                }
                                loadDataWithBaseURL(
                                    "https://extension.local/",
                                    fullHtml,
                                    "text/html",
                                    "UTF-8",
                                    null
                                )
                                popupWebView = this
                            }
                        }
                    )
                } else {
                    // Clean native feature panel for Theme / New Tab / Content-Script extensions without HTML popup
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (extension.description.isNotBlank()) {
                            Text(
                                text = extension.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (extension.hasTheme) {
                            val bgPreview = parseHexColorOrNull(extension.themeNtpBgColor) ?: MaterialTheme.colorScheme.surfaceContainerHigh
                            val textPreview = parseHexColorOrNull(extension.themeNtpTextColor) ?: MaterialTheme.colorScheme.onSurface
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = bgPreview,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(72.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = stringResource(R.string.ext_home_theme_active, extension.name),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = textPreview
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (extension.jsCode.isNotBlank() || extension.cssCode.isNotBlank()) {
                                Button(
                                    onClick = {
                                        BrowserExtensionManager.executeExtensionInWebView(
                                            webView = activeWebView,
                                            extension = extension,
                                            isManualTrigger = true
                                        ) { msg ->
                                            Toast.makeText(context, "${extension.name}: $msg", Toast.LENGTH_SHORT).show()
                                        }
                                        onDismiss()
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.ext_popup_run_on_page))
                                }
                            }
                            if (viewModel != null) {
                                OutlinedButton(
                                    onClick = {
                                        viewModel.toggleExtensionEnabled(extension.id)
                                        onDismiss()
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (extension.isEnabled) "Nonaktifkan" else "Aktifkan")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
