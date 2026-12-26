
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
