package br.com.tfeventos.ptz.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Visual de mesa de controle: teclas "físicas" (degradê, fio de luz em cima, contorno escuro), placas para os faders
// e o joystick, e luz azul mostrando a direção do movimento.

// ====================================================================== teclas

/** Cores de uma tecla: degradê de cima para baixo, cor do texto e o fio de luz da borda de cima. */
enum class KeyTone(val top: Color, val bottom: Color, val text: Color, val highlight: Color) {
    /** Tecla de função apagada. */
    DARK(Color(0xFF474A50), Color(0xFF303237), Color(0xFFE6E8EB), Color(0x1FFFFFFF)),

    /** Predefinição. */
    MID(Color(0xFF6B6E74), Color(0xFF53565B), Color(0xFFF1F2F4), Color(0x29FFFFFF)),

    /** Câmera cadastrada. */
    LIGHT(Color(0xFFF3F4F5), Color(0xFFB7BABE), Color(0xFF16181B), Color(0xE6FFFFFF)),

    /** Vaga de câmera livre. */
    EMPTY(Color(0xFF2A2C30), Color(0xFF222428), Color(0xFF70757D), Color(0x0FFFFFFF)),

    /** Acesa em vermelho: câmera selecionada, APAGAR ligado, TRK ALL OFF armado. */
    RED(Color(0xFFFF3B30), Color(0xFFC2160D), Color(0xFF1C0201), Color(0x59FFFFFF)),

    /** Acesa em verde: tracking ligado. */
    GREEN(Color(0xFF47E487), Color(0xFF1E9F55), Color(0xFF03150A), Color(0x59FFFFFF)),

    /** Acesa em âmbar: SALVAR ligado. */
    AMBER(Color(0xFFFFCB45), Color(0xFFDA9700), Color(0xFF1E1300), Color(0x59FFFFFF)),

    /** Acesa em azul: travas do joystick, foco apertado. */
    CYAN(Color(0xFF63E3F2), Color(0xFF1C9EB1), Color(0xFF001B20), Color(0x59FFFFFF)),
}

private val KeyShape = RoundedCornerShape(6.dp)
private val PlateShape = RoundedCornerShape(8.dp)
private val PlateBrush = Brush.verticalGradient(listOf(Color(0xFF2C2E33), Color(0xFF202125)))

/** Uma tecla "física". Apertada, o degradê inverte (parece afundar). */
@Composable
fun Keycap(
    tone: KeyTone,
    modifier: Modifier = Modifier,
    pressed: Boolean = false,
    shape: Shape = KeyShape,
    content: @Composable BoxScope.() -> Unit,
) {
    val brush = if (pressed) {
        Brush.verticalGradient(listOf(tone.bottom, tone.top))
    } else {
        Brush.verticalGradient(listOf(tone.top, tone.bottom))
    }
    Box(
        modifier
            .clip(shape)
            .background(brush)
            .drawBehind {
                if (!pressed) {
                    val inset = 6.dp.toPx()
                    val y = 1.dp.toPx()
                    drawLine(tone.highlight, Offset(inset, y), Offset(size.width - inset, y), strokeWidth = 1.dp.toPx())
                }
            }
            .border(1.dp, TfColors.Edge, shape),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/** Tecla de tocar. [enabled] = false deixa a tecla apagada e sem resposta. */
@Composable
fun TapKey(
    tone: KeyTone,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = KeyShape,
    content: @Composable BoxScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Keycap(
        tone = tone,
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick),
        pressed = pressed,
        shape = shape,
        content = content,
    )
}

/** Texto de tecla: uma linha só, sem o espaçamento alto que o tema usa por padrão. */
@Composable
fun KeyText(text: String, color: Color, size: TextUnit = 11.sp, weight: FontWeight = FontWeight.Bold) {
    Text(
        text = text,
        color = color,
        fontSize = size,
        fontWeight = weight,
        lineHeight = (size.value + 3f).sp,
        letterSpacing = 0.sp,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        textAlign = TextAlign.Center,
    )
}

/** Tecla pequena com texto (AF, MF...). */
@Composable
fun SmallKey(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TapKey(KeyTone.DARK, onClick, modifier) {
        KeyText(label, KeyTone.DARK.text)
    }
}

/** Tecla "segura para valer" (foco PERTO / LONGE): [onDown] quando o dedo encosta, [onUp] quando solta. Acende enquanto apertada. */
@Composable
fun HoldKey(label: String, onDown: () -> Unit, onUp: () -> Unit, modifier: Modifier = Modifier) {
    var pressed by remember { mutableStateOf(false) }
    val down by rememberUpdatedState(onDown)
    val up by rememberUpdatedState(onUp)
    val tone = if (pressed) KeyTone.CYAN else KeyTone.DARK
    Keycap(
        tone = tone,
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                pressed = true
                down()
                try {
                    waitForUpOrCancellation()
                } finally {
                    pressed = false
                    up()
                }
            }
        },
        pressed = pressed,
    ) {
        KeyText(label, tone.text)
    }
}

