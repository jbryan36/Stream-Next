package com.streamnext.tv.ui

import android.app.AlertDialog
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.ActivityNotFoundException
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import okhttp3.OkHttpClient
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import com.streamnext.tv.ui.PlayerNetwork
import android.graphics.drawable.GradientDrawable
import android.transition.TransitionManager
import android.util.TypedValue
import android.widget.LinearLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import android.view.animation.DecelerateInterpolator

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    companion object {
        private const val TAG = "StreamNextPlayer"
        const val EXTRA_STREAM_URL = "com.streamnext.tv.EXTRA_STREAM_URL"
        const val EXTRA_STREAM_TITLE = "com.streamnext.tv.EXTRA_STREAM_TITLE"
        const val EXTRA_SUBTITLE_URL = "com.streamnext.tv.EXTRA_SUBTITLE_URL"
        const val EXTRA_YEAR = "com.streamnext.tv.EXTRA_YEAR"
        const val EXTRA_TMDBID = "com.streamnext.tv.EXTRA_TMDB_ID"
        const val EXTRA_SOURCE_NAMES = "com.streamnext.tv.EXTRA_SOURCE_NAMES" // ArrayList
        const val EXTRA_SOURCE_URLS = "com.streamnext.tv.EXTRA_SOURCE_URLS"   // ArrayList
        private const val CONTROLS_TIMEOUT_MS = 5000L
    }

    private var player: ExoPlayer? = null
    private var trackSelector: BestAudioTrackSelector? = null
    private var playerView: PlayerView? = null
    private var mpvAttempted = false
    private var mpvActive = false
    private var mpvEngine: MpvPlayerEngine? = null
    private enum class EngineMode {
       AUTO,
       EXOPLAYER,
       MPV
   }

    private var engineMode = EngineMode.AUTO
    private lateinit var tvUi: PlayerTvUi
    private lateinit var memory: TrackMemory
    private lateinit var rootSplitLayout: LinearLayout
    private lateinit var playerContainer: FrameLayout
    private lateinit var settingsDrawer: PlayerSettingsDrawer

    private val backgroundExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentUrl: String = ""
    private var sourceNames = listOf<String>()
    private var sourceUrls = listOf<String>()
    private var mediaIdentity: MediaIdentity? = null
    private var progressRestored = false
    private var trackMemoryApplied = false

    private val skipSegments = mutableListOf<SkipSegments.Segment>()
    private var activeSkipSegment: SkipSegments.Segment? = null
    private var dismissedSkipSegment: SkipSegments.Segment? = null
    private var skipShownAtMs = 0L

    private var keySeekStartPos = -1L
    private var keySeekAccumulated = 0L

    private val resizeModes = intArrayOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_FILL,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    )
    private val resizeNames = arrayOf("Ajustar", "Estirar", "Zoom")
    private var resizeIndex = 0

    private val hideControlsRunnable = Runnable { tvUi.hideControls() }
    private val clearOsdRunnable = Runnable {
        tvUi.hideOsd()
        keySeekStartPos = -1L
        keySeekAccumulated = 0L
    }

    private fun openInExternalPlayer() {
        val url = currentUrl
        if (url.isBlank()) return
        player?.pause()

        val title = intent.getStringExtra(EXTRA_STREAM_TITLE).orEmpty()
        val base = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(url), "video/*")
            putExtra(Intent.EXTRA_TITLE, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        // Orden de preferencia; si ninguno está instalado, se muestra el selector
        val preferred = listOf(
            "com.brouken.player",       // Just Player
            "org.videolan.vlc",         // VLC
            "com.mxtech.videoplayer.ad" // MX Player
        )
        val installed = preferred.firstOrNull { pkg ->
            runCatching { packageManager.getPackageInfo(pkg, 0) }.isSuccess
        }

        val launch = if (installed != null) {
            Intent(base).setPackage(installed)
        } else {
            Intent.createChooser(base, "Abrir con")
        }

        try {
            startActivity(launch)
        } catch (e: ActivityNotFoundException) {
            showOsdMessage("No hay reproductor externo instalado")
        }
    }

