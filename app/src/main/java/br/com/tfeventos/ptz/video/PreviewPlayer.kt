package br.com.tfeventos.ptz.video

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource

/**
 * Toca o vídeo RTSP da câmera selecionada numa [TextureView] com o mínimo de atraso (só vídeo, sem som).
 *
 *  - Se a conexão cai, o vídeo trava ou o atraso começa a crescer, recomeça sozinho (com espera crescente).
 *  - A tela ([TextureView]) pode trocar sem derrubar a conexão: [attach] liga uma tela nova e [detach] tira a velha
 *    (ao girar o aparelho a tela é refeita). Sem tela por mais de [SURFACE_LOST_MS], solta a conexão.
 *  - [snapshot] tira uma foto do quadro atual (miniatura das predefinições).
 *
 * Tudo aqui roda na thread principal (a do ExoPlayer).
 */
@OptIn(UnstableApi::class)
class PreviewPlayer(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onAspect: (Float) -> Unit,
    private val log: (String) -> Unit = {},
) {
    private val handler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var view: TextureView? = null

    private var url = ""
    private var forceTcp = true
    private var lowLatency = true

    /** O app está na frente e o usuário quer ver o vídeo. */
    private var active = false
    private var released = false
    private var live = false
    private var failures = 0
    private var bufferingSinceMs = 0L
    private var videoW = 0
    private var videoH = 0

    private val surfaceLostTask = Runnable {
        if (!released && view == null) stopPlayer()
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> bufferingSinceMs = SystemClock.elapsedRealtime()
                Player.STATE_ENDED -> {
                    live = false
                    onStatus("sem sinal")
                    scheduleRestart()
                }
                else -> {}
            }
        }

        override fun onRenderedFirstFrame() {
            failures = 0
            live = true
            onStatus("ao vivo")
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                videoW = videoSize.width
                videoH = videoSize.height
                val ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                if (ratio > 0.2f && ratio < 5f) onAspect(ratio)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            live = false
            log("vídeo: erro ${error.errorCodeName}: ${error.message}")
            onStatus("sem sinal")
            scheduleRestart()
        }
    }

    private val restartTask = Runnable { start() }

    private val tick = object : Runnable {
        override fun run() {
            val p = player
            if (p == null || released) return
            if (lowLatency) {
                val bufferedMs = p.totalBufferedDuration
                when {
                    // atraso acumulando demais: recomeça do "agora"
                    bufferedMs > 4000 -> {
                        log("vídeo: atraso de ${bufferedMs} ms, recomeçando")
                        start()
                        return
                    }
                    // um pouco de atraso: acelera de leve até alcançar
                    bufferedMs > 1500 -> p.setPlaybackSpeed(1.15f)
                    bufferedMs < 300 -> p.setPlaybackSpeed(1f)
                }
            }
            if (p.playbackState == Player.STATE_BUFFERING &&
                SystemClock.elapsedRealtime() - bufferingSinceMs > 8000
            ) {
                live = false
                onStatus("sem sinal")
                scheduleRestart()
                return
            }
            handler.postDelayed(this, 500)
        }
    }

    // ------------------------------------------------------------------ comandos (thread principal)

    /** Define o que tocar. Se mudou alguma coisa e o vídeo está ativo, reconecta. */
    fun configure(newUrl: String, tcp: Boolean, low: Boolean) {
        if (released) return
        val changed = newUrl != url || tcp != forceTcp || low != lowLatency
        url = newUrl
        forceTcp = tcp
        lowLatency = low
        if (changed) {
            failures = 0
            videoW = 0
            videoH = 0
            if (active) start()
        }
    }

    /** Liga ou desliga o vídeo (app em segundo plano ou "mostrar vídeo" desligado = solta a conexão). */
    fun setActive(on: Boolean) {
        if (released || on == active) return
        active = on
        if (on) {
            failures = 0
            start()
        } else {
            stopPlayer()
            live = false
        }
    }

    /** Toque na imagem: tenta de novo agora. */
    fun reconnect() {
        if (released) return
        failures = 0
        if (active) start()
    }

    /** Liga o player a [v]. Se o vídeo já está rodando (tela refeita), só passa a desenhar na tela nova. */
    fun attach(v: TextureView) {
        if (released || view === v) return
        handler.removeCallbacks(surfaceLostTask)
        val old = view
        val p = player
        if (old != null && p != null) p.clearVideoTextureView(old)
        view = v
        if (p != null) {
            p.setVideoTextureView(v)
        } else if (active) {
            start()
        }
    }

    /** Tira [v] (a tela vai sumir). Se nenhuma tela nova aparecer logo, solta a conexão. */
    fun detach(v: TextureView) {
        if (view !== v) return
        player?.clearVideoTextureView(v)
        view = null
        handler.removeCallbacks(surfaceLostTask)
        handler.postDelayed(surfaceLostTask, SURFACE_LOST_MS)
    }

    /** Foto do quadro atual (largura [width]); null se o vídeo não está ao vivo. */
    fun snapshot(width: Int = 320): Bitmap? {
        val v = view ?: return null
        if (!live || !v.isAvailable) return null
        val aspect = if (videoW > 0 && videoH > 0) videoW.toFloat() / videoH else 16f / 9f
        val h = (width / aspect).toInt().coerceAtLeast(1)
        return try {
            v.getBitmap(width, h)
        } catch (e: Exception) {
            null
        }
    }

    fun release() {
        released = true
        handler.removeCallbacksAndMessages(null)
        stopPlayer()
        view = null
    }

    // ------------------------------------------------------------------ por dentro

    private fun start() {
        if (released) return
        stopPlayer()
        if (!active) return
        live = false
        if (url.isBlank()) {
            onStatus("sem vídeo configurado")
            return
        }
        // sem tela agora: o attach() recomeça quando uma aparecer
        val v = view ?: return
        onStatus(if (failures == 0) "conectando…" else "sem sinal, tentando de novo…")

        val loadControl = if (lowLatency) {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(250, 600, 80, 150)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        } else {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(1500, 4000, 500, 1000)
                .build()
        }
        val renderers = DefaultRenderersFactory(context.applicationContext).setEnableDecoderFallback(true)
        val p = ExoPlayer.Builder(context.applicationContext, renderers)
            .setLoadControl(loadControl)
            .build()
        // só vídeo: o preview nunca toca som
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build()
        p.volume = 0f
        p.addListener(listener)
        p.setVideoTextureView(v)

        val source = RtspMediaSource.Factory()
            .setForceUseRtpTcp(forceTcp)
            .setTimeoutMs(6000)
            .createMediaSource(MediaItem.fromUri(url))
        p.setMediaSource(source)
        p.prepare()
        p.playWhenReady = true

        player = p
        bufferingSinceMs = SystemClock.elapsedRealtime()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 500)
    }

    private fun scheduleRestart() {
        if (released || !active) return
        failures++
        handler.removeCallbacks(tick)
        handler.removeCallbacks(restartTask)
        handler.postDelayed(restartTask, (600L * failures).coerceAtMost(4000L))
    }

    private fun stopPlayer() {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(restartTask)
        val p = player
        player = null
        if (p != null) {
            try {
                p.removeListener(listener)
                p.release()
            } catch (_: Exception) {
                // já liberado
            }
        }
    }

    private companion object {
        /** Quanto tempo o vídeo segue conectado sem nenhuma tela (girar o aparelho leva bem menos que isso). */
        const val SURFACE_LOST_MS = 1500L
    }
}
