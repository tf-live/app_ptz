package br.com.tfeventos.ptz.ui

import android.view.HapticFeedbackConstants
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.tfeventos.ptz.data.AppSettings

/**
 * A tela do app, no estilo mesa de controle: teclas das câmeras, vídeo da câmera selecionada, predefinições, teclas de
 * função, faders (velocidade e zoom), joystick e foco. Ajustes e editor ficam por cima.
 */
@Composable
fun MainScreen(vm: MainViewModel, onImmersive: (Boolean) -> Unit) {
    val screen by vm.screen.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val confirm by vm.confirmSlot.collectAsStateWithLifecycle()

    LaunchedEffect(settings.immersive) { onImmersive(settings.immersive) }
    BackHandler(enabled = screen != Screen.MAIN) { vm.closeScreen() }

    Box(Modifier.fillMaxSize().background(TfColors.Bg)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth > maxHeight) LandscapeLayout(vm) else PortraitLayout(vm)
        }

        if (screen == Screen.SETTINGS) SettingsScreen(vm)
        if (screen == Screen.EDIT) CameraEditorScreen(vm)

        if (message.isNotEmpty()) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 16.dp, end = 16.dp, bottom = 28.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xF01C1D21))
                    .border(1.dp, TfColors.Border, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(message, color = TfColors.Text, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
            }
        }

        if (confirm >= 0) {
            AlertDialog(
                onDismissRequest = { vm.cancelConfirm() },
                confirmButton = {
                    TextButton(onClick = { vm.confirmSave() }) { Text("GRAVAR NA CÂMERA", color = TfColors.Warn) }
                },
                dismissButton = {
                    TextButton(onClick = { vm.cancelConfirm() }) { Text("Cancelar") }
                },
                title = { Text("Gravar na memória da câmera?") },
                text = {
                    Text(
                        "A predefinição ${confirm + 1} da câmera será trocada pela posição atual. " +
                            "Isso muda a memória da própria câmera (vale também para outros controles que usem essa predefinição).",
                    )
                },
                containerColor = TfColors.Panel,
            )
        }
    }
}

private val CAMERA_ROW_PORTRAIT = 46.dp

/** Altura máxima das teclas de câmera com o aparelho deitado (num tablet, a sobra de altura deixaria as teclas enormes). */
private val CAMERA_ROW_LANDSCAPE_MAX = 64.dp
private const val CAMERA_COLUMNS = 4
private val PRESET_ROW_PORTRAIT = 38.dp
private val FUNCTION_ROW_PORTRAIT = 52.dp

/** Altura mínima que o joystick e os faders precisam para continuarem confortáveis. */
private val DECK_MIN = 250.dp

@Composable
private fun PortraitLayout(vm: MainViewModel) {
    val cams by vm.cameras.collectAsStateWithLifecycle()
    BoxWithConstraints(Modifier.fillMaxSize().padding(4.dp)) {
        // só as fileiras de câmera em uso: com poucas câmeras sobra mais espaço para o vídeo e o joystick
        val gridH = cameraGridHeight(cameraRows(cams.size), CAMERA_ROW_PORTRAIT)
        // o vídeo ocupa a largura toda (16:9); em telas baixas ele encolhe para o joystick não ficar pequeno demais
        val fixed = gridH + PRESET_ROW_PORTRAIT * 2 + 4.dp + FUNCTION_ROW_PORTRAIT + 16.dp
        val previewH = minOf(maxWidth * (9f / 16f), maxOf(120.dp, maxHeight - fixed - DECK_MIN))
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CameraGrid(vm, CAMERA_ROW_PORTRAIT, Modifier.fillMaxWidth())
            PreviewBox(vm, Modifier.fillMaxWidth().height(previewH))
            PresetGrid(vm, PRESET_ROW_PORTRAIT, Modifier.fillMaxWidth())
            FunctionRow(vm, Modifier.fillMaxWidth().height(FUNCTION_ROW_PORTRAIT))
            ControlDeck(vm, Modifier.fillMaxWidth().weight(1f), portrait = true)
        }
    }
}

@Composable
private fun LandscapeLayout(vm: MainViewModel) {
    Row(Modifier.fillMaxSize().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        // esquerda: câmeras em cima e o vídeo logo abaixo, juntos e centralizados na altura
        BoxWithConstraints(Modifier.weight(0.513f).fillMaxHeight()) {
            val previewH = maxOf(0.dp, minOf(maxWidth * (9f / 16f), maxHeight - 88.dp))
            // teclas do tamanho que teriam com 2 fileiras: não mudam de tamanho quando a 2ª fileira aparece ou some
            val rowH = minOf(CAMERA_ROW_LANDSCAPE_MAX, (maxHeight - previewH - 8.dp) / 2)
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                CameraGrid(vm, rowH, Modifier.fillMaxWidth())
                PreviewBox(vm, Modifier.fillMaxWidth().height(previewH))
            }
        }
        // direita: predefinições, teclas de função e a mesa (faders, joystick e foco)
        Column(Modifier.weight(0.487f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PresetGrid(vm, 34.dp, Modifier.fillMaxWidth())
            FunctionRow(vm, Modifier.fillMaxWidth().height(46.dp))
            ControlDeck(vm, Modifier.fillMaxWidth().weight(1f), portrait = false)
        }
    }
}

