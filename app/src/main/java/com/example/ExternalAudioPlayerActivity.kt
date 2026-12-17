package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.service.ExternalAudioPlaybackService
import com.example.service.ExternalAudioUiState
import com.example.ui.theme.*
import java.util.Locale

/**
 * Lightweight floating overlay player launched when audio files are opened from the Files app.
 * Uses [ExternalAudioPlaybackService] so the main app, queue, and library stay completely untouched.
 * Tapping outside or "Background" closes this overlay while audio keeps playing in the background.
 */
class ExternalAudioPlayerActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)

        setContent {
            MyApplicationTheme(themeMode = "DARK") {
                val uiState by ExternalAudioPlaybackService.uiState.collectAsStateWithLifecycle()

                ExternalAudioOverlayScreen(
                    uiState = uiState,
                    onTogglePlayPause = { ExternalAudioPlaybackService.togglePlayPause(this) },
                    onSeekTo = { targetMs -> ExternalAudioPlaybackService.seekTo(this, targetMs) },
                    onSeekBy = { deltaMs -> ExternalAudioPlaybackService.seekBy(this, deltaMs) },
                    onMinimizeToBackground = { finish() },
                    onStopAndClose = {
                        ExternalAudioPlaybackService.stopPlayback(this)
                        finish()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = intent.data ?: intent.getStringExtra(ExternalAudioPlaybackService.EXTRA_URI_STRING)
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (uri != null) {
            ExternalAudioPlaybackService.startPlayUri(this, uri)
        }
    }
}

@Composable
internal fun ExternalAudioOverlayScreen(
    uiState: ExternalAudioUiState,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit,
    onMinimizeToBackground: () -> Unit,
    onStopAndClose: () -> Unit
) {
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableFloatStateOf(0f) }

    val durationMs = uiState.durationMs.coerceAtLeast(0L)
    val effectivePositionMs = if (isScrubbing) {
        scrubPositionMs.toLong()
    } else {
        uiState.currentPositionMs.coerceIn(0L, durationMs.coerceAtLeast(1L))
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.42f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onMinimizeToBackground
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .testTag("external_audio_overlay_card"),
            shape = RoundedCornerShape(26.dp),
            color = BentoCardSurface,
            border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.55f)),
            shadowElevation = 18.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = BentoCardDarkPurple,
                        modifier = Modifier.size(56.dp)
                    ) {
                        val art = uiState.artworkBitmap
                        if (art != null) {
                            Image(
                                bitmap = art.asImageBitmap(),
                                contentDescription = uiState.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.MusicNote,
                                    contentDescription = uiState.title,
                                    tint = BentoPrimary,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(14.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = uiState.title,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = uiState.subtitle,
                            fontSize = 12.5.sp,
                            color = BentoTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    IconButton(
                        onClick = onStopAndClose,
                        modifier = Modifier.testTag("external_audio_stop_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Stop and close",
                            tint = BentoTextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                uiState.errorMessage?.let { err ->
                    Text(
                        text = err,
                        fontSize = 12.sp,
                        color = BentoAccentPinkText
                    )
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    Slider(
                        value = if (durationMs > 0L) effectivePositionMs.toFloat().coerceIn(0f, durationMs.toFloat()) else 0f,
                        onValueChange = { value ->
                            isScrubbing = true
                            scrubPositionMs = value
                        },
                        onValueChangeFinished = {
                            val target = scrubPositionMs.toLong()
                            isScrubbing = false
                            onSeekTo(target)
                        },
                        valueRange = 0f..(durationMs.coerceAtLeast(1L).toFloat()),
                        enabled = durationMs > 0L,
                        colors = SliderDefaults.colors(
                            thumbColor = BentoPrimary,
                            activeTrackColor = BentoPrimary,
                            inactiveTrackColor = BentoTextSecondary.copy(alpha = 0.25f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatExternalDuration(effectivePositionMs),
                            fontSize = 11.5.sp,
                            color = BentoTextSecondary
                        )
                        Text(
                            text = formatExternalDuration(durationMs),
                            fontSize = 11.5.sp,
                            color = BentoTextSecondary
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onMinimizeToBackground,
                        modifier = Modifier.testTag("external_audio_background_button")
                    ) {
                        Text(
                            text = "Background",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoPrimary
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        IconButton(onClick = { onSeekBy(-10_000L) }) {
                            Icon(
                                imageVector = Icons.Default.Replay10,
                                contentDescription = "Back 10 seconds",
                                tint = BentoTextPrimary
                            )
                        }

                        Surface(
                            onClick = onTogglePlayPause,
                            shape = CircleShape,
                            color = BentoPrimary,
                            modifier = Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .testTag("external_audio_play_pause_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (uiState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (uiState.isPlaying) "Pause" else "Play",
                                    tint = BentoOnPrimary,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }

                        IconButton(onClick = { onSeekBy(10_000L) }) {
                            Icon(
                                imageVector = Icons.Default.Forward10,
                                contentDescription = "Forward 10 seconds",
                                tint = BentoTextPrimary
                            )
                        }
                    }

                    TextButton(onClick = onStopAndClose) {
                        Text(
                            text = "Stop",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoAccentPinkText
                        )
                    }
                }
            }
        }
    }
}

private fun formatExternalDuration(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L)) / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
}
