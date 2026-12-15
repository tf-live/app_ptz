package br.com.tfeventos.ptz.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Cores do app: grafite neutro, como uma mesa de controle. As teclas têm as cores delas em [KeyTone]. */
object TfColors {
    val Bg = Color(0xFF0E0F11)
    val Panel = Color(0xFF1C1D21)
    val Button = Color(0xFF33363B)
    val Border = Color(0xFF45484E)
    val Text = Color(0xFFE6E8EB)
    val TextDim = Color(0xFF9EA3AB)

    /** Luz do joystick, do zoom e do fader de velocidade. */
    val Accent = Color(0xFF29C5DB)
    val AccentLight = Color(0xFFBFF6FF)
    val AccentDark = Color(0xFF0F4C55)

    val Ok = Color(0xFF2BD46F)
    val Warn = Color(0xFFFFB300)
    val Bad = Color(0xFFFF3B30)

    /** Contorno escuro das teclas e das placas. */
    val Edge = Color(0xFF0A0A0B)
}

@Composable
fun TfTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = TfColors.Accent,
            onPrimary = Color.Black,
            background = TfColors.Bg,
            onBackground = TfColors.Text,
            surface = TfColors.Panel,
            onSurface = TfColors.Text,
        ),
        content = content,
    )
}