/** Tecla redonda de liga/desliga (as travas ↔ e ↕ nos cantos do joystick). Acesa em azul quando ligada. */
@Composable
fun RoundKey(label: String, on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tone = if (on) KeyTone.CYAN else KeyTone.DARK
    TapKey(tone, onClick, modifier, shape = CircleShape) {
        KeyText(label, tone.text, 15.sp)
    }
}

// ====================================================================== luzes

@Composable
fun Dot(color: Color, size: Dp = 10.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color))
}

/** Luz num "soquete" escuro: verde = câmera respondendo, vermelha = sem resposta, cinza = ainda não sei. */
@Composable
fun Led(on: Boolean?, modifier: Modifier = Modifier, size: Dp = 10.dp) {
    val color = when (on) {
        true -> TfColors.Ok
        false -> TfColors.Bad
        null -> Color(0xFF5A5E65)
    }
    Box(modifier.size(size).clip(CircleShape).background(Color(0xFF0E0F10)), contentAlignment = Alignment.Center) {
        Box(Modifier.size(size * 0.6f).clip(CircleShape).background(color))
    }
}

@Composable
private fun TrkTag() {
    Box(Modifier.clip(RoundedCornerShape(3.dp)).background(TfColors.Ok).padding(horizontal = 4.dp)) {
        Text(
            "TRK",
            color = Color(0xFF03150A),
            fontSize = 8.sp,
            fontWeight = FontWeight.ExtraBold,
            lineHeight = 11.sp,
            letterSpacing = 0.sp,
            maxLines = 1,
        )
    }
}

// ====================================================================== câmeras

/**
 * Tecla de câmera: clara = cadastrada, vermelha = selecionada, escura com "+" = cadastrar mais uma ([name] = null).
 * Luz no canto = se a câmera responde. TRK = o tracking dela está ligado.
 * Toque seleciona (ou, no "+", cadastra); segurar abre o cadastro da câmera.
 */
@Composable
fun CameraKey(
    name: String?,
    selected: Boolean,
    online: Boolean?,
    tracking: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pressed by remember { mutableStateOf(false) }
    val tap by rememberUpdatedState(onTap)
    val longPress by rememberUpdatedState(onLongPress)
    val tone = when {
        name == null -> KeyTone.EMPTY
        selected -> KeyTone.RED
        else -> KeyTone.LIGHT
    }
    Keycap(
        tone = tone,
        pressed = pressed,
        modifier = modifier.pointerInput(Unit) {
            detectTapGestures(
                onPress = {
                    pressed = true
                    tryAwaitRelease()
                    pressed = false
                },
                onTap = { tap() },
                onLongPress = { longPress() },
            )
        },
    ) {
        if (name == null) {
            Text("+", color = tone.text, fontSize = 22.sp, fontWeight = FontWeight.Medium, lineHeight = 24.sp)
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    name,
                    color = tone.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 18.sp,
                    letterSpacing = 0.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                if (tracking) TrkTag()
            }
            Led(online, Modifier.align(Alignment.TopEnd).padding(4.dp))
        }
    }
}

// ====================================================================== predefinições

