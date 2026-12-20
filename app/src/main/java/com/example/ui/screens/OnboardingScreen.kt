package com.example.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.FolderInfo
import com.example.scanner.ScanProgress
import com.example.ui.components.OnboardingLaunchIntro
import com.example.ui.theme.*
import com.example.util.HapticUtils
import kotlin.math.roundToInt

enum class InitialScanMode {
    SPECIFIC_FOLDERS,
    FULL_DEVICE
}

private data class OnboardingThemeOption(
    val id: String,
    val title: String,
    val subtitle: String,
    val previewBg: Color,
    val previewSurface: Color,
    val previewAccent: Color,
    val previewInk: Color,
    val icon: ImageVector
)

private data class OnboardingFeatureHighlight(
    val icon: ImageVector,
    val title: String,
    val subtitle: String
)

/**
 * Editorial, open-canvas 4-step Onboarding experience for OffGrid Music:
 * - Zero nested box-inside-box cards: generous breathing room, hairline dividers, luminous aurora stage
 * - Preserves 100% of original options, theme picker, UI Layout Studio shadow mode, storage access,
 *   full-device scan toggle + confirmations, short-clip duration slider/presets, folder picker, and scan progress
 * - Finishing Step 4 plays a silky 3.4s native [OnboardingLaunchIntro] ("Your Music. Your Way.") before opening Home
 */
