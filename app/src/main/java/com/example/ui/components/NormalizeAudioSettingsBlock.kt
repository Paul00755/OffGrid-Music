package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cached
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.service.NormalizationModeState
import com.example.service.NormalizationRuntimeStatus
import com.example.ui.theme.BentoBorder
import com.example.ui.theme.BentoCardPurple
import com.example.ui.theme.BentoPrimary
import com.example.ui.theme.BentoSecondary
import com.example.ui.theme.BentoTextPrimary
import com.example.ui.theme.BentoTextSecondary
import java.util.Locale

private val HOW_IT_WORKS_POINTS = listOf(
    "Analyzes individual songs.",
    "Adjusts loudness according to each song.",
    "Preserves intentional vocal and instrumental dynamics.",
    "Avoids unnecessary compression.",
    "Analyzes upcoming tracks efficiently."
)

@Composable
fun NormalizeAudioSettingsBlock(
    normalizeAudio: Boolean,
    onSetNormalizeAudio: (Boolean) -> Unit,
    normalizationStatus: NormalizationRuntimeStatus,
    isEqualizerActive: Boolean,
    voiceBoostAutoDisabledMessage: String?,
    onDismissVoiceBoostAutoDisabledMessage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isEqSuspending = normalizeAudio &&
        (isEqualizerActive || normalizationStatus.mode == NormalizationModeState.SUSPENDED_BY_EQUALIZER)

    // In-app alert dialog state (fires once per conflict transition; inline banners stay visible too)
    var activeVoiceBoostAlertMessage by remember { mutableStateOf<String?>(null) }
    var lastAlertedVoiceBoostMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(voiceBoostAutoDisabledMessage) {
        val current = voiceBoostAutoDisabledMessage?.takeIf { it.isNotBlank() }
        if (current != null && current != lastAlertedVoiceBoostMessage) {
            lastAlertedVoiceBoostMessage = current
            activeVoiceBoostAlertMessage = current
        } else if (current == null) {
            lastAlertedVoiceBoostMessage = null
            activeVoiceBoostAlertMessage = null
        }
    }

    var showEqSuspendedAlert by remember { mutableStateOf(false) }
    var hasAlertedEqSuspended by remember { mutableStateOf(false) }
    LaunchedEffect(isEqSuspending) {
        if (isEqSuspending && !hasAlertedEqSuspended) {
            hasAlertedEqSuspended = true
            showEqSuspendedAlert = true
        } else if (!isEqSuspending) {
            hasAlertedEqSuspended = false
            showEqSuspendedAlert = false
        }
    }

    if (activeVoiceBoostAlertMessage != null) {
        val accentColor = MaterialTheme.colorScheme.tertiary
        AlertDialog(
            onDismissRequest = { activeVoiceBoostAlertMessage = null },
            containerColor = BentoCardPurple,
            icon = {
                Icon(
                    imageVector = Icons.Default.RecordVoiceOver,
                    contentDescription = "Voice Boost turned off",
                    tint = accentColor
                )
            },
            title = {
                Text(
                    text = "Voice Boost Turned Off",
                    fontWeight = FontWeight.Bold,
                    color = BentoTextPrimary
                )
            },
            text = {
                Text(
                    text = activeVoiceBoostAlertMessage.orEmpty(),
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = BentoTextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = { activeVoiceBoostAlertMessage = null }) {
                    Text("Got it", fontWeight = FontWeight.SemiBold, color = BentoPrimary)
                }
            },
            modifier = Modifier.testTag("voice_boost_disabled_alert_dialog")
        )
    } else if (showEqSuspendedAlert) {
        val warningColor = MaterialTheme.colorScheme.secondary
        AlertDialog(
            onDismissRequest = { showEqSuspendedAlert = false },
            containerColor = BentoCardPurple,
            icon = {
                Icon(
                    imageVector = Icons.Default.Equalizer,
                    contentDescription = "Equalizer active",
                    tint = warningColor
                )
            },
            title = {
                Text(
                    text = "Normalize Audio Paused",
                    fontWeight = FontWeight.Bold,
                    color = BentoTextPrimary
                )
            },
            text = {
                Text(
                    text = "Normalize Audio is temporarily inactive while the Equalizer is enabled. Disable the Equalizer to use audio normalization.",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = BentoTextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = { showEqSuspendedAlert = false }) {
                    Text("Got it", fontWeight = FontWeight.SemiBold, color = BentoPrimary)
                }
            },
            modifier = Modifier.testTag("normalize_eq_suspended_alert_dialog")
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("normalize_audio_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SettingsToggleRow(
            title = "Normalize Audio",
            subtitle = "Automatically balances perceived volume between songs for a more consistent listening experience, while preserving the original dynamics and character of your music.",
            checked = normalizeAudio,
            onCheckedChange = onSetNormalizeAudio,
            icon = Icons.Default.GraphicEq,
            accentColor = BentoPrimary,
            modifier = Modifier.testTag("normalize_audio_switch")
        )

        // Mutual exclusivity notice when Voice Boost was automatically turned off
        AnimatedVisibility(
            visible = !voiceBoostAutoDisabledMessage.isNullOrBlank(),
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            val accentColor = MaterialTheme.colorScheme.tertiary
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = accentColor.copy(alpha = 0.12f),
                border = BorderStroke(0.8.dp, accentColor.copy(alpha = 0.36f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("voice_boost_disabled_notice")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.RecordVoiceOver,
                        contentDescription = "Voice Boost turned off",
                        tint = accentColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = voiceBoostAutoDisabledMessage.orEmpty(),
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp,
                        color = BentoTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismissVoiceBoostAutoDisabledMessage) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss Voice Boost notice",
                            tint = BentoTextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Equalizer interaction notice when custom/non-flat Equalizer temporarily suspends normalization
        AnimatedVisibility(
            visible = isEqSuspending,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            val warningColor = MaterialTheme.colorScheme.secondary
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = warningColor.copy(alpha = 0.12f),
                border = BorderStroke(0.8.dp, warningColor.copy(alpha = 0.38f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("normalize_eq_suspended_notice")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Equalizer,
                        contentDescription = "Equalizer active",
                        tint = warningColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Normalize Audio is temporarily inactive while the Equalizer is enabled. Disable the Equalizer to use audio normalization.",
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp,
                        color = BentoTextPrimary
                    )
                }
            }
        }

        // Live contextual status badge while normalization is enabled and not suspended by Equalizer
        AnimatedVisibility(
            visible = normalizeAudio && !isEqSuspending,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            val statusPresentation = resolveStatusPresentation(normalizationStatus)
            if (statusPresentation != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = BentoPrimary.copy(alpha = 0.09f),
                    border = BorderStroke(0.7.dp, BentoPrimary.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("normalize_status_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = statusPresentation.icon,
                            contentDescription = statusPresentation.title,
                            tint = statusPresentation.tint,
                            modifier = Modifier.size(16.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = statusPresentation.title,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = BentoTextPrimary
                            )
                            if (statusPresentation.detail != null) {
                                Text(
                                    text = statusPresentation.detail,
                                    fontSize = 11.sp,
                                    lineHeight = 14.5.sp,
                                    color = BentoTextSecondary
                                )
                            }
                        }
                        if (statusPresentation.metricChip != null) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = BentoCardPurple.copy(alpha = 0.65f),
                                border = BorderStroke(0.6.dp, BentoBorder.copy(alpha = 0.35f))
                            ) {
                                Text(
                                    text = statusPresentation.metricChip,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = BentoPrimary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Compact "How it works" informational block
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = BentoCardPurple.copy(alpha = 0.38f),
            border = BorderStroke(0.6.dp, BentoBorder.copy(alpha = 0.25f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("normalize_how_it_works")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = BentoPrimary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "How it works",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = BentoTextPrimary
                    )
                }

                HOW_IT_WORKS_POINTS.forEach { point ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(start = 2.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(BentoPrimary.copy(alpha = 0.78f))
                        )
                        Text(
                            text = point,
                            fontSize = 11.sp,
                            lineHeight = 14.5.sp,
                            color = BentoTextSecondary
                        )
                    }
                }
            }
        }
    }
}

private data class NormalizationStatusPresentation(
    val title: String,
    val detail: String?,
    val metricChip: String?,
    val icon: ImageVector,
    val tint: androidx.compose.ui.graphics.Color
)

@Composable
private fun resolveStatusPresentation(status: NormalizationRuntimeStatus): NormalizationStatusPresentation? {
    val gainChip = status.appliedGainDb?.let { gainDb ->
        val lufsText = status.integratedLufs?.let { lufs ->
            String.format(Locale.US, "%.1f LUFS • ", lufs)
        }.orEmpty()
        String.format(Locale.US, "%s%+.1f dB", lufsText, gainDb)
    }

    return when (status.mode) {
        NormalizationModeState.DISABLED -> null
        NormalizationModeState.SUSPENDED_BY_EQUALIZER -> null
        NormalizationModeState.SUSPENDED_BY_JAM -> NormalizationStatusPresentation(
            title = "Paused for OffGrid Jam",
            detail = "Synchronized Jam playback keeps shared device levels unchanged.",
            metricChip = null,
            icon = Icons.Default.PauseCircle,
            tint = BentoSecondary
        )
        NormalizationModeState.ACTIVE_ANALYZING -> NormalizationStatusPresentation(
            title = "Analyzing song loudness",
            detail = if (status.currentTrackTitle.isNotBlank()) {
                "Measuring \"${status.currentTrackTitle}\" while preserving dynamics."
            } else {
                "Measuring track loudness and headroom in the background."
            },
            metricChip = gainChip,
            icon = Icons.Default.HourglassTop,
            tint = BentoPrimary
        )
        NormalizationModeState.ACTIVE_CACHED -> NormalizationStatusPresentation(
            title = "Cached loudness analysis reused",
            detail = status.lraLu?.let { lra ->
                String.format(Locale.US, "Dynamic range %.1f LU preserved", lra)
            } ?: "Saved loudness profile verified and applied smoothly.",
            metricChip = gainChip,
            icon = Icons.Default.Cached,
            tint = BentoPrimary
        )
        NormalizationModeState.ACTIVE_FALLBACK -> NormalizationStatusPresentation(
            title = "Conservative fallback active",
            detail = "Applying a safe, transparent level until track analysis completes.",
            metricChip = gainChip,
            icon = Icons.Default.Tune,
            tint = BentoSecondary
        )
        NormalizationModeState.ACTIVE_ANALYZED -> NormalizationStatusPresentation(
            title = "Adaptive loudness active",
            detail = status.lraLu?.let { lra ->
                if (status.isUsingGentleLimiting) {
                    String.format(Locale.US, "%.1f LU range • gentle peak protection", lra)
                } else {
                    String.format(Locale.US, "%.1f LU range • pure dynamic gain", lra)
                }
            } ?: "Per-song loudness balancing is active.",
            metricChip = gainChip,
            icon = Icons.Default.AutoAwesome,
            tint = BentoPrimary
        )
    }
}
