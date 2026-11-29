package com.example.ui.theme

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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

/**
 * Dynamic layout metrics derived from actual available container constraints via [BoxWithConstraints].
 * Ensures every screen and sheet adapts seamlessly across small phones, tall flagships,
 * multi-window split-screen, foldables, and tablets without relying on static display metrics.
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
    val gridColumns: Int = 2,
    val bottomBarClearance: Dp = 124.dp
) {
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