/** Tecla de predefinição: com foto quando foi salva no app; em SALVAR fica com contorno âmbar, em APAGAR vermelho. */
@Composable
fun PresetKey(
    number: Int,
    thumb: ImageBitmap?,
    filled: Boolean,
    edit: PresetEdit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val outline = when (edit) {
        PresetEdit.SAVE -> TfColors.Warn
        PresetEdit.DELETE -> if (filled) TfColors.Bad else null
        PresetEdit.NONE -> null
    }
    TapKey(KeyTone.MID, onClick, modifier) {
        if (thumb != null) {
            Image(bitmap = thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().border(1.dp, Color(0x1AFFFFFF), KeyShape))
            Text(
                "$number",
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 13.sp,
                letterSpacing = 0.sp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .background(Color(0xA6000000), RoundedCornerShape(bottomEnd = 5.dp))
                    .padding(horizontal = 4.dp),
            )
        } else {
            Text("$number", color = KeyTone.MID.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, lineHeight = 18.sp, letterSpacing = 0.sp)
            if (filled) {
                // salva na memória da câmera (sem foto): um risquinho azul embaixo do número
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 4.dp)
                        .size(width = 18.dp, height = 3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(TfColors.Accent),
                )
            }
        }
        if (outline != null) Box(Modifier.fillMaxSize().border(2.dp, outline, KeyShape))
    }
}

// ====================================================================== teclas de função

enum class KeyIcon { SAVE, DELETE, HOME, TRACK, GEAR }

/** Tecla de função: ícone (ou um texto curto, como "TRK") em cima e o nome embaixo. [badge] = sinal no canto (ex.: "?"). */
@Composable
fun FuncKey(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: KeyIcon? = null,
    topText: String? = null,
    tone: KeyTone = KeyTone.DARK,
    enabled: Boolean = true,
    badge: String? = null,
) {
    TapKey(tone, onClick, modifier, enabled = enabled) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (icon != null) {
                KeyIconView(icon, tone.text, Modifier.size(20.dp))
            } else if (topText != null) {
                Text(topText, color = tone.text, fontSize = 14.sp, fontWeight = FontWeight.Black, lineHeight = 18.sp, letterSpacing = 0.5.sp, maxLines = 1)
            }
            Spacer(Modifier.height(3.dp))
            Text(
                label,
                color = tone.text,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 12.sp,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                softWrap = false,
            )
        }
        if (badge != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(TfColors.Warn),
                contentAlignment = Alignment.Center,
            ) {
                Text(badge, color = Color.Black, fontSize = 9.sp, fontWeight = FontWeight.Bold, lineHeight = 10.sp)
            }
        }
    }
}

/** Ícones desenhados numa grade de 24 x 24 (traço 2). */
@Composable
fun KeyIconView(icon: KeyIcon, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val u = size.minDimension / 24f
        val w = 2f * u
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(color, Offset(x1 * u, y1 * u), Offset(x2 * u, y2 * u), strokeWidth = w, cap = StrokeCap.Round)
        }
        fun poly(vararg p: Float) {
            var i = 0
            while (i + 3 < p.size) {
                line(p[i], p[i + 1], p[i + 2], p[i + 3])
                i += 2
            }
        }
        fun ring(cx: Float, cy: Float, r: Float) {
            drawCircle(color, r * u, Offset(cx * u, cy * u), style = Stroke(width = w))
        }
        when (icon) {
            KeyIcon.SAVE -> {
                poly(4f, 14f, 4f, 20f, 20f, 20f, 20f, 14f)
                line(12f, 3f, 12f, 14f)
                poly(7.5f, 9.5f, 12f, 14f, 16.5f, 9.5f)
            }
            KeyIcon.DELETE -> {
                line(4f, 7f, 20f, 7f)
                poly(9f, 7f, 9f, 4.5f, 15f, 4.5f, 15f, 7f)
                poly(6.5f, 7f, 7.5f, 20f, 16.5f, 20f, 17.5f, 7f)
                line(10f, 11f, 10f, 16.5f)
                line(14f, 11f, 14f, 16.5f)
            }
            KeyIcon.HOME -> {
                poly(3.5f, 11.5f, 12f, 4f, 20.5f, 11.5f)
                poly(6.5f, 9.5f, 6.5f, 20f, 17.5f, 20f, 17.5f, 9.5f)
                poly(10.3f, 20f, 10.3f, 15f, 13.7f, 15f, 13.7f, 20f)
            }
            KeyIcon.TRACK -> {
                poly(4f, 8f, 4f, 4f, 8f, 4f)
                poly(16f, 4f, 20f, 4f, 20f, 8f)
                poly(20f, 16f, 20f, 20f, 16f, 20f)
                poly(8f, 20f, 4f, 20f, 4f, 16f)
                ring(12f, 10f, 2.6f)
                drawArc(
                    color,
                    180f,
                    180f,
                    false,
                    topLeft = Offset(7.5f * u, 14f * u),
                    size = Size(9f * u, 8f * u),
                    style = Stroke(width = w, cap = StrokeCap.Round),
                )
            }
            KeyIcon.GEAR -> {
                ring(12f, 12f, 6.6f)
                ring(12f, 12f, 2.4f)
                for (k in 0 until 8) {
                    val a = k * PI / 4.0
                    val c = cos(a).toFloat()
                    val s = sin(a).toFloat()
                    drawLine(
                        color,
                        Offset((12f + 6.6f * c) * u, (12f + 6.6f * s) * u),
                        Offset((12f + 9.6f * c) * u, (12f + 9.6f * s) * u),
                        strokeWidth = 2.8f * u,
                        cap = StrokeCap.Butt,
                    )
                }
            }
        }
    }
}