private fun haptic(vm: MainViewModel, view: android.view.View) {
    if (vm.settings.value.haptics) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
}

// ====================================================================== câmeras (as cadastradas e uma tecla "+")

/** Teclas de câmera na tela: uma por câmera cadastrada e uma tecla "+" para cadastrar outra (some ao chegar no limite). */
private fun cameraKeyCount(cameras: Int) = cameras + if (cameras < MainViewModel.MAX_CAMERAS) 1 else 0

/** Fileiras de 4 teclas necessárias: 1 até 3 câmeras (com o "+"), 2 a partir de 4. */
private fun cameraRows(cameras: Int) = (cameraKeyCount(cameras) + CAMERA_COLUMNS - 1) / CAMERA_COLUMNS

private fun cameraGridHeight(rows: Int, rowHeight: Dp) = rowHeight * rows + 4.dp * (rows - 1)

@Composable
private fun CameraGrid(vm: MainViewModel, rowHeight: Dp, modifier: Modifier = Modifier) {
    val cams by vm.cameras.collectAsStateWithLifecycle()
    val selected by vm.selectedId.collectAsStateWithLifecycle()
    val online by vm.online.collectAsStateWithLifecycle()
    val trackState by vm.trackState.collectAsStateWithLifecycle()
    val view = LocalView.current
    val keys = cameraKeyCount(cams.size)

    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (row in 0 until cameraRows(cams.size)) {
            Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (col in 0 until CAMERA_COLUMNS) {
                    val i = row * CAMERA_COLUMNS + col
                    val c = cams.getOrNull(i)
                    // as teclas mantêm a largura de 4 por fileira; depois do "+" o resto da fileira fica livre
                    val cell = Modifier.weight(1f).fillMaxHeight()
                    when {
                        c != null -> CameraKey(
                            name = c.title,
                            selected = c.id == selected,
                            online = online[c.id],
                            tracking = c.trackEnabled && trackState[c.id] == true,
                            onTap = {
                                haptic(vm, view)
                                vm.select(c.id)
                            },
                            onLongPress = {
                                haptic(vm, view)
                                vm.openEditor(c.id)
                            },
                            modifier = cell,
                        )
                        // um "+" só, logo depois da última câmera: ao cadastrar, ele passa para a posição seguinte
                        i < keys -> CameraKey(
                            name = null,
                            selected = false,
                            online = null,
                            tracking = false,
                            onTap = {
                                haptic(vm, view)
                                vm.openEditor(null)
                            },
                            onLongPress = {},
                            modifier = cell,
                        )
                        else -> Spacer(cell)
                    }
                }
            }
        }
    }
}

// ====================================================================== vídeo

@Composable
private fun PreviewSurface(vm: MainViewModel, modifier: Modifier) {
    val context = LocalContext.current
    val view = remember { TextureView(context) }
    DisposableEffect(view) {
        vm.attachPreview(view)
        onDispose { vm.detachPreview(view) }
    }
    AndroidView(modifier = modifier, factory = { view })
}

