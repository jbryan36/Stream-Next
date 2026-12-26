package com.streamnext.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import `is`.xyz.mpv.MPV

class MpvFunctions(
    private val context: Context,
    private val container: FrameLayout,
    private val memory: TrackMemory,
    private val onShowOsd: (String) -> Unit,
    private val onControlsVisibility: (Boolean) -> Unit
) {
    data class MpvTrack(
        val id: Int,
        val type: String, // "video", "audio", "sub"
        val title: String,
        val lang: String,
        val codec: String,
        val selected: Boolean
    )

    private var mpvView: MpvPlayerView? = null
    private var initialized = false
    var isActive: Boolean = false
        private set

    private val panModes = arrayOf("0.0", "0.25", "0.5")
    private val panNames = arrayOf("Ajustar", "Estirar", "Zoom")
    private var resizeIndex = 0

    fun start(
        url: String,
        headers: Map<String, String> = emptyMap(),
        startPositionMs: Long = 0L,
        autoPlay: Boolean = true,
        showKey: String = ""
    ) {
        val view = ensureView()
        view.visibility = View.VISIBLE
        isActive = true

        // Idiomas preferidos recordados
        val rememberedAudio = memory.getRememberedAudio(showKey)
        if (!rememberedAudio.isNullOrBlank()) {
            MPV.setOptionString("alang", "$rememberedAudio,es,spa,lat,en,eng")
        }
        val rememberedSub = memory.getRememberedSubtitle(showKey)
        when {
            rememberedSub == "#off" -> MPV.setOptionString("sid", "no")
            !rememberedSub.isNullOrBlank() -> MPV.setOptionString("slang", "$rememberedSub,es,spa,lat")
        }

        if (startPositionMs > 0L) {
            val startSec = (startPositionMs / 1000.0).toInt()
            MPV.setOptionString("start", "+$startSec")
        } else {
            MPV.setOptionString("start", "none")
        }

        view.playStream(url, headers)
        view.setPaused(!autoPlay)
        onControlsVisibility(autoPlay)
    }

    private fun ensureView(): MpvPlayerView {
        mpvView?.let { return it }
        val view = MpvPlayerView(context).apply {
            keepScreenOn = true
        }
        // Insertamos debajo de los controles OSD (índice 0 del playerContainer)
        container.addView(
            view,
            0,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        if (!initialized) {
            view.initialize(configDir = context.filesDir.path, cacheDir = context.cacheDir.path)
            initialized = true
        }
        mpvView = view
        return view
    }

    fun stopAndHide() {
        isActive = false
        mpvView?.let { view ->
            runCatching {
                view.setPaused(true)
                MPV.command(arrayOf("stop"))
            }
            view.visibility = View.GONE
        }
    }

    fun release() {
        isActive = false
        mpvView?.releasePlayer()
        mpvView?.let { container.removeView(it) }
        mpvView = null
        initialized = false
    }

    // --- Controles de reproducción ---
    fun isPlaying(): Boolean = isActive && !(mpvView?.isPaused() ?: true)

    fun togglePlayPause(): Boolean {
        val view = mpvView ?: return false
        val nextPaused = !view.isPaused()
        view.setPaused(nextPaused)
        view.keepScreenOn = !nextPaused
        onControlsVisibility(!nextPaused)
        return !nextPaused
    }

    fun pause() {
        mpvView?.setPaused(true)
        mpvView?.keepScreenOn = false
    }

    fun play() {
        mpvView?.setPaused(false)
        mpvView?.keepScreenOn = true
    }

    fun seekTo(positionMs: Long) {
        mpvView?.seekToMs(positionMs)
    }

    fun seekBy(deltaMs: Long): Long {
        val current = getCurrentPosition()
        val dur = getDuration()
        val target = if (dur > 0L) (current + deltaMs).coerceIn(0L, dur) else (current + deltaMs).coerceAtLeast(0L)
        seekTo(target)
        return target
    }

    fun getCurrentPosition(): Long = mpvView?.getPositionMs() ?: 0L

    fun getDuration(): Long = mpvView?.getDurationMs() ?: 0L

    fun getSpeed(): Float = (MPV.getPropertyDouble("speed") ?: 1.0).toFloat()

    // --- Ajuste de pantalla (Zoom / Estirar / Ajustar) ---
    fun cycleResizeMode(): String {
        resizeIndex = (resizeIndex + 1) % panModes.size
        when (resizeIndex) {
            0 -> { // Ajustar
                MPV.setPropertyString("panscan", "0.0")
                MPV.setPropertyString("video-aspect-override", "-1")
            }
            1 -> { // Estirar
                MPV.setPropertyString("panscan", "0.0")
                MPV.setPropertyString("video-aspect-override", "16:9")
            }
            2 -> { // Zoom
                MPV.setPropertyString("video-aspect-override", "-1")
                MPV.setPropertyString("panscan", "1.0")
            }
        }
        val name = panNames[resizeIndex]
        onShowOsd("Pantalla: $name")
        return name
    }

    fun currentResizeName(): String = panNames[resizeIndex]

    // --- Lectura y selección de pistas (Audio / Subtítulos / Video) ---
    fun getTracks(): List<MpvTrack> {
        val count = MPV.getPropertyInt("track-list/count") ?: 0
        val list = mutableListOf<MpvTrack>()
        for (i in 0 until count) {
            val type = MPV.getPropertyString("track-list/$i/type").orEmpty()
            val id = MPV.getPropertyInt("track-list/$i/id") ?: continue
            val title = MPV.getPropertyString("track-list/$i/title").orEmpty()
            val lang = MPV.getPropertyString("track-list/$i/lang").orEmpty()
            val codec = MPV.getPropertyString("track-list/$i/codec").orEmpty().uppercase()
            val selected = MPV.getPropertyBoolean("track-list/$i/selected") ?: false
            list.add(MpvTrack(id, type, title, lang, codec, selected))
        }
        return list
    }

    fun selectAudioTrack(track: MpvTrack, showKey: String) {
        MPV.setPropertyInt("aid", track.id)
        if (track.lang.isNotBlank()) {
            memory.rememberAudio(showKey, track.lang)
        }
    }

    fun selectSubtitleTrack(track: MpvTrack?, showKey: String) {
        if (track == null) {
            MPV.setPropertyString("sid", "no")
            memory.rememberSubtitle(showKey, null, disabled = true)
        } else {
            MPV.setPropertyInt("sid", track.id)
            memory.rememberSubtitle(showKey, track.lang.ifBlank { null }, disabled = false)
        }
    }

    fun addExternalSubtitle(subUrl: String) {
        if (subUrl.isNotBlank()) {
            MPV.command(arrayOf("sub-add", subUrl, "select", "Externo"))
        }
    }

    // --- Información técnica para el menú "Info del stream" ---
    fun getVideoSummary(): String {
        val w = MPV.getPropertyInt("video-params/w") ?: 0
        val h = MPV.getPropertyInt("video-params/h") ?: 0
        val fps = MPV.getPropertyDouble("container-fps") ?: 0.0
        val hwdec = MPV.getPropertyString("hwdec-current").orEmpty()
        if (h <= 0) return "Auto"
        val fpsStr = if (fps > 0.0) " · ${String.format("%.2f", fps)} fps" else ""
        val hwStr = if (hwdec.isNotBlank() && hwdec != "no") " ($hwdec)" else ""
        return "${w}x${h}$fpsStr$hwStr"
    }

    fun getAudioSummary(): String {
        val active = getTracks().firstOrNull { it.type == "audio" && it.selected } ?: return "Por defecto"
        val label = active.lang.uppercase().ifBlank { active.title.ifBlank { "Pista #${active.id}" } }
        return if (active.codec.isNotBlank()) "$label · ${active.codec}" else label
    }

    fun getSubtitleSummary(): String {
        val active = getTracks().firstOrNull { it.type == "sub" && it.selected } ?: return "Desactivados"
        return active.lang.uppercase().ifBlank { active.title.ifBlank { "Sub #${active.id}" } }
    }
}
