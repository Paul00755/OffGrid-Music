package com.example.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Container-driven adaptive window width classes based on Material Design 3 breakpoints,
 * plus a COMPACT_NARROW tier for smaller phones (< 360dp) and split-screen panes.
 */
enum class AdaptiveWidthClass {
    COMPACT_NARROW,
    COMPACT,
    MEDIUM,
    EXPANDED
}

enum class AdaptiveDialogSize {
    COMPACT,
    STANDARD,
    WIDE
}

/**
 * Dynamic layout metrics derived from actual available container constraints via [BoxWithConstraints].
 * Ensures every screen, dialog, and sheet adapts seamlessly across small phones, tall flagships,
 * landscape, multi-window split-screen, foldables, and tablets without relying on static display metrics.
 */
@Immutable
data class AdaptiveLayoutMetrics(
    val widthDp: Dp = 400.dp,
    val heightDp: Dp = 840.dp,
    val widthClass: AdaptiveWidthClass = AdaptiveWidthClass.COMPACT,
    val isCompactNarrow: Boolean = false,
    val isShortScreen: Boolean = false,
    val isLandscape: Boolean = false,
    val isMediumOrWider: Boolean = false,
    val isExpanded: Boolean = false,
    val horizontalPadding: Dp = 16.dp,
    val sectionSpacing: Dp = 16.dp,
    val listContentMaxWidth: Dp = 840.dp,
    val formContentMaxWidth: Dp = 720.dp,
    val sheetContentMaxWidth: Dp = 620.dp,
    val playerContentMaxWidth: Dp = 560.dp,
    val compactDialogMaxWidth: Dp = 360.dp,
    val dialogMaxWidth: Dp = 412.dp,
    val wideDialogMaxWidth: Dp = 440.dp,
    val dialogMaxHeight: Dp = 740.dp,
    val dialogOuterPadding: Dp = 16.dp,
    val dialogContentPadding: Dp = 20.dp,
    val dialogCornerRadius: Dp = 26.dp,
    val gridColumns: Int = 2,
    val bottomBarClearance: Dp = 124.dp
) {
    fun maxWidthFor(size: AdaptiveDialogSize): Dp = when (size) {
        AdaptiveDialogSize.COMPACT -> compactDialogMaxWidth
        AdaptiveDialogSize.STANDARD -> dialogMaxWidth
        AdaptiveDialogSize.WIDE -> wideDialogMaxWidth
    }

    companion object {
        fun fromConstraints(maxWidth: Dp, maxHeight: Dp): AdaptiveLayoutMetrics {
            val widthClass = when {
                maxWidth < 360.dp -> AdaptiveWidthClass.COMPACT_NARROW
                maxWidth < 600.dp -> AdaptiveWidthClass.COMPACT
                maxWidth < 840.dp -> AdaptiveWidthClass.MEDIUM
                else -> AdaptiveWidthClass.EXPANDED
            }
            val isCompactNarrow = widthClass == AdaptiveWidthClass.COMPACT_NARROW
            val isShortScreen = maxHeight < 680.dp
            val isLandscape = maxWidth > maxHeight
            val isMediumOrWider = widthClass == AdaptiveWidthClass.MEDIUM || widthClass == AdaptiveWidthClass.EXPANDED
            val isExpanded = widthClass == AdaptiveWidthClass.EXPANDED

            val horizontalPadding = when (widthClass) {
                AdaptiveWidthClass.COMPACT_NARROW -> 12.dp
                AdaptiveWidthClass.COMPACT -> 16.dp
                AdaptiveWidthClass.MEDIUM -> 24.dp
                AdaptiveWidthClass.EXPANDED -> 32.dp
            }
            val sectionSpacing = when {
                isCompactNarrow || isShortScreen -> 14.dp
                isMediumOrWider -> 20.dp
                else -> 16.dp
            }
            val gridColumns = when {
                maxWidth >= 840.dp -> 4
                maxWidth >= 600.dp -> 3
                else -> 2
            }
            val bottomBarClearance = if (isShortScreen) 114.dp else 124.dp

            val dialogOuterPadding = when (widthClass) {
                AdaptiveWidthClass.COMPACT_NARROW -> 10.dp
                AdaptiveWidthClass.COMPACT -> 16.dp
                AdaptiveWidthClass.MEDIUM -> 24.dp
                AdaptiveWidthClass.EXPANDED -> 32.dp
            }
            val availableDialogW = (maxWidth - dialogOuterPadding * 2).coerceAtLeast(240.dp)
            val compactDialogMaxWidth = minOf(
                availableDialogW,
                when (widthClass) {
                    AdaptiveWidthClass.COMPACT_NARROW -> availableDialogW
                    AdaptiveWidthClass.COMPACT -> 368.dp
                    AdaptiveWidthClass.MEDIUM -> 420.dp
                    AdaptiveWidthClass.EXPANDED -> 460.dp
                }
            )
            val dialogMaxWidth = minOf(
                availableDialogW,
                when (widthClass) {
                    AdaptiveWidthClass.COMPACT_NARROW -> availableDialogW
                    AdaptiveWidthClass.COMPACT -> 412.dp
                    AdaptiveWidthClass.MEDIUM -> 500.dp
                    AdaptiveWidthClass.EXPANDED -> 560.dp
                }
            )
            val wideDialogMaxWidth = minOf(
                availableDialogW,
                when (widthClass) {
                    AdaptiveWidthClass.COMPACT_NARROW -> availableDialogW
                    AdaptiveWidthClass.COMPACT -> 448.dp
                    AdaptiveWidthClass.MEDIUM -> 560.dp
                    AdaptiveWidthClass.EXPANDED -> 640.dp
                }
            )
            val heightRatio = if (isShortScreen || isLandscape) 0.92f else 0.88f
            val dialogMaxHeight = (maxHeight * heightRatio).coerceAtMost((maxHeight - 20.dp).coerceAtLeast(220.dp))
                .coerceIn(220.dp, 820.dp)
            val dialogContentPadding = when {
                isCompactNarrow || isShortScreen -> 16.dp
                isMediumOrWider -> 24.dp
                else -> 20.dp
            }
            val dialogCornerRadius = if (isCompactNarrow || isShortScreen) 22.dp else 28.dp

            return AdaptiveLayoutMetrics(
                widthDp = maxWidth,
                heightDp = maxHeight,
                widthClass = widthClass,
                isCompactNarrow = isCompactNarrow,
                isShortScreen = isShortScreen,
                isLandscape = isLandscape,
                isMediumOrWider = isMediumOrWider,
                isExpanded = isExpanded,
                horizontalPadding = horizontalPadding,
                sectionSpacing = sectionSpacing,
                listContentMaxWidth = if (isExpanded) 960.dp else 840.dp,
                formContentMaxWidth = 720.dp,
                sheetContentMaxWidth = 620.dp,
                playerContentMaxWidth = 560.dp,
                compactDialogMaxWidth = compactDialogMaxWidth,
                dialogMaxWidth = dialogMaxWidth,
                wideDialogMaxWidth = wideDialogMaxWidth,
                dialogMaxHeight = dialogMaxHeight,
                dialogOuterPadding = dialogOuterPadding,
                dialogContentPadding = dialogContentPadding,
                dialogCornerRadius = dialogCornerRadius,
                gridColumns = gridColumns,
                bottomBarClearance = bottomBarClearance
            )
        }
    }
}

