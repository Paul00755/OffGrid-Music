package com.example.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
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
 * Dynamic layout metrics derived from actual available container constraints via [BoxWithConstraints]
 * combined with live [WindowInsets] (status bar, 3-button vs gesture navigation bar, cutouts, and IME).
 * Ensures every screen, dialog, and sheet adapts cleanly across small phones, tall flagships,
 * 3-button navigation bars, landscape, multi-window split-screen, foldables, and tablets.
 */
@Immutable
data class AdaptiveLayoutMetrics(
    val widthDp: Dp = 400.dp,
    val heightDp: Dp = 840.dp,
    val usableWidthDp: Dp = widthDp,
    val usableHeightDp: Dp = heightDp,
    val statusBarTopDp: Dp = 0.dp,
    val navBarBottomDp: Dp = 0.dp,
    val imeBottomDp: Dp = 0.dp,
    val isThreeButtonNav: Boolean = false,
    val isImeVisible: Boolean = false,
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
    val sheetMaxHeight: Dp = 700.dp,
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

    /**
     * Computes a safe scrollable body height cap inside dialogs so headers and footer action
     * buttons never clip on short screens, 3-button nav devices, or when the IME is open.
     */
    fun proportionalDialogBodyMaxHeight(
        fraction: Float = 0.54f,
        reservedChromeDp: Dp = 156.dp,
        minHeight: Dp = 88.dp,
        maxHeight: Dp = 520.dp
    ): Dp {
        val budget = (dialogMaxHeight - reservedChromeDp).coerceAtLeast(72.dp)
        val effectiveMin = minOf(minHeight, budget)
        val desired = (dialogMaxHeight * fraction).coerceIn(effectiveMin, maxHeight)
        return minOf(desired, budget).coerceAtLeast(effectiveMin)
    }

    /**
     * Computes a safe scrollable body height cap inside modal bottom sheets accounting for
     * status/nav bars, 3-button nav bar height, and active IME height.
     */
    fun proportionalSheetBodyMaxHeight(
        fraction: Float = 0.62f,
        reservedChromeDp: Dp = 160.dp,
        minHeight: Dp = 96.dp,
        maxHeight: Dp = 560.dp
    ): Dp {
        val budget = (sheetMaxHeight - reservedChromeDp).coerceAtLeast(80.dp)
        val effectiveMin = minOf(minHeight, budget)
        val desired = (sheetMaxHeight * fraction).coerceIn(effectiveMin, maxHeight)
        return minOf(desired, budget).coerceAtLeast(effectiveMin)
    }

    companion object {
        fun fromConstraints(
            maxWidth: Dp,
            maxHeight: Dp,
            safeTopInset: Dp = 0.dp,
            safeBottomInset: Dp = 0.dp,
            safeHorizontalInset: Dp = 0.dp,
            imeBottomInset: Dp = 0.dp,
            tappableBottomInset: Dp = 0.dp
        ): AdaptiveLayoutMetrics {
            val cleanTopInset = safeTopInset.coerceAtLeast(0.dp)
            val cleanNavBottomInset = safeBottomInset.coerceAtLeast(0.dp)
            val cleanHorizontalInset = safeHorizontalInset.coerceAtLeast(0.dp)
            val cleanImeBottom = imeBottomInset.coerceAtLeast(0.dp)
            val cleanTappableBottom = tappableBottomInset.coerceAtLeast(0.dp)

            val effectiveBottomChrome = maxOf(cleanNavBottomInset, cleanImeBottom)
            val usableWidth = (maxWidth - cleanHorizontalInset).coerceAtLeast(minOf(maxWidth, 240.dp))
            val usableHeight = (maxHeight - cleanTopInset - effectiveBottomChrome)
                .coerceAtLeast(minOf(maxHeight, 200.dp))

            val isThreeButtonNav = cleanTappableBottom >= 28.dp || cleanNavBottomInset >= 36.dp
            val isImeVisible = cleanImeBottom > (cleanNavBottomInset + 40.dp)

            val widthClass = when {
                usableWidth < 360.dp -> AdaptiveWidthClass.COMPACT_NARROW
                usableWidth < 600.dp -> AdaptiveWidthClass.COMPACT
                usableWidth < 840.dp -> AdaptiveWidthClass.MEDIUM
                else -> AdaptiveWidthClass.EXPANDED
            }
            val isCompactNarrow = widthClass == AdaptiveWidthClass.COMPACT_NARROW
            val isShortScreen = usableHeight < 660.dp || (isThreeButtonNav && maxHeight < 710.dp)
            val isLandscape = usableWidth > usableHeight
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
                usableWidth >= 840.dp -> 4
                usableWidth >= 600.dp -> 3
                else -> 2
            }
            val bottomBarClearance = (if (isShortScreen) 114.dp else 124.dp) +
                if (isThreeButtonNav) 12.dp else 0.dp

            val dialogOuterPadding = when (widthClass) {
                AdaptiveWidthClass.COMPACT_NARROW -> 10.dp
                AdaptiveWidthClass.COMPACT -> 16.dp
                AdaptiveWidthClass.MEDIUM -> 24.dp
                AdaptiveWidthClass.EXPANDED -> 32.dp
            }
            val availableDialogW = (usableWidth - dialogOuterPadding * 2).coerceAtLeast(240.dp)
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
            val heightRatio = when {
                isImeVisible -> 0.94f
                isShortScreen || isLandscape -> 0.92f
                else -> 0.88f
            }
            val dialogMaxHeight = (usableHeight * heightRatio)
                .coerceAtMost((usableHeight - 20.dp).coerceAtLeast(180.dp))
                .coerceIn(180.dp, 820.dp)
            val sheetRatio = when {
                isImeVisible -> 0.94f
                isShortScreen || isLandscape -> 0.90f
                else -> 0.86f
            }
            val sheetMaxHeight = (usableHeight * sheetRatio)
                .coerceAtMost((usableHeight - 16.dp).coerceAtLeast(200.dp))
                .coerceIn(200.dp, 780.dp)
            val dialogContentPadding = when {
                isCompactNarrow || isShortScreen || isImeVisible -> 16.dp
                isMediumOrWider -> 24.dp
                else -> 20.dp
            }
            val dialogCornerRadius = if (isCompactNarrow || isShortScreen) 22.dp else 28.dp

            return AdaptiveLayoutMetrics(
                widthDp = maxWidth,
                heightDp = maxHeight,
                usableWidthDp = usableWidth,
                usableHeightDp = usableHeight,
                statusBarTopDp = cleanTopInset,
                navBarBottomDp = cleanNavBottomInset,
                imeBottomDp = cleanImeBottom,
                isThreeButtonNav = isThreeButtonNav,
                isImeVisible = isImeVisible,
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
                sheetMaxHeight = sheetMaxHeight,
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
private val LocalInsideAdaptiveDialog = staticCompositionLocalOf { false }

internal fun resolveAdaptiveDialogEffectiveHeight(
    isNestedDialog: Boolean,
    rawWindowHeightDp: Dp,
    parentHeightDp: Dp,
    statusTopDp: Dp,
    bottomInsetDp: Dp
): Dp {
    if (isNestedDialog) {
        // BoxWithConstraints inside the nested Dialog already has navigationBarsPadding().imePadding()
        // applied; never subtract parent insets a second time from an outer dialog's shrunk height.
        return rawWindowHeightDp.coerceAtLeast(180.dp)
    }
    val activityViewportWithoutChrome = (parentHeightDp - statusTopDp - bottomInsetDp)
        .coerceAtLeast(180.dp)
    return minOf(rawWindowHeightDp, activityViewportWithoutChrome).coerceAtLeast(180.dp)
}

@Composable
fun ProvideAdaptiveLayoutMetrics(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val statusTopDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    val navBottomDp = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
    val tappableBottomDp = with(density) { WindowInsets.tappableElement.getBottom(density).toDp() }
    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp() }
    val safeHorizontalDp = with(density) {
        val safe = WindowInsets.safeDrawing
        (safe.getLeft(density, layoutDirection) + safe.getRight(density, layoutDirection)).toDp()
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val metrics = remember(
            maxWidth,
            maxHeight,
            statusTopDp,
            navBottomDp,
            tappableBottomDp,
            imeBottomDp,
            safeHorizontalDp
        ) {
            AdaptiveLayoutMetrics.fromConstraints(
                maxWidth = maxWidth,
                maxHeight = maxHeight,
                safeTopInset = statusTopDp,
                safeBottomInset = navBottomDp,
                safeHorizontalInset = safeHorizontalDp,
                imeBottomInset = imeBottomDp,
                tappableBottomInset = tappableBottomDp
            )
        }
        CompositionLocalProvider(LocalAdaptiveMetrics provides metrics) {
            content()
        }
    }
}

/**
 * Container-aware adaptive Dialog wrapper. Measures the live dialog window constraints via
 * [BoxWithConstraints] combined with system/navigation-bar/IME insets so dialogs automatically
 * scale across narrow phones, 3-button navigation bars, open keyboards, landscape, split-screen,
 * foldables, and tablets while preserving native outside-tap dismissal.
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
    val isNestedDialog = LocalInsideAdaptiveDialog.current
    val density = LocalDensity.current
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = dismissOnBackPress,
            dismissOnClickOutside = dismissOnClickOutside
        )
    ) {
        val dialogImeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp() }
        val dialogNavBottomDp = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
        val dialogStatusTopDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
        val dialogTappableBottomDp = with(density) { WindowInsets.tappableElement.getBottom(density).toDp() }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding(),
            contentAlignment = Alignment.Center
        ) {
            val rawWidth = if (maxWidth.value.isFinite() && maxWidth > 0.dp) maxWidth else parentMetrics.usableWidthDp
            val rawHeight = if (maxHeight.value.isFinite() && maxHeight > 0.dp) maxHeight else parentMetrics.usableHeightDp

            // Avoid double-subtracting insets in nested dialogs (e.g. Search Online Covers inside
            // Tag & Lyrics Editor) where parentMetrics.heightDp is already reduced by IME/chrome.
            val effectiveWidth = minOf(rawWidth, parentMetrics.usableWidthDp).coerceAtLeast(240.dp)
            val effectiveHeight = resolveAdaptiveDialogEffectiveHeight(
                isNestedDialog = isNestedDialog,
                rawWindowHeightDp = rawHeight,
                parentHeightDp = parentMetrics.heightDp,
                statusTopDp = maxOf(parentMetrics.statusBarTopDp, dialogStatusTopDp),
                bottomInsetDp = maxOf(parentMetrics.navBarBottomDp, dialogNavBottomDp, parentMetrics.imeBottomDp, dialogImeBottomDp)
            )

            val dialogMetrics = remember(
                effectiveWidth,
                effectiveHeight,
                parentMetrics.isThreeButtonNav,
                dialogTappableBottomDp,
                dialogImeBottomDp,
                parentMetrics.imeBottomDp,
                parentMetrics.navBarBottomDp,
                parentMetrics.statusBarTopDp
            ) {
                AdaptiveLayoutMetrics.fromConstraints(
                    maxWidth = effectiveWidth,
                    maxHeight = effectiveHeight,
                    tappableBottomInset = maxOf(
                        dialogTappableBottomDp,
                        if (parentMetrics.isThreeButtonNav) 36.dp else 0.dp
                    )
                ).copy(
                    statusBarTopDp = maxOf(parentMetrics.statusBarTopDp, dialogStatusTopDp),
                    navBarBottomDp = maxOf(parentMetrics.navBarBottomDp, dialogNavBottomDp),
                    imeBottomDp = maxOf(parentMetrics.imeBottomDp, dialogImeBottomDp),
                    isThreeButtonNav = parentMetrics.isThreeButtonNav || dialogTappableBottomDp >= 28.dp,
                    isImeVisible = parentMetrics.isImeVisible || dialogImeBottomDp > 40.dp
                )
            }
            val resolvedMaxWidth = dialogMetrics.maxWidthFor(size)
            val resolvedMaxHeight = dialogMetrics.dialogMaxHeight
            CompositionLocalProvider(
                LocalAdaptiveMetrics provides dialogMetrics,
                LocalInsideAdaptiveDialog provides true
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = dialogMetrics.dialogOuterPadding,
                            vertical = if (dialogMetrics.isShortScreen || dialogMetrics.isLandscape || dialogMetrics.isImeVisible) 8.dp else 16.dp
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
        .navigationBarsPadding()
        .imePadding()
        .padding(
            horizontal = metrics.dialogOuterPadding,
            vertical = if (metrics.isShortScreen || metrics.isLandscape || metrics.isImeVisible) 8.dp else 16.dp
        )
        .widthIn(max = metrics.maxWidthFor(size))
        .fillMaxWidth()
        .heightIn(max = metrics.dialogMaxHeight)
}

