package br.com.tfeventos.ptz.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Ajustes do "toque" do controle. Tudo em valores simples para salvar e mostrar nos Ajustes. */
data class Tuning(
    /** Limite da velocidade de pan, em % do máximo da câmera (10..100). */
    val panPct: Int = 100,
    /** Limite da velocidade de tilt (10..100). */
    val tiltPct: Int = 100,
    /** Limite da velocidade do zoom (10..100). */
    val zoomPct: Int = 100,
    /** Curva do joystick: 1 = linear; maior = bem devagar no começo e rápido só no fim do curso (1..3). */
    val expo: Float = 2.2f,
    /** Folga no centro do joystick (0..0.3): abaixo disso a câmera fica parada. */
    val deadzone: Float = 0.06f,
    /** Suavidade das partidas e paradas (0 = seco, 1 = bem macio). Padrão: 0,8 ("Macio"). */
    val smooth: Float = 0.8f,
    val invertPan: Boolean = false,
    val invertTilt: Boolean = false,
    /** Trava no eixo horizontal: ignora o movimento vertical do joystick. */
    val lockH: Boolean = false,
    /** Trava no eixo vertical: ignora o movimento horizontal. */
    val lockV: Boolean = false,
    /** Quando o dedo está quase reto num eixo, anula o outro (panorâmica sem "escorregar"). */
    val axisSnap: Boolean = true,
    /** Velocidade (1..24) com que a câmera vai até uma predefinição do app. */
    val presetSpeed: Int = 8,
)

/** Um comando que o motor mandou enviar. [important] = nunca descartar (parar, por exemplo). */
class PtzOut(val bytes: ByteArray, val important: Boolean)

/**
 * O "motor" do joystick: transforma o dedo (um número de -1 a 1 em cada eixo) em comandos VISCA de velocidade variável.
 *
 *  1. folga no centro + curva (expo): o começo do curso é bem lento e preciso;
 *  2. rampa de aceleração e de frenagem: a câmera nunca "arranca" nem "trava" de uma vez; perto de parado a rampa é
 *     ainda mais lenta, então o começo e o fim de cada movimento saem macios (sem tranco);
 *  3. só manda comando quando a velocidade muda (e repete a cada 400 ms para a câmera não "esquecer");
 *  4. ao parar, manda o comando de parada mais duas vezes (se um pacote UDP se perder, a câmera não sai andando).
 *
 * Não tem relógio nem thread própria: quem usa chama [tick] a cada [TICK_MS] ms e envia o que ele devolver.
 * Por isso dá para testar em segundos sem câmera.
 */
class PtzEngine(tuning: Tuning = Tuning()) {

    private var tuning = tuning

    private var sx = 0f
    private var sy = 0f
    private var sz = 0f

    private var curPan = 0f
    private var curTilt = 0f
    private var curZoom = 0f

    // último estado ENVIADO à câmera
    private var sPanDir = 0
    private var sPanSpd = 0
    private var sTiltDir = 0
    private var sTiltSpd = 0
    private var sZoom = 0

    private var lastPtAt = 0L
    private var lastZAt = 0L
    private var ptStops = 0
    private var ptStopAt = 0L
    private var zStops = 0
    private var zStopAt = 0L

    @Synchronized
    fun setTuning(t: Tuning) {
        tuning = t
    }

    /** Posição do joystick: x para a direita é positivo, y para cima é positivo (-1..1). */
    @Synchronized
    fun stick(x: Float, y: Float) {
        sx = x.coerceIn(-1f, 1f)
        sy = y.coerceIn(-1f, 1f)
    }

    /** Zoom: -1..1 (positivo = aproximar). */
    @Synchronized
    fun zoom(z: Float) {
        sz = z.coerceIn(-1f, 1f)
    }

    /** Dedo saiu do joystick: a rampa de parada acontece nos próximos ticks. */
    @Synchronized
    fun releaseStick() {
        sx = 0f
        sy = 0f
    }

    @Synchronized
    fun releaseZoom() {
        sz = 0f
    }

    /** Tem alguma coisa em movimento (ou parada por terminar de avisar)? */
    @Synchronized
    fun isActive(): Boolean =
        sx != 0f || sy != 0f || sz != 0f || curPan != 0f || curTilt != 0f || curZoom != 0f ||
            sPanDir != 0 || sTiltDir != 0 || sZoom != 0 || ptStops > 0 || zStops > 0

    /**
     * Para tudo AGORA, sem rampa, mas só se alguma coisa estiver em movimento por causa deste controle.
     * (Se estiver tudo parado não manda nada: assim não interrompe uma predefinição que a câmera ainda está cumprindo.)
     */
    @Synchronized
    fun stopIfActive(): List<PtzOut> {
        val moving = sPanDir != 0 || sTiltDir != 0 || sZoom != 0 || curPan != 0f || curTilt != 0f || curZoom != 0f ||
            sx != 0f || sy != 0f || sz != 0f
        sx = 0f
        sy = 0f
        sz = 0f
        curPan = 0f
        curTilt = 0f
        curZoom = 0f
        sPanDir = 0
        sPanSpd = 0
        sTiltDir = 0
        sTiltSpd = 0
        sZoom = 0
        ptStops = 0
        zStops = 0
        if (!moving) return emptyList()
        return listOf(
            PtzOut(Visca.panTiltStop(), true),
            PtzOut(Visca.zoom(0), true),
            PtzOut(Visca.panTiltStop(), true),
            PtzOut(Visca.zoom(0), true),
        )
    }

