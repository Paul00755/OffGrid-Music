package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.cast.CastDualVolumeState
import com.example.cast.CastVolumeTargetMode
import com.example.cast.ResolvedCastVolumeTarget
import com.example.ui.theme.BentoBorder
import com.example.ui.theme.BentoCardPurple
import com.example.ui.theme.BentoCardSurface
import com.example.ui.theme.BentoOnPrimary
import com.example.ui.theme.BentoPrimary
import com.example.ui.theme.BentoTextPrimary
import com.example.ui.theme.BentoTextSecondary
import com.example.util.HapticUtils
import kotlin.math.roundToInt

/**
 * Non-blocking top floating HUD surfaced whenever hardware volume buttons are pressed
 * during an active TV Cast session. Displays live TV + Phone STREAM_MUSIC sliders and
 * provides an instant, sticky routing toggle (Auto / TV / Phone / Both).
 */
@Composable
fun CastVolumeHudOverlay(
    visible: Boolean,
    state: CastDualVolumeState,
    onSelectTargetMode: (CastVolumeTargetMode) -> Unit,
    onSetTvVolume: (Float) -> Unit,
    onSetPhoneVolume: (Float) -> Unit,
    onToggleTvMute: () -> Unit,
    onTogglePhoneMute: () -> Unit,
    onOpenSystemVolumePanel: () -> Unit,
    onInteractionChanged: (Boolean) -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(tween(200)) { -it } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(180)) { -it } + fadeOut(tween(150))
        ) {
            val deviceLabel = state.activeDeviceName?.takeIf { it.isNotBlank() } ?: "TV Cast"
            val targetStatusLabel = when (state.targetMode) {
                CastVolumeTargetMode.AUTO -> when (state.resolvedTarget) {
                    ResolvedCastVolumeTarget.PHONE -> "Auto · Phone media active"
                    ResolvedCastVolumeTarget.BOTH -> "Auto · TV + Phone"
                    ResolvedCastVolumeTarget.TV -> "Auto · Controlling $deviceLabel"
                }
                CastVolumeTargetMode.TV -> "Sticky · Rockers control TV"
                CastVolumeTargetMode.PHONE -> "Sticky · Rockers control Phone"
                CastVolumeTargetMode.BOTH -> "Synced · Rockers control TV + Phone"
            }

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = BentoCardSurface,
                border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.50f)),
                shadowElevation = 14.dp,
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .testTag("cast_dual_volume_hud")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Header: Title + live routing badge + system volume shortcut + close
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(BentoPrimary.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.CastConnected,
                                contentDescription = null,
                                tint = BentoPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Cast & Phone Volume",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoTextPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = targetStatusLabel,
                                fontSize = 11.5.sp,
                                color = BentoPrimary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("text_cast_volume_active_target")
                            )
                        }
                        IconButton(
                            onClick = {
                                HapticUtils.performTickHaptic(context)
                                onOpenSystemVolumePanel()
                            },
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("btn_system_volume_panel")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = "System volume panel",
                                tint = BentoTextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                HapticUtils.performTickHaptic(context)
                                onDismiss()
                            },
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("btn_dismiss_cast_volume_hud")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close volume controls",
                                tint = BentoTextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    // Instant sticky mode selector: Auto | TV | Phone | Both
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (mode in CastVolumeTargetMode.entries) {
                            val selected = state.targetMode == mode
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) BentoPrimary else BentoCardPurple.copy(alpha = 0.65f),
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (selected) BentoPrimary else BentoBorder.copy(alpha = 0.30f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 34.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .semantics { this.selected = selected }
                                    .clickable {
                                        HapticUtils.performTickHaptic(context)
                                        onSelectTargetMode(mode)
                                    }
                                    .testTag("volume_target_chip_${mode.name.lowercase()}")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 7.dp)
                                ) {
                                    Text(
                                        text = mode.label,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) BentoOnPrimary else BentoTextPrimary,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    // TV Volume row
                    DualVolumeSliderRow(
                        rowTag = "cast_hud_tv_row",
                        muteButtonTag = "btn_mute_tv_volume",
                        sliderTag = "slider_tv_volume",
                        percentTag = "text_tv_volume_percent",
                        title = deviceLabel,
                        icon = if (state.isTvMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.Default.Tv,
                        iconContentDescription = "Mute or unmute TV volume",
                        volume = state.tvVolume,
                        isTargetedByKeys = state.resolvedTarget == ResolvedCastVolumeTarget.TV ||
                            state.resolvedTarget == ResolvedCastVolumeTarget.BOTH,
                        onToggleMute = {
                            HapticUtils.performTickHaptic(context)
                            onToggleTvMute()
                        },
                        onValueChange = {
                            onInteractionChanged(true)
                            onSetTvVolume(it)
                        },
                        onValueChangeFinished = {
                            onInteractionChanged(false)
                        }
                    )

                    // Phone STREAM_MUSIC Volume row
                    DualVolumeSliderRow(
                        rowTag = "cast_hud_phone_row",
                        muteButtonTag = "btn_mute_phone_volume",
                        sliderTag = "slider_phone_volume",
                        percentTag = "text_phone_volume_percent",
                        title = if (state.isExternalPhoneAudioActive) {
                            "Phone · Active audio"
                        } else {
                            "Phone Media"
                        },
                        icon = if (state.isPhoneMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.Default.Smartphone,
                        iconContentDescription = "Mute or unmute phone volume",
                        volume = state.phoneVolume,
                        isTargetedByKeys = state.resolvedTarget == ResolvedCastVolumeTarget.PHONE ||
                            state.resolvedTarget == ResolvedCastVolumeTarget.BOTH,
                        onToggleMute = {
                            HapticUtils.performTickHaptic(context)
                            onTogglePhoneMute()
                        },
                        onValueChange = {
                            onInteractionChanged(true)
                            onSetPhoneVolume(it)
                        },
                        onValueChangeFinished = {
                            onInteractionChanged(false)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun DualVolumeSliderRow(
    rowTag: String,
    muteButtonTag: String,
    sliderTag: String,
    percentTag: String,
    title: String,
    icon: ImageVector,
    iconContentDescription: String,
    volume: Float,
    isTargetedByKeys: Boolean,
    onToggleMute: () -> Unit,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    val safeVol = volume.coerceIn(0f, 1f)
    val percent = (safeVol * 100f).roundToInt().coerceIn(0, 100)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isTargetedByKeys) {
            BentoPrimary.copy(alpha = 0.09f)
        } else {
            BentoCardPurple.copy(alpha = 0.45f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (isTargetedByKeys) BentoPrimary.copy(alpha = 0.42f) else BentoBorder.copy(alpha = 0.22f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(rowTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onToggleMute,
                modifier = Modifier
                    .size(36.dp)
                    .testTag(muteButtonTag)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = iconContentDescription,
                    tint = if (isTargetedByKeys) BentoPrimary else BentoTextSecondary,
                    modifier = Modifier.size(19.dp)
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = title,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = BentoTextPrimary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (isTargetedByKeys) {
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 6.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(BentoPrimary)
                        )
                    }
                    Text(
                        text = "$percent%",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isTargetedByKeys) BentoPrimary else BentoTextSecondary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.testTag(percentTag)
                    )
                }
                Slider(
                    value = safeVol,
                    onValueChange = onValueChange,
                    onValueChangeFinished = onValueChangeFinished,
                    colors = SliderDefaults.colors(
                        thumbColor = if (isTargetedByKeys) BentoPrimary else BentoTextPrimary,
                        activeTrackColor = if (isTargetedByKeys) BentoPrimary else BentoTextSecondary.copy(alpha = 0.75f),
                        inactiveTrackColor = BentoTextSecondary.copy(alpha = 0.22f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .testTag(sliderTag)
                )
            }
        }
    }
}
