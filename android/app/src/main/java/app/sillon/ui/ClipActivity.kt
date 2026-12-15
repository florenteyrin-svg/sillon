package app.sillon.ui

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import app.sillon.player.PlaybackService
import com.google.common.util.concurrent.ListenableFuture

/**
 * Full-screen player for the clips of Mes Clips: sideways, the music paused while it plays and resumed after.
 * Previous / next go through the list it was opened with (an artist's clips).
 */
class ClipActivity : ComponentActivity() {
    companion object {
        const val URLS = "urls"
        const val TITLES = "titles"
        const val ARTISTS = "artists"
        const val INDEX = "index"
    }

    private var player: ExoPlayer? = null
    private var music: ListenableFuture<MediaController>? = null
    private var resumeMusic = false
    private val controls = mutableStateOf(true)
    private val current = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val urls = intent.getStringArrayListExtra(URLS).orEmpty()
        val titles = intent.getStringArrayListExtra(TITLES).orEmpty()
        val artists = intent.getStringArrayListExtra(ARTISTS).orEmpty()
        if (urls.isEmpty()) { finish(); return }

        // The music pauses while the clip plays, and starts again when the player is closed
        if (savedInstanceState == null) {
            val f = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
            music = f
            f.addListener({
                runCatching { f.get() }.getOrNull()?.let { c -> if (c.isPlaying) { resumeMusic = true; c.pause() } }
            }, mainExecutor)
        } else resumeMusic = savedInstanceState.getBoolean("resume")

        val p = ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
            .build()
        player = p
        p.setMediaItems(urls.mapIndexed { i, u ->
            MediaItem.Builder().setUri(u).setMediaMetadata(MediaMetadata.Builder()
                .setTitle(titles.getOrNull(i)).setArtist(artists.getOrNull(i)).build()).build()
        }, savedInstanceState?.getInt("i") ?: intent.getIntExtra(INDEX, 0), savedInstanceState?.getLong("pos") ?: 0L)
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { current.intValue = p.currentMediaItemIndex }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) finish() }
        })
        current.intValue = p.currentMediaItemIndex
        p.prepare()
        p.play()

        setContent {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                AndroidView({ c ->
                    PlayerView(c).apply {
                        this.player = p
                        setShowNextButton(true); setShowPreviousButton(true)
                        setShowRewindButton(true); setShowFastForwardButton(true)
                        setShowSubtitleButton(false)
                        controllerShowTimeoutMs = 3500
                        setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v -> controls.value = v == android.view.View.VISIBLE })
                    }
                }, Modifier.fillMaxSize())
                val shown by controls
                AnimatedVisibility(shown, enter = fadeIn(), exit = fadeOut()) {
                    val i = current.intValue
                    Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)))
                        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Fermer", tint = Color.White) }
                        Column(Modifier.weight(1f)) {
                            Text(titles.getOrNull(i) ?: "", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(artists.getOrNull(i) ?: "", color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, maxLines = 1)
                        }
                        titles.getOrNull(i + 1)?.let { next ->
                            Text("Suivant : $next", color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.background(Color.White.copy(alpha = 0.15f), androidx.compose.foundation.shape.RoundedCornerShape(50))
                                    .padding(horizontal = 10.dp, vertical = 4.dp))
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        player?.let { outState.putInt("i", it.currentMediaItemIndex); outState.putLong("pos", it.currentPosition) }
        outState.putBoolean("resume", resumeMusic)
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        music?.let { f ->
            if (isFinishing && resumeMusic && f.isDone) runCatching { f.get().play() }
            MediaController.releaseFuture(f)
        }
        super.onDestroy()
    }
}