    /** Um passo do motor. [now] em milissegundos (qualquer relógio que só avance). */
    @Synchronized
    fun tick(now: Long): List<PtzOut> {
        val t = tuning
        val out = ArrayList<PtzOut>(2)

        var x = sx
        var y = sy
        if (t.lockH) y = 0f
        if (t.lockV) x = 0f
        if (t.axisSnap && !t.lockH && !t.lockV) {
            val ax = abs(x)
            val ay = abs(y)
            if (ay < SNAP * ax) y = 0f else if (ax < SNAP * ay) x = 0f
        }
        if (t.invertPan) x = -x
        if (t.invertTilt) y = -y

        val panT = target(x, Visca.PAN_MAX * t.panPct / 100f, t.expo, t.deadzone)
        val tiltT = target(y, Visca.TILT_MAX * t.tiltPct / 100f, t.expo, t.deadzone)
        val zoomT = target(sz, Visca.ZOOM_LEVELS * t.zoomPct / 100f, max(1f, t.expo - 0.6f), t.deadzone)

        curPan = ramp(curPan, panT, t.smooth, 1f)
        curTilt = ramp(curTilt, tiltT, t.smooth, 1f)
        curZoom = ramp(curZoom, zoomT, t.smooth, 0.35f)

        // ---- pan / tilt
        val panSpd = min(Visca.PAN_MAX, abs(curPan).roundToInt())
        val panDir = if (panSpd == 0) 0 else if (curPan > 0f) 1 else -1
        val tiltSpd = min(Visca.TILT_MAX, abs(curTilt).roundToInt())
        val tiltDir = if (tiltSpd == 0) 0 else if (curTilt > 0f) 1 else -1
        val moving = panDir != 0 || tiltDir != 0
        val changed = panDir != sPanDir || panSpd != sPanSpd || tiltDir != sTiltDir || tiltSpd != sTiltSpd
        if (changed) {
            if (moving) {
                out.add(PtzOut(Visca.panTilt(panSpd, tiltSpd, panDir, tiltDir), false))
                ptStops = 0
            } else {
                out.add(PtzOut(Visca.panTiltStop(), true))
                ptStops = STOP_REPEATS
                ptStopAt = now + STOP_REPEAT_MS
            }
            sPanDir = panDir
            sPanSpd = panSpd
            sTiltDir = tiltDir
            sTiltSpd = tiltSpd
            lastPtAt = now
        } else if (moving) {
            if (now - lastPtAt >= REFRESH_MS) {
                out.add(PtzOut(Visca.panTilt(panSpd, tiltSpd, panDir, tiltDir), false))
                lastPtAt = now
            }
        } else if (ptStops > 0 && now >= ptStopAt) {
            out.add(PtzOut(Visca.panTiltStop(), true))
            ptStops--
            ptStopAt = now + STOP_REPEAT_MS
        }

        // ---- zoom
        val zLvl = min(Visca.ZOOM_LEVELS, abs(curZoom).roundToInt())
        val zCode = if (zLvl == 0) 0 else if (curZoom > 0f) zLvl else -zLvl
        if (zCode != sZoom) {
            out.add(PtzOut(Visca.zoom(zCode), zCode == 0))
            if (zCode == 0) {
                zStops = STOP_REPEATS
                zStopAt = now + STOP_REPEAT_MS
            } else {
                zStops = 0
            }
            sZoom = zCode
            lastZAt = now
        } else if (zCode != 0) {
            if (now - lastZAt >= REFRESH_MS) {
                out.add(PtzOut(Visca.zoom(zCode), false))
                lastZAt = now
            }
        } else if (zStops > 0 && now >= zStopAt) {
            out.add(PtzOut(Visca.zoom(0), true))
            zStops--
            zStopAt = now + STOP_REPEAT_MS
        }
        return out
    }

    // ------------------------------------------------------------------ contas

    private fun target(v: Float, maxLevels: Float, expo: Float, dz: Float): Float {
        val a = abs(v)
        if (a <= dz) return 0f
        val n = ((a - dz) / (1f - dz)).coerceIn(0f, 1f)
        val lvl = max(1f, n.toDouble().pow(expo.toDouble()).toFloat() * max(1f, maxLevels))
        return if (v < 0f) -lvl else lvl
    }

    private fun ramp(cur: Float, target: Float, smooth: Float, scale: Float): Float {
        val s = smooth.coerceIn(0f, 1f)
        // Perto de parado a velocidade muda mais devagar: a partida "desliza" (1, 2, 3, 5...) e a chegada no zero
        // também, como uma câmera de cabeça fluida. Em velocidade alta a rampa volta ao normal.
        val ease = 0.35f + 0.65f * min(1f, abs(cur) / (EASE_LEVELS * scale))
        val up = (8.0f + (0.9f - 8.0f) * s) * scale * ease
        val down = (12.0f + (1.8f - 12.0f) * s) * scale * ease
        if (target == 0f) return toward(cur, 0f, down)
        if (cur != 0f && (cur > 0f) != (target > 0f)) return toward(cur, 0f, down) // inverteu: freia primeiro
        return if (abs(target) > abs(cur)) toward(cur, target, up) else toward(cur, target, down)
    }

    private fun toward(cur: Float, goal: Float, step: Float): Float {
        val d = goal - cur
        return if (abs(d) <= step) goal else cur + (if (d > 0f) step else -step)
    }

    companion object {
        /** Passo do relógio do motor (20 vezes por segundo). */
        const val TICK_MS = 50L

        /** De quanto em quanto tempo repetir o comando de movimento enquanto a velocidade não muda. */
        const val REFRESH_MS = 400L

        const val STOP_REPEAT_MS = 120L
        const val STOP_REPEATS = 2

        /** Se um eixo for menos que 18% do outro (cerca de 10 graus), o eixo pequeno é zerado. */
        private const val SNAP = 0.18f

        /** Abaixo desta velocidade (em níveis de pan) a rampa fica mais lenta, para não dar tranco. */
        private const val EASE_LEVELS = 6f
    }
}
