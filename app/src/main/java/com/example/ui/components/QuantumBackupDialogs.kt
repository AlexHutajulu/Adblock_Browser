package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.example.R
import com.example.crypto.QuantumBackupManager
import com.example.manager.PasswordVaultManager
import com.example.ui.theme.AdBlockRadius

/**
 * Passphrase entry dialog for sealing a `.pqvault` (`AQP1`) post-quantum backup.
 * Enforces [SecureFlagPolicy.SecureOn] by default unless the user explicitly allows screenshots.
 */
@Composable
fun QuantumBackupExportDialog(
    savedPasswordsCount: Int,
    allowScreenRecording: Boolean = false,
    onConfirm: (passphrase: CharArray, includePasswords: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var includePasswords by remember { mutableStateOf(savedPasswordsCount > 0) }
    var showPassphrase by remember { mutableStateOf(false) }

    val strength = remember(passphrase) { PasswordVaultManager.estimatePasswordStrength(passphrase) }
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

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = if (allowScreenRecording) SecureFlagPolicy.SecureOff else SecureFlagPolicy.SecureOn
        )
    ) {
        com.example.manager.EnforceDialogWindowCapturePolicy(allowScreenRecording)
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 460.dp),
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.backup_export_dialog_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Text(
                    text = stringResource(R.string.backup_export_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text(text = stringResource(R.string.backup_passphrase_label)) },
                    singleLine = true,
                    visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassphrase = !showPassphrase }) {
                            Icon(
                                imageVector = if (showPassphrase) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = null
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = confirmPassphrase,
                    onValueChange = { confirmPassphrase = it },
                    label = { Text(text = stringResource(R.string.backup_passphrase_confirm_label)) },
                    singleLine = true,
                    visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )

                if (passphrase.isNotEmpty()) {
                    Text(
                        text = strengthLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (passphrase.length >= QuantumBackupManager.MIN_PASSPHRASE_LENGTH) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (savedPasswordsCount > 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = includePasswords,
                            onCheckedChange = { includePasswords = it }
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.backup_include_passwords_label, savedPasswordsCount),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(text = stringResource(R.string.action_cancel))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (passphrase.length < QuantumBackupManager.MIN_PASSPHRASE_LENGTH) {
                                Toast.makeText(
                                    context,
                                    context.getString(
                                        R.string.backup_passphrase_too_short,
                                        QuantumBackupManager.MIN_PASSPHRASE_LENGTH
                                    ),
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@Button
                            }
                            if (passphrase != confirmPassphrase) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.backup_passphrase_mismatch),
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@Button
                            }
                            val chars = passphrase.toCharArray()
                            passphrase = ""
                            confirmPassphrase = ""
                            onConfirm(chars, includePasswords && savedPasswordsCount > 0)
                        }
                    ) {
                        Text(text = stringResource(R.string.backup_action_export))
                    }
                }
            }
        }
    }
}

/**
 * Passphrase entry dialog for opening and restoring a `.pqvault` (`AQP1`) backup.
 * Enforces [SecureFlagPolicy.SecureOn] by default unless the user explicitly allows screenshots.
 */
@Composable
fun QuantumBackupImportDialog(
    allowScreenRecording: Boolean = false,
    onConfirm: (passphrase: CharArray) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var passphrase by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = if (allowScreenRecording) SecureFlagPolicy.SecureOff else SecureFlagPolicy.SecureOn
        )
    ) {
        com.example.manager.EnforceDialogWindowCapturePolicy(allowScreenRecording)
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(AdBlockRadius.xl),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.backup_import_dialog_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Text(
                    text = stringResource(R.string.backup_import_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text(text = stringResource(R.string.backup_passphrase_label)) },
                    singleLine = true,
                    visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassphrase = !showPassphrase }) {
                            Icon(
                                imageVector = if (showPassphrase) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = null
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(text = stringResource(R.string.action_cancel))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (passphrase.isEmpty()) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.backup_passphrase_empty),
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@Button
                            }
                            val chars = passphrase.toCharArray()
                            passphrase = ""
                            onConfirm(chars)
                        }
                    ) {
                        Text(text = stringResource(R.string.backup_action_import))
                    }
                }
            }
        }
    }
}