private val uiTicker = object : Runnable {
    override fun run() {
        if (mpvActive) {
            val engine = mpvEngine
            if (engine != null) {
                val pos = engine.getCurrentPosition()
                val dur = engine.getDuration()

                tvUi.updateTimes(
                    pos,
                    dur,
                    engine.getSpeed()
                )

                updateSkipSegmentState(pos, dur)
            }
        } else {
            val exo = player
            if (exo != null) {
                val pos = exo.currentPosition
                val dur = exo.duration

                tvUi.updateTimes(
                    pos,
                    dur,
                    exo.playbackParameters.speed
                )

                updateSkipSegmentState(pos, dur)
            }
        }

        mainHandler.postDelayed(this, 500L)
    }
}

    private val progressSaverTicker = object : Runnable {
        override fun run() {
            saveCurrentProgress()
            mainHandler.postDelayed(this, 15_000L)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Error (${error.errorCodeName}): ${error.message}", error)

            if (engineMode == EngineMode.AUTO && !mpvAttempted) {
                tryMpvFallback()
            } else {
                Toast.makeText(
                    this@PlayerActivity,
                   "Error: ${error.errorCodeName}",
                   Toast.LENGTH_SHORT
               ).show()
           }
        }

        override fun onTracksChanged(tracks: Tracks) {
            updateFormatBadges(tracks)
            applyRememberedTracks(tracks)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playerView?.keepScreenOn = isPlaying
            if (!isPlaying) {
                saveCurrentProgress()
                showControlsWithTimeout(autoHide = false)
            } else if (tvUi.isVisible) {
                showControlsWithTimeout(autoHide = true)
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            val exo = player ?: return
            if (state == Player.STATE_READY) {
                if (!progressRestored) {
                    progressRestored = true
                    restoreSavedProgress(exo)
                }
                fetchSkipSegments(exo.duration)
            } else if (state == Player.STATE_ENDED) {
                saveCurrentProgress()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val streamUrl = intent.getStringExtra(EXTRA_STREAM_URL).orEmpty().trim()
        if (streamUrl.isBlank()) {
            finish()
            return
        }

        memory = TrackMemory(this)

rootSplitLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    setBackgroundColor(Color.BLACK)
}

playerContainer = FrameLayout(this).apply {
    setBackgroundColor(Color.BLACK)
}

val view = PlayerView(this).apply {
    keepScreenOn = true
    useController = false
    subtitleView?.apply {
        setApplyEmbeddedStyles(false)
        setApplyEmbeddedFontSizes(false)
        setFractionalTextSize(0.055f)
        setStyle(
            CaptionStyleCompat(
                Color.WHITE,
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK,
                Typeface.DEFAULT_BOLD
            )
        )
    }
}
this.playerView = view
playerContainer.addView(
    view,
    FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )
)

tvUi = PlayerTvUi(this)
tvUi.attachToRoot(playerContainer)

settingsDrawer = PlayerSettingsDrawer(this) {
    toggleSettingsDrawer(false)
}

rootSplitLayout.addView(
    playerContainer,
    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
)
rootSplitLayout.addView(
    settingsDrawer.container,
    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.38f)
)

setupUiListeners()
setContentView(rootSplitLayout)


        player = createPlayer(view)
        loadMedia(intent, forceReload = true)
    }

private fun setupUiListeners() {
    tvUi.btnSkip85.setOnClickListener {
        if (mpvActive) {
            mpvEngine?.seekBy(85_000L)
        } else {
            player?.let { exo ->
                val target = (exo.currentPosition + 85_000L).coerceAtMost(
                    exo.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                )
                exo.seekTo(target)
            }
        }

        showOsdMessage("+01:25")
        resetHideTimer()
    }

    tvUi.floatingSkipButton.setOnClickListener {
        val seg = activeSkipSegment ?: return@setOnClickListener

        dismissedSkipSegment = seg
        tvUi.floatingSkipButton.visibility = View.GONE

        val duration = if (mpvActive) {
            mpvEngine?.getDuration() ?: 0L
        } else {
            player?.duration ?: 0L
        }

        val target = if (seg.endMs == C.TIME_END_OF_SOURCE) {
            duration
        } else {
            seg.endMs
        }

        if (target > 0L) {
            if (mpvActive) {
                mpvEngine?.seekTo(target)
            } else {
                player?.seekTo(target)
            }

            showOsdMessage(seg.kind.label)
        }
    }

    tvUi.btnSettings.setOnClickListener {
        toggleSettingsDrawer(true)
    }

    tvUi.seekBar.setOnSeekBarChangeListener(
        object : SeekBar.OnSeekBarChangeListener {

            override fun onProgressChanged(
                seekBar: SeekBar?,
                progress: Int,
                fromUser: Boolean
            ) {
                if (!fromUser) return

                val duration = if (mpvActive) {
                    mpvEngine?.getDuration() ?: 0L
                } else {
                    player?.duration ?: 0L
                }

                if (duration > 0L) {
                    val newPos = (duration * progress) / 1000L

                    if (mpvActive) {
                        mpvEngine?.seekTo(newPos)
                        tvUi.updateTimes(
                            newPos,
                            duration,
                            mpvEngine?.getSpeed() ?: 1.0f
                        )
                    } else {
                        player?.let { exo ->
                            exo.seekTo(newPos)
                            tvUi.updateTimes(
                                newPos,
                                duration,
                                exo.playbackParameters.speed
                            )
                        }
                    }
                }

                resetHideTimer()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                tvUi.setScrubbingState(true)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                tvUi.setScrubbingState(false)
            }
        }
    )
}

