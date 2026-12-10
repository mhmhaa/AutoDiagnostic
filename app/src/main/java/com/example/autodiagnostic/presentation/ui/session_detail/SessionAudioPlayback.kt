package com.example.autodiagnostic.presentation.ui.session_detail

import android.media.AudioAttributes
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.roundToLong

private enum class PlaybackState { IDLE, LOADING, PLAYING, PAUSED, ERROR }

@Composable
internal fun SessionAudioPlayback(path: String) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var player by remember(path, lifecycle) { mutableStateOf<MediaPlayer?>(null) }
    var state by remember(path, lifecycle) { mutableStateOf(PlaybackState.IDLE) }
    var durationMs by remember(path) { mutableLongStateOf(0L) }
    var positionMs by remember(path) { mutableLongStateOf(0L) }
    var scrubPosition by remember(path) { mutableStateOf<Long?>(null) }
    var seeking by remember(path) { mutableStateOf(false) }

    fun release(next: PlaybackState) {
        val previous = player
        player = null
        previous?.release()
        state = next
        seeking = false
        scrubPosition = null
        positionMs = 0L
    }

    fun seek(toMs: Long) {
        positionMs = toMs
        val active = player ?: return
        seeking = true
        try {
            active.seekTo(toMs, MediaPlayer.SEEK_CLOSEST)
        } catch (_: IllegalStateException) {
            release(PlaybackState.ERROR)
        }
    }

    LaunchedEffect(path) {
        val measured = withContext(Dispatchers.IO) { readDuration(path, context.filesDir) }
        if (durationMs == 0L) durationMs = measured
    }
    LaunchedEffect(player, state) {
        val playing = player ?: return@LaunchedEffect
        if (state != PlaybackState.PLAYING) return@LaunchedEffect
        while (player === playing && state == PlaybackState.PLAYING) {
            if (!seeking && scrubPosition == null) {
                try {
                    positionMs = playing.currentPosition.toLong()
                } catch (_: IllegalStateException) {
                    release(PlaybackState.ERROR)
                }
            }
            delay(150)
        }
    }
    DisposableEffect(path, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) release(PlaybackState.IDLE)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            release(PlaybackState.IDLE)
        }
    }

    val togglePlayback: () -> Unit = {
        try {
            when (state) {
                PlaybackState.PLAYING -> {
                    val playing = checkNotNull(player)
                    playing.pause()
                    if (!seeking) positionMs = playing.currentPosition.toLong()
                    state = PlaybackState.PAUSED
                }
                PlaybackState.PAUSED -> {
                    checkNotNull(player).start()
                    state = PlaybackState.PLAYING
                }
                PlaybackState.IDLE, PlaybackState.ERROR -> {
                    val audio = audioFile(path, context.filesDir)
                    val opened = MediaPlayer()
                    player = opened
                    state = PlaybackState.LOADING
                    opened.setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                    opened.setOnPreparedListener {
                        if (player === it) {
                            try {
                                durationMs = it.duration.toLong().coerceAtLeast(0L)
                                if (positionMs in 1 until durationMs) {
                                    seek(positionMs)
                                } else {
                                    positionMs = 0L
                                    it.start()
                                    state = PlaybackState.PLAYING
                                }
                            } catch (_: IllegalStateException) {
                                release(PlaybackState.ERROR)
                            }
                        }
                    }
                    opened.setOnSeekCompleteListener {
                        if (player === it) {
                            try {
                                seeking = false
                                if (state == PlaybackState.LOADING) {
                                    it.start()
                                    state = PlaybackState.PLAYING
                                }
                            } catch (_: IllegalStateException) {
                                release(PlaybackState.ERROR)
                            }
                        }
                    }
                    opened.setOnCompletionListener {
                        if (player === it) release(PlaybackState.IDLE)
                    }
                    opened.setOnErrorListener { failed, _, _ ->
                        if (player === failed) release(PlaybackState.ERROR)
                        true
                    }
                    audio.inputStream().use { opened.setDataSource(it.fd) }
                    opened.prepareAsync()
                }
                PlaybackState.LOADING -> Unit
            }
        } catch (_: IOException) {
            release(PlaybackState.ERROR)
        } catch (_: RuntimeException) {
            release(PlaybackState.ERROR)
        }
    }
    val colors = MaterialTheme.colorScheme
    val displayedPosition = (scrubPosition ?: positionMs).coerceIn(0L, durationMs)
    Column(
        Modifier.fillMaxWidth().background(colors.primaryContainer, RoundedCornerShape(20.dp)).padding(12.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val label = when (state) {
                PlaybackState.LOADING -> "Открываем запись"
                PlaybackState.PLAYING -> "Приостановить"
                PlaybackState.PAUSED -> "Продолжить прослушивание"
                else -> "Прослушать запись"
            }
            FilledIconButton(
                onClick = togglePlayback,
                enabled = state != PlaybackState.LOADING,
                modifier = Modifier.size(52.dp).semantics { contentDescription = label }
            ) {
                PlaybackIcon(showPause = state == PlaybackState.PLAYING)
            }
            Column {
                Text("Аудиозапись", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                val status = when (state) {
                    PlaybackState.PAUSED -> "На паузе"
                    PlaybackState.PLAYING -> "Воспроизводится"
                    PlaybackState.LOADING -> "Открываем запись…"
                    else -> null
                }
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        Slider(
            value = displayedPosition.toFloat(),
            onValueChange = { scrubPosition = it.roundToLong() },
            onValueChangeFinished = {
                val target = scrubPosition
                scrubPosition = null
                if (target != null) seek(target.coerceIn(0, durationMs))
            },
            valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(),
            enabled = durationMs > 0 && state != PlaybackState.LOADING && state != PlaybackState.ERROR,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Перемотка записи" }
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(playbackTime(displayedPosition), style = MaterialTheme.typography.labelMedium)
            Text(if (durationMs > 0) playbackTime(durationMs) else "–:––", style = MaterialTheme.typography.labelMedium)
        }
        if (state == PlaybackState.ERROR) {
            Text("Не удалось воспроизвести сохранённую запись.", color = colors.error)
        }
    }
}

@Composable
private fun PlaybackIcon(showPause: Boolean) {
    val ink = MaterialTheme.colorScheme.onPrimary
    Canvas(Modifier.size(24.dp)) {
        if (showPause) {
            val bar = Size(size.width * 0.18f, size.height * 0.62f)
            drawRect(ink, Offset(size.width * 0.27f, size.height * 0.19f), bar)
            drawRect(ink, Offset(size.width * 0.55f, size.height * 0.19f), bar)
        } else {
            drawPath(Path().apply {
                moveTo(size.width * 0.31f, size.height * 0.17f)
                lineTo(size.width * 0.82f, size.height * 0.50f)
                lineTo(size.width * 0.31f, size.height * 0.83f)
                close()
            }, ink)
        }
    }
}

private fun audioFile(path: String, filesDir: File): File {
    val file = File(path).canonicalFile
    if (!file.toPath().startsWith(filesDir.canonicalFile.toPath()) || !file.isFile) {
        throw IOException("Session audio unavailable")
    }
    return file
}

private fun readDuration(path: String, filesDir: File): Long {
    return try {
        val file = audioFile(path, filesDir)
        val metadata = MediaMetadataRetriever()
        try {
            file.inputStream().use { metadata.setDataSource(it.fd) }
            metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        } finally {
            metadata.release()
        }
    } catch (_: IOException) {
        0L
    } catch (_: RuntimeException) {
        0L
    }
}

private fun playbackTime(milliseconds: Long): String {
    val seconds = milliseconds / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
