package br.com.tfeventos.ptz.ui

import android.app.Application
import android.os.Build
import android.os.SystemClock
import android.view.TextureView
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import br.com.tfeventos.ptz.core.ControlProbe
import br.com.tfeventos.ptz.core.PtzEngine
import br.com.tfeventos.ptz.core.RtspProbe
import br.com.tfeventos.ptz.core.TrackKind
import br.com.tfeventos.ptz.core.Tracking
import br.com.tfeventos.ptz.core.Visca
import br.com.tfeventos.ptz.core.ViscaLink
import br.com.tfeventos.ptz.data.AppSettings
import br.com.tfeventos.ptz.data.Diag
import br.com.tfeventos.ptz.data.Preset
import br.com.tfeventos.ptz.data.PtzCamera
import br.com.tfeventos.ptz.data.Store
import br.com.tfeventos.ptz.net.NetworkBinder
import br.com.tfeventos.ptz.video.PreviewPlayer
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { MAIN, SETTINGS, EDIT }

/** O que um toque numa predefinição faz: chamar (NONE), gravar a posição atual (SAVE) ou apagar (DELETE). */
enum class PresetEdit { NONE, SAVE, DELETE }

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val store = Store(app)
    private val net = NetworkBinder(app)
    private val engine = PtzEngine()

    // ------------------------------------------------------------------ estado que a tela observa

    private val _cameras = MutableStateFlow(store.loadCameras())
    val cameras: StateFlow<List<PtzCamera>> = _cameras.asStateFlow()

    private val _selectedId = MutableStateFlow("")
    val selectedId: StateFlow<String> = _selectedId.asStateFlow()

    private val _settings = MutableStateFlow(store.loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _screen = MutableStateFlow(Screen.MAIN)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    private val _online = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val online: StateFlow<Map<String, Boolean>> = _online.asStateFlow()

    private val _previewStatus = MutableStateFlow("")
    val previewStatus: StateFlow<String> = _previewStatus.asStateFlow()

    private val _aspect = MutableStateFlow(16f / 9f)
    val aspect: StateFlow<Float> = _aspect.asStateFlow()

    private val _presets = MutableStateFlow<List<Preset>>(emptyList())
    val presets: StateFlow<List<Preset>> = _presets.asStateFlow()

    private val _thumbVersion = MutableStateFlow(0)
    val thumbVersion: StateFlow<Int> = _thumbVersion.asStateFlow()

    private val _presetEdit = MutableStateFlow(PresetEdit.NONE)
    val presetEdit: StateFlow<PresetEdit> = _presetEdit.asStateFlow()

    /** Predefinição "na câmera" esperando o "sim, pode gravar por cima" (-1 = nenhuma). */
    private val _confirmSlot = MutableStateFlow(-1)
    val confirmSlot: StateFlow<Int> = _confirmSlot.asStateFlow()

    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message.asStateFlow()

    private val _draft = MutableStateFlow<PtzCamera?>(null)
    val draft: StateFlow<PtzCamera?> = _draft.asStateFlow()

    private val _draftIsNew = MutableStateFlow(false)
    val draftIsNew: StateFlow<Boolean> = _draftIsNew.asStateFlow()

    private val _detectLog = MutableStateFlow("")
    val detectLog: StateFlow<String> = _detectLog.asStateFlow()

    private val _detecting = MutableStateFlow(false)
    val detecting: StateFlow<Boolean> = _detecting.asStateFlow()

    /** Tracking (rastreamento por IA) de cada câmera: true = ligado, false = desligado. Sem entrada = não sei (ainda). */
    private val _trackState = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val trackState: StateFlow<Map<String, Boolean>> = _trackState.asStateFlow()

    /** Câmeras cujo botão TRACKING acabou de ser tocado e que ainda estão cumprindo o comando. */
    private val _trackBusy = MutableStateFlow<Set<String>>(emptySet())
    val trackBusy: StateFlow<Set<String>> = _trackBusy.asStateFlow()

    /** O botão TRK ALL OFF está desligando o tracking de todas as câmeras agora. */
    private val _trackAllOffBusy = MutableStateFlow(false)
    val trackAllOffBusy: StateFlow<Boolean> = _trackAllOffBusy.asStateFlow()

    /** Resultado do último teste ou detecção de tracking no editor de câmera. */
    private val _trackLog = MutableStateFlow("")
    val trackLog: StateFlow<String> = _trackLog.asStateFlow()

    val preview = PreviewPlayer(
        context = app,
        onStatus = { _previewStatus.value = it },
        onAspect = { _aspect.value = it },
        log = { Diag.add(it) },
    )

    // ------------------------------------------------------------------ por dentro

    /** Uma conexão por câmera (só a thread principal mexe no mapa). */
    private val links = HashMap<String, ViscaLink>()
    private val linkSig = HashMap<String, String>()

    /** A conexão da câmera selecionada: é para ela que o joystick manda. */
    @Volatile private var activeLink: ViscaLink? = null

    private var running = false
    private var tickJob: Job? = null
    private var watchJob: Job? = null
    private var trackJob: Job? = null
    private var toastJob: Job? = null
    private var editReturn = Screen.MAIN

    /** Leituras seguidas do estado do tracking que ficaram sem resposta, por câmera (só a thread principal mexe). */
    private val trackMisses = HashMap<String, Int>()

    /** Quando (relógio do aparelho) vale ler de novo o estado do tracking de cada câmera. */
    private val trackNextRead = HashMap<String, Long>()

    init {
        engine.setTuning(_settings.value.tuning)
        val saved = store.selectedId
        val first = _cameras.value.firstOrNull { it.id == saved } ?: _cameras.value.firstOrNull()
        _selectedId.value = first?.id ?: ""
        loadPresets()
        if (first == null) _previewStatus.value = "adicione uma câmera"
    }

    // ------------------------------------------------------------------ ciclo de vida

    fun onStart() {
        if (running) return
        running = true
        if (_settings.value.bindWifi) net.start()
        syncLinks()
        applyPreview()
        startTick()
        startWatch()
        startTrackWatch()
    }

    fun onStop() {
        if (!running) return
        running = false
        tickJob?.cancel()
        watchJob?.cancel()
        trackJob?.cancel()
        // se o joystick estava movendo a câmera, manda parar antes de largar a conexão
        val link = activeLink
        if (link != null) for (o in engine.stopIfActive()) link.send(o.bytes, 0L)
        preview.setActive(false)
        closeAllLinks()
        net.stop()
    }

    override fun onCleared() {
        tickJob?.cancel()
        watchJob?.cancel()
        trackJob?.cancel()
        preview.release()
        closeAllLinks()
        net.stop()
        super.onCleared()
    }

    /** A cada 50 ms o motor do joystick decide o que mandar para a câmera selecionada. */
    private fun startTick() {
        tickJob?.cancel()
        tickJob = viewModelScope.launch(Dispatchers.Default) {
            var next = SystemClock.elapsedRealtime()
            while (isActive) {
                val outs = engine.tick(SystemClock.elapsedRealtime())
                val link = activeLink
                if (link != null) {
                    for (o in outs) link.send(o.bytes, if (o.important) 0L else 300L)
                }
                next += PtzEngine.TICK_MS
                val wait = next - SystemClock.elapsedRealtime()
                if (wait > 0) delay(wait) else next = SystemClock.elapsedRealtime()
            }
        }
    }

    /** Atualiza as bolinhas verdes (câmera respondendo) 2 vezes por segundo. */
    private fun startWatch() {
        watchJob?.cancel()
        watchJob = viewModelScope.launch {
            while (isActive) {
                val m = HashMap<String, Boolean>()
                for ((id, l) in links) m[id] = l.online
                _online.value = m
                delay(500)
            }
        }
    }

    // ------------------------------------------------------------------ conexões com as câmeras

    private fun syncLinks() {
        if (!running) return
        val cams = _cameras.value
        val ids = cams.map { it.id }.toSet()
        for (id in links.keys.toList()) if (id !in ids) closeLink(id)
        for (c in cams) {
            val sig = "${c.host.trim()}|${c.port}|${c.linkKind.name}"
            val cur = links[c.id]
            if (cur != null && linkSig[c.id] == sig) continue
            if (cur != null) closeLink(c.id)
            if (c.host.isBlank()) continue
            val l = ViscaLink(c.host.trim(), c.port, c.linkKind, 2500L) { Diag.add(it) }
            l.start()
            links[c.id] = l
            linkSig[c.id] = sig
            Diag.add("conexão com ${c.title}: ${l.describe()}")
        }
        activeLink = links[_selectedId.value]
    }

    private fun closeLink(id: String) {
        val l = links.remove(id)
        linkSig.remove(id)
        forgetTrack(id)
        if (l != null) {
            Thread { l.closeGracefully(500L) }.also { it.isDaemon = true }.start()
        }
    }

    private fun closeAllLinks() {
        for (id in links.keys.toList()) closeLink(id)
        activeLink = null
        _online.value = emptyMap()
        _trackState.value = emptyMap()
    }

    private fun selectedCamera(): PtzCamera? = _cameras.value.firstOrNull { it.id == _selectedId.value }

    // ------------------------------------------------------------------ escolher câmera

    fun select(id: String) {
        if (id == _selectedId.value) return
        // para qualquer movimento do joystick na câmera antiga (e só nele: não cancela uma predefinição em andamento)
        val old = activeLink
        if (old != null) for (o in engine.stopIfActive()) old.send(o.bytes, 0L)
        selectInternal(id)
        applyPreview()
    }

    private fun selectInternal(id: String) {
        _selectedId.value = id
        store.selectedId = id
        activeLink = links[id]
        // SALVAR continua ligado na troca de câmera (só desliga tocando nele); APAGAR desliga, por segurança
        if (_presetEdit.value == PresetEdit.DELETE) _presetEdit.value = PresetEdit.NONE
        _confirmSlot.value = -1
        _aspect.value = 16f / 9f
        loadPresets()
    }

    private fun applyPreview() {
        val cam = selectedCamera()
        val s = _settings.value
        preview.configure(cam?.playUrl() ?: "", cam?.rtpTcp ?: true, s.lowLatency)
        val wanted = running && s.videoEnabled && cam != null
        preview.setActive(wanted)
        when {
            cam == null -> _previewStatus.value = "adicione uma câmera"
            !s.videoEnabled -> _previewStatus.value = "vídeo desligado nos Ajustes"
        }
    }

    fun attachPreview(v: TextureView) = preview.attach(v)

    fun detachPreview(v: TextureView) = preview.detach(v)

    fun reconnectPreview() = preview.reconnect()

    // ------------------------------------------------------------------ movimento

    fun stick(x: Float, y: Float) = engine.stick(x, y)

    fun releaseStick() = engine.releaseStick()

    fun zoom(z: Float) = engine.zoom(z)

    fun releaseZoom() = engine.releaseZoom()

    fun home() {
        val link = activeLink ?: return
        for (o in engine.stopIfActive()) link.send(o.bytes, 0L)
        link.send(Visca.home())
    }

    fun focusAuto() {
        activeLink?.send(Visca.focusAuto())
    }

    fun focusManual() {
        activeLink?.send(Visca.focusManual())
    }

    fun focusOnePush() {
        activeLink?.send(Visca.focusOnePush())
    }

    /** Foco manual enquanto o botão está apertado: perto ou longe; ao soltar, para. */
    fun focusHold(near: Boolean, pressed: Boolean) {
        val link = activeLink ?: return
        if (pressed) {
            link.send(Visca.focusManual())
            link.send(if (near) Visca.focusNear() else Visca.focusFar())
        } else {
            link.send(Visca.focusStop())
            link.send(Visca.focusStop())
        }
    }

    // ------------------------------------------------------------------ ajustes

    fun updateSettings(f: (AppSettings) -> AppSettings) {
        val old = _settings.value
        val new = f(old)
        if (new == old) return
        _settings.value = new
        store.saveSettings(new)
        engine.setTuning(new.tuning)
        if (running && new.bindWifi != old.bindWifi) {
            if (new.bindWifi) net.start() else net.stop()
        }
        if (new.videoEnabled != old.videoEnabled || new.lowLatency != old.lowLatency) applyPreview()
    }

    /** Velocidade geral do joystick (10 a 100 %): o fader VEL da tela principal. */
    fun setSpeedPct(pct: Int) = updateSettings { it.copy(tuning = it.tuning.copy(panPct = pct, tiltPct = pct)) }

    fun toggleLockH() = updateSettings {
        it.copy(tuning = it.tuning.copy(lockH = !it.tuning.lockH, lockV = false))
    }

    fun toggleLockV() = updateSettings {
        it.copy(tuning = it.tuning.copy(lockV = !it.tuning.lockV, lockH = false))
    }

    // ------------------------------------------------------------------ predefinições

    private fun loadPresets() {
        val id = _selectedId.value
        _presets.value = if (id.isEmpty()) emptyList() else store.loadPresets(id)
        _thumbVersion.value = _thumbVersion.value + 1
    }

    /** Miniatura de uma predefinição da câmera selecionada (null = não tem). */
    fun thumb(slot: Int): ImageBitmap? {
        val id = _selectedId.value
        if (id.isEmpty()) return null
        return store.loadThumb(id, slot)?.asImageBitmap()
    }

    fun setPresetEdit(mode: PresetEdit) {
        _presetEdit.value = if (_presetEdit.value == mode) PresetEdit.NONE else mode
        _confirmSlot.value = -1
    }

    fun onPresetTap(slot: Int) {
        when (_presetEdit.value) {
            PresetEdit.SAVE -> {
                if (_settings.value.presetMode == AppSettings.PRESETS_CAMERA) {
                    _confirmSlot.value = slot // grava na memória da câmera: pede confirmação antes
                } else {
                    doSave(slot)
                }
            }
            PresetEdit.DELETE -> doDelete(slot)
            PresetEdit.NONE -> doRecall(slot)
        }
    }

    fun confirmSave() {
        val slot = _confirmSlot.value
        _confirmSlot.value = -1
        if (slot >= 0) doSave(slot)
    }

    fun cancelConfirm() {
        _confirmSlot.value = -1
    }

    private fun doRecall(slot: Int) {
        val link = activeLink ?: run {
            toast("Nenhuma câmera conectada")
            return
        }
        val s = _settings.value
        if (s.presetMode == AppSettings.PRESETS_CAMERA) {
            for (o in engine.stopIfActive()) link.send(o.bytes, 0L)
            link.send(Visca.presetRecall(slot))
            return
        }
        val p = _presets.value.firstOrNull { it.slot == slot }
        if (p == null) {
            toast("Predefinição ${slot + 1} vazia. Toque em SALVAR e depois no número.")
            return
        }
        // o joystick manda mais que a predefinição: se estava movendo, para primeiro
        for (o in engine.stopIfActive()) link.send(o.bytes, 0L)
        val speed = s.tuning.presetSpeed
        link.send(Visca.absolutePanTilt(speed, speed, p.pan, p.tilt))
        link.send(Visca.zoomDirect(p.zoom))
    }

    private fun doSave(slot: Int) {
        val cam = selectedCamera() ?: return
        val link = activeLink ?: run {
            toast("Nenhuma câmera conectada")
            return
        }
        val camId = cam.id
        val mode = _settings.value.presetMode
        viewModelScope.launch {
            var pan = 0
            var tilt = 0
            var zoom = 0
            if (mode == AppSettings.PRESETS_APP) {
                val pos = withContext(Dispatchers.IO) { Visca.parsePanTilt(link.inquire(Visca.inqPanTilt(), 1200L)) }
                val z = withContext(Dispatchers.IO) { Visca.parseZoom(link.inquire(Visca.inqZoom(), 1200L)) }
                if (pos == null || z == null) {
                    toast("Não consegui ler a posição da câmera. Ela está online?")
                    return@launch
                }
                pan = pos[0]
                tilt = pos[1]
                zoom = z
            } else {
                link.send(Visca.presetSet(slot))
            }
            // miniatura: foto do vídeo neste instante (se o vídeo estiver ao vivo)
            val bmp = preview.snapshot(320)
            withContext(Dispatchers.IO) {
                if (bmp != null) store.saveThumb(camId, slot, bmp) else store.deleteThumb(camId, slot)
                val list = store.loadPresets(camId).filter { it.slot != slot } +
                    Preset(slot, pan, tilt, zoom, System.currentTimeMillis())
                store.savePresets(camId, list.sortedBy { it.slot })
            }
            if (_selectedId.value == camId) loadPresets()
            // SALVAR continua ligado: dá para gravar várias seguidas; desliga só quando tocar nele de novo
            toast("Predefinição ${slot + 1} salva" + if (bmp == null) " (sem miniatura: o vídeo não estava ao vivo)" else "")
        }
    }

    private fun doDelete(slot: Int) {
        val camId = _selectedId.value
        if (camId.isEmpty()) return
        val list = store.loadPresets(camId).filter { it.slot != slot }
        store.savePresets(camId, list)
        store.deleteThumb(camId, slot)
        loadPresets()
        toast("Predefinição ${slot + 1} apagada")
    }

    // ------------------------------------------------------------------ telas

    fun openSettings() {
        _screen.value = Screen.SETTINGS
    }

    /** Fecha Ajustes ou o editor de câmera. */
    fun closeScreen() {
        _screen.value = if (_screen.value == Screen.EDIT) editReturn else Screen.MAIN
        if (_screen.value == Screen.MAIN) editReturn = Screen.MAIN
    }

    // ------------------------------------------------------------------ editor de câmera

    fun openEditor(id: String?) {
        val existing = if (id == null) null else _cameras.value.firstOrNull { it.id == id }
        if (existing == null && _cameras.value.size >= MAX_CAMERAS) {
            toast("O app controla até $MAX_CAMERAS câmeras. Apague uma em Ajustes para cadastrar outra.")
            return
        }
        editReturn = _screen.value
        _draftIsNew.value = existing == null
        _draft.value = existing ?: PtzCamera(
            id = UUID.randomUUID().toString(),
            name = "Câmera ${_cameras.value.size + 1}",
        )
        _detectLog.value = ""
        _trackLog.value = ""
        _detecting.value = false
        _screen.value = Screen.EDIT
    }

    fun updateDraft(f: (PtzCamera) -> PtzCamera) {
        val d = _draft.value ?: return
        _draft.value = f(d)
    }

    fun saveDraft() {
        val d = _draft.value ?: return
        val clean = d.copy(
            name = d.name.trim(),
            host = d.host.trim(),
            rtspUrl = d.rtspUrl.trim(),
            rtspUser = d.rtspUser.trim(),
        )
        if (clean.host.isEmpty()) {
            toast("Digite o IP da câmera")
            return
        }
        val list = _cameras.value.toMutableList()
        val i = list.indexOfFirst { it.id == clean.id }
        if (i >= 0) list[i] = clean else list.add(clean)
        _cameras.value = list
        store.saveCameras(list)
        forgetTrack(clean.id) // o jeito de ligar o tracking pode ter mudado: lê de novo
        if (_selectedId.value.isEmpty() || list.none { it.id == _selectedId.value }) selectInternal(clean.id)
        syncLinks()
        applyPreview()
        closeScreen()
        toast("Câmera salva")
    }

    fun deleteCamera(id: String) {
        val list = _cameras.value.filter { it.id != id }
        _cameras.value = list
        store.saveCameras(list)
        store.forgetCamera(id)
        if (_selectedId.value == id) selectInternal(list.firstOrNull()?.id ?: "")
        syncLinks()
        applyPreview()
        closeScreen()
    }

    // ------------------------------------------------------------------ detecção automática

    private fun rtspPortOf(url: String): Int {
        val m = Regex("""rtsp://(?:[^@/]*@)?[^/:]+:(\d+)""").find(url.trim())
        return m?.groupValues?.get(1)?.toIntOrNull() ?: 554
    }

    fun detectControl() {
        val d = _draft.value ?: return
        val host = d.host.trim()
        if (host.isEmpty()) {
            _detectLog.value = "Digite o IP da câmera primeiro."
            return
        }
        if (_detecting.value) return
        _detecting.value = true
        viewModelScope.launch {
            val msg = detectControlNow(host)
            _detectLog.value = msg
            _detecting.value = false
        }
    }

    fun detectVideo() {
        val d = _draft.value ?: return
        val host = d.host.trim()
        if (host.isEmpty()) {
            _detectLog.value = "Digite o IP da câmera primeiro."
            return
        }
        if (_detecting.value) return
        _detecting.value = true
        viewModelScope.launch {
            val msg = detectVideoNow(host, d.rtspUrl, d.rtspUser, d.rtspPass)
            _detectLog.value = msg
            _detecting.value = false
        }
    }

    fun detectAll() {
        val d = _draft.value ?: return
        val host = d.host.trim()
        if (host.isEmpty()) {
            _detectLog.value = "Digite o IP da câmera primeiro."
            return
        }
        if (_detecting.value) return
        _detecting.value = true
        viewModelScope.launch {
            val a = detectControlNow(host)
            val cur = _draft.value
            val b = detectVideoNow(host, cur?.rtspUrl ?: "", cur?.rtspUser ?: "", cur?.rtspPass ?: "")
            _detectLog.value = a + "\n" + b
            _detecting.value = false
        }
    }

    private suspend fun detectControlNow(host: String): String {
        _detectLog.value = "Procurando como controlar $host…"
        val found = withContext(Dispatchers.IO) {
            ControlProbe.find(host) { step -> _detectLog.value = "Testando $step" }
        }
        return if (found != null) {
            updateDraft { it.copy(linkKind = found.kind, port = found.port) }
            Diag.add("detecção de controle em $host: ${found.kind.label} porta ${found.port}")
            "Controle: ${found.kind.label}, porta ${found.port} (respondeu em ${found.millis} ms)."
        } else {
            Diag.add("detecção de controle em $host: nada respondeu")
            "Controle: não achei. Confira o IP, se o celular está na mesma rede da câmera e se o VISCA sobre IP está ligado nela."
        }
    }

    private suspend fun detectVideoNow(host: String, currentUrl: String, user: String, pass: String): String {
        _detectLog.value = "Procurando o vídeo de $host…"
        val port = rtspPortOf(currentUrl)
        val rep = withContext(Dispatchers.IO) {
            RtspProbe.findStreams(host, port, user = user.trim(), pass = pass) { step -> _detectLog.value = "Testando $step" }
        }
        val pick = rep.pick
        return if (pick != null) {
            val url = "rtsp://$host:$port${pick.path}"
            updateDraft { it.copy(rtspUrl = url) }
            val kind = if (pick.isSub) "fluxo secundário (leve)" else "fluxo principal"
            Diag.add("detecção de vídeo em $host: $url ${pick.codec}")
            "Vídeo: $url — $kind" + (if (pick.codec.isNotEmpty()) ", ${pick.codec}" else "") + "."
        } else {
            Diag.add("detecção de vídeo em $host: ${rep.note}")
            "Vídeo: ${rep.note}"
        }
    }

    // ------------------------------------------------------------------ tracking (rastreamento por IA)

    private fun setTrackState(id: String, on: Boolean?) {
        val m = _trackState.value.toMutableMap()
        if (on == null) m.remove(id) else m[id] = on
        _trackState.value = m
    }

    private fun forgetTrack(id: String) {
        trackMisses.remove(id)
        trackNextRead.remove(id)
        if (_trackState.value.containsKey(id)) setTrackState(id, null)
    }

    /**
     * De tempos em tempos lê na câmera se o tracking está ligado, para o botão e a etiqueta TRK mostrarem a verdade
     * mesmo quando alguém liga ou desliga pelo controle remoto ou pela página da câmera. Só vale para as câmeras que
     * sabem informar o estado; nas outras, o botão mostra o que foi mandado por último.
     */
    private fun startTrackWatch() {
        trackJob?.cancel()
        trackJob = viewModelScope.launch {
            while (isActive) {
                for (c in _cameras.value) {
                    if (!isActive) break
                    val inq = if (c.trackEnabled) Tracking.stateInquiry(c.trackKind) else null
                    val l = links[c.id]
                    if (inq == null || l == null) continue
                    if (!l.online) {
                        // sem resposta da câmera: o que estava na tela deixou de valer
                        if (_trackState.value.containsKey(c.id)) setTrackState(c.id, null)
                        continue
                    }
                    if (c.id in _trackBusy.value || engine.isActive()) continue // não atrapalha o comando nem o movimento
                    if (SystemClock.elapsedRealtime() < (trackNextRead[c.id] ?: 0L)) continue
                    val state = withContext(Dispatchers.IO) { Tracking.parseState(c.trackKind, l.inquire(inq, 700L)) }
                    if (links[c.id] !== l || c.id in _trackBusy.value) continue // a conexão foi trocada ou o botão foi tocado
                    if (state != null) {
                        trackMisses[c.id] = 0
                        trackNextRead[c.id] = SystemClock.elapsedRealtime() + TRACK_READ_MS
                        setTrackState(c.id, state)
                    } else {
                        val misses = (trackMisses[c.id] ?: 0) + 1
                        trackMisses[c.id] = misses
                        // câmera que não informa o estado: para de perguntar o tempo todo
                        trackNextRead[c.id] = SystemClock.elapsedRealtime() + if (misses >= 3) 30_000L else 1_500L
                    }
                }
                delay(1000)
            }
        }
    }

    /** Botão TRACKING da tela principal: liga se estava desligado e desliga se estava ligado (câmera selecionada). */
    fun toggleTracking() {
        val cam = selectedCamera() ?: return
        if (!cam.trackEnabled) return
        val camId = cam.id
        if (camId in _trackBusy.value) return
        val link = links[camId]
        if (link == null) {
            toast("Nenhuma câmera conectada")
            return
        }
        val setup = cam.trackSetup
        if (Tracking.command(setup, true) == null || Tracking.command(setup, false) == null) {
            toast("Faltam os comandos de tracking desta câmera. Veja em Ajustes, na câmera, a parte Tracking.")
            return
        }
        val inq = Tracking.stateInquiry(setup.kind)
        val canRead = inq != null && (trackMisses[camId] ?: 0) < 3
        val assumed = _trackState.value[camId]
        _trackBusy.value = _trackBusy.value + camId
        viewModelScope.launch {
            try {
                // lê o estado de verdade antes de decidir (o que está na tela pode estar uns segundos atrasado)
                val real = if (canRead && inq != null) {
                    withContext(Dispatchers.IO) { Tracking.parseState(setup.kind, link.inquire(inq, 700L)) }
                } else {
                    null
                }
                val want = (real ?: assumed) != true
                val verb = if (want) "ligar" else "desligar"
                val r = withContext(Dispatchers.IO) { Tracking.apply(link, setup, want) }
                Diag.add("tracking ${cam.title}: $verb -> ${r.message}")
                val sameLink = links[camId] === link
                if (r.ok) {
                    if (sameLink) setTrackState(camId, r.state)
                    if (r.verified) trackMisses[camId] = 0
                    toast(
                        if (r.verified) {
                            "Tracking ${if (want) "ligado" else "desligado"}"
                        } else {
                            "Tracking: comando de $verb aceito (a câmera não confirma o estado)"
                        },
                    )
                } else {
                    if (r.state != null && sameLink) setTrackState(camId, r.state)
                    // primeira vez numa câmera nova: o tipo padrão pode não ser o dela
                    toast(if (r.notUnderstood) r.message + " Em Ajustes, na câmera, toque em Detectar tracking." else r.message)
                }
            } finally {
                _trackBusy.value = _trackBusy.value - camId
            }
        }
    }

    /**
     * Botão TRK ALL OFF: desliga o tracking de TODAS as câmeras que têm tracking, seja qual for a selecionada. Cada câmera
     * recebe o comando pela sua própria conexão, todas ao mesmo tempo; no fim aparece quantas confirmaram.
     */
    fun trackAllOff() {
        if (_trackAllOffBusy.value) return
        val failed = ArrayList<String>()
        val targets = ArrayList<Triple<PtzCamera, ViscaLink, br.com.tfeventos.ptz.core.TrackSetup>>()
        for (c in _cameras.value) {
            if (!c.trackEnabled) continue
            val l = links[c.id] ?: continue
            if (Tracking.command(c.trackSetup, false) == null) {
                failed.add("${c.title} (sem comando de desligar)")
                continue
            }
            targets.add(Triple(c, l, c.trackSetup))
        }
        if (targets.isEmpty()) {
            toast(if (failed.isEmpty()) "Nenhuma câmera com tracking conectada" else "Falhou: ${failed.joinToString(", ")}")
            return
        }
        val ids = targets.map { it.first.id }.toSet()
        _trackAllOffBusy.value = true
        _trackBusy.value = _trackBusy.value + ids
        viewModelScope.launch {
            try {
                val results = targets.map { (c, link, setup) ->
                    async(Dispatchers.IO) { Triple(c, link, Tracking.apply(link, setup, false)) }
                }.awaitAll()
                for ((c, link, r) in results) {
                    Diag.add("TRK ALL OFF ${c.title}: ${r.message}")
                    val sameLink = links[c.id] === link
                    if (r.ok) {
                        if (sameLink) setTrackState(c.id, false)
                    } else {
                        if (r.state != null && sameLink) setTrackState(c.id, r.state)
                        val why = when {
                            r.silent -> "não respondeu"
                            r.notUnderstood -> "não entendeu o comando"
                            r.state == true -> "continua ligado"
                            else -> "erro"
                        }
                        failed.add("${c.title} ($why)")
                    }
                }
                val total = results.size + failed.count { it.endsWith("(sem comando de desligar)") }
                toast(
                    if (failed.isEmpty()) {
                        if (total == 1) "Tracking desligado (1 câmera)" else "Tracking desligado nas $total câmeras"
                    } else {
                        "Tracking desligado em ${total - failed.size} de $total. Falhou: ${failed.joinToString(", ")}"
                    },
                )
            } finally {
                _trackBusy.value = _trackBusy.value - ids
                _trackAllOffBusy.value = false
            }
        }
    }

    /** Usa a conexão que já existe com a câmera do editor; se não houver (câmera nova ou IP mudou), abre uma só para o teste. */
    private suspend fun <T> withDraftLink(d: PtzCamera, block: (ViscaLink) -> T): T {
        val sig = "${d.host.trim()}|${d.port}|${d.linkKind.name}"
        val existing = links[d.id]
        if (existing != null && linkSig[d.id] == sig) return withContext(Dispatchers.IO) { block(existing) }
        val tmp = ViscaLink(d.host.trim(), d.port, d.linkKind, 0L) { Diag.add(it) }
        try {
            return withContext(Dispatchers.IO) { block(tmp) }
        } finally {
            tmp.close()
        }
    }

    /** Editor: manda LIGAR ou DESLIGAR o tracking com o que está na tela (mesmo sem salvar), para conferir olhando a câmera. */
    fun testTracking(on: Boolean) {
        val d = _draft.value ?: return
        if (d.host.isBlank()) {
            _trackLog.value = "Digite o IP da câmera primeiro."
            return
        }
        if (_detecting.value) return
        _detecting.value = true
        _trackLog.value = "Mandando ${if (on) "LIGAR" else "DESLIGAR"} o tracking…"
        viewModelScope.launch {
            val text = try {
                withDraftLink(d) { link -> Tracking.apply(link, d.trackSetup, on).message }
            } catch (e: Exception) {
                "Não consegui falar com a câmera: ${e.message ?: e.javaClass.simpleName}"
            }
            Diag.add("teste de tracking em ${d.host} (${if (on) "ligar" else "desligar"}): $text")
            _trackLog.value = text
            _detecting.value = false
        }
    }

    /**
     * Editor: descobre qual comando de tracking a câmera aceita. Liga o tracking por um instante para testar e
     * devolve ao que estava (ou deixa desligado se a câmera não informa o estado).
     */
    fun detectTracking() {
        val d = _draft.value ?: return
        if (d.host.isBlank()) {
            _trackLog.value = "Digite o IP da câmera primeiro."
            return
        }
        if (_detecting.value) return
        _detecting.value = true
        _trackLog.value = "Procurando o comando de tracking da câmera…"
        val draftId = d.id
        viewModelScope.launch {
            val res = try {
                withDraftLink(d) { link -> Tracking.detect(link) { step -> _trackLog.value = "Testando $step…" } }
            } catch (e: Exception) {
                null
            }
            if (res == null) {
                _trackLog.value = "Não consegui falar com a câmera. Confira o IP, a porta e o jeito de controle."
            } else {
                val k = res.kind
                // só mexe no cadastro se ainda for a mesma câmera aberta no editor
                if (k != null && _draft.value?.id == draftId) updateDraft { it.copy(trackKind = k, trackEnabled = true) }
                Diag.add("detecção de tracking em ${d.host}: ${res.lines.joinToString(" | ")}")
                _trackLog.value = res.text()
            }
            _detecting.value = false
        }
    }

    // ------------------------------------------------------------------ avisos e diagnóstico

    fun toast(text: String) {
        _message.value = text
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            delay(3000)
            _message.value = ""
        }
    }

    fun diagnostics(): String {
        val sb = StringBuilder()
        sb.append("TF PTZ 1.0\n")
        sb.append("Aparelho: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
        val s = _settings.value
        sb.append("Ajustes: predefinições=${if (s.presetMode == AppSettings.PRESETS_APP) "no app" else "na câmera"}, ")
        sb.append("baixa latência=${s.lowLatency}, vídeo=${s.videoEnabled}, Wi-Fi fixo=${s.bindWifi}\n")
        sb.append("Joystick: ${s.tuning}\n\n")
        for (c in _cameras.value) {
            val shownUrl = c.rtspUrl.ifBlank { "(sem vídeo)" }
            sb.append("Câmera ${c.title}: ${c.host} ${c.linkKind.label} porta ${c.port}, vídeo $shownUrl")
            sb.append(if (c.rtspUser.isNotBlank()) " (com usuário/senha)" else "")
            sb.append(", RTP por ${if (c.rtpTcp) "TCP" else "UDP"}\n")
            val l = links[c.id]
            if (l != null) sb.append("   ").append(l.stats()).append(if (l.online) "  [online]" else "  [offline]").append('\n')
            if (c.trackEnabled) {
                val st = _trackState.value[c.id]
                val stText = if (st == null) "desconhecido" else if (st) "ligado" else "desligado"
                sb.append("   tracking: ${c.trackKind.label}, estado $stText")
                if (c.trackKind == TrackKind.CUSTOM) {
                    sb.append(", liga=${c.trackOnHex.ifBlank { "-" }} desliga=${c.trackOffHex.ifBlank { "-" }}")
                }
                sb.append('\n')
            } else {
                sb.append("   tracking: sem botão nesta câmera\n")
            }
        }
        sb.append("\nVídeo: ${_previewStatus.value}\n\nRegistro:\n")
        sb.append(Diag.dump())
        return sb.toString()
    }

    companion object {
        /** Quantas câmeras cabem nas teclas da tela principal. */
        const val MAX_CAMERAS = 8

        /** De quanto em quanto tempo ler o estado do tracking de uma câmera que informa. */
        private const val TRACK_READ_MS = 2800L
    }
}