private fun startMpvPlayback(
    positionMs: Long = 0L,
    autoPlay: Boolean = true
) {
    if (currentUrl.isBlank()) return

    try {
        player?.pause()
        player?.stop()

        val engine = mpvEngine ?: MpvPlayerEngine(
            this,
            playerContainer,
            playerView
        ).also {
            mpvEngine = it
        }

        engine.play(currentUrl)

        if (positionMs > 0L) {
            engine.seekTo(positionMs)
        }

        if (!autoPlay) {
            engine.pause()
        }

        mpvActive = true
        playerView?.keepScreenOn = autoPlay

        showControlsWithTimeout(autoHide = autoPlay)

        Log.d(TAG, "Reproducción iniciada con MPV")

    } catch (e: Exception) {
        Log.e(TAG, "No se pudo iniciar MPV", e)

        mpvActive = false
        mpvEngine?.release()
        mpvEngine = null

        Toast.makeText(
            this,
            "No se pudo iniciar MPV",
            Toast.LENGTH_LONG
        ).show()
    }
}

private fun tryMpvFallback() {
    if (engineMode != EngineMode.AUTO) return
    if (mpvAttempted || mpvActive) return

    mpvAttempted = true

    val position = player?.currentPosition ?: 0L
    val wasPlaying = player?.playWhenReady ?: true

    Log.w(TAG, "Intentando cambiar de ExoPlayer a MPV")

    startMpvPlayback(
        positionMs = position,
        autoPlay = wasPlaying
    )
}