// ====================================================================== placas, faders e joystick

/** Placa escura onde ficam os faders e o joystick. */
@Composable
fun Plate(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier
            .clip(PlateShape)
            .background(PlateBrush)
            .drawBehind {
                val y = 1.dp.toPx()
                drawLine(Color(0x14FFFFFF), Offset(8.dp.toPx(), y), Offset(size.width - 8.dp.toPx(), y), strokeWidth = 1.dp.toPx())
            }
            .border(1.dp, TfColors.Edge, PlateShape),
        content = content,
    )
}

/** Trilho do fader: fenda escura e marquinhas dos dois lados. [centerTick] = marca do meio mais longa (zoom). */
private fun DrawScope.drawFaderTrack(top: Float, bottom: Float, centerTick: Boolean) {
    val cx = size.width / 2f
    drawRoundRect(
        Color(0xFF0B0C0D),
        topLeft = Offset(cx - 4.dp.toPx(), top),
        size = Size(8.dp.toPx(), bottom - top),
        cornerRadius = CornerRadius(4.dp.toPx()),
    )
    drawLine(
        Color(0x0FFFFFFF),
        Offset(cx + 3.5f.dp.toPx(), top + 4.dp.toPx()),
        Offset(cx + 3.5f.dp.toPx(), bottom - 4.dp.toPx()),
        strokeWidth = 2f,
    )
    val n = 13
    val gap = 7.dp.toPx()
    for (i in 0 until n) {
        val y = top + 6.dp.toPx() + (bottom - top - 12.dp.toPx()) * i / (n - 1)
        val mid = centerTick && i == n / 2
        val len = (if (mid) 11 else 6).dp.toPx()
        val col = if (mid) Color(0xFF8A8F97) else Color(0xFF5A5E65)
        drawLine(col, Offset(cx - gap - len, y), Offset(cx - gap, y), strokeWidth = 1.dp.toPx())
        drawLine(col, Offset(cx + gap, y), Offset(cx + gap + len, y), strokeWidth = 1.dp.toPx())
    }
}

