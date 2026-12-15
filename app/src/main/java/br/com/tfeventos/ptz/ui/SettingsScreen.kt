package br.com.tfeventos.ptz.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.tfeventos.ptz.core.LinkKind
import br.com.tfeventos.ptz.core.TrackKind
import br.com.tfeventos.ptz.core.Tracking
import br.com.tfeventos.ptz.data.AppSettings

/** Ajustes, por cima da tela principal. */
@Composable
fun SettingsScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val cams by vm.cameras.collectAsStateWithLifecycle()
    val t = s.tuning
    val context = LocalContext.current

    Column(
        Modifier
            .fillMaxSize()
            .background(TfColors.Bg)
            .pointerInput(Unit) {} // não deixa o toque passar para a tela de trás
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { vm.closeScreen() }) { Text("← Voltar") }
            Text(
                "Ajustes",
                color = TfColors.Text,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 14.dp),
            )
        }

        Section("Câmeras")
        cams.forEach { c ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(TfColors.Panel)
                    .clickable { vm.openEditor(c.id) }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(c.title, color = TfColors.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${c.host} • ${c.linkKind.label} ${c.port} • " + if (c.rtspUrl.isNotBlank()) "com vídeo" else "sem vídeo",
                        color = TfColors.TextDim,
                        fontSize = 12.sp,
                    )
                }
                Text("Editar ›", color = TfColors.Accent, fontWeight = FontWeight.Bold)
            }
        }
        OutlinedButton(onClick = { vm.openEditor(null) }) { Text("+ Adicionar câmera") }

        Section("Joystick")
        Label("Suavidade da partida e da parada (mais macio = a câmera leva mais tempo para acelerar e para frear)")
        ChoiceRow(
            listOf("Seco" to 0f, "Normal" to 0.5f, "Macio" to 0.8f, "Bem macio" to 1f),
            t.smooth,
        ) { v -> vm.updateSettings { it.copy(tuning = it.tuning.copy(smooth = v)) } }
        Label("Sensibilidade no começo do curso (mais suave = bem devagar perto do centro, rápido só no fim)")
        ChoiceRow(
            listOf("Direta" to 1f, "Suave" to 1.6f, "Mais suave" to 2.2f, "Máxima" to 2.8f),
            t.expo,
        ) { v -> vm.updateSettings { it.copy(tuning = it.tuning.copy(expo = v)) } }
        Label("Velocidade máxima de pan e tilt: agora ${t.panPct}% (o fader VEL da tela principal mexe aqui também)")
        ChoiceRow(
            listOf("20%" to 20, "35%" to 35, "65%" to 65, "100%" to 100),
            t.panPct,
        ) { v -> vm.updateSettings { it.copy(tuning = it.tuning.copy(panPct = v, tiltPct = v)) } }
        Label("Velocidade máxima do zoom")
        ChoiceRow(
            listOf("25%" to 25, "50%" to 50, "75%" to 75, "100%" to 100),
            t.zoomPct,
        ) { v -> vm.updateSettings { it.copy(tuning = it.tuning.copy(zoomPct = v)) } }
        SettingSwitch(
            "Inverter esquerda e direita",
            "Use se a câmera estiver de cabeça para baixo (instalada no teto).",
            t.invertPan,
        ) { v -> vm.updateSettings { it.copy(tuning = it.tuning.copy(invertPan = v)) } }
        SettingSwitch(
            "Inverter cima e baixo",
            null,
            t.invertTilt,
        ) { v -> vm.updateSettings { it.copy(tuning = it.tuning.copy(invertTilt = v)) } }
        SettingSwitch(
            "Ímã de eixo",
            "Quando o dedo está quase reto na horizontal (ou vertical), o outro eixo fica parado: panorâmica sem \"escorregar\".",
            t.axisSnap,
        ) { v -> vm.updateSettings { it.copy(tuning = it.tuning.copy(axisSnap = v)) } }
        SettingSwitch("Vibrar ao tocar", null, s.haptics) { v -> vm.updateSettings { it.copy(haptics = v) } }

        Section("Predefinições")
        Label("Onde as posições ficam guardadas")
        ChoiceRow(
            listOf("No app (recomendado)" to AppSettings.PRESETS_APP, "Na câmera" to AppSettings.PRESETS_CAMERA),
            s.presetMode,
        ) { v -> vm.updateSettings { it.copy(presetMode = v) } }
        Label(
            if (s.presetMode == AppSettings.PRESETS_APP) {
                "No app: o app guarda a posição (pan, tilt e zoom) e a foto do momento. Não mexe na memória da câmera, " +
                    "então as predefinições que a câmera já tem ficam como estão."
            } else {
                "Na câmera: o app chama e grava as predefinições da memória da própria câmera (números 1 a 12). " +
                    "Ao gravar, o app pergunta antes de trocar o que já estava lá."
            },
        )
        Label("Velocidade ao ir para uma predefinição do app (menor = movimento mais lento e suave)")
        ChoiceRow(
            listOf("Lenta" to 4, "Média" to 8, "Rápida" to 14, "Máxima" to 24),
            t.presetSpeed,
        ) { v -> vm.updateSettings { it.copy(tuning = it.tuning.copy(presetSpeed = v)) } }

        Section("Vídeo do preview")
        SettingSwitch("Mostrar vídeo", null, s.videoEnabled) { v -> vm.updateSettings { it.copy(videoEnabled = v) } }
        SettingSwitch(
            "Menor atraso",
            "Liga: o vídeo chega mais rápido (cerca de meio segundo), mas é mais sensível a falhas do Wi-Fi. " +
                "Desligue se a imagem ficar travando.",
            s.lowLatency,
        ) { v -> vm.updateSettings { it.copy(lowLatency = v) } }
        Label(
            "O vídeo é só para você enxergar o que a câmera está pegando (tem algum atraso). " +
                "O movimento da câmera não espera o vídeo. O app usa o fluxo RTSP da câmera; NDI não está incluído.",
        )

        Section("Tela e conexão")
        SettingSwitch(
            "Sempre usar a rede Wi-Fi / cabo",
            "Mesmo se o Wi-Fi do evento não tiver internet, o app não manda o tráfego pelos dados móveis. " +
                "Também segura o Wi-Fi do aparelho em modo de baixo atraso.",
            s.bindWifi,
        ) { v -> vm.updateSettings { it.copy(bindWifi = v) } }
        SettingSwitch(
            "Tela cheia (esconder barras do Android)",
            null,
            s.immersive,
        ) { v -> vm.updateSettings { it.copy(immersive = v) } }

        Section("Diagnóstico")
        Label("Se algo não funcionar, copie o diagnóstico e envie na conversa: ele mostra o que o app conseguiu falar com cada câmera.")
        OutlinedButton(onClick = {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("TF PTZ", vm.diagnostics()))
            vm.toast("Diagnóstico copiado. Cole numa mensagem para enviar.")
        }) { Text("Copiar diagnóstico") }

        Spacer(Modifier.height(10.dp))
        Label("TF PTZ 1.0 • TF Eventos")
        Spacer(Modifier.height(24.dp))
    }
}