private fun createPlayer(
    view: PlayerView,
    proxyHeaders: Map<String, String> = emptyMap()
): ExoPlayer {
    val renderersFactory = DefaultRenderersFactory(this).apply {
        setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        setEnableDecoderFallback(true)
        // Clave en Android 12+ (Chromecast Google TV) para evitar micro-tirones y desincronización A/V:
        forceEnableMediaCodecAsynchronousQueueing()
    }

    val dataSourceFactory = PlayerNetwork.createDataSourceFactory(this, proxyHeaders)

    // Búfer equilibrado para la RAM del Chromecast sin disparar Garbage Collection:
    val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            20_000, // minBufferMs: 20s constantes en memoria
            50_000, // maxBufferMs: 50s máximo
            2_500,  // bufferForPlaybackMs: inicio rápido
            5_000   // bufferForPlaybackAfterRebufferMs
        )
        .setTargetBufferBytes(45 * 1024 * 1024) // 45 MB seguros para no saturar RAM del Chromecast
        .setPrioritizeTimeOverSizeThresholds(true) // Prioriza mantener siempre los 20s de tiempo
        .build()

    val selector = BestAudioTrackSelector(this).apply {
        setParameters(
            buildUponParameters()
                .setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true)
                .setIgnoredTextSelectionFlags(0)
                .setSelectUndeterminedTextLanguage(true)
        )
    }
    trackSelector = selector

    val audioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()

    return ExoPlayer.Builder(this, renderersFactory)
        .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(dataSourceFactory))
        .setTrackSelector(selector)
        .setLoadControl(loadControl)
        // Deja que MatroskaHeader controle el cambio de Hz sin conflictos dobles:
        .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
        .setSeekBackIncrementMs(10_000L)
        .setSeekForwardIncrementMs(10_000L)
        .build()
        .also { exo ->
            exo.setAudioAttributes(audioAttributes, true)
            exo.addListener(playerListener) 
            exo.addListener(object : Player.Listener {

                override fun onPlayerError(error: PlaybackException) {
                    Log.e(
                        "STREAM_ENGINE",
                       "Error: ${error.errorCodeName}",
                       error
        )
    }

    override fun onPlaybackStateChanged(state: Int) {
        val name = when (state) {
            Player.STATE_IDLE -> "IDLE"
            Player.STATE_BUFFERING -> "BUFFERING"
            Player.STATE_READY -> "READY"
            Player.STATE_ENDED -> "ENDED"
            else -> "UNKNOWN"
        }

        Log.d("STREAM_ENGINE", "Estado: $name")
    }

    override fun onIsLoadingChanged(isLoading: Boolean) {
        Log.d("STREAM_ENGINE", "Cargando: $isLoading")
    }
})
            view.player = exo
        }
}

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val nextUrl = intent.getStringExtra(EXTRA_STREAM_URL).orEmpty().trim()
        if (nextUrl.isNotBlank()) {
            loadMedia(intent, forceReload = false)
        }
    }

    private fun loadMedia(sourceIntent: Intent, forceReload: Boolean) {
        val exo = player ?: return
        val url = sourceIntent.getStringExtra(EXTRA_STREAM_URL).orEmpty().trim()
        if (url.isBlank()) return

        if (!forceReload && url == currentUrl && exo.playbackState != Player.STATE_IDLE) {
            exo.playWhenReady = true
            return
        }

        currentUrl = url
        sourceNames = sourceIntent.getStringArrayListExtra(EXTRA_SOURCE_NAMES) ?: emptyList()
        sourceUrls = sourceIntent.getStringArrayListExtra(EXTRA_SOURCE_URLS) ?: emptyList()
        progressRestored = false
        trackMemoryApplied = false
        skipSegments.clear()
        activeSkipSegment = null
        dismissedSkipSegment = null
        tvUi.floatingSkipButton.visibility = View.GONE

        val uri = Uri.parse(url)
        mediaIdentity = MediaIdentity.fromUri(uri)
        val fallbackTitle = sourceIntent.getStringExtra(EXTRA_STREAM_TITLE).orEmpty().trim()
        tvUi.updateTitle(mediaIdentity, fallbackTitle)
        mpvAttempted = false

        val showKey = getShowKey()
        val rememberedAudio = memory.getRememberedAudio(showKey)
        if (!rememberedAudio.isNullOrBlank()) {
            trackSelector?.setParameters(
                trackSelector!!.buildUponParameters()
                    .setPreferredAudioLanguages(rememberedAudio)
            )
        }

        val mediaItemBuilder = MediaItem.Builder().setUri(uri)

        val subUrl = sourceIntent.getStringExtra(EXTRA_SUBTITLE_URL).orEmpty().trim()
        if (subUrl.isNotBlank()) {
            val mimeType = when {
                subUrl.contains(".vtt", ignoreCase = true) -> MimeTypes.TEXT_VTT
                subUrl.contains(".ass", ignoreCase = true) || subUrl.contains(".ssa", ignoreCase = true) -> MimeTypes.TEXT_SSA
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            val subConfig = MediaItem.SubtitleConfiguration.Builder(Uri.parse(subUrl))
                .setMimeType(mimeType)
                .setLanguage("spa")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            mediaItemBuilder.setSubtitleConfigurations(listOf(subConfig))
        }

        BestAudioTrackSelector.clearDetectedObjectAudio()

        if (engineMode == EngineMode.MPV) {
            val savedPosition = memory.getProgress(getMediaKey())

            startMpvPlayback(
                positionMs = savedPosition,
                autoPlay = true
            )
            return
        }

        // Si venimos de MPV, liberamos su motor antes de volver a ExoPlayer.
        if (mpvActive || mpvEngine != null) {
            mpvEngine?.release()
            mpvEngine = null
            mpvActive = false
        }

        exo.setMediaItem(mediaItemBuilder.build())
        exo.prepare()
        exo.playWhenReady = true

        showControlsWithTimeout(autoHide = true)
    }

    private fun prepareWithMkvFrameRate(exo: ExoPlayer, uri: Uri) {
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || !scheme.startsWith("http")) {
            exo.prepare()
            exo.playWhenReady = true
            return
        }

        backgroundExecutor.execute {
            val rawFps: Float = try {
                MatroskaHeader.readFrameRate(uri)
            } catch (e: Exception) {
                Format.NO_VALUE.toFloat()
            }

            mainHandler.post {
                if (player != exo) return@post
                if (rawFps <= 0f) {
                    exo.prepare()
                    exo.playWhenReady = true
                    return@post
                }

                val targetFps: Float = MatroskaHeader.normalizeFrameRate(rawFps)
                val switched: Boolean = MatroskaHeader.applyFrameRateMode(this, targetFps)
                if (!switched) {
                    exo.prepare()
                    exo.playWhenReady = true
                    return@post
                }

                val displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                var started = false
                val startPlayback = {
                    if (!started && player == exo) {
                        started = true
                        exo.prepare()
                        exo.playWhenReady = true
                    }
                }

                val listener = object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) {}
                    override fun onDisplayRemoved(displayId: Int) {}
                    override fun onDisplayChanged(displayId: Int) {
                        displayManager.unregisterDisplayListener(this)
                        mainHandler.postDelayed(startPlayback, 900L)
                    }
                }
                displayManager.registerDisplayListener(listener, mainHandler)
                mainHandler.postDelayed({
                    displayManager.unregisterDisplayListener(listener)
                    startPlayback()
                }, 4500L)
            }
        }
    }

    private fun fetchSkipSegments(durationMs: Long) {
        val identity = mediaIdentity ?: return
        if (identity.imdbId == null) return

        backgroundExecutor.execute {
            val found = try {
                SkipSegments.fromTheIntroDb(identity, durationMs)
            } catch (e: Exception) {
                emptyList()
            }
            if (found.isNotEmpty()) {
                mainHandler.post {
                    if (mediaIdentity == identity) {
                        skipSegments.clear()
                        skipSegments.addAll(found)
                    }
                }
            }
        }
    }

    private fun updateSkipSegmentState(positionMs: Long, durationMs: Long) {
        var current: SkipSegments.Segment? = null
        for (seg in skipSegments) {
            if (seg.contains(positionMs, durationMs)) {
                current = seg
                break
            }
        }

        if (current != activeSkipSegment) {
            activeSkipSegment = current
            skipShownAtMs = SystemClock.uptimeMillis()
        }

        val shouldShow = current != null &&
                current != dismissedSkipSegment &&
                !tvUi.isVisible &&
                (SystemClock.uptimeMillis() - skipShownAtMs) < 15_000L

        if (shouldShow && current != null) {
            tvUi.floatingSkipButton.text = current.kind.label
            if (tvUi.floatingSkipButton.visibility != View.VISIBLE) {
                tvUi.floatingSkipButton.alpha = 0f
                tvUi.floatingSkipButton.visibility = View.VISIBLE
                tvUi.floatingSkipButton.animate().alpha(1f).setDuration(200L).start()
            }
        } else if (tvUi.floatingSkipButton.visibility == View.VISIBLE) {
            tvUi.floatingSkipButton.visibility = View.GONE
        }
    }

    private fun updateFormatBadges(tracks: Tracks) {
        var videoFormat: Format? = null
        var audioFormat: Format? = null

        for (group in tracks.groups) {
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) {
                    val fmt = group.getTrackFormat(i)
                    if (group.type == C.TRACK_TYPE_VIDEO) videoFormat = fmt
                    else if (group.type == C.TRACK_TYPE_AUDIO) audioFormat = fmt
                }
            }
        }

        tvUi.updateBadges(videoFormat, audioFormat)
    }

    private fun applyRememberedTracks(tracks: Tracks) {
        if (trackMemoryApplied || tracks.isEmpty) return
        val exo = player ?: return
        val savedSub = memory.getRememberedSubtitle(getShowKey()) ?: return
        trackMemoryApplied = true

        if (savedSub == "#off") {
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            return
        }

        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until group.length) {
                val lang = group.getTrackFormat(i).language
                if (lang != null && lang.equals(savedSub, ignoreCase = true)) {
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                        .build()
                    return
                }
            }
        }
    }

    private fun getMediaKey(): String {
        val id = mediaIdentity
        if (id != null && !id.imdbId.isNullOrBlank()) {
            return if (id.isEpisode()) "${id.imdbId}_s${id.season}e${id.episode}" else id.imdbId
        }
        val title = intent.getStringExtra(EXTRA_STREAM_TITLE).orEmpty().trim()
        val raw = if (title.isNotBlank()) title else currentUrl.substringBefore("?")
        return raw.hashCode().toString()
    }

    private fun getShowKey(): String {
        val id = mediaIdentity
        if (id != null && !id.imdbId.isNullOrBlank()) return id.imdbId
        val title = intent.getStringExtra(EXTRA_STREAM_TITLE).orEmpty().trim()
        val baseTitle = title.replace(Regex("(?i)[sS]\\d+.*[eE]\\d+.*"), "").trim()
        return if (baseTitle.isNotBlank()) baseTitle.hashCode().toString() else getMediaKey()
    }

    private fun saveCurrentProgress() {
        val exo = player ?: return
        memory.saveProgress(getMediaKey(), exo.currentPosition, exo.duration)
    }

    private fun restoreSavedProgress(exo: ExoPlayer) {
        val saved = memory.getProgress(getMediaKey())
        if (saved > 0L) {
            exo.seekTo(saved)
            Toast.makeText(
                this,
                "Reanudando en ${PlayerTvUi.formatMillis(saved)}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun cycleResizeMode() {
        val view = playerView ?: return
        resizeIndex = (resizeIndex + 1) % resizeModes.size
        view.resizeMode = resizeModes[resizeIndex]
        val name = resizeNames[resizeIndex]
        showOsdMessage("Pantalla: $name")
    }

private fun openEngineSubmenu() {
    val items = listOf(
        PlayerSettingsDrawer.SettingItem(
            "engine_auto", "✓", "Automático",
            hasSubmenu = false
        ) {
            engineMode = EngineMode.AUTO
            openMainSettingsMenu("engine")
        },
        PlayerSettingsDrawer.SettingItem(
            "engine_exo", "▶", "ExoPlayer",
            hasSubmenu = false
        ) {
            engineMode = EngineMode.EXOPLAYER
            openMainSettingsMenu("engine")
        },
        PlayerSettingsDrawer.SettingItem(
            "engine_mpv", "▶", "MPV",
            subtitle = "Motor experimental",
            hasSubmenu = false
        ) {
           val position = if (mpvActive) {
               mpvEngine?.getCurrentPosition() ?: 0L
           } else {
               player?.currentPosition ?: 0L
           }

           engineMode = EngineMode.MPV

           startMpvPlayback(
               positionMs = position,
               autoPlay = true
           )

           openMainSettingsMenu("engine")
       }
    )

    settingsDrawer.show("Motor de reproducción", items)
}    

private fun toggleSettingsDrawer(open: Boolean) {
    TransitionManager.beginDelayedTransition(rootSplitLayout)
    val lp = playerContainer.layoutParams as LinearLayout.LayoutParams
    if (open) {
        mainHandler.removeCallbacks(hideControlsRunnable)
        tvUi.hideControls()
        tvUi.floatingSkipButton.visibility = View.GONE
        lp.width = 0
        lp.weight = 0.62f
       // Márgenes más equilibrados para que el recuadro no quede tan aplastado
        lp.setMargins(dp(28), dp(44), dp(22), dp(44))
        // Fondo ligeramente más claro en el padre para que resalte el recuadro negro
        rootSplitLayout.setBackgroundColor(Color.parseColor("#121316"))
        playerContainer.background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            setColor(Color.BLACK)
        }
        playerContainer.clipToOutline = true
        openMainSettingsMenu()
    } else {
        if (settingsDrawer.isOpen) settingsDrawer.hide()
        lp.width = 0
        lp.weight = 1f
        lp.setMargins(0, 0, 0, 0)
        playerContainer.clipToOutline = false
        showControlsWithTimeout(autoHide = true)
    }
    playerContainer.layoutParams = lp
}

    private fun openMainSettingsMenu(focusItemId: String? = null) {
        val exo = player ?: return
        val tracks = exo.currentTracks

        var activeVideo = "Auto"
        var activeAudio = "Por defecto"
        var activeSub = if (tracks.isTypeSelected(C.TRACK_TYPE_TEXT)) "Activados" else "Desactivados"

        for (group in tracks.groups) {
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) {
                    val fmt = group.getTrackFormat(i)
                    when (group.type) {
                        C.TRACK_TYPE_VIDEO -> {
                            val fps = if (fmt.frameRate > 0f) " · ${String.format("%.2f", fmt.frameRate)} fps" else ""
                            activeVideo = "${fmt.height}p$fps"
                        }
                        C.TRACK_TYPE_AUDIO -> {
                            activeAudio = "${BestAudioTrackSelector.languageName(fmt)} · ${BestAudioTrackSelector.describeCodec(fmt)}"
                        }
                        C.TRACK_TYPE_TEXT -> {
                            activeSub = BestAudioTrackSelector.languageName(fmt)
                        }
                    }
                }
            }
        }

        val items = mutableListOf<PlayerSettingsDrawer.SettingItem>()

        if (sourceUrls.size > 1) {
            val currentIndex = sourceUrls.indexOf(currentUrl)
            val currentSourceName = sourceNames.getOrNull(currentIndex) ?: "Fuente ${currentIndex + 1}"
            items.add(
                PlayerSettingsDrawer.SettingItem(
                    id = "sources",
                    icon = "☰",
                    title = "Fuentes / Enlaces",
                    subtitle = currentSourceName,
                    hasSubmenu = true
                ) { openSourcesSubmenu() }
            )
        }

        items.add(
            PlayerSettingsDrawer.SettingItem(
                id = "subtitles",
                icon = "☷",
                title = "Subtítulos",
                subtitle = activeSub,
                hasSubmenu = true
            ) { openTrackSubmenu(C.TRACK_TYPE_TEXT, "Subtítulos") }
        )

        items.add(
            PlayerSettingsDrawer.SettingItem(
                id = "audio",
                icon = "♪",
                title = "Audio",
                subtitle = activeAudio,
                hasSubmenu = true
            ) { openTrackSubmenu(C.TRACK_TYPE_AUDIO, "Audio") }
        )

        items.add(
            PlayerSettingsDrawer.SettingItem(
                id = "resize",
                icon = "⤢",
                title = "Ajustar pantalla",
                subtitle = resizeNames[resizeIndex],
                hasSubmenu = false
            ) {
                cycleResizeMode()
                openMainSettingsMenu(focusItemId = "resize")
            }
        )

        items.add(
            PlayerSettingsDrawer.SettingItem(
                id = "info",
                icon = "ⓘ",
                title = "Info del stream",
                subtitle = activeVideo,
                hasSubmenu = true
            ) { openStreamInfoSubmenu() }
        )

        items.add(
           PlayerSettingsDrawer.SettingItem(
               id = "engine",
               icon = "⚙",
               title = "Motor de reproducción",
               subtitle = when (engineMode) {
               EngineMode.AUTO -> "Automático"
               EngineMode.EXOPLAYER -> "ExoPlayer"
               EngineMode.MPV -> "MPV"
               },
               hasSubmenu = true
           )  {
              openEngineSubmenu()
           }
        )

        items.add(
            PlayerSettingsDrawer.SettingItem(
                id = "external",
                icon = "↗",
                title = "Reproductor externo",
                subtitle = "Abrir en Just Player / VLC",
                hasSubmenu = false
            ) {
                toggleSettingsDrawer(false)
                openInExternalPlayer()
            }
        )

        settingsDrawer.show("Configuración", items, delayMs = 240L, focusItemId = focusItemId)
    }

    private fun openTrackSubmenu(trackType: Int, title: String) {
        val exo = player ?: return
        val tracks = exo.currentTracks
        val showKey = getShowKey()
        val items = mutableListOf<PlayerSettingsDrawer.SettingItem>()

        items.add(
            PlayerSettingsDrawer.SettingItem(
                id = "back",
                icon = "←",
                title = "Volver",
                subtitle = null,
                hasSubmenu = false
            ) { openMainSettingsMenu() }
        )

        if (trackType == C.TRACK_TYPE_TEXT) {
            val isOff = !tracks.isTypeSelected(C.TRACK_TYPE_TEXT)
            items.add(
                PlayerSettingsDrawer.SettingItem(
                    id = "sub_off",
                    icon = if (isOff) "✓" else "",
                    title = "Desactivados",
                    hasSubmenu = false
                ) {
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                    memory.rememberSubtitle(showKey, null, disabled = true)
                    openMainSettingsMenu()
                }
            )
        }

        for (group in tracks.groups) {
            if (group.type != trackType) continue
            for (i in 0 until group.length) {
                val fmt = group.getTrackFormat(i)
                val langName = BestAudioTrackSelector.languageName(fmt)
                val details = if (trackType == C.TRACK_TYPE_AUDIO) {
                    val codec = BestAudioTrackSelector.describeCodec(fmt)
                    val role = BestAudioTrackSelector.excludedRole(fmt)?.let { " · $it" } ?: ""
                    "$codec$role"
                } else {
                    fmt.label?.takeIf { !it.equals(langName, ignoreCase = true) }
                }

                val selected = group.isTrackSelected(i)
                val trackGroup = group.mediaTrackGroup
                val trackIndex = i

                items.add(
                    PlayerSettingsDrawer.SettingItem(
                        id = "track_${group.hashCode()}_$i",
                        icon = if (selected) "✓" else "",
                        title = langName,
                        subtitle = details,
                        hasSubmenu = false
                    ) {
                        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(trackType, false)
                            .setOverrideForType(TrackSelectionOverride(trackGroup, trackIndex))
                            .build()
                        if (trackType == C.TRACK_TYPE_AUDIO) {
                            memory.rememberAudio(showKey, fmt.language)
                        } else {
                            memory.rememberSubtitle(showKey, fmt.language, disabled = false)
                        }
                        openMainSettingsMenu()
                    }
                )
            }
        }

        settingsDrawer.show(title, items)
    }

    private fun openStreamInfoSubmenu() {
        val exo = player ?: return
        var videoInfo = "Desconocido"
        var audioInfo = "Desconocido"

        for (group in exo.currentTracks.groups) {
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) {
                    val fmt = group.getTrackFormat(i)
                    if (group.type == C.TRACK_TYPE_VIDEO) {
                        val fps = if (fmt.frameRate > 0f) String.format("%.3f fps", fmt.frameRate) else "Auto fps"
                        videoInfo = "${fmt.width}x${fmt.height} · $fps"
                    } else if (group.type == C.TRACK_TYPE_AUDIO) {
                        audioInfo = "${BestAudioTrackSelector.languageName(fmt)} · ${BestAudioTrackSelector.describeCodec(fmt)}"
                    }
                }
            }
        }

        val displayHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.mode?.refreshRate ?: 60f
            exo.videoDecoderCounters?.droppedBufferCount ?: 0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.refreshRate
        }

        val items = listOf(
            PlayerSettingsDrawer.SettingItem("back", "←", "Volver", hasSubmenu = false) { openMainSettingsMenu() },
            PlayerSettingsDrawer.SettingItem("v_info", "HD", "Video", videoInfo, hasSubmenu = false) {},
            PlayerSettingsDrawer.SettingItem("hz_info", "⤢", "Tasa de refresco TV", String.format("%.3f Hz", displayHz), hasSubmenu = false) {},
            PlayerSettingsDrawer.SettingItem("a_info", "♪", "Pista de audio", audioInfo, hasSubmenu = false) {}
        )
        settingsDrawer.show("Info del stream", items)
    }

    private fun openSourcesSubmenu() {
        val items = mutableListOf<PlayerSettingsDrawer.SettingItem>()

        items.add(
            PlayerSettingsDrawer.SettingItem(
                id = "back",
                icon = "←",
                title = "Volver",
                hasSubmenu = false
            ) { openMainSettingsMenu() }
        )

        sourceUrls.forEachIndexed { index, url ->
            val name = sourceNames.getOrNull(index)?.takeIf { it.isNotBlank() } ?: "Enlace #${index + 1}"
            val isCurrent = (url == currentUrl)

            items.add(
                PlayerSettingsDrawer.SettingItem(
                    id = "src_$index",
                    icon = if (isCurrent) "✓" else "",
                    title = name,
                    subtitle = if (isCurrent) "Reproduciendo ahora" else null,
                    hasSubmenu = false
                ) {
                    if (!isCurrent) {
                        switchStreamSource(url, name)
                    }
                    toggleSettingsDrawer(false)
                }
            )
        }

        settingsDrawer.show("Seleccionar Fuente", items)
    }

    private fun switchStreamSource(newUrl: String, sourceName: String) {
        val exo = player ?: return
        saveCurrentProgress()
        exo.stop()
        exo.clearMediaItems()
        showOsdMessage("Cambiando a: $sourceName")

        val nextIntent = Intent(intent).apply {
            putExtra(EXTRA_STREAM_URL, newUrl)
        }

        setIntent(nextIntent)
        loadMedia(nextIntent, forceReload = true)
    }
    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun showControlsWithTimeout(autoHide: Boolean) {
        tvUi.showControls(focusSeekBar = true)
        mainHandler.removeCallbacks(hideControlsRunnable)
        if (autoHide && player?.isPlaying == true) {
            mainHandler.postDelayed(hideControlsRunnable, CONTROLS_TIMEOUT_MS)
        }
    }

    private fun resetHideTimer() {
        mainHandler.removeCallbacks(hideControlsRunnable)
        if (player?.isPlaying == true) {
            mainHandler.postDelayed(hideControlsRunnable, CONTROLS_TIMEOUT_MS)
        }
    }

    private fun showOsdMessage(text: String) {
        mainHandler.removeCallbacks(clearOsdRunnable)
        tvUi.showOsd(text)
        mainHandler.postDelayed(clearOsdRunnable, 1200L)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val exo = player ?: return super.onKeyDown(keyCode, event)
                if (settingsDrawer.isOpen) {
                if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    toggleSettingsDrawer(false)
                    return true
                    }
            return super.onKeyDown(keyCode, event)
        }

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (!tvUi.isVisible && tvUi.floatingSkipButton.visibility == View.VISIBLE) {
                    tvUi.floatingSkipButton.performClick()
                    return true
                }
                togglePlayPause(exo)
                return true
            }
        }

        if (!tvUi.isVisible) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    performStepSeek(exo, +10_000L)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    performStepSeek(exo, -10_000L)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> {
                    showControlsWithTimeout(autoHide = true)
                    return true
                }
            }
        } else {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                tvUi.hideControls()
                return true
            }
            resetHideTimer()
        }

        return super.onKeyDown(keyCode, event)
    }

    private fun togglePlayPause(exo: ExoPlayer) {
        if (exo.isPlaying) exo.pause() else exo.play()
        showControlsWithTimeout(autoHide = exo.isPlaying)
    }

    private fun performStepSeek(exo: ExoPlayer, deltaMs: Long) {
        if (keySeekStartPos < 0L) {
            keySeekStartPos = exo.currentPosition
            keySeekAccumulated = 0L
        }
        keySeekAccumulated += deltaMs
        val maxDur = exo.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = (keySeekStartPos + keySeekAccumulated).coerceIn(0L, maxDur)
        exo.seekTo(target)

        val sign = if (keySeekAccumulated >= 0L) "+" else "-"
        val diffFormatted = PlayerTvUi.formatMillis(abs(keySeekAccumulated))
        val targetFormatted = PlayerTvUi.formatMillis(target)
        showOsdMessage("$sign$diffFormatted\n$targetFormatted")
    }

    override fun onStart() {
        super.onStart()
        mainHandler.post(uiTicker)
        mainHandler.postDelayed(progressSaverTicker, 15_000L)
    }

    override fun onStop() {
        super.onStop()
        mainHandler.removeCallbacks(uiTicker)
        mainHandler.removeCallbacks(progressSaverTicker)
        saveCurrentProgress()
        player?.pause()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val params = window.attributes
            if (params.preferredDisplayModeId != 0) {
                params.preferredDisplayModeId = 0
                window.attributes = params
            }
        }
        mainHandler.removeCallbacksAndMessages(null)
        player?.removeListener(playerListener)
        player?.release()
        player = null
        playerView?.player = null
        backgroundExecutor.shutdownNow()
        mpvEngine?.release()
        mpvEngine = null
        mpvActive = false
        super.onDestroy()
    }
}
