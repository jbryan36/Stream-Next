package com.streamnext.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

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
    var isActive: Boolean = false
        private set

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

        // Inicializa antes de aplicar opciones de sesión
        view.initializePlayer()

        val rememberedAudio = memory.getRememberedAudio(showKey)
        if (!rememberedAudio.isNullOrBlank()) {
            view.setOption("alang", "$rememberedAudio,es,spa,lat,en,eng")
        }
        val rememberedSub = memory.getRememberedSubtitle(showKey)
        when {
            rememberedSub == "#off" -> view.setOption("sid", "no")
            !rememberedSub.isNullOrBlank() -> view.setOption("slang", "$rememberedSub,es,spa,lat")
        }

        if (startPositionMs > 0L) {
            val startSec = (startPositionMs / 1000.0).toInt()
            view.setOption("start", "+$startSec")
        } else {
            view.setOption("start", "none")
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
        container.addView(
            view,
            0,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        mpvView = view
        return view
    }

    fun stopAndHide() {
        isActive = false
        val view = mpvView ?: return
        try {
            view.setPaused(true)
            view.command("stop")
        } catch (_: Exception) {
        }
        view.visibility = View.GONE
    }

    fun release() {
        isActive = false
        mpvView?.releasePlayer()
        mpvView?.let { container.removeView(it) }
        mpvView = null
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

    fun getSpeed(): Float = (mpvView?.getProp<Number>("speed")?.toFloat()) ?: 1.0f

    // --- Ajuste de pantalla ---
    fun cycleResizeMode(): String {
        val view = mpvView ?: return panNames[resizeIndex]
        resizeIndex = (resizeIndex + 1) % panNames.size
        when (resizeIndex) {
            0 -> { // Ajustar
                view.setProp("panscan", 0.0)
                view.setProp("video-aspect-override", "-1")
            }
            1 -> { // Estirar
                view.setProp("panscan", 0.0)
                view.setProp("video-aspect-override", "16:9")
            }
            2 -> { // Zoom
                view.setProp("video-aspect-override", "-1")
                view.setProp("panscan", 1.0)
            }
        }
        val name = panNames[resizeIndex]
        onShowOsd("Pantalla: $name")
        return name
    }

    fun currentResizeName(): String = panNames[resizeIndex]

    // --- Pistas de Audio y Subtítulos ---
    fun getTracks(): List<MpvTrack> {
        val view = mpvView ?: return emptyList()
        val count = view.getProp<Number>("track-list/count")?.toInt() ?: 0
        val list = mutableListOf<MpvTrack>()
        for (i in 0 until count) {
            val type = view.getProp<String>("track-list/$i/type").orEmpty()
            val id = view.getProp<Number>("track-list/$i/id")?.toInt() ?: continue
            val title = view.getProp<String>("track-list/$i/title").orEmpty()
            val lang = view.getProp<String>("track-list/$i/lang").orEmpty()
            val codec = view.getProp<String>("track-list/$i/codec").orEmpty().uppercase()
            val selected = view.getProp<Boolean>("track-list/$i/selected") ?: false
            list.add(MpvTrack(id, type, title, lang, codec, selected))
        }
        return list
    }

    fun selectAudioTrack(track: MpvTrack, showKey: String) {
        mpvView?.setProp("aid", track.id)
        if (track.lang.isNotBlank()) {
            memory.rememberAudio(showKey, track.lang)
        }
    }

    fun selectSubtitleTrack(track: MpvTrack?, showKey: String) {
        if (track == null) {
            mpvView?.setProp("sid", "no")
            memory.rememberSubtitle(showKey, null, disabled = true)
        } else {
            mpvView?.setProp("sid", track.id)
            memory.rememberSubtitle(showKey, track.lang.ifBlank { null }, disabled = false)
        }
    }

    fun addExternalSubtitle(subUrl: String) {
        if (subUrl.isNotBlank()) {
            mpvView?.command("sub-add", subUrl, "select", "Externo")
        }
    }

    // --- Info del stream ---
    fun getVideoSummary(): String {
        val view = mpvView ?: return "Auto"
        val w = view.getProp<Number>("video-params/w")?.toInt() ?: 0
        val h = view.getProp<Number>("video-params/h")?.toInt() ?: 0
        val fps = view.getProp<Number>("container-fps")?.toDouble() ?: 0.0
        val hwdec = view.getProp<String>("hwdec-current").orEmpty()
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