// ====================================================================== editor de câmera

@Composable
fun CameraEditorScreen(vm: MainViewModel) {
    val d by vm.draft.collectAsStateWithLifecycle()
    val isNew by vm.draftIsNew.collectAsStateWithLifecycle()
    val log by vm.detectLog.collectAsStateWithLifecycle()
    val trackLog by vm.trackLog.collectAsStateWithLifecycle()
    val busy by vm.detecting.collectAsStateWithLifecycle()
    var askDelete by remember { mutableStateOf(false) }
    val cam = d ?: return

    Column(
        Modifier
            .fillMaxSize()
            .background(TfColors.Bg)
            .pointerInput(Unit) {}
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { vm.closeScreen() }) { Text("← Voltar") }
            Text(
                if (isNew) "Nova câmera" else "Editar câmera",
                color = TfColors.Text,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 14.dp),
            )
        }

        FieldText("Nome da câmera", cam.name, { v -> vm.updateDraft { it.copy(name = v) } })
        FieldText("IP da câmera (ex.: 192.168.0.10)", cam.host, { v -> vm.updateDraft { it.copy(host = v.trim()) } }, KeyboardType.Uri)
        Button(onClick = { vm.detectAll() }, enabled = !busy) { Text("Detectar tudo (controle e vídeo)") }
        if (log.isNotEmpty()) {
            Text(log, color = if (busy) TfColors.Warn else TfColors.TextDim, fontSize = 13.sp)
        }

        Section("Controle (VISCA sobre IP)")
        Label("Como o app fala com a câmera. As Runpu e a maioria das câmeras PTZ usam TCP 5678 ou UDP 1259.")
        ChoiceRow(
            listOf("TCP 5678" to LinkKind.TCP_RAW, "UDP 1259" to LinkKind.UDP_RAW, "Sony 52381" to LinkKind.UDP_SONY),
            cam.linkKind,
        ) { k -> vm.updateDraft { it.copy(linkKind = k, port = k.defaultPort) } }
        NumberField("Porta", cam.port, 1, 65535) { n -> vm.updateDraft { it.copy(port = n) } }
        OutlinedButton(onClick = { vm.detectControl() }, enabled = !busy) { Text("Detectar controle") }

        Section("Tracking (rastreamento por IA)")
        SettingSwitch(
            "Esta câmera tem tracking",
            "Ligado: aparece o botão TRACKING na tela principal para ligar e desligar o rastreamento desta câmera.",
            cam.trackEnabled,
        ) { v -> vm.updateDraft { it.copy(trackEnabled = v) } }
        if (cam.trackEnabled) {
            Label(
                "Cada família de câmeras liga o tracking com um comando VISCA diferente e o da Runpu não é público. " +
                    "Toque em Detectar tracking: o app primeiro só pergunta à câmera (sem mexer em nada) e depois testa. " +
                    "Ou escolha o tipo à mão. O padrão é o Tipo C, o mais provável para as Runpu 4K NDI.",
            )
            ChoiceRow(
                listOf("Tipo A" to TrackKind.A, "Tipo B" to TrackKind.B, "Tipo C" to TrackKind.C, "Outro" to TrackKind.CUSTOM),
                cam.trackKind,
            ) { k -> vm.updateDraft { it.copy(trackKind = k) } }
            Label(Tracking.summary(cam.trackSetup))
            if (cam.trackKind == TrackKind.CUSTOM) {
                FieldText(
                    "Comando para LIGAR (hexa do manual, ex.: 81 0A 11 54 02 FF)",
                    cam.trackOnHex,
                    { v -> vm.updateDraft { it.copy(trackOnHex = v) } },
                )
                FieldText(
                    "Comando para DESLIGAR (hexa do manual)",
                    cam.trackOffHex,
                    { v -> vm.updateDraft { it.copy(trackOffHex = v) } },
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.testTracking(true) }, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Text("Testar LIGAR", maxLines = 1)
                }
                OutlinedButton(onClick = { vm.testTracking(false) }, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Text("Testar DESLIGAR", maxLines = 1)
                }
            }
            OutlinedButton(onClick = { vm.detectTracking() }, enabled = !busy) { Text("Detectar tracking") }
            if (trackLog.isNotEmpty()) {
                Text(trackLog, color = if (busy) TfColors.Warn else TfColors.TextDim, fontSize = 13.sp)
            }
            Label(
                "Os testes e a detecção ligam o tracking por um instante. Com a câmera no ar, faça isso com o rastreamento " +
                    "sem ninguém na cena, porque a imagem pode se mexer. Com o tracking ligado, a câmera pode seguir a pessoa " +
                    "e ignorar o joystick: desligue o tracking para operar à mão.",
            )
        }

        Section("Vídeo do preview (RTSP)")
        FieldText(
            "Endereço do vídeo (rtsp://IP:554/...)",
            cam.rtspUrl,
            { v -> vm.updateDraft { it.copy(rtspUrl = v.trim()) } },
            KeyboardType.Uri,
        )
        FieldText("Usuário do vídeo (só se a câmera pedir)", cam.rtspUser, { v -> vm.updateDraft { it.copy(rtspUser = v) } })
        FieldText("Senha do vídeo", cam.rtspPass, { v -> vm.updateDraft { it.copy(rtspPass = v) } }, KeyboardType.Password, password = true)
        SettingSwitch(
            "Vídeo por TCP (mais estável no Wi-Fi)",
            "Desligado usa UDP: um pouco mais rápido em rede boa, mas pode falhar em Wi-Fi cheio.",
            cam.rtpTcp,
        ) { v -> vm.updateDraft { it.copy(rtpTcp = v) } }
        OutlinedButton(onClick = { vm.detectVideo() }, enabled = !busy) { Text("Detectar vídeo") }
        Label("Dica: o fluxo secundário (menor) é o melhor para o celular: leve e sem travar. Deixe o vídeo vazio para usar a câmera sem imagem.")

        Spacer(Modifier.height(8.dp))
        Button(onClick = { vm.saveDraft() }, enabled = !busy) { Text("Salvar câmera") }
        if (!isNew) {
            OutlinedButton(onClick = { askDelete = true }) { Text("Excluir esta câmera", color = TfColors.Bad) }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (askDelete) {
        AlertDialog(
            onDismissRequest = { askDelete = false },
            confirmButton = {
                TextButton(onClick = {
                    askDelete = false
                    vm.deleteCamera(cam.id)
                }) { Text("EXCLUIR", color = TfColors.Bad) }
            },
            dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Cancelar") } },
            title = { Text("Excluir ${cam.title}?") },
            text = { Text("A câmera e as predefinições dela guardadas no app serão apagadas. A câmera em si não é alterada.") },
            containerColor = TfColors.Panel,
        )
    }
}

