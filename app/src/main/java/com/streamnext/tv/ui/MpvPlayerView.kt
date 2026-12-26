
package com.streamnext.tv.ui

import android.content.Context
import android.util.AttributeSet
import `is`.xyz.mpv.BaseMPVView

class MpvPlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : BaseMPVView(context, attrs) {

    private var initialized = false

    // Opciones aplicadas antes de inicializar libmpv.
    override fun initOptions() {
        mpv.setOptionString("hwdec", "mediacodec-copy")
        mpv.setOptionString("vo", "gpu")
        mpv.setOptionString("gpu-context", "android")
        mpv.setOptionString("opengl-es", "yes")

        // Caché en RAM.
        mpv.setOptionString("cache", "yes")
        mpv.setOptionString("demuxer-max-bytes", "45MiB")
        mpv.setOptionString("demuxer-max-back-bytes", "15MiB")

        // Sincronización de audio y vídeo.
        mpv.setOptionString("video-sync", "audio")
        mpv.setOptionString("hr-seek", "yes")

        // Red.
        mpv.setOptionString(
            "user-agent",
            PlayerNetwork.DEFAULT_USER_AGENT
        )
        mpv.setOptionString("network-timeout", "20")

        // Idiomas y subtítulos.
        mpv.setOptionString("alang", "es,spa,lat,en,eng")
        mpv.setOptionString("slang", "es,spa,lat")
        mpv.setOptionString("sub-auto", "fuzzy")

        // Mantener el reproductor abierto al terminar.
        mpv.setOptionString("keep-open", "yes")
    }

    // Opciones aplicadas después de inicializar libmpv.
    override fun postInitOptions() {
        // Reservado para opciones posteriores a la inicialización.
    }

    override fun observeProperties() {
        // No necesitamos observar propiedades todavía.
       // Se añadirán cuando conectemos los controles de reproducción.
    }

    /**
     * Inicializa la instancia MPV.
     * Debe llamarse antes de comenzar la reproducción.
     */
    fun initializePlayer() {
        if (initialized) return

        initialize(
            configDir = context.filesDir.path,
            cacheDir = context.cacheDir.path
        )

        initialized = true
    }

    /**
     * Reproduce una URL o ruta de vídeo.
     */
    fun playStream(
        url: String,
        headers: Map<String, String> = emptyMap()
    ) {
        require(url.isNotBlank()) {
            "La URL de reproducción está vacía"
        }

        initializePlayer()

        if (headers.isNotEmpty()) {
            val headerList = headers.entries.joinToString(",") {
                val key = it.key.replace("\r", "").replace("\n", "")
                val value = it.value.replace("\r", "").replace("\n", "")
                "$key: $value"
            }

            mpv.setOptionString(
                "http-header-fields",
                headerList
            )
        }

        playFile(url)
    }

    /**
     * Pausa o reanuda la reproducción.
     */
    fun setPaused(paused: Boolean) {
        if (!initialized) return
        mpv.prop["pause"] = paused
    }

    fun isPaused(): Boolean {
        if (!initialized) return false
        return mpv.prop["pause"] as? Boolean ?: false
    }

    /**
     * Busca una posición expresada en milisegundos.
     */
    fun seekToMs(positionMs: Long) {
        if (!initialized) return

        val seconds = (positionMs.coerceAtLeast(0L) / 1000.0)

        mpv.command(
            "seek",
            seconds.toString(),
            "absolute"
        )
    }

    /**
     * Obtiene la posición actual en milisegundos.
     */
    fun getPositionMs(): Long {
        if (!initialized) return 0L

        val seconds = mpv.prop["time-pos"] as? Number
            ?: return 0L

        return (seconds.toDouble() * 1000.0).toLong()
    }

    /**
     * Obtiene la duración en milisegundos.
     */
    fun getDurationMs(): Long {
        if (!initialized) return 0L

        val seconds = mpv.prop["duration"] as? Number
            ?: return 0L

        return (seconds.toDouble() * 1000.0).toLong()
    }

    fun setOption(name: String, value: String) {
        mpv.setOptionString(name, value)
    }

    fun setProp(name: String, value: Any) {
        if (initialized) mpv.prop[name] = value
    }

    inline fun <reified T> getProp(name: String): T? {
        if (!isInitialized()) return null
        return mpv.prop[name] as? T
    }

    fun isInitialized(): Boolean = initialized

    fun command(vararg args: String) {
        if (initialized) mpv.command(*args)
    }

    /**
     * Detiene y libera MPV.
     */
    fun releasePlayer() {
        if (!initialized) return

        runCatching {
            mpv.command("stop")
        }

        runCatching {
            mpv.destroy()
        }

        initialized = false
    }
}
