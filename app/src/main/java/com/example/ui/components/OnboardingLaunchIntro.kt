package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * Full-screen cinematic post-onboarding brand intro (~3.4 seconds total, 60/120fps native Canvas):
 * - Expanding cyan/violet/magenta ambient aurora blooms
 * - Concentric sonic ripple rings + dancing symmetric equalizer bars
 * - Spring-scaled OffGrid Music emblem with sweeping iridescent rim light
 * - Wordmark reveal ("OffGrid — M U S I C —") followed by "Your Music. Your Way."
 * - Seamless dissolve straight into Home (tap anywhere to skip immediately)
 */
@Composable
fun OnboardingLaunchIntro(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    var hasFinished by remember { mutableStateOf(false) }

    val auroraProgress = remember { Animatable(0f) }
    val rippleProgress = remember { Animatable(0f) }
    val logoScale = remember { Animatable(0.58f) }
    val logoAlpha = remember { Animatable(0f) }
    val eqAmplitude = remember { Animatable(0f) }
    val titleAlpha = remember { Animatable(0f) }
    val titleOffsetY = remember { Animatable(24f) }
    val quoteAlpha = remember { Animatable(0f) }
    val quoteOffsetY = remember { Animatable(18f) }
    val taglineAlpha = remember { Animatable(0f) }
    val exitAlpha = remember { Animatable(1f) }
    val exitScale = remember { Animatable(1f) }

    val finishOnce: () -> Unit = {
        if (!hasFinished) {
            hasFinished = true
            onFinished()
        }
    }

    LaunchedEffect(Unit) {
        // Phase 1 (0.0s – 1.1s): Ignite aurora + sonic ripples + logo bloom
        launch {
            auroraProgress.animateTo(1f, animationSpec = tween(1050, easing = FastOutSlowInEasing))
        }
        launch {
            delay(140L)
            rippleProgress.animateTo(1f, animationSpec = tween(1350, easing = FastOutSlowInEasing))
        }
        launch {
            delay(220L)
            logoAlpha.animateTo(1f, animationSpec = tween(420, easing = FastOutSlowInEasing))
        }
        launch {
            delay(220L)
            logoScale.animateTo(
                1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessLow
                )
            )
        }
        launch {
            delay(360L)
            eqAmplitude.animateTo(1f, animationSpec = tween(550, easing = FastOutSlowInEasing))
            delay(1350L)
            eqAmplitude.animateTo(0.32f, animationSpec = tween(700, easing = FastOutSlowInEasing))
        }

        // Phase 2 (1.0s – 1.8s): Wordmark glide
        launch {
            delay(980L)
            titleAlpha.animateTo(1f, animationSpec = tween(520, easing = FastOutSlowInEasing))
        }
        launch {
            delay(980L)
            titleOffsetY.animateTo(0f, animationSpec = tween(560, easing = FastOutSlowInEasing))
        }

        // Phase 3 (1.65s – 2.85s): Quote "Your Music. Your Way." + subtle offline tagline
        launch {
            delay(1650L)
            quoteAlpha.animateTo(1f, animationSpec = tween(620, easing = FastOutSlowInEasing))
        }
        launch {
            delay(1650L)
            quoteOffsetY.animateTo(0f, animationSpec = tween(640, easing = FastOutSlowInEasing))
        }
        launch {
            delay(2050L)
            taglineAlpha.animateTo(1f, animationSpec = tween(480, easing = FastOutSlowInEasing))
        }

        // Phase 4 (2.98s – 3.42s): Seamless zoom-fade dissolve into Home
        delay(2980L)
        launch {
            exitScale.animateTo(1.06f, animationSpec = tween(420, easing = FastOutLinearInEasing))
        }
        exitAlpha.animateTo(0f, animationSpec = tween(400, easing = FastOutLinearInEasing))
        finishOnce()
    }

    val infiniteTransition = rememberInfiniteTransition(label = "intro_continuous")
    val ringRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ring_rotation"
    )
    val eqPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "eq_phase"
    )

    val cyan = Color(0xFF00E5FF)
    val violet = Color(0xFF9D4EDD)
    val magenta = Color(0xFFFF2A85)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF05060B),
                        Color(0xFF0B0A16),
                        Color(0xFF040509)
                    )
                )
            )
            .alpha(exitAlpha.value.coerceIn(0f, 1f))
            .scale(exitScale.value)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = finishOnce
            )
            .testTag("onboarding_launch_intro"),
        contentAlignment = Alignment.Center
    ) {
        // Full-bleed atmospheric aurora + expanding concentric acoustic wave ripples
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.44f
            val baseR = size.minDimension * 0.55f
            val a = auroraProgress.value

            // Soft cyan upper-left & violet/magenta lower-right light blooms
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        cyan.copy(alpha = 0.24f * a),
                        cyan.copy(alpha = 0.06f * a),
                        Color.Transparent
                    ),
                    center = Offset(cx - baseR * 0.36f * a, cy - baseR * 0.26f * a),
                    radius = (baseR * 1.15f * (0.4f + 0.6f * a)).coerceAtLeast(1f)
                ),
                radius = (baseR * 1.15f * (0.4f + 0.6f * a)).coerceAtLeast(1f),
                center = Offset(cx - baseR * 0.36f * a, cy - baseR * 0.26f * a)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        magenta.copy(alpha = 0.20f * a),
                        violet.copy(alpha = 0.14f * a),
                        Color.Transparent
                    ),
                    center = Offset(cx + baseR * 0.34f * a, cy + baseR * 0.28f * a),
                    radius = (baseR * 1.2f * (0.4f + 0.6f * a)).coerceAtLeast(1f)
                ),
                radius = (baseR * 1.2f * (0.4f + 0.6f * a)).coerceAtLeast(1f),
                center = Offset(cx + baseR * 0.34f * a, cy + baseR * 0.28f * a)
            )

            // 3 concentric expanding sonic ripple rings
            val rp = rippleProgress.value
            if (rp > 0f && rp < 1f) {
                for (i in 0 until 3) {
                    val staggered = ((rp - i * 0.16f) / 0.68f).coerceIn(0f, 1f)
                    if (staggered > 0f && staggered < 1f) {
                        val ringR = 72.dp.toPx() + staggered * (size.minDimension * 0.44f)
                        val alpha = (1f - staggered) * 0.36f
                        val ringColor = when (i) {
                            0 -> cyan
                            1 -> violet
                            else -> magenta
                        }
                        drawCircle(
                            color = ringColor.copy(alpha = alpha),
                            radius = ringR,
                            center = Offset(cx, cy),
                            style = Stroke(width = (2.2f - staggered * 1.4f).dp.toPx())
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Emblem + rotating iridescent arc + soft glow aura
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(188.dp)
                    .scale(logoScale.value)
                    .alpha(logoAlpha.value)
            ) {
                // Soft inner circular aura
                Box(
                    modifier = Modifier
                        .size(176.dp)
                        .background(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    cyan.copy(alpha = 0.26f),
                                    violet.copy(alpha = 0.12f),
                                    Color.Transparent
                                )
                            ),
                            shape = CircleShape
                        )
                )

                // Rotating sweep-gradient luminous ring
                Canvas(modifier = Modifier.size(166.dp)) {
                    rotate(degrees = ringRotation) {
                        drawCircle(
                            brush = Brush.sweepGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    cyan.copy(alpha = 0.85f),
                                    violet.copy(alpha = 0.72f),
                                    magenta.copy(alpha = 0.82f),
                                    Color.Transparent
                                )
                            ),
                            radius = size.minDimension / 2f - 3.dp.toPx(),
                            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                    // Subtle steady inner hairline circle
                    drawCircle(
                        color = Color.White.copy(alpha = 0.14f),
                        radius = size.minDimension / 2f - 10.dp.toPx(),
                        style = Stroke(width = 0.9.dp.toPx())
                    )
                }

                // Pure app emblem (zero external watermark)
                Image(
                    painter = painterResource(id = R.drawable.ic_launcher_foreground),
                    contentDescription = "OffGrid Music Logo",
                    modifier = Modifier
                        .size(148.dp)
                        .scale(1.16f)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Symmetric dancing equalizer wave bars
            Canvas(
                modifier = Modifier
                    .width(146.dp)
                    .height(26.dp)
                    .alpha((logoAlpha.value * (0.2f + 0.8f * eqAmplitude.value)).coerceIn(0f, 1f))
            ) {
                val barCount = 13
                val centerIdx = (barCount - 1) / 2f
                val slotW = size.width / barCount
                val barW = (slotW * 0.44f).coerceAtLeast(2.5.dp.toPx())
                val maxH = size.height
                val minH = 4.dp.toPx()

                for (i in 0 until barCount) {
                    val distFromCenter = kotlin.math.abs(i - centerIdx) / centerIdx
                    val envelope = (1f - distFromCenter * 0.62f).coerceIn(0.32f, 1f)
                    val wave = (sin(eqPhase + i * 0.68f).toFloat() * 0.5f + 0.5f)
                    val h = (minH + (maxH - minH) * wave * envelope * eqAmplitude.value).coerceIn(minH, maxH)
                    val x = i * slotW + (slotW - barW) * 0.5f
                    val y = (maxH - h) * 0.5f
                    val t = i.toFloat() / (barCount - 1).coerceAtLeast(1)
                    val barColor = when {
                        t < 0.5f -> androidx.compose.ui.graphics.lerp(cyan, violet, t * 2f)
                        else -> androidx.compose.ui.graphics.lerp(violet, magenta, (t - 0.5f) * 2f)
                    }
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(x, y),
                        size = Size(barW, h),
                        cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Wordmark: OffGrid — M U S I C —
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .offset(y = titleOffsetY.value.dp)
                    .alpha(titleAlpha.value.coerceIn(0f, 1f))
            ) {
                Text(
                    text = "OffGrid",
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White,
                    letterSpacing = 1.6.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(30.dp)
                            .height(1.8.dp)
                            .background(Brush.horizontalGradient(listOf(Color.Transparent, cyan)))
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "M U S I C",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFD8D9E6),
                        letterSpacing = 4.5.sp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .width(30.dp)
                            .height(1.8.dp)
                            .background(Brush.horizontalGradient(listOf(magenta, Color.Transparent)))
                    )
                }
            }

            Spacer(modifier = Modifier.height(26.dp))

            // Signature Quote: "Your Music. Your Way."
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .offset(y = quoteOffsetY.value.dp)
                    .alpha(quoteAlpha.value.coerceIn(0f, 1f))
            ) {
                Text(
                    text = "Your Music. Your Way.",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.94f),
                    letterSpacing = 0.8.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("onboarding_launch_intro_quote")
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Offline · Lossless · Ad-Free",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White.copy(alpha = 0.56f),
                    letterSpacing = 1.8.sp,
                    modifier = Modifier.alpha(taglineAlpha.value.coerceIn(0f, 1f))
                )
            }
        }
    }
}