// ====================================================================== peças

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(10.dp))
    Text(title.uppercase(), color = TfColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun Label(text: String) {
    Text(text, color = TfColors.TextDim, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun SettingSwitch(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onChange(!checked) }
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = TfColors.Text, fontSize = 15.sp)
            if (subtitle != null) Text(subtitle, color = TfColors.TextDim, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun <T> ChoiceRow(options: List<Pair<String, T>>, selected: T, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (label, value) ->
            val on = value == selected
            Box(
                Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (on) TfColors.Accent else TfColors.Button)
                    .clickable { onSelect(value) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (on) Color.Black else TfColors.Text,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Campo de texto que também acompanha mudanças feitas por fora (a detecção automática preenche o endereço). */
@Composable
private fun FieldText(
    label: String,
    value: String,
    onValue: (String) -> Unit,
    keyboard: KeyboardType = KeyboardType.Text,
    password: Boolean = false,
) {
    var text by remember { mutableStateOf(value) }
    LaunchedEffect(value) { if (value != text) text = value }
    OutlinedTextField(
        value = text,
        onValueChange = { t ->
            text = t
            onValue(t)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun NumberField(label: String, value: Int, min: Int, max: Int, onValue: (Int) -> Unit) {
    var text by remember { mutableStateOf(value.toString()) }
    LaunchedEffect(value) { if (text.toIntOrNull() != value) text = value.toString() }
    OutlinedTextField(
        value = text,
        onValueChange = { t ->
            val clean = t.filter { it.isDigit() }.take(5)
            text = clean
            val n = clean.toIntOrNull()
            if (n != null && n in min..max) onValue(n)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
