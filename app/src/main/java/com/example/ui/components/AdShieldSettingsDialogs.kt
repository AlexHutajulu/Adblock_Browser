package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.example.R
import com.example.manager.FilterListManager
import com.example.manager.LinkBlacklistAddResult
import com.example.manager.LinkBlacklistMatcher
import com.example.manager.LinkBlacklistValidationError
import com.yourbrowser.adblock.AdGuardDnsFilter
import com.yourbrowser.adblock.DohProvider

@Composable
fun dohProviderDisplayName(provider: DohProvider): String = when (provider) {
    DohProvider.ADGUARD_DEFAULT -> stringResource(R.string.doh_provider_adguard_default)
    DohProvider.ADGUARD_FAMILY -> stringResource(R.string.doh_provider_adguard_family)
    DohProvider.CLOUDFLARE_SECURITY -> stringResource(R.string.doh_provider_cloudflare_security)
    DohProvider.QUAD9 -> stringResource(R.string.doh_provider_quad9)
    DohProvider.MULLVAD_ADBLOCK -> stringResource(R.string.doh_provider_mullvad_adblock)
    DohProvider.CUSTOM -> stringResource(R.string.doh_provider_custom)
}

@Composable
private fun dohProviderSubtitle(provider: DohProvider): String = when (provider) {
    DohProvider.ADGUARD_DEFAULT -> stringResource(R.string.doh_provider_adguard_default_desc)
    DohProvider.ADGUARD_FAMILY -> stringResource(R.string.doh_provider_adguard_family_desc)
    DohProvider.CLOUDFLARE_SECURITY -> stringResource(R.string.doh_provider_cloudflare_security_desc)
    DohProvider.QUAD9 -> stringResource(R.string.doh_provider_quad9_desc)
    DohProvider.MULLVAD_ADBLOCK -> stringResource(R.string.doh_provider_mullvad_adblock_desc)
    DohProvider.CUSTOM -> stringResource(R.string.doh_provider_custom_desc)
}

@Composable
fun DohProviderDialog(
    currentProvider: DohProvider,
    currentCustomUrl: String,
    onSave: (DohProvider, String) -> Boolean,
    onDismiss: () -> Unit
) {
    var selectedProvider by remember(currentProvider) { mutableStateOf(currentProvider) }
    var customUrlInput by remember(currentCustomUrl) { mutableStateOf(currentCustomUrl) }
    var showUrlError by remember { mutableStateOf(false) }

    val allowCapture = com.example.manager.LocalAllowScreenCapture.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = com.example.manager.ScreenCaptureGuard.resolveSecureFlagPolicy(allowCapture)
        )
    ) {
        com.example.manager.EnforceDialogWindowCapturePolicy(allowCapture)
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 520.dp)
                .heightIn(max = 680.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Dns,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.doh_dialog_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.doh_dialog_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.adshield_action_close)
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DohProvider.entries.forEach { provider ->
                        val isSelected = selectedProvider == provider
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    selectedProvider = provider
                                    showUrlError = false
                                },
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            },
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = {
                                        selectedProvider = provider
                                        showUrlError = false
                                    }
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = dohProviderDisplayName(provider),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                    )
                                    Text(
                                        text = dohProviderSubtitle(provider),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (provider.defaultUrl.isNotEmpty()) {
                                        Text(
                                            text = provider.defaultUrl,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (selectedProvider == DohProvider.CUSTOM) {
                        Spacer(Modifier.height(4.dp))
                        OutlinedTextField(
                            value = customUrlInput,
                            onValueChange = {
                                customUrlInput = it
                                showUrlError = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.doh_custom_url_label)) },
                            placeholder = { Text(stringResource(R.string.doh_custom_url_placeholder)) },
                            singleLine = true,
                            isError = showUrlError,
                            supportingText = {
                                Text(
                                    text = if (showUrlError) {
                                        stringResource(R.string.doh_custom_url_invalid)
                                    } else {
                                        stringResource(R.string.doh_custom_url_hint)
                                    }
                                )
                            }
                        )
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.doh_tls13_security_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_cancel))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (selectedProvider == DohProvider.CUSTOM &&
                                !AdGuardDnsFilter.isValidCustomDohUrl(customUrlInput, resolveDns = false)
                            ) {
                                showUrlError = true
                                return@Button
                            }
                            if (onSave(selectedProvider, customUrlInput.trim())) {
                                onDismiss()
                            } else {
                                showUrlError = true
                            }
                        }
                    ) {
                        Text(stringResource(R.string.action_save))
                    }
                }
            }
        }
    }
}

