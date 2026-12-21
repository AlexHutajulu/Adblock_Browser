package com.example.ui.components

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.example.R
import com.example.data.PasswordItem
import com.example.manager.BiometricLockManager
import com.example.manager.PasswordVaultManager
import com.example.ui.theme.AdBlockRadius
import com.example.ui.viewmodel.BrowserViewModel
import kotlin.math.roundToInt

/**
 * Full-screen Post-Quantum Password Vault dialog with adaptive responsive layout,
 * default [SecureFlagPolicy.SecureOn] (respecting user's allowScreenRecording toggle),
 * device biometric / PIN unlock gate (scoped strictly to the vault), CSPRNG password generator,
 * and sensitive auto-clearing clipboard copy.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PasswordVaultDialog(
    viewModel: BrowserViewModel,
    activePageUrl: String = "",
    onFillIntoActivePage: ((username: String, password: String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val passwords by viewModel.savedPasswordsState.collectAsState()
    val biometricLockEnabled by viewModel.vaultBiometricLockEnabled.collectAsState()
    val isVaultUnlocked by viewModel.isPasswordVaultUnlocked.collectAsState()
    val allowScreenRecording by viewModel.allowScreenRecording.collectAsState()
    val vaultSecurePolicy = if (allowScreenRecording) SecureFlagPolicy.SecureOff else SecureFlagPolicy.SecureOn

    val availability = remember(context) { BiometricLockManager.checkAvailability(context) }
    val requiresUnlock = biometricLockEnabled && !isVaultUnlocked

    var searchQuery by remember { mutableStateOf("") }
    val revealedMap = remember { mutableStateMapOf<String, PasswordVaultManager.DecryptedPasswordEntry>() }
    var editingEntry by remember { mutableStateOf<PasswordVaultManager.DecryptedPasswordEntry?>(null) }
    var showEditorDialog by remember { mutableStateOf(false) }
    var pendingDeleteItem by remember { mutableStateOf<PasswordItem?>(null) }
    var autoPromptTriggered by remember { mutableStateOf(false) }

    val closeVault: () -> Unit = {
        revealedMap.clear()
        viewModel.lockPasswordVault()
        onDismiss()
    }

    val launchBiometricPrompt: () -> Unit = {
        val activity = BiometricLockManager.findFragmentActivity(context)
        if (activity != null) {
            BiometricLockManager.authenticateForPasswordVault(
                activity = activity,
                title = context.getString(R.string.vault_biometric_prompt_title),
                subtitle = context.getString(R.string.vault_biometric_prompt_subtitle),
                onSuccess = { viewModel.unlockPasswordVault() },
                onError = { err ->
                    Toast.makeText(
                        context,
                        context.getString(R.string.vault_auth_error_toast, err),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }
    }

    LaunchedEffect(requiresUnlock, availability) {
        if (requiresUnlock && availability == BiometricLockManager.BiometricAvailability.AVAILABLE && !autoPromptTriggered) {
            autoPromptTriggered = true
            launchBiometricPrompt()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            revealedMap.clear()
            viewModel.lockPasswordVault()
        }
    }

    val filteredPasswords = remember(passwords, searchQuery, activePageUrl) {
        val q = searchQuery.trim()
        val matched = if (q.isEmpty()) passwords
        else passwords.filter {
            it.siteName.contains(q, ignoreCase = true) ||
                it.origin.contains(q, ignoreCase = true) ||
                it.username.contains(q, ignoreCase = true)
        }
        if (activePageUrl.isBlank()) {
            matched
        } else {
            matched.sortedByDescending { item ->
                PasswordVaultManager.isOriginMatchForAutofill(item.origin, activePageUrl)
            }
        }
    }

    if (showEditorDialog) {
        val suggestedOrigin = if (editingEntry == null && activePageUrl.isNotBlank()) {
            PasswordVaultManager.normalizeCredentialOrigin(activePageUrl)
        } else {
            ""
        }
        PasswordEditorDialog(
            initialEntry = editingEntry,
            suggestedOrigin = suggestedOrigin,
            securePolicy = vaultSecurePolicy,
            onSave = { origin, siteName, username, password, notes ->
                viewModel.savePasswordCredential(
                    originInput = origin,
                    siteName = siteName,
                    username = username,
                    password = password,
                    notes = notes,
                    existingId = editingEntry?.id,
                    existingCreatedAt = editingEntry?.createdAt
                ) { result ->
                    result.onSuccess {
                        editingEntry?.id?.let { revealedMap.remove(it) }
                        Toast.makeText(context, context.getString(R.string.vault_saved_toast), Toast.LENGTH_SHORT).show()
                        showEditorDialog = false
                        editingEntry = null
                    }.onFailure { err ->
                        Toast.makeText(
                            context,
                            context.getString(R.string.vault_save_failed_toast, err.message ?: ""),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            },
            onDismiss = {
                showEditorDialog = false
                editingEntry = null
            }
        )
    }

    pendingDeleteItem?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingDeleteItem = null },
            properties = DialogProperties(securePolicy = vaultSecurePolicy),
            title = {
                Text(
                    text = stringResource(R.string.vault_delete_confirm_title),
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(text = stringResource(R.string.vault_delete_confirm_body, item.siteName))
            },
            confirmButton = {
                Button(
                    onClick = {
                        revealedMap.remove(item.id)
                        viewModel.deletePasswordCredential(item.id)
                        pendingDeleteItem = null
                        Toast.makeText(context, context.getString(R.string.vault_deleted_toast), Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(text = stringResource(R.string.vault_action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteItem = null }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }

    Dialog(
        onDismissRequest = closeVault,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = true,
            securePolicy = vaultSecurePolicy
        )
    ) {
        com.example.manager.EnforceDialogWindowCapturePolicy(allowScreenRecording)
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentWindowInsets = WindowInsets.navigationBars.union(WindowInsets.ime),
            topBar = {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    title = {
                        Column {
                            Text(
                                text = stringResource(R.string.vault_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.vault_subtitle_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = closeVault) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.action_cancel)
                            )
                        }
                    }
                )
            },
            floatingActionButton = {
                if (!requiresUnlock) {
                    FloatingActionButton(
                        onClick = {
                            editingEntry = null
                            showEditorDialog = true
                        },
                        modifier = Modifier
                            .navigationBarsPadding()
                            .padding(bottom = 12.dp, end = 4.dp),
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = stringResource(R.string.vault_add_credential)
                        )
                    }
                }
            }
        ) { innerPadding ->
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                val isCompactHeight = maxHeight < 520.dp
                val isCompactWidth = maxWidth < 360.dp
                val outerHorizontalPad = if (isCompactWidth) 14.dp else 20.dp
                val outerVerticalPad = if (isCompactHeight) 12.dp else 20.dp

                if (requiresUnlock) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = outerHorizontalPad, vertical = outerVerticalPad),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 440.dp),
                            shape = RoundedCornerShape(AdBlockRadius.xl),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        ) {
                            Column(
                                modifier = Modifier.padding(if (isCompactHeight || isCompactWidth) 18.dp else 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 10.dp else 12.dp)
                            ) {
                                Icon(
                                    imageVector = if (availability == BiometricLockManager.BiometricAvailability.AVAILABLE) {
                                        Icons.Outlined.Fingerprint
                                    } else {
                                        Icons.Outlined.Lock
                                    },
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(if (isCompactHeight) 42.dp else 56.dp)
                                )
                                Text(
                                    text = stringResource(R.string.vault_locked_title),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = stringResource(R.string.vault_locked_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                if (availability == BiometricLockManager.BiometricAvailability.AVAILABLE) {
                                    Button(
                                        onClick = launchBiometricPrompt,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Fingerprint,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = stringResource(R.string.vault_unlock_button),
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                } else {
                                    Text(
                                        text = stringResource(R.string.vault_no_biometric_notice),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.tertiary,
                                        textAlign = TextAlign.Center
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
                                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    }
                                                )
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.vault_open_device_security),
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                    Button(
                                        onClick = { viewModel.unlockPasswordVault() },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.vault_continue_without_biometric),
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 720.dp)
                            .align(Alignment.TopCenter)
                    ) {
                        if (passwords.isNotEmpty()) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text(text = stringResource(R.string.vault_search_hint)) },
                                leadingIcon = { Icon(imageVector = Icons.Outlined.Search, contentDescription = null) },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(imageVector = Icons.Outlined.Close, contentDescription = null)
                                        }
                                    }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(AdBlockRadius.pill),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = outerHorizontalPad, vertical = 10.dp)
                            )
                        }

                        if (filteredPasswords.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 96.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Key,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(if (isCompactHeight) 42.dp else 52.dp)
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = if (searchQuery.isNotBlank()) {
                                        stringResource(R.string.vault_no_search_results)
                                    } else {
                                        stringResource(R.string.vault_empty_title)
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center
                                )
                                if (searchQuery.isBlank()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = stringResource(R.string.vault_empty_subtitle),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = outerHorizontalPad,
                                    end = outerHorizontalPad,
                                    top = 4.dp,
                                    bottom = 96.dp
                                ),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                            items(filteredPasswords, key = { it.id }) { item ->
                                val revealed = revealedMap[item.id]
                                val canFillCurrentPage = onFillIntoActivePage != null &&
                                    activePageUrl.isNotBlank() &&
                                    PasswordVaultManager.isOriginMatchForAutofill(item.origin, activePageUrl)
                                PasswordVaultCard(
                                    item = item,
                                    revealed = revealed,
                                    canFillCurrentPage = canFillCurrentPage,
                                    onFillCurrentPage = if (canFillCurrentPage) {
                                        {
                                            if (revealed != null) {
                                                onFillIntoActivePage?.invoke(item.username, revealed.password)
                                                closeVault()
                                            } else {
                                                viewModel.decryptPasswordCredential(item) { res ->
                                                    res.onSuccess { entry ->
                                                        onFillIntoActivePage?.invoke(entry.username, entry.password)
                                                        closeVault()
                                                    }.onFailure {
                                                        Toast.makeText(
                                                            context,
                                                            context.getString(R.string.vault_decrypt_failed_toast),
                                                            Toast.LENGTH_LONG
                                                        ).show()
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                    onToggleReveal = {
                                        if (revealed != null) {
                                            revealedMap.remove(item.id)
                                        } else {
                                            viewModel.decryptPasswordCredential(item) { res ->
                                                res.onSuccess { entry ->
                                                    revealedMap[item.id] = entry
                                                }.onFailure {
                                                    Toast.makeText(
                                                        context,
                                                        context.getString(R.string.vault_decrypt_failed_toast),
                                                        Toast.LENGTH_LONG
                                                    ).show()
                                                }
                                            }
                                        }
                                    },
                                    onCopyUsername = {
                                        PasswordVaultManager.copySensitiveToClipboard(
                                            context = context,
                                            label = item.siteName,
                                            secret = item.username
                                        )
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.vault_copied_username_toast),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    onCopyPassword = {
                                        if (revealed != null) {
                                            PasswordVaultManager.copySensitiveToClipboard(
                                                context = context,
                                                label = item.siteName,
                                                secret = revealed.password
                                            )
                                            Toast.makeText(
                                                context,
                                                context.getString(R.string.vault_copied_password_toast),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        } else {
                                            viewModel.decryptPasswordCredential(item) { res ->
                                                res.onSuccess { entry ->
                                                    PasswordVaultManager.copySensitiveToClipboard(
                                                        context = context,
                                                        label = item.siteName,
                                                        secret = entry.password
                                                    )
                                                    Toast.makeText(
                                                        context,
                                                        context.getString(R.string.vault_copied_password_toast),
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }.onFailure {
                                                    Toast.makeText(
                                                        context,
                                                        context.getString(R.string.vault_decrypt_failed_toast),
                                                        Toast.LENGTH_LONG
                                                    ).show()
                                                }
                                            }
                                        }
                                    },
                                    onEdit = {
                                        viewModel.decryptPasswordCredential(item) { res ->
                                            res.onSuccess { entry ->
                                                editingEntry = entry
                                                showEditorDialog = true
                                            }.onFailure {
                                                Toast.makeText(
                                                    context,
                                                    context.getString(R.string.vault_decrypt_failed_toast),
                                                    Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    },
                                    onDelete = { pendingDeleteItem = item }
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
private fun PasswordVaultCard(
    item: PasswordItem,
    revealed: PasswordVaultManager.DecryptedPasswordEntry?,
    canFillCurrentPage: Boolean = false,
    onFillCurrentPage: (() -> Unit)? = null,
    onToggleReveal: () -> Unit,
    onCopyUsername: () -> Unit,
    onCopyPassword: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AdBlockRadius.lg),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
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
                Icon(
                    imageVector = Icons.Outlined.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.siteName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = item.origin,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = item.username,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onEdit) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = stringResource(R.string.vault_edit_credential),
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.vault_action_delete),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (revealed != null) {
                Surface(
                    shape = RoundedCornerShape(AdBlockRadius.sm),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = revealed.password,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (revealed.notes.isNotBlank()) {
                            Text(
                                text = revealed.notes,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCopyUsername,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.vault_action_copy_user),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FilledTonalButton(
                    onClick = onCopyPassword,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.vault_action_copy_pass),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onToggleReveal) {
                    Icon(
                        imageVector = if (revealed != null) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = stringResource(
                            if (revealed != null) R.string.vault_action_hide else R.string.vault_action_reveal
                        )
                    )
                }
            }
            if (canFillCurrentPage && onFillCurrentPage != null) {
                Button(
                    onClick = onFillCurrentPage,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.vault_action_fill_page),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PasswordEditorDialog(
    initialEntry: PasswordVaultManager.DecryptedPasswordEntry?,
    suggestedOrigin: String = "",
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.SecureOn,
    onSave: (origin: String, siteName: String, username: String, password: String, notes: String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var origin by remember(initialEntry, suggestedOrigin) {
        mutableStateOf(initialEntry?.origin ?: suggestedOrigin)
    }
    var siteName by remember(initialEntry, suggestedOrigin) {
        mutableStateOf(
            initialEntry?.siteName ?: if (suggestedOrigin.isNotBlank()) {
                PasswordVaultManager.deriveDisplaySiteName(suggestedOrigin)
            } else {
                ""
            }
        )
    }
    var username by remember(initialEntry) { mutableStateOf(initialEntry?.username ?: "") }
    var password by remember(initialEntry) { mutableStateOf(initialEntry?.password ?: "") }
    var notes by remember(initialEntry) { mutableStateOf(initialEntry?.notes ?: "") }
    var showPassword by remember { mutableStateOf(false) }

    var showGenerator by remember { mutableStateOf(false) }
    var genLength by remember { mutableFloatStateOf(20f) }
    var genUpper by remember { mutableStateOf(true) }
    var genLower by remember { mutableStateOf(true) }
    var genDigits by remember { mutableStateOf(true) }
    var genSymbols by remember { mutableStateOf(true) }

    val strength = remember(password) { PasswordVaultManager.estimatePasswordStrength(password) }
    val strengthLabel = when (strength.level) {
        PasswordVaultManager.PasswordStrengthLevel.WEAK ->
            stringResource(R.string.vault_strength_weak, strength.entropyBits)
        PasswordVaultManager.PasswordStrengthLevel.FAIR ->
            stringResource(R.string.vault_strength_fair, strength.entropyBits)
        PasswordVaultManager.PasswordStrengthLevel.STRONG ->
            stringResource(R.string.vault_strength_strong, strength.entropyBits)
        PasswordVaultManager.PasswordStrengthLevel.QUANTUM_GRADE ->
            stringResource(R.string.vault_strength_quantum, strength.entropyBits)
    }
    val strengthColor = when (strength.level) {
        PasswordVaultManager.PasswordStrengthLevel.WEAK -> MaterialTheme.colorScheme.error
        PasswordVaultManager.PasswordStrengthLevel.FAIR -> MaterialTheme.colorScheme.tertiary
        PasswordVaultManager.PasswordStrengthLevel.STRONG -> MaterialTheme.colorScheme.secondary
        PasswordVaultManager.PasswordStrengthLevel.QUANTUM_GRADE -> MaterialTheme.colorScheme.primary
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = true,
            securePolicy = securePolicy
        )
    ) {
        com.example.manager.EnforceDialogWindowCapturePolicy(securePolicy == SecureFlagPolicy.SecureOff)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 500.dp)
                    .heightIn(max = maxHeight),
                shape = RoundedCornerShape(AdBlockRadius.xl),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(
                        if (initialEntry == null) R.string.vault_add_credential else R.string.vault_edit_credential
                    ),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )

                OutlinedTextField(
                    value = origin,
                    onValueChange = { origin = it },
                    label = { Text(text = stringResource(R.string.vault_field_origin)) },
                    placeholder = { Text(text = stringResource(R.string.vault_field_origin_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = siteName,
                    onValueChange = { siteName = it },
                    label = { Text(text = stringResource(R.string.vault_field_site_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(text = stringResource(R.string.vault_field_username)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(text = stringResource(R.string.vault_field_password)) },
                    singleLine = true,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = null
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                if (password.isNotEmpty()) {
                    Text(
                        text = strengthLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = strengthColor,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                FilledTonalButton(
                    onClick = {
                        showGenerator = !showGenerator
                        if (showGenerator && password.isEmpty()) {
                            password = PasswordVaultManager.generateStrongPassword(
                                length = genLength.roundToInt(),
                                includeUppercase = genUpper,
                                includeLowercase = genLower,
                                includeDigits = genDigits,
                                includeSymbols = genSymbols
                            )
                            showPassword = true
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.vault_generate_password))
                }

                if (showGenerator) {
                    Surface(
                        shape = RoundedCornerShape(AdBlockRadius.md),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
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
                                Text(
                                    text = stringResource(R.string.vault_generator_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.vault_generator_length, genLength.roundToInt()),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Slider(
                                value = genLength,
                                onValueChange = { genLength = it },
                                valueRange = 12f..48f
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                FilterChip(
                                    selected = genUpper,
                                    onClick = { genUpper = !genUpper },
                                    label = { Text(text = stringResource(R.string.vault_generator_upper)) }
                                )
                                FilterChip(
                                    selected = genLower,
                                    onClick = { genLower = !genLower },
                                    label = { Text(text = stringResource(R.string.vault_generator_lower)) }
                                )
                                FilterChip(
                                    selected = genDigits,
                                    onClick = { genDigits = !genDigits },
                                    label = { Text(text = stringResource(R.string.vault_generator_digits)) }
                                )
                                FilterChip(
                                    selected = genSymbols,
                                    onClick = { genSymbols = !genSymbols },
                                    label = { Text(text = stringResource(R.string.vault_generator_symbols)) }
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    password = PasswordVaultManager.generateStrongPassword(
                                        length = genLength.roundToInt(),
                                        includeUppercase = genUpper,
                                        includeLowercase = genLower,
                                        includeDigits = genDigits,
                                        includeSymbols = genSymbols
                                    )
                                    showPassword = true
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = stringResource(R.string.vault_generate_password))
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text(text = stringResource(R.string.vault_field_notes)) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(text = stringResource(R.string.action_cancel))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (origin.isBlank() || username.isBlank() || password.isEmpty()) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.vault_validation_required),
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@Button
                            }
                            onSave(origin, siteName, username, password, notes)
                        }
                    ) {
                        Text(text = stringResource(R.string.vault_action_save))
                    }
                }
            }
            }
        }
    }
}
