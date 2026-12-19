package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*
import com.example.util.HapticUtils
import kotlin.math.roundToInt

data class EqPreset(
    val id: String,
    val name: String,
    val bands: List<Float>,
    val bassBoost: Int = 0,
    val virtualizer: Int = 0
)

val EQ_PRESETS = listOf(
    EqPreset("NORMAL", "Flat / Normal", listOf(0f, 0f, 0f, 0f, 0f), 0, 0),
    EqPreset("BASS_BOOST", "Bass Booster", listOf(0.50f, 0.30f, 0.05f, -0.05f, 0.05f), 500, 150),
    EqPreset("TREBLE_BOOST", "Treble Booster", listOf(-0.10f, 0.0f, 0.15f, 0.40f, 0.55f), 0, 100),
    EqPreset("VOCAL", "Vocal Booster", listOf(-0.15f, 0.10f, 0.45f, 0.25f, 0.10f), 0, 100),
    EqPreset("ROCK", "Rock", listOf(0.40f, 0.20f, -0.10f, 0.25f, 0.45f), 350, 200),
    EqPreset("POP", "Pop", listOf(-0.10f, 0.15f, 0.35f, 0.20f, -0.05f), 150, 150),
    EqPreset("JAZZ", "Jazz", listOf(0.25f, 0.15f, -0.10f, 0.20f, 0.30f), 200, 200),
    EqPreset("ELECTRONIC", "Electronic", listOf(0.45f, 0.25f, 0.0f, 0.25f, 0.45f), 450, 300),
    EqPreset("CLASSICAL", "Classical", listOf(0.30f, 0.15f, -0.10f, 0.20f, 0.35f), 0, 250),
    EqPreset("HIP_HOP", "Hip-Hop", listOf(0.55f, 0.35f, 0.05f, 0.15f, 0.40f), 600, 150),
    EqPreset("ACOUSTIC", "Acoustic", listOf(0.20f, 0.10f, 0.10f, 0.25f, 0.30f), 100, 150)
)

val FREQUENCY_LABELS = listOf("60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz")

private const val EQ_DRAG_DISPATCH_INTERVAL_MS = 48L