private enum class AdShieldRuleTab {
    BLACKLIST,
    WHITELIST,
    ZAPPER,
    CUSTOM_FILTERS
}

@Composable
fun LinkBlacklistDialog(
    blacklistedLinks: List<String>,
    onAddBlacklistedLink: (String, Boolean) -> LinkBlacklistAddResult,
    onRemoveBlacklistedLink: (String) -> Unit,
    onClearAllBlacklistedLinks: () -> Unit,
    securePolicy: SecureFlagPolicy = com.example.manager.rememberScreenCaptureSecurePolicy(),
    onDismiss: () -> Unit
) {
    val allowCapture = securePolicy == SecureFlagPolicy.SecureOff
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = securePolicy
        )
    ) {
        com.example.manager.EnforceDialogWindowCapturePolicy(allowCapture)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .fillMaxHeight(0.86f)
                    .heightIn(max = 680.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.LinkOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.blacklist_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.blacklist_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.adshield_action_close)
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        LinkBlacklistContent(
                            blacklistedLinks = blacklistedLinks,
                            onAddBlacklistedLink = onAddBlacklistedLink,
                            onRemoveBlacklistedLink = onRemoveBlacklistedLink,
                            onClearAllBlacklistedLinks = onClearAllBlacklistedLinks
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LinkBlacklistContent(
    blacklistedLinks: List<String>,
    onAddBlacklistedLink: (String, Boolean) -> LinkBlacklistAddResult,
    onRemoveBlacklistedLink: (String) -> Unit,
    onClearAllBlacklistedLinks: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    var linkInput by remember { mutableStateOf("") }
    var blockWholeDomain by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<LinkBlacklistValidationError?>(null) }
    var searchQuery by remember { mutableStateOf("") }

    val previewRule = remember(linkInput, blockWholeDomain) {
        if (linkInput.isBlank()) null else LinkBlacklistMatcher.previewRule(linkInput, blockWholeDomain)
    }

    val filteredLinks = remember(blacklistedLinks, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) blacklistedLinks else blacklistedLinks.filter { it.contains(q, ignoreCase = true) }
    }

    fun submitInput() {
        when (val result = onAddBlacklistedLink(linkInput, blockWholeDomain)) {
            is LinkBlacklistAddResult.Added -> {
                linkInput = ""
                validationError = null
                Toast.makeText(
                    context,
                    context.getString(R.string.blacklist_added_toast, result.normalizedRule),
                    Toast.LENGTH_SHORT
                ).show()
            }
            is LinkBlacklistAddResult.Rejected -> {
                validationError = result.error
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = linkInput,
            onValueChange = {
                linkInput = it
                validationError = null
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.blacklist_input_label)) },
            placeholder = { Text(stringResource(R.string.blacklist_input_placeholder)) },
            singleLine = true,
            isError = validationError != null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submitInput() }),
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (linkInput.isNotEmpty()) {
                        IconButton(onClick = {
                            linkInput = ""
                            validationError = null
                        }) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.blacklist_clear_input_cd),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    IconButton(onClick = {
                        val clipText = clipboardManager.getText()?.text?.trim().orEmpty()
                        if (clipText.isNotEmpty()) {
                            linkInput = clipText
                            validationError = null
                        } else {
                            Toast.makeText(
                                context,
                                context.getString(R.string.blacklist_clipboard_empty),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }) {
                        Icon(
                            imageVector = Icons.Outlined.ContentPaste,
                            contentDescription = stringResource(R.string.blacklist_paste_cd),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            },
            supportingText = validationError?.let { err ->
                {
                    Text(
                        when (err) {
                            LinkBlacklistValidationError.EMPTY -> stringResource(R.string.blacklist_err_empty)
                            LinkBlacklistValidationError.INVALID_URL -> stringResource(R.string.blacklist_err_invalid)
                            LinkBlacklistValidationError.UNSUPPORTED_SCHEME -> stringResource(R.string.blacklist_err_scheme)
                            LinkBlacklistValidationError.DUPLICATE -> stringResource(R.string.blacklist_err_duplicate)
                            LinkBlacklistValidationError.LIMIT_REACHED -> stringResource(R.string.blacklist_err_limit)
                        }
                    )
                }
            }
        )

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = !blockWholeDomain,
                onClick = {
                    blockWholeDomain = false
                    validationError = null
                },
                label = {
                    Text(
                        text = stringResource(R.string.blacklist_mode_link),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
            FilterChip(
                selected = blockWholeDomain,
                onClick = {
                    blockWholeDomain = true
                    validationError = null
                },
                label = {
                    Text(
                        text = stringResource(R.string.blacklist_mode_domain),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
            Spacer(Modifier.weight(1f))
            FilledTonalButton(onClick = { submitInput() }) {
                Icon(
                    imageVector = Icons.Outlined.Block,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.blacklist_action_block))
            }
        }

        if (previewRule != null) {
            val isDomainRule = LinkBlacklistMatcher.isDomainOnlyRule(previewRule)
            Spacer(Modifier.height(6.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
            ) {
                Text(
                    text = if (isDomainRule) {
                        stringResource(R.string.blacklist_preview_domain, previewRule)
                    } else {
                        stringResource(R.string.blacklist_preview_link, previewRule)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        if (blacklistedLinks.size > 4) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.blacklist_search_placeholder)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.blacklist_clear_input_cd),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                } else null,
                singleLine = true
            )
            Spacer(Modifier.height(8.dp))
        }

        if (blacklistedLinks.isEmpty()) {
            AdShieldEmptyState(
                icon = Icons.Outlined.LinkOff,
                text = stringResource(R.string.blacklist_empty)
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.blacklist_count_header, blacklistedLinks.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(onClick = onClearAllBlacklistedLinks) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteSweep,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.adshield_clear_all))
                }
            }

            if (filteredLinks.isEmpty()) {
                AdShieldEmptyState(
                    icon = Icons.Outlined.Search,
                    text = stringResource(R.string.blacklist_search_empty)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filteredLinks, key = { it }) { rule ->
                        val isDomainRule = LinkBlacklistMatcher.isDomainOnlyRule(rule)
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (isDomainRule) Icons.Outlined.Language else Icons.Outlined.LinkOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = rule,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (isDomainRule) {
                                            stringResource(R.string.blacklist_badge_domain)
                                        } else {
                                            stringResource(R.string.blacklist_badge_url)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { onRemoveBlacklistedLink(rule) }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = stringResource(R.string.action_delete),
                                        tint = MaterialTheme.colorScheme.error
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

@Composable
fun AdShieldRulesDialog(
    whitelistedDomains: Set<String>,
    zapperRulesByDomain: Map<String, List<String>>,
    customAbpRules: List<String>,
    blacklistedLinks: List<String> = emptyList(),
    onAddBlacklistedLink: (String, Boolean) -> LinkBlacklistAddResult = { _, _ ->
        LinkBlacklistAddResult.Rejected(LinkBlacklistValidationError.INVALID_URL)
    },
    onRemoveBlacklistedLink: (String) -> Unit = {},
    onClearAllBlacklistedLinks: () -> Unit = {},
    onAddWhitelistDomain: (String) -> Boolean,
    onRemoveWhitelistDomain: (String) -> Unit,
    onClearAllWhitelist: () -> Unit,
    onRemoveZapperRule: (String, String) -> Unit,
    onClearZapperForHost: (String) -> Unit,
    onClearAllZapper: () -> Unit,
    onAddCustomAbpRule: (String) -> FilterListManager.CustomRuleValidationError?,
    onRemoveCustomAbpRule: (String) -> Unit,
    onClearAllCustomAbpRules: () -> Unit,
    onDismiss: () -> Unit
) {
    var activeTab by remember { mutableStateOf(AdShieldRuleTab.BLACKLIST) }
    var domainInput by remember { mutableStateOf("") }
    var domainError by remember { mutableStateOf(false) }
    var filterRuleInput by remember { mutableStateOf("") }
    var filterRuleError by remember { mutableStateOf<FilterListManager.CustomRuleValidationError?>(null) }

    val sortedWhitelist = remember(whitelistedDomains) { whitelistedDomains.sorted() }
    val totalZapperCount = remember(zapperRulesByDomain) { zapperRulesByDomain.values.sumOf { it.size } }

    val allowCapture = com.example.manager.LocalAllowScreenCapture.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = com.example.manager.ScreenCaptureGuard.resolveSecureFlagPolicy(allowCapture)
        )
    ) {
        com.example.manager.EnforceDialogWindowCapturePolicy(allowCapture)
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.86f)
                .widthIn(max = 600.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.adshield_rules_dialog_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.adshield_rules_dialog_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.adshield_action_close)
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AdShieldTabPill(
                        modifier = Modifier.weight(1f),
                        label = stringResource(R.string.adshield_tab_blacklist, blacklistedLinks.size),
                        icon = Icons.Outlined.LinkOff,
                        selected = activeTab == AdShieldRuleTab.BLACKLIST,
                        onClick = { activeTab = AdShieldRuleTab.BLACKLIST }
                    )
                    AdShieldTabPill(
                        modifier = Modifier.weight(1f),
                        label = stringResource(R.string.adshield_tab_whitelist, sortedWhitelist.size),
                        icon = Icons.Outlined.Block,
                        selected = activeTab == AdShieldRuleTab.WHITELIST,
                        onClick = { activeTab = AdShieldRuleTab.WHITELIST }
                    )
                    AdShieldTabPill(
                        modifier = Modifier.weight(1f),
                        label = stringResource(R.string.adshield_tab_zapper, totalZapperCount),
                        icon = Icons.Outlined.Bolt,
                        selected = activeTab == AdShieldRuleTab.ZAPPER,
                        onClick = { activeTab = AdShieldRuleTab.ZAPPER }
                    )
                    AdShieldTabPill(
                        modifier = Modifier.weight(1f),
                        label = stringResource(R.string.adshield_tab_custom_filters, customAbpRules.size),
                        icon = Icons.Outlined.Code,
                        selected = activeTab == AdShieldRuleTab.CUSTOM_FILTERS,
                        onClick = { activeTab = AdShieldRuleTab.CUSTOM_FILTERS }
                    )
                }

                Spacer(Modifier.height(14.dp))

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (activeTab) {
                        AdShieldRuleTab.BLACKLIST -> {
                            LinkBlacklistContent(
                                blacklistedLinks = blacklistedLinks,
                                onAddBlacklistedLink = onAddBlacklistedLink,
                                onRemoveBlacklistedLink = onRemoveBlacklistedLink,
                                onClearAllBlacklistedLinks = onClearAllBlacklistedLinks
                            )
                        }

                        AdShieldRuleTab.WHITELIST -> {
                            Column(modifier = Modifier.fillMaxSize()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = domainInput,
                                        onValueChange = {
                                            domainInput = it
                                            domainError = false
                                        },
                                        modifier = Modifier.weight(1f),
                                        label = { Text(stringResource(R.string.adshield_whitelist_input_label)) },
                                        placeholder = { Text(stringResource(R.string.adshield_whitelist_input_placeholder)) },
                                        singleLine = true,
                                        isError = domainError,
                                        supportingText = if (domainError) {
                                            { Text(stringResource(R.string.adshield_whitelist_invalid_domain)) }
                                        } else null
                                    )
                                    FilledTonalButton(
                                        onClick = {
                                            if (onAddWhitelistDomain(domainInput)) {
                                                domainInput = ""
                                                domainError = false
                                            } else {
                                                domainError = true
                                            }
                                        },
                                        modifier = Modifier.padding(top = 8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.adshield_action_add))
                                    }
                                }

                                Spacer(Modifier.height(8.dp))

                                if (sortedWhitelist.isEmpty()) {
                                    AdShieldEmptyState(
                                        icon = Icons.Outlined.Block,
                                        text = stringResource(R.string.adshield_whitelist_empty)
                                    )
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        TextButton(onClick = onClearAllWhitelist) {
                                            Icon(
                                                imageVector = Icons.Outlined.DeleteSweep,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.adshield_clear_all))
                                        }
                                    }
                                    LazyColumn(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        items(sortedWhitelist, key = { it }) { domain ->
                                            Surface(
                                                modifier = Modifier.fillMaxWidth(),
                                                shape = RoundedCornerShape(12.dp),
                                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.CheckCircle,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                    Spacer(Modifier.width(10.dp))
                                                    Text(
                                                        text = domain,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        modifier = Modifier.weight(1f),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    IconButton(onClick = { onRemoveWhitelistDomain(domain) }) {
                                                        Icon(
                                                            imageVector = Icons.Outlined.Delete,
                                                            contentDescription = stringResource(R.string.action_delete),
                                                            tint = MaterialTheme.colorScheme.error
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AdShieldRuleTab.ZAPPER -> {
                            Column(modifier = Modifier.fillMaxSize()) {
                                if (zapperRulesByDomain.isEmpty()) {
                                    AdShieldEmptyState(
                                        icon = Icons.Outlined.Bolt,
                                        text = stringResource(R.string.adshield_zapper_empty)
                                    )
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        TextButton(onClick = onClearAllZapper) {
                                            Icon(
                                                imageVector = Icons.Outlined.DeleteSweep,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.adshield_clear_all))
                                        }
                                    }
                                    val domainEntries = remember(zapperRulesByDomain) {
                                        zapperRulesByDomain.entries.toList()
                                    }
                                    LazyColumn(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        items(domainEntries, key = { it.key }) { (host, selectors) ->
                                            Surface(
                                                modifier = Modifier.fillMaxWidth(),
                                                shape = RoundedCornerShape(14.dp),
                                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                                border = BorderStroke(
                                                    1.dp,
                                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                                )
                                            ) {
                                                Column(modifier = Modifier.padding(12.dp)) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(
                                                            text = host,
                                                            style = MaterialTheme.typography.titleSmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                            modifier = Modifier.weight(1f),
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        TextButton(onClick = { onClearZapperForHost(host) }) {
                                                            Text(stringResource(R.string.adshield_zapper_clear_host))
                                                        }
                                                    }
                                                    HorizontalDivider(
                                                        modifier = Modifier.padding(vertical = 4.dp),
                                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                                    )
                                                    selectors.forEach { selector ->
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(vertical = 4.dp),
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Text(
                                                                text = selector,
                                                                style = MaterialTheme.typography.bodySmall.copy(
                                                                    fontFamily = FontFamily.Monospace
                                                                ),
                                                                color = MaterialTheme.colorScheme.onSurface,
                                                                modifier = Modifier.weight(1f),
                                                                maxLines = 2,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                            IconButton(
                                                                onClick = { onRemoveZapperRule(host, selector) },
                                                                modifier = Modifier.size(36.dp)
                                                            ) {
                                                                Icon(
                                                                    imageVector = Icons.Outlined.Delete,
                                                                    contentDescription = stringResource(R.string.action_delete),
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
                        }

                        AdShieldRuleTab.CUSTOM_FILTERS -> {
                            Column(modifier = Modifier.fillMaxSize()) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)
                                ) {
                                    Text(
                                        text = stringResource(R.string.adshield_custom_filter_syntax_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }

                                Spacer(Modifier.height(10.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = filterRuleInput,
                                        onValueChange = {
                                            filterRuleInput = it
                                            filterRuleError = null
                                        },
                                        modifier = Modifier.weight(1f),
                                        label = { Text(stringResource(R.string.adshield_custom_filter_input_label)) },
                                        placeholder = { Text(stringResource(R.string.adshield_custom_filter_input_placeholder)) },
                                        singleLine = true,
                                        isError = filterRuleError != null,
                                        supportingText = filterRuleError?.let { err ->
                                            {
                                                val errRes = when (err) {
                                                    FilterListManager.CustomRuleValidationError.EMPTY ->
                                                        R.string.adshield_custom_filter_err_empty
                                                    FilterListManager.CustomRuleValidationError.TOO_LONG ->
                                                        R.string.adshield_custom_filter_err_too_long
                                                    FilterListManager.CustomRuleValidationError.UNSAFE_SYNTAX ->
                                                        R.string.adshield_custom_filter_err_unsafe
                                                    FilterListManager.CustomRuleValidationError.UNSAFE_COSMETIC_SELECTOR ->
                                                        R.string.adshield_custom_filter_err_cosmetic
                                                    FilterListManager.CustomRuleValidationError.UNPARSEABLE ->
                                                        R.string.adshield_custom_filter_err_unparseable
                                                }
                                                Text(stringResource(errRes))
                                            }
                                        }
                                    )
                                    FilledTonalButton(
                                        onClick = {
                                            val err = onAddCustomAbpRule(filterRuleInput)
                                            if (err == null) {
                                                filterRuleInput = ""
                                                filterRuleError = null
                                            } else {
                                                filterRuleError = err
                                            }
                                        },
                                        modifier = Modifier.padding(top = 8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.adshield_action_add))
                                    }
                                }

                                Spacer(Modifier.height(8.dp))

                                if (customAbpRules.isEmpty()) {
                                    AdShieldEmptyState(
                                        icon = Icons.Outlined.Code,
                                        text = stringResource(R.string.adshield_custom_filter_empty)
                                    )
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        TextButton(onClick = onClearAllCustomAbpRules) {
                                            Icon(
                                                imageVector = Icons.Outlined.DeleteSweep,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.adshield_clear_all))
                                        }
                                    }
                                    LazyColumn(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        items(customAbpRules, key = { it }) { rule ->
                                            Surface(
                                                modifier = Modifier.fillMaxWidth(),
                                                shape = RoundedCornerShape(12.dp),
                                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = rule,
                                                        style = MaterialTheme.typography.bodySmall.copy(
                                                            fontFamily = FontFamily.Monospace
                                                        ),
                                                        modifier = Modifier.weight(1f),
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    IconButton(onClick = { onRemoveCustomAbpRule(rule) }) {
                                                        Icon(
                                                            imageVector = Icons.Outlined.Delete,
                                                            contentDescription = stringResource(R.string.action_delete),
                                                            tint = MaterialTheme.colorScheme.error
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
                }
            }
        }
    }
}

@Composable
private fun AdShieldTabPill(
    modifier: Modifier = Modifier,
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        }
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AdShieldEmptyState(
    icon: ImageVector,
    text: String
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