/** Manopla do fader, centrada em [cy]. [accentLine] = risco do meio aceso. */
private fun DrawScope.drawFaderHandle(cy: Float, accentLine: Boolean) {
    val cx = size.width / 2f
    val hw = min(size.width - 10.dp.toPx(), 40.dp.toPx())
    val hh = 24.dp.toPx()
    val r = CornerRadius(4.dp.toPx())
    val topLeft = Offset(cx - hw / 2f, cy - hh / 2f)
    drawRoundRect(Color(0x80000000), topLeft = topLeft + Offset(0f, 2.dp.toPx()), size = Size(hw, hh), cornerRadius = r)
    drawRoundRect(
        Brush.verticalGradient(listOf(Color(0xFF8E9299), Color(0xFF4A4D53)), startY = cy - hh / 2f, endY = cy + hh / 2f),
        topLeft = topLeft,
        size = Size(hw, hh),
        cornerRadius = r,
    )
    drawRoundRect(Color(0xFF101113), topLeft = topLeft, size = Size(hw, hh), cornerRadius = r, style = Stroke(width = 1.dp.toPx()))
    for (d in listOf(-4, 0, 4)) {
        val y = cy + d.dp.toPx()
        val c = if (d == 0 && accentLine) TfColors.Accent else Color(0xFF2A2C30)
        drawLine(c, Offset(cx - hw / 2f + 6.dp.toPx(), y), Offset(cx + hw / 2f - 6.dp.toPx(), y), strokeWidth = 1.dp.toPx())
    }
}

/** Barra de luz dentro do trilho, de [y1] a [y2]. */
private fun DrawScope.drawTrackLight(y1: Float, y2: Float) {
    val cx = size.width / 2f
    val a = min(y1, y2)
    val b = max(y1, y2)
    if (b - a < 1f) return
    drawRoundRect(
        TfColors.Accent.copy(alpha = 0.25f),
        topLeft = Offset(cx - 5.dp.toPx(), a),
        size = Size(10.dp.toPx(), b - a),
        cornerRadius = CornerRadius(5.dp.toPx()),
    )
    drawRoundRect(TfColors.Accent, topLeft = Offset(cx - 2.dp.toPx(), a), size = Size(4.dp.toPx(), b - a), cornerRadius = CornerRadius(2.dp.toPx()))
}

/** Fader de velocidade do joystick (10 a 100 %, de 5 em 5): arrasta ou toca na altura desejada. */
@Composable
fun SpeedFader(value: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    val change by rememberUpdatedState(onChange)
    var drag by remember { mutableStateOf<Int?>(null) }
    val shown = (drag ?: value).coerceIn(10, 100)
    Plate(
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                val y0 = SPEED_TOP.toPx() + 6.dp.toPx()
                val y1 = size.height - SPEED_BOTTOM.toPx() - 6.dp.toPx()
                fun at(y: Float): Int {
                    val f = if (y1 > y0) ((y1 - y) / (y1 - y0)).coerceIn(0f, 1f) else 0f
                    return ((10f + f * 90f) / 5f).roundToInt() * 5
                }
                var last = at(down.position.y)
                drag = last
                change(last)
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val c = event.changes.firstOrNull { it.id == down.id } ?: break
                        c.consume()
                        if (!c.pressed) break
                        val v = at(c.position.y)
                        if (v != last) {
                            last = v
                            drag = v
                            change(v)
                        }
                    }
                } finally {
                    drag = null
                }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val top = SPEED_TOP.toPx()
            val bottom = size.height - SPEED_BOTTOM.toPx()
            drawFaderTrack(top, bottom, centerTick = false)
            val y0 = top + 6.dp.toPx()
            val y1 = bottom - 6.dp.toPx()
            val hy = y1 - (y1 - y0) * (shown - 10) / 90f
            drawTrackLight(hy, y1)
            drawFaderHandle(hy, accentLine = true)
        }
        Text(
            "VEL",
            color = TfColors.TextDim,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 12.sp,
            letterSpacing = 0.sp,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 7.dp),
        )
        Text(
            "$shown%",
            color = TfColors.Accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
            lineHeight = 15.sp,
            letterSpacing = 0.sp,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 19.dp),
        )
    }
}

private val SPEED_TOP = 40.dp
private val SPEED_BOTTOM = 14.dp
private val ZOOM_MARGIN = 30.dp

/**
 * Fader de zoom com mola: empurra para cima = aproxima (T), para baixo = afasta (W); quanto mais longe do meio, mais
 * rápido. Solta e volta ao meio (para). Acende na direção do zoom. [onZoom] recebe de -1 a 1.
 */