@Composable
fun EqualizerVisualizer(
    currentPreset: String,
    customBands: List<Float>,
    bassBoostStrength: Int,
    virtualizerStrength: Int,
    onPresetChange: (String) -> Unit,
    onBandsChange: (List<Float>) -> Unit,
    onBassBoostChange: (Int) -> Unit,
    onVirtualizerChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var bands by remember {
        mutableStateOf(if (customBands.size >= 5) customBands.take(5) else listOf(0f, 0f, 0f, 0f, 0f))
    }
    var selectedPresetId by remember { mutableStateOf(currentPreset) }
    var isDraggingGraph by remember { mutableStateOf(false) }
    var activeBandIndex by remember { mutableIntStateOf(-1) }
    var lastDispatchedAtMs by remember { mutableLongStateOf(0L) }

    var localBassBoost by remember { mutableIntStateOf(bassBoostStrength.coerceIn(0, 1000)) }
    var isDraggingBass by remember { mutableStateOf(false) }
    var localVirtualizer by remember { mutableIntStateOf(virtualizerStrength.coerceIn(0, 1000)) }
    var isDraggingVirtualizer by remember { mutableStateOf(false) }

    LaunchedEffect(currentPreset) {
        if (!isDraggingGraph && !isDraggingBass && !isDraggingVirtualizer) {
            selectedPresetId = currentPreset
        }
    }
    LaunchedEffect(customBands) {
        if (!isDraggingGraph && customBands.size >= 5) {
            bands = customBands.take(5)
        }
    }
    LaunchedEffect(bassBoostStrength) {
        if (!isDraggingBass) {
            localBassBoost = bassBoostStrength.coerceIn(0, 1000)
        }
    }
    LaunchedEffect(virtualizerStrength) {
        if (!isDraggingVirtualizer) {
            localVirtualizer = virtualizerStrength.coerceIn(0, 1000)
        }
    }

    val latestBands by rememberUpdatedState(bands)
    val latestPresetId by rememberUpdatedState(selectedPresetId)
    val latestOnPresetChange by rememberUpdatedState(onPresetChange)
    val latestOnBandsChange by rememberUpdatedState(onBandsChange)

    val isLightSurface = BentoCardSurface.luminance() > 0.5f
    val primaryCol = BentoPrimary
    val secondaryCol = if (isLightSurface) Color(0xFF00838F) else Color(0xFF00E5FF)
    val graphBgColor = if (isLightSurface) {
        BentoCardPurple.copy(alpha = 0.72f)
    } else {
        Color.Black.copy(alpha = 0.24f)
    }
    val graphBorderColor = if (isLightSurface) {
        BentoBorder.copy(alpha = 0.90f)
    } else {
        Color.White.copy(alpha = 0.14f)
    }
    val gridLineColor = if (isLightSurface) {
        Color(0xFF0F172A).copy(alpha = 0.12f)
    } else {
        Color.White.copy(alpha = 0.12f)
    }
    val zeroLineColor = if (isLightSurface) {
        primaryCol.copy(alpha = 0.55f)
    } else {
        primaryCol.copy(alpha = 0.45f)
    }
    val inactiveRailColor = if (isLightSurface) {
        Color(0xFF0F172A).copy(alpha = 0.14f)
    } else {
        Color.White.copy(alpha = 0.16f)
    }
    val dbLabelColor = if (isLightSurface) {
        Color(0xFF334155)
    } else {
        BentoTextSubtle
    }
    val handleCoreColor = Color.White
    val handleOuterRingColor = if (isLightSurface) {
        Color(0xFF0F172A).copy(alpha = 0.16f)
    } else {
        Color.White.copy(alpha = 0.28f)
    }

    fun applyBandUpdate(bandIdx: Int, level: Float, forceDispatch: Boolean) {
        val clampedLevel = level.coerceIn(-1.0f, 1.0f)
        val updated = latestBands.toMutableList()
        updated[bandIdx] = clampedLevel
        bands = updated
        if (!latestPresetId.equals("CUSTOM", ignoreCase = true)) {
            selectedPresetId = "CUSTOM"
            latestOnPresetChange("CUSTOM")
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (forceDispatch || (now - lastDispatchedAtMs) >= EQ_DRAG_DISPATCH_INTERVAL_MS) {
            lastDispatchedAtMs = now
            latestOnBandsChange(updated)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(BentoCardSurface)
            .border(1.dp, BentoBorder, RoundedCornerShape(20.dp))
            .padding(16.dp)
            .testTag("equalizer_visualizer_card"),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(primaryCol.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Equalizer,
                        contentDescription = null,
                        tint = primaryCol,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = "Master Audio Equalizer",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = BentoTextPrimary
                    )
                    val activePreset = EQ_PRESETS.find { it.id.equals(selectedPresetId, ignoreCase = true) }
                    val labelText = when {
                        selectedPresetId.equals("CUSTOM", ignoreCase = true) -> "Custom Active"
                        selectedPresetId.equals("NORMAL", ignoreCase = true) -> "Default (Flat) Active"
                        activePreset != null -> "${activePreset.name} Active"
                        else -> "${selectedPresetId} Active"
                    }
                    Text(
                        text = labelText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = primaryCol
                    )
                }
            }

            IconButton(
                onClick = {
                    HapticUtils.performClickHaptic(context)
                    val flatBands = listOf(0f, 0f, 0f, 0f, 0f)
                    bands = flatBands
                    localBassBoost = 0
                    localVirtualizer = 0
                    selectedPresetId = "NORMAL"
                    onPresetChange("NORMAL")
                },
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(BentoCardPurple)
            ) {
                Icon(
                    imageVector = Icons.Default.RestartAlt,
                    contentDescription = "Reset EQ",
                    tint = BentoTextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Preset Chips Carousel
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp)
        ) {
            if (selectedPresetId.equals("CUSTOM", ignoreCase = true)) {
                item(key = "custom_active_chip") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = primaryCol,
                        border = androidx.compose.foundation.BorderStroke(1.dp, primaryCol)
                    ) {
                        Text(
                            text = "Custom",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoOnPrimary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
            }
            items(EQ_PRESETS, key = { it.id }) { preset ->
                val isSelected = selectedPresetId.equals(preset.id, ignoreCase = true)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) primaryCol else BentoCardPurple,
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        if (isSelected) primaryCol else BentoBorder
                    ),
                    modifier = Modifier.clickable {
                        HapticUtils.performClickHaptic(context)
                        selectedPresetId = preset.id
                        bands = preset.bands
                        localBassBoost = preset.bassBoost
                        localVirtualizer = preset.virtualizer
                        onPresetChange(preset.id)
                    }
                ) {
                    Text(
                        text = preset.name,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) BentoOnPrimary else BentoTextPrimary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
        }

        // Adaptive Light/Dark 5-Band Parametric Graph with smooth single-band lock dragging
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(graphBgColor)
                .border(1.dp, graphBorderColor, RoundedCornerShape(16.dp))
                .padding(start = 10.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Dedicated dB scale gutter so labels never collide with the leftmost band track or handle
            Column(
                modifier = Modifier
                    .width(34.dp)
                    .fillMaxHeight()
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End
            ) {
                Text("+10", fontSize = 9.5.sp, color = dbLabelColor, fontWeight = FontWeight.Bold)
                Text("+5", fontSize = 8.5.sp, color = dbLabelColor.copy(alpha = 0.72f), fontWeight = FontWeight.Medium)
                Text("0dB", fontSize = 9.5.sp, color = primaryCol, fontWeight = FontWeight.ExtraBold)
                Text("-5", fontSize = 8.5.sp, color = dbLabelColor.copy(alpha = 0.72f), fontWeight = FontWeight.Medium)
                Text("-10", fontSize = 9.5.sp, color = dbLabelColor, fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.width(6.dp))

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .testTag("equalizer_graph_canvas")
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragStart = { startOffset ->
                                val width = size.width.toFloat()
                                val height = size.height.toFloat()
                                if (width > 0f && height > 0f) {
                                    val bandWidth = width / 5f
                                    val lockedIdx = (startOffset.x / bandWidth).toInt().coerceIn(0, 4)
                                    activeBandIndex = lockedIdx
                                    isDraggingGraph = true
                                    val padY = 16f.coerceAtMost(height * 0.14f)
                                    val midY = height / 2f
                                    val usableHalfHeight = (midY - padY).coerceAtLeast(1f)
                                    val normLevel = ((midY - startOffset.y) / usableHalfHeight).coerceIn(-1f, 1f)
                                    applyBandUpdate(lockedIdx, normLevel, forceDispatch = false)
                                }
                            },
                            onDragEnd = {
                                if (activeBandIndex in 0..4) {
                                    latestOnBandsChange(latestBands)
                                }
                                isDraggingGraph = false
                                activeBandIndex = -1
                            },
                            onDragCancel = {
                                if (activeBandIndex in 0..4) {
                                    latestOnBandsChange(latestBands)
                                }
                                isDraggingGraph = false
                                activeBandIndex = -1
                            },
                            onVerticalDrag = { change, _ ->
                                val bandIdx = activeBandIndex
                                if (bandIdx in 0..4) {
                                    change.consume()
                                    val height = size.height.toFloat()
                                    if (height > 0f) {
                                        val padY = 16f.coerceAtMost(height * 0.14f)
                                        val midY = height / 2f
                                        val usableHalfHeight = (midY - padY).coerceAtLeast(1f)
                                        val normLevel = ((midY - change.position.y) / usableHalfHeight).coerceIn(-1f, 1f)
                                        applyBandUpdate(bandIdx, normLevel, forceDispatch = false)
                                    }
                                }
                            }
                        )
                    }
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            val width = size.width.toFloat()
                            val height = size.height.toFloat()
                            if (width > 0f && height > 0f) {
                                val bandWidth = width / 5f
                                val bandIdx = (offset.x / bandWidth).toInt().coerceIn(0, 4)
                                val padY = 16f.coerceAtMost(height * 0.14f)
                                val midY = height / 2f
                                val usableHalfHeight = (midY - padY).coerceAtLeast(1f)
                                val normLevel = ((midY - offset.y) / usableHalfHeight).coerceIn(-1f, 1f)
                                applyBandUpdate(bandIdx, normLevel, forceDispatch = true)
                            }
                        }
                    }
            ) {
                val w = size.width
                val h = size.height
                val padY = 16f.coerceAtMost(h * 0.14f)
                val midY = h / 2f
                val usableHalfHeight = (midY - padY).coerceAtLeast(1f)
                val trackTop = midY - usableHalfHeight
                val trackBottom = midY + usableHalfHeight
                val dashedEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)

                // Horizontal reference grid (+10, +5, 0, -5, -10 dB)
                val levels = listOf(1f, 0.5f, 0f, -0.5f, -1f)
                levels.forEach { lvl ->
                    val gy = midY - (lvl * usableHalfHeight)
                    drawLine(
                        color = if (lvl == 0f) zeroLineColor else gridLineColor,
                        start = Offset(0f, gy),
                        end = Offset(w, gy),
                        strokeWidth = if (lvl == 0f) 2.2f else 1.25f,
                        pathEffect = if (lvl == 0f) null else dashedEffect
                    )
                }

                // Calculate Point Offsets for 5 Bands
                val points = bands.mapIndexed { idx, level ->
                    val x = (idx + 0.5f) * (w / 5f)
                    val y = midY - (level.coerceIn(-1f, 1f) * usableHalfHeight)
                    Offset(x, y.coerceIn(trackTop, trackBottom))
                }

                // 1. Vertical Band Rails & Active Gain Fill Bars
                bands.forEachIndexed { idx, _ ->
                    val centerX = (idx + 0.5f) * (w / 5f)
                    val nodeY = points[idx].y
                    val isBandActive = idx == activeBandIndex

                    if (isBandActive) {
                        drawRoundRect(
                            color = primaryCol.copy(alpha = if (isLightSurface) 0.11f else 0.14f),
                            topLeft = Offset(idx * (w / 5f) + 4f, trackTop - 6f),
                            size = Size((w / 5f) - 8f, (trackBottom - trackTop) + 12f),
                            cornerRadius = CornerRadius(12f, 12f)
                        )
                    }

                    // Inactive Vertical Track Rail
                    drawLine(
                        color = inactiveRailColor,
                        start = Offset(centerX, trackTop),
                        end = Offset(centerX, trackBottom),
                        strokeWidth = if (isBandActive) 8f else 6f,
                        cap = StrokeCap.Round
                    )

                    // Active Gain Bar from 0dB (midY) to current nodeY
                    val activeBarTop = minOf(midY, nodeY)
                    val activeBarBottom = maxOf(midY, nodeY)
                    val activeHeight = activeBarBottom - activeBarTop
                    if (activeHeight > 1f) {
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(primaryCol, secondaryCol),
                                startY = activeBarTop,
                                endY = activeBarBottom
                            ),
                            topLeft = Offset(centerX - 4.5f, activeBarTop),
                            size = Size(9f, activeHeight),
                            cornerRadius = CornerRadius(4.5f, 4.5f)
                        )
                    }
                }

                // 2. Smooth Cubic Bezier Curve across nodes
                val curvePath = Path().apply {
                    moveTo(points[0].x, points[0].y)
                    for (i in 0 until points.size - 1) {
                        val p0 = points[i]
                        val p1 = points[i + 1]
                        val controlX = (p0.x + p1.x) / 2f
                        cubicTo(controlX, p0.y, controlX, p1.y, p1.x, p1.y)
                    }
                }

                // Soft Gradient Area anchored to 0dB baseline
                val fillPath = Path().apply {
                    addPath(curvePath)
                    lineTo(points.last().x, midY)
                    lineTo(points.first().x, midY)
                    close()
                }
                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            primaryCol.copy(alpha = if (isLightSurface) 0.24f else 0.30f),
                            secondaryCol.copy(alpha = if (isLightSurface) 0.12f else 0.16f),
                            primaryCol.copy(alpha = 0.04f)
                        ),
                        startY = trackTop,
                        endY = trackBottom
                    )
                )

                // Soft outer curve halo + sharp main stroke
                drawPath(
                    path = curvePath,
                    brush = Brush.horizontalGradient(
                        colors = listOf(primaryCol, secondaryCol, primaryCol)
                    ),
                    style = Stroke(
                        width = if (isLightSurface) 8f else 9f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    ),
                    alpha = if (isLightSurface) 0.16f else 0.24f
                )
                drawPath(
                    path = curvePath,
                    brush = Brush.horizontalGradient(
                        colors = listOf(primaryCol, secondaryCol, primaryCol)
                    ),
                    style = Stroke(
                        width = 5f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )

                // 3. Tactile High-Contrast Control Handles
                points.forEachIndexed { idx, pt ->
                    val isBandActive = idx == activeBandIndex
                    val glowRadius = if (isBandActive) 28f else 20f
                    val nodeRadius = if (isBandActive) 14.5f else 12f

                    drawCircle(
                        color = primaryCol.copy(alpha = if (isBandActive) 0.34f else if (isLightSurface) 0.18f else 0.25f),
                        radius = glowRadius,
                        center = pt
                    )
                    drawCircle(
                        color = handleOuterRingColor,
                        radius = nodeRadius + 2f,
                        center = pt
                    )
                    drawCircle(
                        color = primaryCol,
                        radius = nodeRadius,
                        center = pt
                    )
                    drawCircle(
                        color = handleCoreColor,
                        radius = if (isBandActive) 5.8f else 4.8f,
                        center = pt
                    )
                }
            }
        }

        // Frequency Labels and dB Values Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            bands.forEachIndexed { idx, level ->
                val freqLabel = FREQUENCY_LABELS.getOrElse(idx) { "" }
                val dbValue = (level * 10f).roundToInt()
                val isBandActive = idx == activeBandIndex
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (dbValue > 0) "+${dbValue}dB" else "${dbValue}dB",
                        fontSize = 12.sp,
                        fontWeight = if (isBandActive) FontWeight.ExtraBold else FontWeight.Bold,
                        color = if (isBandActive || dbValue != 0) primaryCol else BentoTextSecondary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = freqLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isBandActive) BentoTextPrimary else BentoTextSubtle
                    )
                }
            }
        }

        HorizontalDivider(color = BentoBorder)

        // Bass Boost & 3D Surround Sliders (smooth local drag + debounced flush)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(BentoCardPurple)
                    .border(1.dp, BentoBorder, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VolumeUp,
                            contentDescription = null,
                            tint = primaryCol,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "Bass Boost",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoTextPrimary,
                            maxLines = 1
                        )
                    }
                    Text(
                        text = "${(localBassBoost / 10)}%",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryCol
                    )
                }

                Slider(
                    value = localBassBoost.toFloat(),
                    onValueChange = { raw ->
                        isDraggingBass = true
                        localBassBoost = raw.toInt().coerceIn(0, 1000)
                        if (!selectedPresetId.equals("CUSTOM", ignoreCase = true)) {
                            selectedPresetId = "CUSTOM"
                            onPresetChange("CUSTOM")
                        }
                    },
                    onValueChangeFinished = {
                        isDraggingBass = false
                        onBassBoostChange(localBassBoost)
                    },
                    valueRange = 0f..1000f,
                    colors = SliderDefaults.colors(
                        thumbColor = primaryCol,
                        activeTrackColor = primaryCol,
                        inactiveTrackColor = inactiveRailColor
                    )
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(BentoCardPurple)
                    .border(1.dp, BentoBorder, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SurroundSound,
                            contentDescription = null,
                            tint = secondaryCol,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "3D Surround",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoTextPrimary,
                            maxLines = 1
                        )
                    }
                    Text(
                        text = "${(localVirtualizer / 10)}%",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = secondaryCol
                    )
                }

                Slider(
                    value = localVirtualizer.toFloat(),
                    onValueChange = { raw ->
                        isDraggingVirtualizer = true
                        localVirtualizer = raw.toInt().coerceIn(0, 1000)
                        if (!selectedPresetId.equals("CUSTOM", ignoreCase = true)) {
                            selectedPresetId = "CUSTOM"
                            onPresetChange("CUSTOM")
                        }
                    },
                    onValueChangeFinished = {
                        isDraggingVirtualizer = false
                        onVirtualizerChange(localVirtualizer)
                    },
                    valueRange = 0f..1000f,
                    colors = SliderDefaults.colors(
                        thumbColor = secondaryCol,
                        activeTrackColor = secondaryCol,
                        inactiveTrackColor = inactiveRailColor
                    )
                )
            }
        }
    }
}
