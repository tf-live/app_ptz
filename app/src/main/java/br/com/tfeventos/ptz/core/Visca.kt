package br.com.tfeventos.ptz.core

import kotlin.math.abs

/**
 * Comandos e respostas do protocolo VISCA (o "idioma" das câmeras PTZ: Sony, PTZOptics, Runpu e quase todas as outras).
 *
 * Tudo aqui é Kotlin puro: roda igual no celular e no computador (por isso dá para testar sem o Android).
 * A câmera tem endereço 1: os comandos começam com 0x81 e as respostas com 0x90.
 */
object Visca {
    /** Velocidade máxima de pan (esquerda/direita) no VISCA: 0x18 = 24. */
    const val PAN_MAX = 0x18

    /** Velocidade máxima de tilt (cima/baixo) no VISCA: 0x14 = 20. */
    const val TILT_MAX = 0x14

    /** Níveis de zoom do app (1..8). No VISCA o zoom variável vai de 0 a 7, então nível = VISCA + 1. */
    const val ZOOM_LEVELS = 8

    private fun b(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }

    private fun u(x: Byte): Int = x.toInt() and 0xFF

    // ------------------------------------------------------------------ movimento

    /**
     * Mover pan/tilt com velocidade variável (o "joystick" de verdade).
     * [dirPan]: -1 esquerda, 0 parado, +1 direita. [dirTilt]: +1 cima, -1 baixo, 0 parado.
     */
    fun panTilt(panSpeed: Int, tiltSpeed: Int, dirPan: Int, dirTilt: Int): ByteArray {
        val vv = panSpeed.coerceIn(1, PAN_MAX)
        val ww = tiltSpeed.coerceIn(1, TILT_MAX)
        val p = if (dirPan < 0) 0x01 else if (dirPan > 0) 0x02 else 0x03
        val q = if (dirTilt > 0) 0x01 else if (dirTilt < 0) 0x02 else 0x03
        return b(0x81, 0x01, 0x06, 0x01, vv, ww, p, q, 0xFF)
    }

    fun panTiltStop(): ByteArray = b(0x81, 0x01, 0x06, 0x01, 0x01, 0x01, 0x03, 0x03, 0xFF)

    /**
     * Zoom com velocidade variável. [level]: 0 = parar; 1..8 = aproximar (tele); -1..-8 = afastar (wide).
     */
    fun zoom(level: Int): ByteArray {
        if (level == 0) return b(0x81, 0x01, 0x04, 0x07, 0x00, 0xFF)
        val p = (abs(level) - 1).coerceIn(0, 7)
        val code = if (level > 0) 0x20 else 0x30
        return b(0x81, 0x01, 0x04, 0x07, code or p, 0xFF)
    }

    fun home(): ByteArray = b(0x81, 0x01, 0x06, 0x04, 0xFF)

    // ------------------------------------------------------------------ posição absoluta (presets "do app")

    /** Ir para uma posição de pan/tilt (valores crus da câmera, com sinal) na velocidade pedida. */
    fun absolutePanTilt(panSpeed: Int, tiltSpeed: Int, pan: Int, tilt: Int): ByteArray {
        val p = nibbles(pan)
        val t = nibbles(tilt)
        return b(
            0x81, 0x01, 0x06, 0x02,
            panSpeed.coerceIn(1, PAN_MAX), tiltSpeed.coerceIn(1, TILT_MAX),
            p[0], p[1], p[2], p[3], t[0], t[1], t[2], t[3], 0xFF,
        )
    }

    /** Ir direto para uma posição de zoom (valor cru da câmera, 0..0x4000 nas câmeras comuns). */
    fun zoomDirect(pos: Int): ByteArray {
        val z = nibbles(pos)
        return b(0x81, 0x01, 0x04, 0x47, z[0], z[1], z[2], z[3], 0xFF)
    }

    // ------------------------------------------------------------------ presets "da câmera" (memória interna)

    fun presetRecall(n: Int): ByteArray = b(0x81, 0x01, 0x04, 0x3F, 0x02, n.coerceIn(0, 254), 0xFF)

    fun presetSet(n: Int): ByteArray = b(0x81, 0x01, 0x04, 0x3F, 0x01, n.coerceIn(0, 254), 0xFF)

    // ------------------------------------------------------------------ foco

    fun focusAuto(): ByteArray = b(0x81, 0x01, 0x04, 0x38, 0x02, 0xFF)

    fun focusManual(): ByteArray = b(0x81, 0x01, 0x04, 0x38, 0x03, 0xFF)

    fun focusOnePush(): ByteArray = b(0x81, 0x01, 0x04, 0x18, 0x01, 0xFF)

    fun focusFar(): ByteArray = b(0x81, 0x01, 0x04, 0x08, 0x02, 0xFF)

    fun focusNear(): ByteArray = b(0x81, 0x01, 0x04, 0x08, 0x03, 0xFF)

    fun focusStop(): ByteArray = b(0x81, 0x01, 0x04, 0x08, 0x00, 0xFF)

    // ------------------------------------------------------------------ perguntas (inquiries)

    /** "Você está ligada?" Quase toda câmera responde (90 50 02 FF). Serve de "ping". */
    fun inqPower(): ByteArray = b(0x81, 0x09, 0x04, 0x00, 0xFF)

    fun inqPanTilt(): ByteArray = b(0x81, 0x09, 0x06, 0x12, 0xFF)

    fun inqZoom(): ByteArray = b(0x81, 0x09, 0x04, 0x47, 0xFF)

    // ------------------------------------------------------------------ respostas

    /** Resposta da pergunta de posição: devolve [pan, tilt] (com sinal) ou null se não for uma resposta válida. */
    fun parsePanTilt(r: ByteArray?): IntArray? {
        if (r == null || !isDataReply(r, 11)) return null
        val pan = join(r, 2).toShort().toInt()
        val tilt = join(r, 6).toShort().toInt()
        return intArrayOf(pan, tilt)
    }

    /** Resposta da pergunta de zoom: devolve a posição ou null. */
    fun parseZoom(r: ByteArray?): Int? {
        if (r == null || !isDataReply(r, 7)) return null
        return join(r, 2)
    }

    /** Texto bonito de um pacote, para o diagnóstico: "81 01 06 01 ...". */
    fun hex(p: ByteArray): String = p.joinToString(" ") { "%02X".format(u(it)) }

    // ------------------------------------------------------------------ detalhes

    private fun isDataReply(r: ByteArray, size: Int): Boolean =
        r.size == size && u(r[0]) == 0x90 && u(r[1]) == 0x50 && u(r[r.size - 1]) == 0xFF

    /** Quatro "nibbles" (0..15) de um valor de 16 bits (com sinal ou sem): é assim que o VISCA manda posições. */
    private fun nibbles(v: Int): IntArray {
        val x = v and 0xFFFF
        return intArrayOf((x shr 12) and 0xF, (x shr 8) and 0xF, (x shr 4) and 0xF, x and 0xF)
    }

    private fun join(r: ByteArray, off: Int): Int =
        ((u(r[off]) and 0xF) shl 12) or ((u(r[off + 1]) and 0xF) shl 8) or ((u(r[off + 2]) and 0xF) shl 4) or (u(r[off + 3]) and 0xF)
}
