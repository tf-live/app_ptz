package br.com.tfeventos.ptz.data

import br.com.tfeventos.ptz.core.LinkKind
import br.com.tfeventos.ptz.core.TrackKind
import br.com.tfeventos.ptz.core.TrackSetup
import br.com.tfeventos.ptz.core.Tuning
import java.net.URLEncoder

/** Uma câmera cadastrada no app. */
data class PtzCamera(
    val id: String,
    val name: String = "",
    val host: String = "",
    /** Jeito de falar VISCA pela rede (veja [LinkKind]). */
    val linkKind: LinkKind = LinkKind.TCP_RAW,
    val port: Int = LinkKind.TCP_RAW.defaultPort,
    /** Endereço do vídeo (RTSP) SEM usuário e senha, por exemplo rtsp://192.168.0.10:554/live/av1. Vazio = sem preview. */
    val rtspUrl: String = "",
    val rtspUser: String = "",
    val rtspPass: String = "",
    /** RTP por TCP: mais estável em Wi-Fi (padrão). Desligado = UDP, um pouco mais rápido em rede boa. */
    val rtpTcp: Boolean = true,
    /** Esta câmera tem tracking (rastreamento por IA)? Sem isso o botão TRACKING não aparece para ela. */
    val trackEnabled: Boolean = true,
    /** Como ligar e desligar o tracking dela (veja [TrackKind]). */
    val trackKind: TrackKind = TrackKind.C,
    /** Só no jeito "Outro": os comandos do manual da câmera, em hexadecimal (ligar / desligar). */
    val trackOnHex: String = "",
    val trackOffHex: String = "",
) {
    /** Nome para mostrar nos botões. */
    val title: String get() = name.ifBlank { host.ifBlank { "Câmera" } }

    /** Os comandos de tracking desta câmera, prontos para o [br.com.tfeventos.ptz.core.Tracking]. */
    val trackSetup: TrackSetup get() = TrackSetup(trackKind, trackOnHex, trackOffHex)

    /** Endereço pronto para o player: com usuário e senha, se a câmera tiver. */
    fun playUrl(): String {
        val u = rtspUrl.trim()
        if (u.isEmpty()) return ""
        if (rtspUser.isBlank()) return u
        val rest = if (u.contains("://")) u.substringAfter("://") else u
        if (rest.substringBefore("/").contains("@")) return u // o endereço já tem usuário: não mexe
        val scheme = if (u.contains("://")) u.substringBefore("://") else "rtsp"
        return "$scheme://${enc(rtspUser.trim())}:${enc(rtspPass)}@$rest"
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/** Uma posição guardada (pan, tilt e zoom crus da câmera). Em "Na câmera" os números não são usados. */
data class Preset(
    val slot: Int,
    val pan: Int,
    val tilt: Int,
    val zoom: Int,
    val savedAt: Long,
)

/** Ajustes do app (valem para todas as câmeras). */
data class AppSettings(
    val tuning: Tuning = Tuning(),
    /** [PRESETS_APP] = posições guardadas no app (padrão, nunca mexe na câmera); [PRESETS_CAMERA] = memória da câmera. */
    val presetMode: Int = PRESETS_APP,
    val haptics: Boolean = true,
    val videoEnabled: Boolean = true,
    /** Preview com o mínimo de atraso (um pouco mais sensível a falhas do Wi-Fi). */
    val lowLatency: Boolean = true,
    /** Usar sempre a rede Wi-Fi / cabo, mesmo sem internet nela. */
    val bindWifi: Boolean = true,
    val immersive: Boolean = false,
) {
    companion object {
        const val PRESETS_APP = 0
        const val PRESETS_CAMERA = 1
        const val PRESET_SLOTS = 12
    }
}
