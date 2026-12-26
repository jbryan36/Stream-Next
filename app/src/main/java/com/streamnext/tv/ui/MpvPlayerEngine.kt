
package com.streamnext.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * Motor experimental de reproducción MPV.
 *
 * Gestiona MpvPlayerView sin duplicar la lógica
 * de resolución de fuentes de Stream Flavors.
 */
class MpvPlayerEngine(
    context: Context,
    private val container: FrameLayout,
    private val exoPlayerView: View? = null
) {

    private val mpvView = MpvPlayerView(context)

    private var initialized = false
    private var released = false

    private var previousExoVisibility: Int? = null

    /**
     * Prepara la superficie MPV dentro del contenedor.
     *
     * Se inserta al principio para mantener los controles
     * de PlayerTvUi por encima de la superficie de vídeo.
     */
    private fun attachView() {
        if (mpvView.parent === container) return

        (mpvView.parent as? ViewGroup)?.removeView(mpvView)

        container.addView(
            mpvView,
            0,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        exoPlayerView?.let { view ->
            previousExoVisibility = view.visibility
            view.visibility = View.GONE
        }
    }

    /**
     * Inicializa MPV y comienza la reproducción.
     */
    fun play(
        url: String,
        headers: Map<String, String> = emptyMap()
    ) {
        check(!released) {
            "MpvPlayerEngine ya fue liberado"
        }

        require(url.isNotBlank()) {
            "La URL de reproducción está vacía"
        }

        attachView()

        mpvView.playStream(
            url = url,
            headers = headers
        )

        initialized = true
    }

    /**
     * Pausa la reproducción.
     */
    fun pause() {
        if (!initialized || released) return
        mpvView.setPaused(true)
    }

    /**
     * Reanuda la reproducción.
     */
    fun resume() {
        if (!initialized || released) return
        mpvView.setPaused(false)
    }

    /**
     * Cambia entre pausa y reproducción.
     */
    fun togglePause() {
        if (!initialized || released) return

        mpvView.setPaused(
            !mpvView.isPaused()
        )
    }

    /**
     * Consulta el estado de pausa.
     */
    fun isPaused(): Boolean {
        if (!initialized || released) return true
        return mpvView.isPaused()
    }

    /**
     * Busca una posición en milisegundos.
     */
    fun seekTo(positionMs: Long) {
        if (!initialized || released) return
        mpvView.seekToMs(positionMs)
    }

    /**
     * Obtiene la posición actual.
     */
    fun getCurrentPosition(): Long {
        if (!initialized || released) return 0L
        return mpvView.getPositionMs()
    }

    /**
     * Obtiene la duración.
     */
    fun getDuration(): Long {
        if (!initialized || released) return 0L
        return mpvView.getDurationMs()
    }

    data class MpvTrack(
        val id: Int,
        val type: String, // "video", "audio", "sub"
        val title: String,
        val lang: String,
        val codec: String,
        val selected: Boolean
    )

    private val panNames = arrayOf("Ajustar", "Estirar", "Zoom")
    private var resizeIndex = 0

    fun getSpeed(): Float {
        if (!initialized || released) return 1.0f
        return mpvView.getProp<Number>("speed")?.toFloat() ?: 1.0f
    }

    fun seekBy(deltaMs: Long): Long {
        val current = getCurrentPosition()
        val dur = getDuration()
        val target = if (dur > 0L) (current + deltaMs).coerceIn(0L, dur) else (current + deltaMs).coerceAtLeast(0L)
        seekTo(target)
        return target
    }

    fun cycleResizeMode(): String {
        if (!initialized || released) return panNames[resizeIndex]
        resizeIndex = (resizeIndex + 1) % panNames.size
        when (resizeIndex) {
            0 -> {
                mpvView.setProp("panscan", 0.0)
                mpvView.setProp("video-aspect-override", "-1")
            }
            1 -> {
                mpvView.setProp("panscan", 0.0)
                mpvView.setProp("video-aspect-override", "16:9")
            }
            2 -> {
                mpvView.setProp("video-aspect-override", "-1")
                mpvView.setProp("panscan", 1.0)
            }
        }
        return panNames[resizeIndex]
    }

    fun currentResizeName(): String = panNames[resizeIndex]

    fun getTracks(): List<MpvTrack> {
        if (!initialized || released) return emptyList()
        val count = mpvView.getProp<Number>("track-list/count")?.toInt() ?: 0
        val list = mutableListOf<MpvTrack>()
        for (i in 0 until count) {
            val type = mpvView.getProp<String>("track-list/$i/type").orEmpty()
            val id = mpvView.getProp<Number>("track-list/$i/id")?.toInt() ?: continue
            val title = mpvView.getProp<String>("track-list/$i/title").orEmpty()
            val lang = mpvView.getProp<String>("track-list/$i/lang").orEmpty()
            val codec = mpvView.getProp<String>("track-list/$i/codec").orEmpty().uppercase()
            val selected = mpvView.getProp<Boolean>("track-list/$i/selected") ?: false
            list.add(MpvTrack(id, type, title, lang, codec, selected))
        }
        return list
    }

    fun selectAudioTrack(trackId: Int) {
        if (initialized && !released) mpvView.setProp("aid", trackId)
    }

    fun selectSubtitleTrack(trackId: Int?) {
        if (!initialized || released) return
        if (trackId == null) mpvView.setProp("sid", "no") else mpvView.setProp("sid", trackId)
    }

    fun addExternalSubtitle(subUrl: String) {
        if (initialized && !released && subUrl.isNotBlank()) {
            mpvView.command("sub-add", subUrl, "select", "Externo")
        }
    }

    fun getVideoSummary(): String {
        if (!initialized || released) return "Auto"
        val w = mpvView.getProp<Number>("video-params/w")?.toInt() ?: 0
        val h = mpvView.getProp<Number>("video-params/h")?.toInt() ?: 0
        val fps = mpvView.getProp<Number>("container-fps")?.toDouble() ?: 0.0
        val hwdec = mpvView.getProp<String>("hwdec-current").orEmpty()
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

    /**
     * Libera MPV y restaura la vista de ExoPlayer.
     */
    fun release() {
        if (released) return

        released = true

        if (initialized) {
            runCatching {
                mpvView.releasePlayer()
            }
        }

        container.removeView(mpvView)

        previousExoVisibility?.let { visibility ->
            exoPlayerView?.visibility = visibility
        }

        previousExoVisibility = null
        initialized = false
    }
}