val LocalAdaptiveMetrics = staticCompositionLocalOf { AdaptiveLayoutMetrics() }

@Composable
fun ProvideAdaptiveLayoutMetrics(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val metrics = remember(maxWidth, maxHeight) {
            AdaptiveLayoutMetrics.fromConstraints(maxWidth = maxWidth, maxHeight = maxHeight)
        }
        CompositionLocalProvider(LocalAdaptiveMetrics provides metrics) {
            content()
        }
    }
}

/**
 * Container-aware adaptive Dialog wrapper. Measures the live dialog window constraints via
 * [BoxWithConstraints] so dialogs automatically scale across narrow phones, short/landscape
 * viewports, split-screen, foldables, and tablets while preserving native outside-tap dismissal.
 */
@Composable
fun AdaptiveDialogWindow(
    onDismissRequest: () -> Unit,
    size: AdaptiveDialogSize = AdaptiveDialogSize.STANDARD,
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    content: @Composable (dialogMetrics: AdaptiveLayoutMetrics, maxDialogWidth: Dp, maxDialogHeight: Dp) -> Unit
) {
    val parentMetrics = LocalAdaptiveMetrics.current
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = dismissOnBackPress,
            dismissOnClickOutside = dismissOnClickOutside
        )
    ) {
        BoxWithConstraints(contentAlignment = Alignment.Center) {
            val effectiveWidth = if (maxWidth.value.isFinite() && maxWidth > 0.dp) maxWidth else parentMetrics.widthDp
            val effectiveHeight = if (maxHeight.value.isFinite() && maxHeight > 0.dp) maxHeight else parentMetrics.heightDp
            val dialogMetrics = remember(effectiveWidth, effectiveHeight) {
                AdaptiveLayoutMetrics.fromConstraints(maxWidth = effectiveWidth, maxHeight = effectiveHeight)
            }
            val resolvedMaxWidth = dialogMetrics.maxWidthFor(size)
            val resolvedMaxHeight = dialogMetrics.dialogMaxHeight
            CompositionLocalProvider(LocalAdaptiveMetrics provides dialogMetrics) {
                Box(
                    modifier = Modifier
                        .padding(
                            horizontal = dialogMetrics.dialogOuterPadding,
                            vertical = if (dialogMetrics.isShortScreen || dialogMetrics.isLandscape) 8.dp else 16.dp
                        )
                        .widthIn(max = resolvedMaxWidth)
                        .heightIn(max = resolvedMaxHeight),
                    contentAlignment = Alignment.Center
                ) {
                    content(dialogMetrics, resolvedMaxWidth, resolvedMaxHeight)
                }
            }
        }
    }
}

/**
 * Standard adaptive width/height modifier for Material 3 [androidx.compose.material3.AlertDialog]
 * paired with `DialogProperties(usePlatformDefaultWidth = false)`.
 */
@Composable
fun rememberAdaptiveAlertDialogModifier(
    size: AdaptiveDialogSize = AdaptiveDialogSize.STANDARD
): Modifier {
    val metrics = LocalAdaptiveMetrics.current
    return Modifier
        .padding(
            horizontal = metrics.dialogOuterPadding,
            vertical = if (metrics.isShortScreen || metrics.isLandscape) 8.dp else 16.dp
        )
        .widthIn(max = metrics.maxWidthFor(size))
        .fillMaxWidth()
        .heightIn(max = metrics.dialogMaxHeight)
}