@Composable
private fun PreviewBox(vm: MainViewModel, modifier: Modifier = Modifier) {
    val aspect by vm.aspect.collectAsStateWithLifecycle()
    val status by vm.previewStatus.collectAsStateWithLifecycle()
    val cams by vm.cameras.collectAsStateWithLifecycle()
    val selected by vm.selectedId.collectAsStateWithLifecycle()
    val online by vm.online.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val cam = cams.firstOrNull { it.id == selected }
    val live = status == "ao vivo"
    val shape = RoundedCornerShape(6.dp)

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val w = minOf(maxWidth, maxHeight * aspect)
        val h = w / aspect
        Box(
            Modifier
                .width(w)
                .height(h)
                .clip(shape)
                .background(Color.Black),
        ) {
            PreviewSurface(vm, Modifier.fillMaxSize())

            // camada de toque por cima do vídeo: toque = reconectar (ou adicionar a primeira câmera)
            Box(
                Modifier.fillMaxSize().clickable {
                    if (cam == null) vm.openEditor(null) else vm.reconnectPreview()
                },
            )

            if (cam == null) {
                Text(
                    "Toque aqui para adicionar sua primeira câmera",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(16.dp),
                )
            } else {
                if (!live) {
                    Column(
                        Modifier.align(Alignment.Center).padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            status.ifBlank { "…" },
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 20.sp,
                            textAlign = TextAlign.Center,
                        )
                        if (settings.videoEnabled) {
                            Text("toque para reconectar", color = TfColors.TextDim, fontSize = 11.sp, lineHeight = 15.sp)
                        }
                    }
                }
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .background(Color(0x9E000000), RoundedCornerShape(bottomEnd = 6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Dot(if (online[cam.id] == false) TfColors.Bad else TfColors.Ok, 8.dp)
                    Text(cam.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, lineHeight = 16.sp, maxLines = 1)
                }
                if (online[cam.id] == false) {
                    // como uma mesa de verdade: faixa vermelha quando a câmera não responde ao controle
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Color(0xE6C2160D))
                            .padding(vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("SEM RESPOSTA DO CONTROLE", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, lineHeight = 14.sp)
                    }
                }
            }
            // moldura por cima do vídeo
            Box(Modifier.fillMaxSize().border(1.dp, Color(0xFF2B2E33), shape))
        }
    }
}

// ====================================================================== predefinições

@Composable
private fun PresetGrid(vm: MainViewModel, rowHeight: Dp, modifier: Modifier = Modifier) {
    val presets by vm.presets.collectAsStateWithLifecycle()
    val edit by vm.presetEdit.collectAsStateWithLifecycle()
    val version by vm.thumbVersion.collectAsStateWithLifecycle()
    val selected by vm.selectedId.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val view = LocalView.current
    val total = AppSettings.PRESET_SLOTS
    val columns = 6
    val rows = (total + columns - 1) / columns

    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (r in 0 until rows) {
            Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (c in 0 until columns) {
                    val slot = r * columns + c
                    if (slot < total) {
                        val filled = settings.presetMode == AppSettings.PRESETS_CAMERA || presets.any { it.slot == slot }
                        val thumb = remember(version, selected, slot) { vm.thumb(slot) }
                        PresetKey(
                            number = slot + 1,
                            thumb = thumb,
                            filled = filled,
                            edit = edit,
                            onClick = {
                                haptic(vm, view)
                                vm.onPresetTap(slot)
                            },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

// ====================================================================== teclas de função

@Composable
private fun FunctionRow(vm: MainViewModel, modifier: Modifier) {
    val edit by vm.presetEdit.collectAsStateWithLifecycle()
    val cams by vm.cameras.collectAsStateWithLifecycle()
    val selected by vm.selectedId.collectAsStateWithLifecycle()
    val trackState by vm.trackState.collectAsStateWithLifecycle()
    val trackBusy by vm.trackBusy.collectAsStateWithLifecycle()
    val allOffBusy by vm.trackAllOffBusy.collectAsStateWithLifecycle()
    val view = LocalView.current

    val cam = cams.firstOrNull { it.id == selected }
    val camTrack = cam != null && cam.trackEnabled
    val state = if (cam != null) trackState[cam.id] else null
    val busy = cam != null && cam.id in trackBusy
    val anyTrack = cams.any { it.trackEnabled }
    val anyOn = cams.any { it.trackEnabled && trackState[it.id] == true }

    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val key = Modifier.weight(1f).fillMaxHeight()
        FuncKey(
            "SALVAR",
            {
                haptic(vm, view)
                vm.setPresetEdit(PresetEdit.SAVE)
            },
            key,
            icon = KeyIcon.SAVE,
            tone = if (edit == PresetEdit.SAVE) KeyTone.AMBER else KeyTone.DARK,
        )
        FuncKey(
            "APAGAR",
            {
                haptic(vm, view)
                vm.setPresetEdit(PresetEdit.DELETE)
            },
            key,
            icon = KeyIcon.DELETE,
            tone = if (edit == PresetEdit.DELETE) KeyTone.RED else KeyTone.DARK,
        )
        FuncKey(
            "HOME",
            {
                haptic(vm, view)
                vm.home()
            },
            key,
            icon = KeyIcon.HOME,
        )
        // tracking da câmera selecionada: verde = ligado; "?" = a câmera ainda não informou
        FuncKey(
            if (busy) "AGUARDE" else "TRACKING",
            {
                haptic(vm, view)
                vm.toggleTracking()
            },
            key,
            icon = KeyIcon.TRACK,
            tone = if (state == true) KeyTone.GREEN else KeyTone.DARK,
            enabled = camTrack && !busy,
            badge = if (camTrack && state == null && !busy) "?" else null,
        )
        // desliga o tracking de todas as câmeras; fica vermelha quando alguma está com tracking ligado
        FuncKey(
            if (allOffBusy) "AGUARDE" else "ALL OFF",
            {
                haptic(vm, view)
                vm.trackAllOff()
            },
            key,
            topText = "TRK",
            tone = if (anyOn) KeyTone.RED else KeyTone.DARK,
            enabled = anyTrack && !allOffBusy,
        )
        FuncKey(
            "AJUSTES",
            {
                haptic(vm, view)
                vm.openSettings()
            },
            key,
            icon = KeyIcon.GEAR,
        )
    }
}

// ====================================================================== mesa: faders, joystick e foco
// O joystick fica sempre na ponta direita e nada fica do lado direito dele: é onde a mão fica, em pé ou deitado.

@Composable
private fun ControlDeck(vm: MainViewModel, modifier: Modifier, portrait: Boolean) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val t = settings.tuning
    if (portrait) {
        // esquerda: foco em cima e os faders embaixo (polegar esquerdo); direita: o joystick (polegar direito)
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.width(108.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FocusGrid(vm, Modifier.fillMaxWidth().height(110.dp))
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SpeedFader(t.panPct, { vm.setSpeedPct(it) }, Modifier.weight(1f).fillMaxHeight())
                    ZoomRocker({ vm.zoom(it) }, { vm.releaseZoom() }, Modifier.weight(1f).fillMaxHeight())
                }
            }
            JoystickPlate(vm, Modifier.weight(1f).fillMaxHeight(), lockSize = 34.dp)
        }
    } else {
        // da esquerda para a direita: foco, velocidade, zoom e, na ponta, o joystick
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            FocusColumn(vm, Modifier.width(90.dp).fillMaxHeight())
            SpeedFader(t.panPct, { vm.setSpeedPct(it) }, Modifier.width(44.dp).fillMaxHeight())
            ZoomRocker({ vm.zoom(it) }, { vm.releaseZoom() }, Modifier.width(44.dp).fillMaxHeight())
            JoystickPlate(vm, Modifier.weight(1f).fillMaxHeight(), lockSize = 30.dp)
        }
    }
}