@Composable
fun ZoomRocker(onZoom: (Float) -> Unit, onRelease: () -> Unit, modifier: Modifier = Modifier) {
    var level by remember { mutableFloatStateOf(0f) }
    var pressed by remember { mutableStateOf(false) }
    val zoom by rememberUpdatedState(onZoom)
    val release by rememberUpdatedState(onRelease)
    Plate(
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                pressed = true
                val cy = size.height / 2f
                val travel = max(1f, cy - ZOOM_MARGIN.toPx() - 6.dp.toPx())
                var p = down.position
                try {
                    while (true) {
                        val v = (-(p.y - cy) / travel).coerceIn(-1f, 1f)
                        level = v
                        zoom(v)
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) break
                        p = change.position
                    }
                } finally {
                    pressed = false
                    level = 0f
                    release()
                }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val top = ZOOM_MARGIN.toPx()
            val bottom = size.height - ZOOM_MARGIN.toPx()
            drawFaderTrack(top, bottom, centerTick = true)
            val mid = (top + bottom) / 2f
            val travel = max(1f, (bottom - top) / 2f - 6.dp.toPx())
            val hy = mid - level * travel
            drawTrackLight(mid, hy)
            drawFaderHandle(hy, accentLine = pressed)
        }
        val up = level > 0.02f
        val dn = level < -0.02f
        Text(
            "T",
            color = if (up) TfColors.Accent else TfColors.TextDim,
            fontSize = 14.sp,
            fontWeight = FontWeight.ExtraBold,
            lineHeight = 17.sp,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
        )
        Text(
            "W",
            color = if (dn) TfColors.Accent else TfColors.TextDim,
            fontSize = 14.sp,
            fontWeight = FontWeight.ExtraBold,
            lineHeight = 17.sp,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp),
        )
    }
}

/**
 * O joystick: o dedo "empurra" o manche; quanto mais longe do centro, mais rápido (o motor aplica a curva e a rampa
 * suave). O anel acende em azul na direção do movimento, mais forte quanto mais longe. Ao soltar, volta ao centro e a
 * câmera para. [onMove] recebe x (direita +) e y (cima +), de -1 a 1.
 */
