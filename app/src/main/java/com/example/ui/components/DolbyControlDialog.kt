package com.example.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HdrOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SpatialAudioOff
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.HdrEnhancedSelect
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.SpeakerGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.manager.DolbyAtmosProfile
import com.example.manager.DolbyDeviceCapabilities
import com.example.manager.DolbyVisionMode
import com.example.ui.theme.browserSurface
import com.example.ui.theme.isAppInDarkTheme
import com.example.ui.viewmodel.BrowserViewModel

@Composable
fun DolbyControlDialog(
    viewModel: BrowserViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val isDark = isAppInDarkTheme()
    val atmosEnabled by viewModel.dolbyAtmosEnabled.collectAsState()
    val atmosProfile by viewModel.dolbyAtmosProfile.collectAsState()
    val visionEnabled by viewModel.dolbyVisionEnabled.collectAsState()
    val visionMode by viewModel.dolbyVisionMode.collectAsState()
    val capabilities by viewModel.dolbyDeviceCapabilities.collectAsState()

    val dolbyTabs by viewModel.tabs.collectAsState()
    val dolbyAllowCapture by viewModel.allowScreenRecording.collectAsState()
    val dolbySecurePolicy = if (dolbyAllowCapture) {
        androidx.compose.ui.window.SecureFlagPolicy.SecureOff
    } else if (dolbyTabs.any { it.isPrivate }) {
        androidx.compose.ui.window.SecureFlagPolicy.SecureOn
    } else {
        androidx.compose.ui.window.SecureFlagPolicy.Inherit
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = dolbySecurePolicy
        )
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(14.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .heightIn(max = maxHeight),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                ),
                shadowElevation = 6.dp
            ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val isAnyVerifiedActive = (atmosEnabled && capabilities.canEnableAtmos) ||
                            (visionEnabled && capabilities.canEnableDolbyVision)
                        DolbyAnimatedWaveBadge(isActive = isAnyVerifiedActive)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Dolby Atmos & Dolby Vision",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when {
                                    isAnyVerifiedActive ->
                                        "Dolby aktif"
                                    !capabilities.canEnableAtmos && !capabilities.canEnableDolbyVision ->
                                        "Perangkat tidak mendukung Dolby"
                                    capabilities.canEnableAtmos && !capabilities.canEnableDolbyVision ->
                                        "Hanya mendukung Dolby Atmos"
                                    !capabilities.canEnableAtmos && capabilities.canEnableDolbyVision ->
                                        "Hanya mendukung Dolby Vision"
                                    else ->
                                        "Mendukung Atmos & Vision (Nonaktif)"
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Tutup",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                DolbyHardwareDetectorCard(
                    capabilities = capabilities,
                    onRescan = {
                        viewModel.refreshDolbyDeviceCapabilities()
                        Toast.makeText(
                            context,
                            "Deteksi ulang kapabilitas perangkat selesai",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )

                DolbyAtmosControlCard(
                    enabled = atmosEnabled && capabilities.canEnableAtmos,
                    canEnable = capabilities.canEnableAtmos,
                    disabledReason = capabilities.atmosDisabledReason,
                    selectedProfile = atmosProfile,
                    onToggle = { requested ->
                        val decision = viewModel.setDolbyAtmosEnabled(requested)
                        Toast.makeText(
                            context,
                            decision.reason,
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onSelectProfile = { profile ->
                        viewModel.setDolbyAtmosProfile(profile)
                    }
                )

                DolbyVisionControlCard(
                    enabled = visionEnabled && capabilities.canEnableDolbyVision,
                    canEnable = capabilities.canEnableDolbyVision,
                    disabledReason = capabilities.visionDisabledReason,
                    selectedMode = visionMode,
                    onToggle = { requested ->
                        val decision = viewModel.setDolbyVisionEnabled(requested)
                        Toast.makeText(
                            context,
                            decision.reason,
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onSelectMode = { mode ->
                        viewModel.setDolbyVisionMode(mode)
                    }
                )
            }
        }
        }
    }
}

@Composable
fun DolbyAnimatedWaveBadge(
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(
                if (isActive) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceContainerHighest
            )
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (isActive) Icons.Default.GraphicEq else Icons.Default.SpatialAudioOff,
            contentDescription = "Status Dolby",
            tint = if (isActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
fun DolbyHardwareDetectorCard(
    capabilities: DolbyDeviceCapabilities,
    onRescan: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showDetails by remember { mutableStateOf(false) }
    val rescanInteraction = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .browserSurface(
                isActive = false,
                shape = RoundedCornerShape(20.dp),
                elevation = 1.dp
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Memory,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = "Detektor Hardware",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Cek MediaCodec, DSP, & Layar HDR",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Box(
                modifier = Modifier
                    .height(34.dp)
                    .browserSurface(
                        shape = RoundedCornerShape(100.dp),
                        elevation = 0.dp
                    )
                    .clickable(
                        interactionSource = rescanInteraction,
                        indication = ripple(bounded = true),
                        onClick = onRescan
                    )
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Deteksi Ulang",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Cek Ulang",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        HardwareStatusBadgeRow(
            title = "Dolby Atmos",
            badgeText = capabilities.atmosHardwareBadge,
            isNativeSupported = capabilities.isNativeAtmosSupported
        )

        HardwareStatusBadgeRow(
            title = "Dolby Vision",
            badgeText = capabilities.visionHardwareBadge,
            isNativeSupported = capabilities.isNativeVisionSupported
        )

        Text(
            text = if (showDetails) "Sembunyikan rincian" else "Lihat rincian (${capabilities.detectedAudioCapabilities.size + capabilities.detectedVideoCapabilities.size} modul)",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { showDetails = !showDetails }
                .padding(vertical = 4.dp)
        )

        AnimatedVisibility(
            visible = showDetails,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Modul Audio Terdeteksi:",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                capabilities.detectedAudioCapabilities.forEach { cap ->
                    Text(
                        text = "• $cap",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Modul Visual & HDR Terdeteksi:",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                capabilities.detectedVideoCapabilities.forEach { cap ->
                    Text(
                        text = "• $cap",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun HardwareStatusBadgeRow(
    title: String,
    badgeText: String,
    isNativeSupported: Boolean
) {
    val badgeColor = if (isNativeSupported) Color(0xFF10B981) else MaterialTheme.colorScheme.error
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(badgeColor.copy(alpha = 0.10f))
            .border(1.dp, badgeColor.copy(alpha = 0.30f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = if (isNativeSupported) Icons.Default.CheckCircle else Icons.Default.Cancel,
            contentDescription = null,
            tint = badgeColor,
            modifier = Modifier.size(18.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = badgeText,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = badgeColor
            )
        }
    }
}

@Composable
fun DolbyAtmosControlCard(
    enabled: Boolean,
    selectedProfile: DolbyAtmosProfile,
    onToggle: (Boolean) -> Unit,
    onSelectProfile: (DolbyAtmosProfile) -> Unit,
    modifier: Modifier = Modifier,
    canEnable: Boolean = false,
    disabledReason: String = "Dolby Atmos native tidak tersedia atau belum terverifikasi."
) {
    val effectiveEnabled = enabled && canEnable
    Column(
        modifier = modifier
            .fillMaxWidth()
            .browserSurface(
                isActive = effectiveEnabled,
                shape = RoundedCornerShape(22.dp),
                elevation = 1.dp
            )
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
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.SurroundSound,
                    contentDescription = null,
                    tint = if (effectiveEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp)
                )
                Column {
                    Text(
                        text = "Dolby Atmos",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (canEnable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                    Text(
                        text = when {
                            effectiveEnabled -> "Aktif • ${selectedProfile.title}"
                            canEnable -> "Nonaktif"
                            else -> disabledReason
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Switch(
                checked = effectiveEnabled,
                onCheckedChange = onToggle,
                enabled = canEnable || enabled
            )
        }

        AnimatedVisibility(
            visible = effectiveEnabled,
            enter = expandVertically(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Pilih Profil Dolby Atmos:",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                DolbyAtmosProfile.entries.forEach { profile ->
                    val isSelected = profile == selectedProfile
                    val rowInteraction = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .browserSurface(
                                isActive = isSelected,
                                shape = RoundedCornerShape(14.dp),
                                elevation = 0.dp
                            )
                            .clickable(
                                interactionSource = rowInteraction,
                                indication = ripple(bounded = true),
                                enabled = canEnable
                            ) { onSelectProfile(profile) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = { onSelectProfile(profile) },
                            enabled = canEnable
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = profile.title,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = profile.subtitle,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DolbyVisionControlCard(
    enabled: Boolean,
    selectedMode: DolbyVisionMode,
    onToggle: (Boolean) -> Unit,
    onSelectMode: (DolbyVisionMode) -> Unit,
    modifier: Modifier = Modifier,
    canEnable: Boolean = false,
    disabledReason: String = "Dolby Vision native tidak tersedia atau belum terverifikasi."
) {
    val effectiveEnabled = enabled && canEnable
    Column(
        modifier = modifier
            .fillMaxWidth()
            .browserSurface(
                isActive = effectiveEnabled,
                shape = RoundedCornerShape(22.dp),
                elevation = 1.dp
            )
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
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.HdrOn,
                    contentDescription = null,
                    tint = if (effectiveEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp)
                )
                Column {
                    Text(
                        text = "Dolby Vision",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (canEnable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                    Text(
                        text = when {
                            effectiveEnabled -> "Aktif • ${selectedMode.title}"
                            canEnable -> "Nonaktif"
                            else -> disabledReason
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Switch(
                checked = effectiveEnabled,
                onCheckedChange = onToggle,
                enabled = canEnable || enabled
            )
        }

        AnimatedVisibility(
            visible = effectiveEnabled,
            enter = expandVertically(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Pilih Mode Dolby Vision:",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                DolbyVisionMode.entries.forEach { mode ->
                    val isSelected = mode == selectedMode
                    val rowInteraction = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .browserSurface(
                                isActive = isSelected,
                                shape = RoundedCornerShape(14.dp),
                                elevation = 0.dp
                            )
                            .clickable(
                                interactionSource = rowInteraction,
                                indication = ripple(bounded = true),
                                enabled = canEnable
                            ) { onSelectMode(mode) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = { onSelectMode(mode) },
                            enabled = canEnable
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mode.title,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = mode.subtitle,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