/**
 * Placa do joystick. As travas ficam do lado ESQUERDO (↔ em cima = só para os lados, ↕ embaixo = só para cima e para
 * baixo); o lado direito fica livre para a mão. Sem trava, o joystick anda em todas as direções, inclusive na diagonal.
 */
@Composable
private fun JoystickPlate(vm: MainViewModel, modifier: Modifier, lockSize: Dp) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val t = settings.tuning
    val view = LocalView.current
    Plate(modifier) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val side = maxOf(0.dp, minOf(maxWidth, maxHeight) - 12.dp)
            Joystick(
                lockH = t.lockH,
                lockV = t.lockV,
                onMove = { x, y -> vm.stick(x, y) },
                onRelease = { vm.releaseStick() },
                modifier = Modifier.size(side),
            )
        }
        RoundKey(
            "↔",
            t.lockH,
            {
                haptic(vm, view)
                vm.toggleLockH()
            },
            Modifier.align(Alignment.TopStart).padding(6.dp).size(lockSize),
        )
        RoundKey(
            "↕",
            t.lockV,
            {
                haptic(vm, view)
                vm.toggleLockV()
            },
            Modifier.align(Alignment.BottomStart).padding(6.dp).size(lockSize),
        )
    }
}

/** Foco em grade (em pé): AF e MF, AF uma vez, PERTO e LONGE (valem enquanto o dedo estiver na tecla). */
@Composable
private fun FocusGrid(vm: MainViewModel, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SmallKey("AF", { vm.focusAuto() }, Modifier.weight(1f).fillMaxHeight())
            SmallKey("MF", { vm.focusManual() }, Modifier.weight(1f).fillMaxHeight())
        }
        SmallKey("AF 1x", { vm.focusOnePush() }, Modifier.fillMaxWidth().weight(1f))
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            HoldKey("PERTO", { vm.focusHold(true, true) }, { vm.focusHold(true, false) }, Modifier.weight(1f).fillMaxHeight())
            HoldKey("LONGE", { vm.focusHold(false, true) }, { vm.focusHold(false, false) }, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/** Foco em coluna (deitado). */
@Composable
private fun FocusColumn(vm: MainViewModel, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val key = Modifier.fillMaxWidth().weight(1f)
        SmallKey("AF", { vm.focusAuto() }, key)
        SmallKey("MF", { vm.focusManual() }, key)
        SmallKey("AF 1x", { vm.focusOnePush() }, key)
        HoldKey("PERTO", { vm.focusHold(true, true) }, { vm.focusHold(true, false) }, key)
        HoldKey("LONGE", { vm.focusHold(false, true) }, { vm.focusHold(false, false) }, key)
    }
}