@Composable
fun Joystick(
    lockH: Boolean,
    lockV: Boolean,
    onMove: (Float, Float) -> Unit,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var knob by remember { mutableStateOf(Offset.Zero) }
    var pressed by remember { mutableStateOf(false) }
    val move by rememberUpdatedState(onMove)
    val release by rememberUpdatedState(onRelease)

    Box(
        modifier
            .aspectRatio(1f)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    pressed = true
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val travel = min(cx, cy) * 0.66f
                    var p = down.position
                    try {
                        while (true) {
                            var vx = (p.x - cx) / travel
                            var vy = (p.y - cy) / travel
                            val len = sqrt(vx * vx + vy * vy)
                            if (len > 1f) {
                                vx /= len
                                vy /= len
                            }
                            knob = Offset(vx, vy)
                            move(vx, -vy)
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) break
                            p = change.position
                        }
                    } finally {
                        pressed = false
                        knob = Offset.Zero
                        release()
                    }
                }
            },
    ) {
        // o que a câmera recebe (com as travas aplicadas)
        val shown = Offset(if (lockV) 0f else knob.x, if (lockH) 0f else knob.y)
        Canvas(Modifier.fillMaxSize()) {
            val c = center
            val r = size.minDimension / 2f

            // aro e canal da luz
            drawCircle(
                Brush.verticalGradient(listOf(Color(0xFF4A4D53), Color(0xFF1C1D21)), startY = c.y - r, endY = c.y + r),
                radius = r,
                center = c,
            )
            drawCircle(TfColors.Edge, radius = r - 0.5f, center = c, style = Stroke(width = 1f))
            drawCircle(Color(0xFF121315), radius = r * 0.86f, center = c, style = Stroke(width = r * 0.12f))
            for (k in 0 until 24) {
                val a = (k * 15.0 + 7.5) * PI / 180.0
                val cs = cos(a).toFloat()
                val sn = sin(a).toFloat()
                drawLine(
                    Color(0xFF2A2C30),
                    Offset(c.x + r * 0.80f * cs, c.y + r * 0.80f * sn),
                    Offset(c.x + r * 0.92f * cs, c.y + r * 0.92f * sn),
                    strokeWidth = r * 0.012f,
                )
            }

            // a luz na direção do movimento
            val m = min(1f, sqrt(shown.x * shown.x + shown.y * shown.y))
            if (m > 0.05f) {
                val deg = atan2(shown.y, shown.x) * 180f / PI.toFloat()
                // arco curto e fino, todo dentro do canal escuro (versão 1.3: 48° e brilho de 0,14 do raio)
                val sweep = 32f
                val rr = r * 0.86f
                val k = 0.35f + 0.65f * m
                val arcTopLeft = Offset(c.x - rr, c.y - rr)
                val arcSize = Size(rr * 2f, rr * 2f)
                for ((wid, al) in listOf(0.095f to 0.12f, 0.072f to 0.22f, 0.05f to 0.45f)) {
                    drawArc(
                        TfColors.Accent.copy(alpha = al * k),
                        deg - sweep / 2f,
                        sweep,
                        false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        style = Stroke(width = r * wid, cap = StrokeCap.Round),
                    )
                }
                drawArc(
                    TfColors.AccentLight.copy(alpha = 0.95f * k),
                    deg - sweep / 2f,
                    sweep,
                    false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = r * 0.03f, cap = StrokeCap.Round),
                )
            }

            // setinhas nos quatro lados
            for (deg in listOf(-90.0, 0.0, 90.0, 180.0)) {
                val t = deg * PI / 180.0
                val d4 = 4.0 * PI / 180.0
                val tri = Path().apply {
                    moveTo(c.x + r * 0.965f * cos(t).toFloat(), c.y + r * 0.965f * sin(t).toFloat())
                    lineTo(c.x + r * 0.935f * cos(t - d4).toFloat(), c.y + r * 0.935f * sin(t - d4).toFloat())
                    lineTo(c.x + r * 0.935f * cos(t + d4).toFloat(), c.y + r * 0.935f * sin(t + d4).toFloat())
                    close()
                }
                drawPath(tri, Color(0xFF6A6E75))
            }

            // prato
            drawCircle(
                Brush.radialGradient(listOf(Color(0xFF2F3237), Color(0xFF1B1C1F)), center = c, radius = r * 0.78f),
                radius = r * 0.78f,
                center = c,
            )
            drawCircle(Color(0x99000000), radius = r * 0.78f, center = c, style = Stroke(width = r * 0.025f))

            // manche
            val kc = Offset(c.x + shown.x * r * 0.38f, c.y + shown.y * r * 0.38f)
            val shadowCenter = kc + Offset(0f, r * 0.04f)
            drawCircle(
                Brush.radialGradient(
                    0.75f to Color(0x8C000000),
                    1f to Color(0x00000000),
                    center = shadowCenter,
                    radius = r * 0.42f,
                ),
                radius = r * 0.42f,
                center = shadowCenter,
            )
            drawCircle(
                Brush.radialGradient(
                    0f to Color(0xFF7A7E85),
                    0.6f to Color(0xFF3E4147),
                    1f to Color(0xFF26282C),
                    center = kc + Offset(-r * 0.102f, -r * 0.136f),
                    radius = r * 0.51f,
                ),
                radius = r * 0.34f,
                center = kc,
            )
            drawCircle(Color(0xFF0D0E10), radius = r * 0.34f, center = kc, style = Stroke(width = r * 0.015f))
            drawCircle(
                Brush.radialGradient(listOf(Color(0xFF2C2F34), Color(0xFF4D5157)), center = kc, radius = r * 0.22f),
                radius = r * 0.22f,
                center = kc,
            )
            drawCircle(Color(0x14FFFFFF), radius = r * 0.22f, center = kc, style = Stroke(width = 1.dp.toPx()))
            if (m > 0.05f || pressed) {
                drawCircle(TfColors.Accent.copy(alpha = 0.8f), radius = r * 0.34f, center = kc, style = Stroke(width = r * 0.018f))
            }
        }
    }
}