@Composable
fun OnboardingScreen(
    scanProgress: ScanProgress,
    hasAllFilesAccess: Boolean = false,
    folders: List<FolderInfo> = emptyList(),
    ignoreDurationSec: Int = 0,
    maxDurationSec: Int = 360,
    fullDeviceScan: Boolean = false,
    selectedThemeMode: String = "DARK",
    isSystemDark: Boolean = true,
    nowPlayingLayout: String = NowPlayingLayout.NEON_WAVEFORM.id,
    homeScreenLayout: String = "HERO_SPOTLIGHT",
    playlistsLayout: String = "BENTO_GRID",
    lyricsLayout: String = "CLASSIC_DEFAULT",
    onSelectThemeMode: (String) -> Unit = {},
    onConfirmLayouts: (nowPlaying: String, home: String, playlists: String, lyrics: String) -> Unit = { _, _, _, _ -> },
    onSetFullDeviceScan: (Boolean) -> Unit = {},
    onSetIgnoreAudioDuration: (Int) -> Unit = {},
    onSetSongDurationRange: (minSec: Int, maxSec: Int) -> Unit = { _, _ -> },
    onAddFolder: (path: String, name: String, isExcluded: Boolean) -> Unit = { _, _, _ -> },
    onRemoveFolder: (path: String) -> Unit = {},
    onRequestStoragePermission: () -> Unit = {},
    onStartScan: (forceFullScan: Boolean) -> Unit = {},
    onComplete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val adaptiveMetrics = LocalAdaptiveMetrics.current
    val totalSteps = 4
    var currentStep by remember { mutableIntStateOf(1) }
    var localFullScan by remember(fullDeviceScan) { mutableStateOf(fullDeviceScan) }
    var isPickingForExclusion by remember { mutableStateOf(false) }
    var showOnboardingLayoutStudio by remember { mutableStateOf(false) }
    var hasCustomizedLayouts by remember { mutableStateOf(false) }
    var showLaunchIntro by remember { mutableStateOf(false) }

    // Confirmation dialogs when Full-Device Scan is toggled or started while folders are configured
    var showFullScanToggleConfirmDialog by remember { mutableStateOf(false) }
    var showFullScanStartConfirmDialog by remember { mutableStateOf(false) }

    val includedFolders = remember(folders) { folders.filter { !it.isExcluded } }
    val excludedFolders = remember(folders) { folders.filter { it.isExcluded } }

    // Cinematic post-onboarding launch animation (plays right after tapping Get Started on Step 4)
    if (showLaunchIntro) {
        OnboardingLaunchIntro(
            onFinished = onComplete,
            modifier = modifier
        )
        return
    }

    // Full-screen structural shadow UI Layout Studio during Onboarding Step 2
    if (showOnboardingLayoutStudio) {
        UiLayoutStudioScreen(
            initialTabId = "NOW_PLAYING",
            currentNowPlayingLayout = nowPlayingLayout,
            currentHomeScreenLayout = homeScreenLayout,
            currentPlaylistsLayout = playlistsLayout,
            currentLyricsLayout = lyricsLayout,
            waveformStyle = "SNAKE",
            isWaveformUserOverridden = false,
            themeMode = selectedThemeMode,
            isGradientEffect = true,
            isGlassEffect = true,
            useDarkColors = false,
            showVolumeBar = false,
            showAdvancedSongInfo = true,
            homeSections = listOf("CONTINUE_LISTENING", "QUICK_ACTIONS", "STATS", "RECENTLY_PLAYED", "MOST_PLAYED"),
            isOnboardingShadowMode = true,
            onSkipOnboarding = {
                showOnboardingLayoutStudio = false
                currentStep++
            },
            onConfirmLayouts = { np, home, pl, lyr ->
                hasCustomizedLayouts = true
                onConfirmLayouts(np, home, pl, lyr)
            },
            onBack = { showOnboardingLayoutStudio = false },
            modifier = modifier
        )
        return
    }

    // Handle system Back button inside Onboarding steps (Step 4 -> Step 3 -> Step 2 -> Step 1)
    BackHandler(enabled = currentStep > 1) {
        currentStep--
    }

    // Native Android System File Manager Folder Picker (OpenDocumentTree) — matches Settings UI
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val docId = android.provider.DocumentsContract.getTreeDocumentId(uri)
                val parts = docId.split(":")
                val storageType = parts.firstOrNull() ?: ""
                val subPath = if (parts.size > 1) parts[1] else ""

                val resolvedPath = when {
                    storageType.equals("primary", ignoreCase = true) -> {
                        if (subPath.isNotBlank()) "/storage/emulated/0/$subPath" else "/storage/emulated/0"
                    }
                    storageType.startsWith("raw:") -> {
                        storageType.removePrefix("raw:").trimEnd('/')
                    }
                    storageType.startsWith("/") -> {
                        if (subPath.isNotBlank()) "$storageType/$subPath" else storageType
                    }
                    else -> {
                        if (subPath.isNotBlank()) "/storage/$storageType/$subPath" else "/storage/$storageType"
                    }
                }

                val folderName = if (subPath.isNotBlank()) {
                    subPath.substringAfterLast('/')
                } else {
                    resolvedPath.substringAfterLast('/').ifBlank { "Selected Folder" }
                }

                onAddFolder(resolvedPath, folderName, isPickingForExclusion)
            } catch (_: Exception) {}
        }
    }

    // Duration filter state matching Settings UI (presets + smooth 0..180s slider)
    val durationPresets = remember {
        listOf(
            0 to "All Audio",
            15 to "15s",
            30 to "30s",
            45 to "45s",
            60 to "1m",
            120 to "2m"
        )
    }
    var currentSliderValue by remember(ignoreDurationSec) {
        mutableFloatStateOf(ignoreDurationSec.toFloat().coerceIn(0f, 180f))
    }
    var isDraggingSlider by remember { mutableStateOf(false) }
    val displayDuration = (if (isDraggingSlider) currentSliderValue.roundToInt() else ignoreDurationSec).coerceIn(0, 180)

    val isDarkTheme = BentoBackground.luminance() < 0.5f
    val animatedBg by animateColorAsState(
        targetValue = BentoBackground,
        animationSpec = tween(360, easing = FastOutSlowInEasing),
        label = "onboarding_bg"
    )
    val secondaryAmbient = LocalGlassThemeConfig.current.secondaryTintColor
    val hairlineColor = if (isDarkTheme) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.08f)

    val stepTitle = remember(currentStep) {
        when (currentStep) {
            1 -> "Welcome"
            2 -> "Appearance"
            3 -> "Storage Access"
            else -> "Library Setup"
        }
    }
    val contentMaxWidth = minOf(adaptiveMetrics.formContentMaxWidth, 540.dp)
    val horizontalPad = if (adaptiveMetrics.isCompactNarrow) 20.dp else 26.dp

    val welcomeHighlights = remember {
        listOf(
            OnboardingFeatureHighlight(
                icon = Icons.Default.GraphicEq,
                title = "Lossless Local Playback",
                subtitle = "Hi-Res audio, smooth crossfade & built-in studio EQ"
            ),
            OnboardingFeatureHighlight(
                icon = Icons.Default.AutoAwesome,
                title = "Neon Studio & Live Lyrics",
                subtitle = "Dynamic artwork colors, synced lyrics & home widgets"
            ),
            OnboardingFeatureHighlight(
                icon = Icons.Default.VerifiedUser,
                title = "Offline-First & Private",
                subtitle = "Zero ads, zero trackers — your library stays on device"
            )
        )
    }

    val ambientTransition = rememberInfiniteTransition(label = "onboarding_aurora")
    val glowAlpha by ambientTransition.animateFloat(
        initialValue = if (isDarkTheme) 0.16f else 0.10f,
        targetValue = if (isDarkTheme) 0.28f else 0.18f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "aurora_alpha"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(animatedBg)
    ) {
        // Atmospheric open-canvas dual aurora glow — breathes smoothly with zero boxed chrome
        val primaryAmbient = BentoPrimary
        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryAmbient.copy(alpha = glowAlpha),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.22f, size.height * 0.08f),
                    radius = size.maxDimension * 0.56f
                ),
                radius = size.maxDimension * 0.56f,
                center = Offset(size.width * 0.22f, size.height * 0.08f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        secondaryAmbient.copy(alpha = glowAlpha * 0.55f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.88f, size.height * 0.84f),
                    radius = size.maxDimension * 0.52f
                ),
                radius = size.maxDimension * 0.52f,
                center = Offset(size.width * 0.88f, size.height * 0.84f)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = horizontalPad, vertical = if (adaptiveMetrics.isShortScreen) 10.dp else 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Minimal hairline step header (no heavy badge boxes)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = contentMaxWidth)
                    .padding(top = if (adaptiveMetrics.isShortScreen) 2.dp else 8.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "$currentStep / $totalSteps",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        color = BentoPrimary
                    )
                    Text(
                        text = stepTitle.uppercase(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.6.sp,
                        color = BentoTextSecondary
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    for (i in 1..totalSteps) {
                        val isActive = i == currentStep
                        val isCompleted = i < currentStep
                        val segColor by animateColorAsState(
                            targetValue = when {
                                isActive -> BentoPrimary
                                isCompleted -> BentoPrimary.copy(alpha = 0.48f)
                                else -> hairlineColor
                            },
                            animationSpec = tween(260),
                            label = "seg_color_$i"
                        )
                        Box(
                            modifier = Modifier
                                .weight(if (isActive) 1.9f else 1f)
                                .height(3.5.dp)
                                .clip(CircleShape)
                                .background(segColor)
                        )
                    }
                }
            }

            // Open-Canvas Animated Step Content
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = currentStep,
                    transitionSpec = {
                        val forward = targetState >= initialState
                        val slideIn = slideInHorizontally(
                            animationSpec = tween(320, easing = FastOutSlowInEasing),
                            initialOffsetX = { fullWidth -> if (forward) fullWidth / 4 else -fullWidth / 4 }
                        ) + fadeIn(animationSpec = tween(260)) + scaleIn(
                            initialScale = 0.97f,
                            animationSpec = tween(300, easing = FastOutSlowInEasing)
                        )
                        val slideOut = slideOutHorizontally(
                            animationSpec = tween(240, easing = FastOutSlowInEasing),
                            targetOffsetX = { fullWidth -> if (forward) -fullWidth / 5 else fullWidth / 5 }
                        ) + fadeOut(animationSpec = tween(190))
                        slideIn togetherWith slideOut
                    },
                    label = "onboarding_step_transition"
                ) { step ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = contentMaxWidth),
                        contentAlignment = Alignment.Center
                    ) {
                        when (step) {
                            1 -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .widthIn(max = contentMaxWidth)
                                        .verticalScroll(rememberScrollState())
                                        .padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(if (adaptiveMetrics.isShortScreen) 18.dp else 26.dp)
                                ) {
                                    // Floating Emblem with luminous radial aura (no boxy frame)
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.size(if (adaptiveMetrics.isShortScreen) 104.dp else 128.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(CircleShape)
                                                .background(
                                                    Brush.radialGradient(
                                                        colors = listOf(
                                                            BentoPrimary.copy(alpha = glowAlpha + 0.14f),
                                                            secondaryAmbient.copy(alpha = glowAlpha * 0.45f),
                                                            Color.Transparent
                                                        )
                                                    )
                                                )
                                        )
                                        Image(
                                            painter = painterResource(id = R.drawable.app_logo),
                                            contentDescription = "OffGrid Music Logo",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(if (adaptiveMetrics.isShortScreen) 80.dp else 94.dp)
                                                .clip(RoundedCornerShape(26.dp))
                                        )
                                    }

                                    // Editorial Headline & Subtitle directly on open canvas
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            text = "Welcome to OffGrid Music",
                                            fontSize = if (adaptiveMetrics.isCompactNarrow) 24.sp else 29.sp,
                                            fontWeight = FontWeight.Black,
                                            letterSpacing = (-0.5).sp,
                                            lineHeight = if (adaptiveMetrics.isCompactNarrow) 29.sp else 34.sp,
                                            color = BentoTextPrimary,
                                            textAlign = TextAlign.Center
                                        )
                                        Text(
                                            text = "Your offline-first studio music player built for effortless listening and rich visual craft.",
                                            fontSize = 14.5.sp,
                                            color = BentoTextSecondary,
                                            textAlign = TextAlign.Center,
                                            lineHeight = 21.sp,
                                            modifier = Modifier.padding(horizontal = 6.dp)
                                        )
                                    }

                                    // Open hairline-separated editorial highlight list (no nested boxes)
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        welcomeHighlights.forEachIndexed { idx, highlight ->
                                            if (idx > 0) {
                                                HorizontalDivider(
                                                    color = hairlineColor,
                                                    thickness = 0.75.dp,
                                                    modifier = Modifier.padding(start = 52.dp)
                                                )
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 14.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(38.dp)
                                                        .clip(CircleShape)
                                                        .background(BentoPrimary.copy(alpha = if (isDarkTheme) 0.16f else 0.12f)),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = highlight.icon,
                                                        contentDescription = null,
                                                        tint = BentoPrimary,
                                                        modifier = Modifier.size(19.dp)
                                                    )
                                                }
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = highlight.title,
                                                        fontSize = 15.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = BentoTextPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(
                                                        text = highlight.subtitle,
                                                        fontSize = 12.5.sp,
                                                        color = BentoTextSecondary,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                        lineHeight = 17.sp
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            2 -> {
                                val normalizedMode = selectedThemeMode.uppercase()
                                val themeOptions = remember(isSystemDark) {
                                    listOf(
                                        OnboardingThemeOption(
                                            id = "DARK",
                                            title = "Dark",
                                            subtitle = "Midnight Obsidian",
                                            previewBg = Color(0xFF0E111A),
                                            previewSurface = Color(0xFF1A1F30),
                                            previewAccent = Color(0xFFA78BFA),
                                            previewInk = Color.White,
                                            icon = Icons.Default.DarkMode
                                        ),
                                        OnboardingThemeOption(
                                            id = "LIGHT",
                                            title = "Light",
                                            subtitle = "Crisp daylight UI",
                                            previewBg = Color(0xFFF6F7FB),
                                            previewSurface = Color(0xFFFFFFFF),
                                            previewAccent = Color(0xFF6D28D9),
                                            previewInk = Color(0xFF0F172A),
                                            icon = Icons.Default.LightMode
                                        ),
                                        OnboardingThemeOption(
                                            id = "AMOLED",
                                            title = "AMOLED",
                                            subtitle = "True pitch black",
                                            previewBg = Color(0xFF000000),
                                            previewSurface = Color(0xFF101016),
                                            previewAccent = Color(0xFF38BDF8),
                                            previewInk = Color.White,
                                            icon = Icons.Default.Contrast
                                        ),
                                        OnboardingThemeOption(
                                            id = "SYSTEM",
                                            title = "System",
                                            subtitle = if (isSystemDark) "Follows OS (Dark)" else "Follows OS (Light)",
                                            previewBg = if (isSystemDark) Color(0xFF141824) else Color(0xFFEDF2FA),
                                            previewSurface = if (isSystemDark) Color(0xFF22283A) else Color(0xFFFFFFFF),
                                            previewAccent = Color(0xFF8B5CF6),
                                            previewInk = if (isSystemDark) Color.White else Color(0xFF0F172A),
                                            icon = Icons.Default.BrightnessAuto
                                        )
                                    )
                                }

                                val activeLayoutSummary = remember(nowPlayingLayout, homeScreenLayout, playlistsLayout, lyricsLayout) {
                                    "${NowPlayingLayout.fromId(nowPlayingLayout).displayName} • ${HomeScreenLayout.fromId(homeScreenLayout).displayName}"
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .widthIn(max = contentMaxWidth)
                                        .verticalScroll(rememberScrollState())
                                        .padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(if (adaptiveMetrics.isShortScreen) 14.dp else 20.dp)
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "Choose Your Look",
                                            fontSize = if (adaptiveMetrics.isCompactNarrow) 23.sp else 27.sp,
                                            fontWeight = FontWeight.Black,
                                            letterSpacing = (-0.4).sp,
                                            color = BentoTextPrimary,
                                            textAlign = TextAlign.Center
                                        )
                                        Text(
                                            text = "Pick the theme that fits your vibe. Neon Studio is set as your default Now Playing screen across every mode.",
                                            fontSize = 13.5.sp,
                                            color = BentoTextSecondary,
                                            textAlign = TextAlign.Center,
                                            lineHeight = 19.sp
                                        )
                                    }

                                    // 2x2 Tactile Visual Theme Swatches (clean, elevated, borderless when unselected)
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        themeOptions.chunked(2).forEach { rowOptions ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                                            ) {
                                                rowOptions.forEach { option ->
                                                    val isSelected = normalizedMode == option.id
                                                    val tileScale by animateFloatAsState(
                                                        targetValue = if (isSelected) 1.0f else 0.975f,
                                                        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
                                                        label = "theme_tile_scale_${option.id}"
                                                    )
                                                    Column(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .scale(tileScale)
                                                            .clip(RoundedCornerShape(20.dp))
                                                            .clickable {
                                                                HapticUtils.performClickHaptic(context)
                                                                onSelectThemeMode(option.id)
                                                            }
                                                            .testTag("onboarding_theme_${option.id.lowercase()}"),
                                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .height(if (adaptiveMetrics.isShortScreen) 66.dp else 82.dp)
                                                                .clip(RoundedCornerShape(20.dp))
                                                                .background(
                                                                    Brush.linearGradient(
                                                                        colors = listOf(option.previewBg, option.previewSurface)
                                                                    )
                                                                )
                                                                .border(
                                                                    width = if (isSelected) 2.2.dp else 0.8.dp,
                                                                    color = if (isSelected) BentoPrimary else option.previewInk.copy(alpha = 0.12f),
                                                                    shape = RoundedCornerShape(20.dp)
                                                                )
                                                                .padding(12.dp)
                                                        ) {
                                                            // Mini abstract player waveform artwork inside swatch
                                                            Column(
                                                                modifier = Modifier.fillMaxSize(),
                                                                verticalArrangement = Arrangement.SpaceBetween
                                                            ) {
                                                                Row(
                                                                    modifier = Modifier.fillMaxWidth(),
                                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                                    verticalAlignment = Alignment.CenterVertically
                                                                ) {
                                                                    Icon(
                                                                        imageVector = option.icon,
                                                                        contentDescription = null,
                                                                        tint = option.previewAccent,
                                                                        modifier = Modifier.size(18.dp)
                                                                    )
                                                                    if (isSelected) {
                                                                        Icon(
                                                                            imageVector = Icons.Default.CheckCircle,
                                                                            contentDescription = "Selected",
                                                                            tint = option.previewAccent,
                                                                            modifier = Modifier.size(18.dp)
                                                                        )
                                                                    }
                                                                }
                                                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                                                    Box(
                                                                        modifier = Modifier
                                                                            .fillMaxWidth(0.72f)
                                                                            .height(5.dp)
                                                                            .clip(CircleShape)
                                                                            .background(option.previewInk.copy(alpha = 0.78f))
                                                                    )
                                                                    Box(
                                                                        modifier = Modifier
                                                                            .fillMaxWidth(0.46f)
                                                                            .height(4.dp)
                                                                            .clip(CircleShape)
                                                                            .background(option.previewAccent)
                                                                    )
                                                                }
                                                            }
                                                        }

                                                        Column(modifier = Modifier.padding(horizontal = 4.dp)) {
                                                            Text(
                                                                text = option.title,
                                                                fontSize = 14.5.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                color = if (isSelected) BentoPrimary else BentoTextPrimary,
                                                                maxLines = 1
                                                            )
                                                            Text(
                                                                text = option.subtitle,
                                                                fontSize = 11.5.sp,
                                                                color = BentoTextSecondary,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    // Open editorial Screen Layout Studio link (hairline-separated, no chunky box)
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        HorizontalDivider(color = hairlineColor, thickness = 0.75.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .clickable {
                                                    HapticUtils.performClickHaptic(context)
                                                    showOnboardingLayoutStudio = true
                                                }
                                                .padding(vertical = 15.dp, horizontal = 2.dp)
                                                .testTag("onboarding_customize_layouts_button"),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(38.dp)
                                                    .clip(CircleShape)
                                                    .background(BentoPrimary.copy(alpha = 0.16f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.AutoAwesomeMosaic,
                                                    contentDescription = null,
                                                    tint = BentoPrimary,
                                                    modifier = Modifier.size(19.dp)
                                                )
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = if (hasCustomizedLayouts) "Screen Layouts Customized" else "Choose Screen UI & Feel",
                                                    fontSize = 14.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = BentoTextPrimary
                                                )
                                                Text(
                                                    text = activeLayoutSummary,
                                                    fontSize = 12.sp,
                                                    color = BentoTextSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Icon(
                                                imageVector = Icons.Default.ChevronRight,
                                                contentDescription = "Open Layout Studio",
                                                tint = BentoPrimary,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                        HorizontalDivider(color = hairlineColor, thickness = 0.75.dp)
                                    }

                                    TextButton(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            currentStep++
                                        },
                                        modifier = Modifier.testTag("onboarding_skip_ui_feel_button")
                                    ) {
                                        Text(
                                            text = "Skip for now — I'll do it later in Settings",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = BentoTextSecondary
                                        )
                                    }
                                }
                            }
                            3 -> {
                                val grantAccent = if (hasAllFilesAccess) Color(0xFF22C55E) else BentoPrimary
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .widthIn(max = contentMaxWidth)
                                        .verticalScroll(rememberScrollState())
                                        .padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(24.dp)
                                ) {
                                    // Luminous circular crest
                                    Box(
                                        modifier = Modifier
                                            .size(96.dp)
                                            .clip(CircleShape)
                                            .background(
                                                Brush.radialGradient(
                                                    listOf(
                                                        grantAccent.copy(alpha = 0.24f),
                                                        grantAccent.copy(alpha = 0.06f),
                                                        Color.Transparent
                                                    )
                                                )
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(72.dp)
                                                .clip(CircleShape)
                                                .background(grantAccent.copy(alpha = 0.16f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = if (hasAllFilesAccess) Icons.Default.VerifiedUser else Icons.Default.FolderSpecial,
                                                contentDescription = null,
                                                tint = grantAccent,
                                                modifier = Modifier.size(34.dp)
                                            )
                                        }
                                    }

                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            text = "Allow Storage Access",
                                            fontSize = if (adaptiveMetrics.isCompactNarrow) 23.sp else 27.sp,
                                            fontWeight = FontWeight.Black,
                                            letterSpacing = (-0.4).sp,
                                            color = BentoTextPrimary,
                                            textAlign = TextAlign.Center
                                        )
                                        Text(
                                            text = "To discover songs, albums, and downloads across your device without missing folders, OffGrid Music requires Storage Access.",
                                            fontSize = 14.sp,
                                            color = BentoTextSecondary,
                                            textAlign = TextAlign.Center,
                                            lineHeight = 20.sp
                                        )
                                    }

                                    // Clean open trust points (no bordered rectangle)
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        HorizontalDivider(color = hairlineColor, thickness = 0.75.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 13.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Icon(Icons.Default.MusicNote, contentDescription = null, tint = BentoPrimary, modifier = Modifier.size(19.dp))
                                            Text(
                                                text = "Reads local audio files & embedded cover art only",
                                                fontSize = 13.5.sp,
                                                color = BentoTextPrimary
                                            )
                                        }
                                        HorizontalDivider(color = hairlineColor, thickness = 0.75.dp, modifier = Modifier.padding(start = 31.dp))
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 13.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Icon(Icons.Default.Lock, contentDescription = null, tint = BentoPrimary, modifier = Modifier.size(19.dp))
                                            Text(
                                                text = "Your tracks stay 100% private on this device",
                                                fontSize = 13.5.sp,
                                                color = BentoTextPrimary
                                            )
                                        }
                                        HorizontalDivider(color = hairlineColor, thickness = 0.75.dp)
                                    }

                                    if (hasAllFilesAccess) {
                                        Surface(
                                            color = Color(0xFF16A34A),
                                            shape = CircleShape,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 52.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.CheckCircle,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(
                                                    text = "Storage Permission Granted",
                                                    color = Color.White,
                                                    fontSize = 14.5.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    } else {
                                        Button(
                                            onClick = {
                                                HapticUtils.performClickHaptic(context)
                                                onRequestStoragePermission()
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary),
                                            shape = CircleShape,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 52.dp)
                                                .testTag("onboarding_grant_storage_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Security,
                                                contentDescription = null,
                                                tint = BentoOnPrimary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "Grant Storage Permission",
                                                color = BentoOnPrimary,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 14.5.sp
                                            )
                                        }
                                    }
                                }
                            }
                            4 -> {
                                val scrollState = rememberScrollState()
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .widthIn(max = contentMaxWidth)
                                        .verticalScroll(scrollState)
                                        .padding(vertical = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(18.dp)
                                ) {
                                    // Editorial Header
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = "Library Setup",
                                            fontSize = if (adaptiveMetrics.isCompactNarrow) 23.sp else 26.sp,
                                            fontWeight = FontWeight.Black,
                                            letterSpacing = (-0.4).sp,
                                            color = BentoTextPrimary
                                        )
                                        Text(
                                            text = "Configure scan options, folders & short audio filter before scanning",
                                            fontSize = 13.sp,
                                            color = BentoTextSecondary,
                                            lineHeight = 18.sp
                                        )
                                    }

                                    // 1. Full-Device Scan (clean open row, no nested box)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(36.dp)
                                                    .clip(CircleShape)
                                                    .background(BentoPrimary.copy(alpha = 0.14f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Default.Devices, contentDescription = null, tint = BentoPrimary, modifier = Modifier.size(19.dp))
                                            }
                                            Column {
                                                Text(
                                                    text = "Full-Device Scan",
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = BentoTextPrimary
                                                )
                                                Text(
                                                    text = if (localFullScan) {
                                                        "Search the entire device file system for audio tracks"
                                                    } else {
                                                        "Restricted strictly to configured music directories"
                                                    },
                                                    fontSize = 12.sp,
                                                    color = BentoTextSecondary,
                                                    lineHeight = 16.sp
                                                )
                                            }
                                        }
                                        Switch(
                                            checked = localFullScan,
                                            onCheckedChange = { isChecked ->
                                                if (isChecked && folders.isNotEmpty()) {
                                                    showFullScanToggleConfirmDialog = true
                                                } else {
                                                    localFullScan = isChecked
                                                    onSetFullDeviceScan(isChecked)
                                                }
                                            },
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = BentoOnPrimary,
                                                checkedTrackColor = BentoPrimary,
                                                uncheckedThumbColor = BentoTextSecondary,
                                                uncheckedTrackColor = BentoCardDarkPurple
                                            )
                                        )
                                    }

                                    HorizontalDivider(color = hairlineColor, thickness = 0.75.dp)

                                    // 2. Filter Short Audio Clips (open layout with pill chips + smooth 0..180s slider)
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(36.dp)
                                                        .clip(CircleShape)
                                                        .background(BentoPrimary.copy(alpha = 0.14f)),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(Icons.Default.FilterList, contentDescription = null, tint = BentoPrimary, modifier = Modifier.size(19.dp))
                                                }
                                                Column {
                                                    Text(
                                                        text = "Filter Short Audio Clips",
                                                        fontSize = 15.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = BentoTextPrimary
                                                    )
                                                    Text(
                                                        text = "Ignore audio files shorter than the selected duration",
                                                        fontSize = 12.sp,
                                                        color = BentoTextSecondary
                                                    )
                                                }
                                            }
                                            Text(
                                                text = when {
                                                    displayDuration == 0 -> "All Files"
                                                    displayDuration < 60 -> "< ${displayDuration}s"
                                                    displayDuration % 60 == 0 -> "< ${displayDuration / 60}m"
                                                    else -> "< ${displayDuration / 60}m ${displayDuration % 60}s"
                                                },
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = if (displayDuration > 0) BentoPrimary else BentoTextSecondary
                                            )
                                        }

                                        LazyRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            items(durationPresets, key = { it.first }) { (sec, label) ->
                                                val isSelected = displayDuration == sec
                                                Surface(
                                                    shape = CircleShape,
                                                    color = if (isSelected) BentoPrimary else BentoTextPrimary.copy(alpha = if (isDarkTheme) 0.08f else 0.06f),
                                                    modifier = Modifier.clickable {
                                                        HapticUtils.performClickHaptic(context)
                                                        isDraggingSlider = false
                                                        currentSliderValue = sec.toFloat()
                                                        onSetIgnoreAudioDuration(sec)
                                                    }
                                                ) {
                                                    Text(
                                                        text = label,
                                                        fontSize = 12.sp,
                                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                        color = if (isSelected) BentoOnPrimary else BentoTextSecondary,
                                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                                                    )
                                                }
                                            }
                                        }

                                        Slider(
                                            value = currentSliderValue,
                                            onValueChange = { newVal ->
                                                isDraggingSlider = true
                                                currentSliderValue = newVal
                                            },
                                            onValueChangeFinished = {
                                                isDraggingSlider = false
                                                val finalSec = currentSliderValue.roundToInt().coerceIn(0, 180)
                                                onSetIgnoreAudioDuration(finalSec)
                                            },
                                            valueRange = 0f..180f,
                                            colors = SliderDefaults.colors(
                                                thumbColor = BentoPrimary,
                                                activeTrackColor = BentoPrimary,
                                                inactiveTrackColor = hairlineColor
                                            ),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    HorizontalDivider(color = hairlineColor, thickness = 0.75.dp)

                                    // 3. Custom Music Directories (clean header + action icons + hairline list)
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                                Text(
                                                    text = "Custom Music Directories",
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = BentoTextPrimary
                                                )
                                                Text(
                                                    text = "Include (+) or exclude (⊘) folders via your file manager",
                                                    fontSize = 12.sp,
                                                    color = BentoTextSecondary
                                                )
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                IconButton(
                                                    onClick = {
                                                        isPickingForExclusion = false
                                                        try {
                                                            folderPickerLauncher.launch(null)
                                                        } catch (_: Exception) {
                                                            Toast.makeText(context, "Unable to open system folder picker", Toast.LENGTH_SHORT).show()
                                                        }
                                                    },
                                                    modifier = Modifier
                                                        .size(40.dp)
                                                        .clip(CircleShape)
                                                        .background(BentoPrimary.copy(alpha = 0.14f))
                                                ) {
                                                    Icon(Icons.Default.Add, contentDescription = "Include Folder", tint = BentoPrimary, modifier = Modifier.size(20.dp))
                                                }
                                                IconButton(
                                                    onClick = {
                                                        isPickingForExclusion = true
                                                        try {
                                                            folderPickerLauncher.launch(null)
                                                        } catch (_: Exception) {
                                                            Toast.makeText(context, "Unable to open system folder picker", Toast.LENGTH_SHORT).show()
                                                        }
                                                    },
                                                    modifier = Modifier
                                                        .size(40.dp)
                                                        .clip(CircleShape)
                                                        .background(Color(0xFFEF5350).copy(alpha = 0.14f))
                                                ) {
                                                    Icon(Icons.Default.Block, contentDescription = "Exclude Folder", tint = Color(0xFFEF5350), modifier = Modifier.size(19.dp))
                                                }
                                            }
                                        }

                                        if (folders.isNotEmpty()) {
                                            Column {
                                                folders.forEachIndexed { fIdx, folder ->
                                                    if (fIdx > 0) {
                                                        HorizontalDivider(color = hairlineColor, thickness = 0.6.dp, modifier = Modifier.padding(start = 30.dp))
                                                    }
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = 8.dp),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Row(
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            modifier = Modifier.weight(1f)
                                                        ) {
                                                            Icon(
                                                                imageVector = if (folder.isExcluded) Icons.Default.Block else Icons.Default.Folder,
                                                                contentDescription = null,
                                                                tint = if (folder.isExcluded) Color(0xFFEF5350) else BentoPrimary,
                                                                modifier = Modifier.size(18.dp)
                                                            )
                                                            Spacer(modifier = Modifier.width(12.dp))
                                                            Column {
                                                                Row(
                                                                    verticalAlignment = Alignment.CenterVertically,
                                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                                ) {
                                                                    Text(
                                                                        text = folder.name,
                                                                        fontSize = 13.5.sp,
                                                                        fontWeight = FontWeight.SemiBold,
                                                                        color = BentoTextPrimary
                                                                    )
                                                                    Text(
                                                                        text = if (folder.isExcluded) "EXCLUDED" else "INCLUDED",
                                                                        fontSize = 9.5.sp,
                                                                        fontWeight = FontWeight.Bold,
                                                                        letterSpacing = 0.6.sp,
                                                                        color = if (folder.isExcluded) Color(0xFFEF5350) else BentoPrimary
                                                                    )
                                                                }
                                                                Text(
                                                                    text = folder.path,
                                                                    fontSize = 11.sp,
                                                                    color = BentoTextSubtle,
                                                                    maxLines = 1,
                                                                    overflow = TextOverflow.Ellipsis
                                                                )
                                                            }
                                                        }
                                                        IconButton(
                                                            onClick = { onRemoveFolder(folder.path) },
                                                            modifier = Modifier.size(32.dp)
                                                        ) {
                                                            Icon(Icons.Default.Close, contentDescription = "Remove", tint = BentoTextSecondary, modifier = Modifier.size(16.dp))
                                                        }
                                                    }
                                                }
                                            }
                                        } else {
                                            Text(
                                                text = "Tap '+' to include specific folders or '⊘' to exclude folders via your device file manager.",
                                                fontSize = 11.5.sp,
                                                color = BentoTextSubtle,
                                                lineHeight = 16.sp
                                            )
                                        }
                                    }

                                    // 4. Primary Action: Start Library Scan (Stadium Pill)
                                    Button(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            if (localFullScan && folders.isNotEmpty()) {
                                                showFullScanStartConfirmDialog = true
                                            } else {
                                                onStartScan(localFullScan)
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 50.dp)
                                            .testTag("onboarding_start_scan_button"),
                                        enabled = !scanProgress.isScanning,
                                        colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary),
                                        shape = CircleShape
                                    ) {
                                        Icon(
                                            imageVector = if (scanProgress.isScanning) Icons.Default.Refresh else Icons.Default.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                            tint = BentoOnPrimary
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (scanProgress.isScanning) "Scanning Audio Files..." else "Start Library Scan",
                                            color = BentoOnPrimary,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.5.sp
                                        )
                                    }

                                    // Scan Progress / Completed Feedback
                                    if (scanProgress.isScanning) {
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            LinearProgressIndicator(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(4.dp)
                                                    .clip(CircleShape),
                                                color = BentoPrimary,
                                                trackColor = hairlineColor
                                            )
                                            Text(
                                                text = if (scanProgress.currentFolder.isNotBlank()) {
                                                    "Scanning ${scanProgress.currentFolder} (${scanProgress.validTracksFound} tracks found)..."
                                                } else {
                                                    "${scanProgress.validTracksFound} tracks found..."
                                                },
                                                fontSize = 12.sp,
                                                color = BentoTextSecondary,
                                                textAlign = TextAlign.Center
                                            )
                                        }
                                    } else if (scanProgress.isFinished) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.CheckCircle,
                                                contentDescription = null,
                                                tint = Color(0xFF22C55E),
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "${scanProgress.validTracksFound} tracks found · Matching your folders & filter",
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = Color(0xFF22C55E)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Minimal Open-Canvas Bottom Navigation Controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = contentMaxWidth)
                    .padding(top = 12.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (currentStep > 1) {
                    TextButton(
                        onClick = {
                            HapticUtils.performClickHaptic(context)
                            currentStep--
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("onboarding_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null,
                            tint = BentoTextSecondary,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "Back",
                            color = BentoTextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.5.sp
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }

                Button(
                    onClick = {
                        HapticUtils.performClickHaptic(context)
                        if (currentStep < totalSteps) {
                            currentStep++
                        } else {
                            // Play cinematic 3.4s OffGrid Music logo & "Your Music. Your Way." launch intro
                            showLaunchIntro = true
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 26.dp, vertical = 13.dp),
                    modifier = Modifier
                        .heightIn(min = 50.dp)
                        .testTag("onboarding_next_button")
                ) {
                    Text(
                        text = if (currentStep == totalSteps) "Get Started" else "Continue",
                        color = BentoOnPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.5.sp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = if (currentStep == totalSteps) Icons.Default.AutoAwesome else Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = BentoOnPrimary,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }

        // Confirmation Dialog when toggling Full-Device Scan ON while folders are configured
        if (showFullScanToggleConfirmDialog) {
            AlertDialog(
                onDismissRequest = { showFullScanToggleConfirmDialog = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
                modifier = rememberAdaptiveAlertDialogModifier(AdaptiveDialogSize.COMPACT),
                title = {
                    Text(
                        text = "Enable Full-Device Scan?",
                        fontWeight = FontWeight.Bold,
                        color = BentoTextPrimary
                    )
                },
                text = {
                    Text(
                        text = "You have ${includedFolders.size} included and ${excludedFolders.size} excluded folder(s) configured.\n\nEnabling Full-Device Scan will scan and fetch audio tracks from all folders across your device, including folders you added to the exclude list.\n\nDo you want to proceed with Full-Device Scan?",
                        fontSize = 13.5.sp,
                        color = BentoTextSecondary,
                        lineHeight = 19.sp
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showFullScanToggleConfirmDialog = false
                            localFullScan = true
                            onSetFullDeviceScan(true)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary, contentColor = BentoOnPrimary)
                    ) {
                        Text("Confirm Full Scan", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showFullScanToggleConfirmDialog = false }) {
                        Text("Keep Folder Filters", color = BentoTextSecondary)
                    }
                },
                containerColor = BentoCardSurface,
                shape = RoundedCornerShape(24.dp)
            )
        }

        // Confirmation Dialog when clicking Start Scan with Full-Device Scan active and folders configured
        if (showFullScanStartConfirmDialog) {
            AlertDialog(
                onDismissRequest = { showFullScanStartConfirmDialog = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
                modifier = rememberAdaptiveAlertDialogModifier(AdaptiveDialogSize.COMPACT),
                title = {
                    Text(
                        text = "Confirm Full-Device Scan",
                        fontWeight = FontWeight.Bold,
                        color = BentoTextPrimary
                    )
                },
                text = {
                    Text(
                        text = "Full-Device Scan is enabled while you have custom included/excluded folders (${includedFolders.size} included, ${excludedFolders.size} excluded).\n\nFull-Device Scan may also include folders that you added in the exclude list and fetch tracks from all folders on your device. Would you like to scan all folders or scan only your selected folders?",
                        fontSize = 13.5.sp,
                        color = BentoTextSecondary,
                        lineHeight = 19.sp
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showFullScanStartConfirmDialog = false
                            onStartScan(true)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary, contentColor = BentoOnPrimary)
                    ) {
                        Text("Scan All Folders", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            showFullScanStartConfirmDialog = false
                            localFullScan = false
                            onSetFullDeviceScan(false)
                            onStartScan(false)
                        }
                    ) {
                        Text("Use Selected Folders Only", color = BentoPrimary)
                    }
                },
                containerColor = BentoCardSurface,
                shape = RoundedCornerShape(24.dp)
            )
        }
    }
}
