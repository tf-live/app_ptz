// Testes do "núcleo" do app (VISCA, conexão, motor do joystick, detecção), sem Android.
// Rodam contra a câmera de mentira (tools/mock_camera.py). Veja tools/run_core_tests.sh.

import br.com.tfeventos.ptz.core.ControlProbe
import br.com.tfeventos.ptz.core.LinkKind
import br.com.tfeventos.ptz.core.PtzEngine
import br.com.tfeventos.ptz.core.PtzOut
import br.com.tfeventos.ptz.core.RtspProbe
import br.com.tfeventos.ptz.core.TrackKind
import br.com.tfeventos.ptz.core.TrackSetup
import br.com.tfeventos.ptz.core.Tracking
import br.com.tfeventos.ptz.core.Tuning
import br.com.tfeventos.ptz.core.Visca
import br.com.tfeventos.ptz.core.ViscaLink
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.system.exitProcess

private var passed = 0
private var failed = 0
private val failures = ArrayList<String>()

private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) {
        passed++
        println("  ok      $name")
    } else {
        failed++
        failures.add(name)
        println("  FALHOU  $name" + if (detail.isNotEmpty()) "   -> $detail" else "")
    }
}

private fun section(title: String) = println("\n== $title")

private fun hex(b: ByteArray?): String = if (b == null) "null" else Visca.hex(b)

private fun bytes(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }

private fun freePort(): Int = ServerSocket(0).use { it.localPort }

// ---------------------------------------------------------------------- ajudantes para ler os comandos do motor

private val PtzOut.text: String get() = Visca.hex(bytes)

private fun PtzOut.isPanTilt() = bytes.size == 9 && bytes[1].toInt() == 0x01 && bytes[2].toInt() == 0x06 && bytes[3].toInt() == 0x01

private fun PtzOut.isPtStop() = text == "81 01 06 01 01 01 03 03 FF"

private fun PtzOut.panSpeed() = bytes[4].toInt() and 0xFF

private fun PtzOut.tiltSpeed() = bytes[5].toInt() and 0xFF

private fun PtzOut.panDir() = when (bytes[6].toInt()) {
    1 -> -1
    2 -> 1
    else -> 0
}

private fun PtzOut.tiltDir() = when (bytes[7].toInt()) {
    1 -> 1
    2 -> -1
    else -> 0
}

private fun PtzOut.isZoom() = bytes.size == 6 && bytes[1].toInt() == 0x01 && bytes[2].toInt() == 0x04 && bytes[3].toInt() == 0x07

private fun PtzOut.zoomLevel(): Int {
    val v = bytes[4].toInt() and 0xFF
    return when {
        v == 0 -> 0
        (v and 0xF0) == 0x20 -> (v and 0x0F) + 1
        else -> -((v and 0x0F) + 1)
    }
}

/** Relógio de mentira: roda o motor passo a passo e guarda tudo que ele mandou enviar. */
private class Sim(val engine: PtzEngine) {
    var now = 1_000L
    val sent = ArrayList<PtzOut>()

    fun run(ms: Long) {
        var t = 0L
        while (t < ms) {
            now += PtzEngine.TICK_MS
            t += PtzEngine.TICK_MS
            sent.addAll(engine.tick(now))
        }
    }

    /** Só os comandos de pan/tilt que MOVEM (sem os de parar). */
    val moves: List<PtzOut> get() = sent.filter { it.isPanTilt() && !it.isPtStop() }
    val stops: List<PtzOut> get() = sent.filter { it.isPtStop() }
    val zooms: List<PtzOut> get() = sent.filter { it.isZoom() }
}

// ---------------------------------------------------------------------- câmera de mentira

private class Mock(
    script: String,
    val log: File,
    val tcp: Int = 0,
    val udp: Int = 0,
    val sony: Int = 0,
    val rtsp: Int = 0,
    rtspPaths: String = "/live/av1,/live/av0",
    track: String = "none",
    trackStart: String = "off",
) {
    private val proc: Process

    init {
        val cmd = ArrayList<String>()
        cmd.addAll(listOf("python3", "-I", script, "--log", log.absolutePath, "--rtsp-paths", rtspPaths))
        cmd.addAll(listOf("--track", track, "--track-start", trackStart))
        if (tcp != 0) cmd.addAll(listOf("--tcp", tcp.toString()))
        if (udp != 0) cmd.addAll(listOf("--udp", udp.toString()))
        if (sony != 0) cmd.addAll(listOf("--sony", sony.toString()))
        if (rtsp != 0) cmd.addAll(listOf("--rtsp", rtsp.toString()))
        proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        var line: String? = null
        val reader = BufferedReader(InputStreamReader(proc.inputStream))
        val t = thread(isDaemon = true) { line = reader.readLine() }
        t.join(8000)
        if (line?.trim() != "pronto") {
            proc.destroy()
            throw IllegalStateException("a câmera de mentira não ficou pronta (saída: $line)")
        }
    }

    fun lines(): List<String> = if (log.exists()) log.readLines() else emptyList()

    fun stop() {
        proc.destroy()
        proc.waitFor(3, TimeUnit.SECONDS)
    }
}

// ---------------------------------------------------------------------- 1. VISCA

private fun testVisca() {
    section("Visca: montagem dos comandos e leitura das respostas")
    check("pan direita + tilt cima", Visca.hex(Visca.panTilt(10, 5, 1, 1)) == "81 01 06 01 0A 05 02 01 FF")
    check("pan esquerda + tilt baixo", Visca.hex(Visca.panTilt(3, 3, -1, -1)) == "81 01 06 01 03 03 01 02 FF")
    check("velocidades fora do limite são corrigidas", Visca.hex(Visca.panTilt(0, 99, 1, 0)) == "81 01 06 01 01 14 02 03 FF")
    check("parar pan/tilt", Visca.hex(Visca.panTiltStop()) == "81 01 06 01 01 01 03 03 FF")
    check("zoom parar", Visca.hex(Visca.zoom(0)) == "81 01 04 07 00 FF")
    check("zoom aproximar nível 1 e 8", Visca.hex(Visca.zoom(1)) == "81 01 04 07 20 FF" && Visca.hex(Visca.zoom(8)) == "81 01 04 07 27 FF")
    check("zoom afastar nível 3", Visca.hex(Visca.zoom(-3)) == "81 01 04 07 32 FF")
    check("zoom fora do limite é corrigido", Visca.hex(Visca.zoom(99)) == "81 01 04 07 27 FF" && Visca.hex(Visca.zoom(-99)) == "81 01 04 07 37 FF")
    check("home", Visca.hex(Visca.home()) == "81 01 06 04 FF")
    check(
        "posição absoluta (com sinal)",
        Visca.hex(Visca.absolutePanTilt(8, 8, 0x0100, -0x0100)) == "81 01 06 02 08 08 00 01 00 00 0F 0F 00 00 FF",
    )
    check("zoom direto", Visca.hex(Visca.zoomDirect(0x1234)) == "81 01 04 47 01 02 03 04 FF")
    check("predefinição: chamar e gravar", Visca.hex(Visca.presetRecall(3)) == "81 01 04 3F 02 03 FF" && Visca.hex(Visca.presetSet(0)) == "81 01 04 3F 01 00 FF")
    check("predefinição fora do limite", Visca.hex(Visca.presetRecall(300)) == "81 01 04 3F 02 FE FF")
    check(
        "foco",
        Visca.hex(Visca.focusAuto()) == "81 01 04 38 02 FF" && Visca.hex(Visca.focusManual()) == "81 01 04 38 03 FF" &&
            Visca.hex(Visca.focusOnePush()) == "81 01 04 18 01 FF" && Visca.hex(Visca.focusFar()) == "81 01 04 08 02 FF" &&
            Visca.hex(Visca.focusNear()) == "81 01 04 08 03 FF" && Visca.hex(Visca.focusStop()) == "81 01 04 08 00 FF",
    )
    check(
        "perguntas",
        Visca.hex(Visca.inqPower()) == "81 09 04 00 FF" && Visca.hex(Visca.inqPanTilt()) == "81 09 06 12 FF" &&
            Visca.hex(Visca.inqZoom()) == "81 09 04 47 FF",
    )

    val pt = Visca.parsePanTilt(bytes(0x90, 0x50, 0x00, 0x01, 0x00, 0x00, 0x0F, 0x0F, 0x00, 0x00, 0xFF))
    check("lê posição pan/tilt (com sinal)", pt != null && pt[0] == 256 && pt[1] == -256, pt?.toList().toString())
    check("lê zoom", Visca.parseZoom(bytes(0x90, 0x50, 0x01, 0x02, 0x03, 0x04, 0xFF)) == 0x1234)
    check(
        "respostas inválidas viram null",
        Visca.parsePanTilt(null) == null && Visca.parsePanTilt(bytes(0x90, 0x41, 0xFF)) == null &&
            Visca.parseZoom(bytes(0x90, 0x60, 0x02, 0xFF)) == null && Visca.parseZoom(null) == null,
    )
}

// ---------------------------------------------------------------------- 2. motor do joystick

private fun testEngine() {
    section("Motor do joystick")

    run {
        val s = Sim(PtzEngine())
        s.run(2000)
        check("parado: não manda nada", s.sent.isEmpty() && !s.engine.isActive())
    }

    run {
        val s = Sim(PtzEngine())
        s.engine.stick(1f, 0f)
        s.run(3000)
        val m = s.moves
        check("joystick todo para a direita: começa para a direita", m.isNotEmpty() && m.first().panDir() == 1, m.firstOrNull()?.text ?: "")
        check("começo suave (primeira velocidade baixa)", m.isNotEmpty() && m.first().panSpeed() <= 8, "primeira=${m.firstOrNull()?.panSpeed()}")
        check("chega na velocidade máxima de pan (0x18)", m.isNotEmpty() && m.last().panSpeed() == Visca.PAN_MAX, "última=${m.lastOrNull()?.panSpeed()}")
        check("a velocidade só sobe durante a partida", m.zipWithNext().all { (a, b) -> b.panSpeed() >= a.panSpeed() })
        val maxJump = m.zipWithNext().maxOfOrNull { (a, b) -> b.panSpeed() - a.panSpeed() } ?: 0
        check("nenhum 'tranco' maior que 6 níveis entre dois comandos", maxJump <= 6, "maior salto=$maxJump")
        check("tilt fica parado", m.all { it.tiltDir() == 0 })
        check("movimento não é marcado como importante (pode ser descartado se ficar velho)", m.none { it.important })
        check("quantidade de comandos razoável em 3 s (no máximo ~8 por segundo)", s.sent.size in 8..24, "enviados=${s.sent.size}")
        check("partida macia: as 3 primeiras velocidades sobem de 1 em 1 (1, 2, 3)", m.size >= 3 && m.take(3).map { it.panSpeed() } == listOf(1, 2, 3), m.take(5).map { it.panSpeed() }.toString())
        val toMax = m.indexOfFirst { it.panSpeed() == Visca.PAN_MAX }
        check("chega no máximo em menos de 1 s (macio, mas sem moleza)", toMax in 1..19, "comandos até o máximo=$toMax")

        // soltar o dedo
        s.sent.clear()
        s.engine.releaseStick()
        s.run(2000)
        val down = s.moves
        check("ao soltar: a velocidade desce em degraus, sem parar de vez", down.isNotEmpty() && down.zipWithNext().all { (a, b) -> b.panSpeed() < a.panSpeed() }, down.map { it.panSpeed() }.toString())
        check("ao soltar: o último degrau antes de parar é bem baixo (chegada macia)", down.isNotEmpty() && down.last().panSpeed() <= 2, down.map { it.panSpeed() }.toString())
        check("ao soltar: para em menos de meio segundo (a imagem não 'escorrega')", down.size <= 9, "degraus=${down.size}")
        check("ao soltar: manda parar 3 vezes (a 1ª + 2 de garantia para UDP)", s.stops.size == 3, "paradas=${s.stops.size}")
        check("parar é importante (nunca descartado)", s.stops.all { it.important })
        check("depois de parar o motor fica quieto", !s.engine.isActive())
        s.sent.clear()
        s.run(1000)
        check("e não manda mais nada", s.sent.isEmpty())
    }

    run {
        val s = Sim(PtzEngine())
        s.engine.stick(1f, 0f)
        s.run(1000)
        s.sent.clear()
        s.run(2000)
        check("velocidade constante: repete o comando a cada ~400 ms (câmera não esquece)", s.moves.size in 4..6, "repetições=${s.moves.size}")
    }

    run {
        val s = Sim(PtzEngine())
        s.engine.stick(1f, 0f)
        s.run(1500)
        s.engine.stick(-1f, 0f)
        s.run(2500)
        val seq = s.sent.filter { it.isPanTilt() }.map { if (it.isPtStop()) 0 else it.panDir() }
        val flips = seq.zipWithNext().count { (a, b) -> a * b < 0 }
        check("inverter o joystick: passa por parar, nunca vira de direita para esquerda direto", flips == 0 && seq.contains(1) && seq.contains(-1) && seq.contains(0), seq.toString())
    }

    run {
        val s = Sim(PtzEngine())
        s.engine.stick(0.05f, 0.05f)
        s.run(1000)
        check("folga do centro: 5% de toque não move a câmera", s.sent.isEmpty())
    }

    run {
        val s = Sim(PtzEngine())
        s.engine.stick(0.5f, 0f)
        s.run(3000)
        val v = s.moves.lastOrNull()?.panSpeed() ?: -1
        check("curva suave: metade do curso = velocidade baixa", v in 3..6, "velocidade=$v")
    }

    run {
        val s0 = Sim(PtzEngine(Tuning(smooth = 0f)))
        val s1 = Sim(PtzEngine(Tuning(smooth = 1f)))
        s0.engine.stick(1f, 0f)
        s1.engine.stick(1f, 0f)
        s0.run(100)
        s1.run(100)
        val a = s0.moves.first().panSpeed()
        val b = s1.moves.first().panSpeed()
        check("'Suavidade' muda a partida: seco arranca mais forte que macio", a > b && b <= 2, "seco=$a macio=$b")
    }

    run {
        val s = Sim(PtzEngine(Tuning(lockH = true)))
        s.engine.stick(0.5f, 1f)
        s.run(1500)
        check("trava horizontal: ignora o vertical", s.moves.isNotEmpty() && s.moves.all { it.tiltDir() == 0 })
    }

    run {
        val s = Sim(PtzEngine(Tuning(lockV = true)))
        s.engine.stick(1f, 0.5f)
        s.run(1500)
        check("trava vertical: ignora o horizontal", s.moves.isNotEmpty() && s.moves.all { it.panDir() == 0 } && s.moves.any { it.tiltDir() == 1 })
    }

    run {
        val s = Sim(PtzEngine(Tuning(invertPan = true)))
        s.engine.stick(1f, 0f)
        s.run(500)
        check("inverter pan: direita vira esquerda", s.moves.isNotEmpty() && s.moves.all { it.panDir() == -1 })
        val t = Sim(PtzEngine(Tuning(invertTilt = true)))
        t.engine.stick(0f, 1f)
        t.run(500)
        check("inverter tilt: cima vira baixo", t.moves.isNotEmpty() && t.moves.all { it.tiltDir() == -1 })
    }

    run {
        val s = Sim(PtzEngine())
        s.engine.stick(1f, 0.1f)
        s.run(1500)
        check("imã de eixo: quase reto na horizontal não 'escorrega' na vertical", s.moves.isNotEmpty() && s.moves.all { it.tiltDir() == 0 })
        val d = Sim(PtzEngine())
        d.engine.stick(1f, 0.6f)
        d.run(1500)
        check("diagonal de verdade move os dois eixos", d.moves.any { it.panDir() == 1 && it.tiltDir() == 1 })
        val f = Sim(PtzEngine(Tuning(axisSnap = false)))
        f.engine.stick(1f, 0.1f)
        f.run(1500)
        check("sem o imã de eixo o tilt se mexe", f.moves.any { it.tiltDir() == 1 })
    }

    run {
        val s = Sim(PtzEngine())
        s.engine.zoom(1f)
        s.run(2500)
        val z = s.zooms
        check("zoom: começa devagar", z.isNotEmpty() && z.first().zoomLevel() in 1..3, "primeiro=${z.firstOrNull()?.zoomLevel()}")
        check("zoom: chega no nível 8", z.isNotEmpty() && z.last().zoomLevel() == Visca.ZOOM_LEVELS)
        s.sent.clear()
        s.engine.releaseZoom()
        s.run(2000)
        val stops = s.zooms.filter { it.zoomLevel() == 0 }
        check("zoom: ao soltar, desce e para 3 vezes", stops.size == 3 && stops.all { it.important }, "paradas=${stops.size}")
        check("zoom: motor quieto depois", !s.engine.isActive())
    }

    run {
        val e = PtzEngine()
        check("stopIfActive parado não manda nada (não atrapalha uma predefinição em andamento)", e.stopIfActive().isEmpty())
        val s = Sim(e)
        e.stick(1f, 0.6f)
        e.zoom(-1f)
        s.run(600)
        val stop = e.stopIfActive()
        check("stopIfActive em movimento: manda parar pan/tilt e zoom (duas vezes)", stop.size == 4 && stop.all { it.important }, stop.map { it.text }.toString())
        check("e deixa o motor parado", !e.isActive())
        s.sent.clear()
        s.run(500)
        check("sem comandos depois do stopIfActive", s.sent.isEmpty())
    }

    run {
        val s = Sim(PtzEngine(Tuning(panPct = 50)))
        s.engine.stick(1f, 0f)
        s.run(3000)
        check("limite de velocidade de pan em 50%", s.moves.last().panSpeed() == Visca.PAN_MAX / 2, "velocidade=${s.moves.last().panSpeed()}")
    }
}

// ---------------------------------------------------------------------- 3. conexão

private fun testLinks(script: String, tmp: File) {
    section("Conexão VISCA contra a câmera de mentira")
    val m = Mock(script, File(tmp, "links.log"), tcp = freePort(), udp = freePort(), sony = freePort())
    try {
        // ---- TCP
        val tcp = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        tcp.send(Visca.panTilt(10, 5, 1, 0))
        tcp.send(Visca.panTiltStop())
        val power = tcp.inquire(Visca.inqPower())
        check("TCP: responde 'ligada'", hex(power) == "90 50 02 FF", hex(power))
        var lines = m.lines()
        val iMove = lines.indexOf("TCP 81 01 06 01 0A 05 02 03 FF")
        val iStop = lines.indexOf("TCP 81 01 06 01 01 01 03 03 FF")
        check("TCP: o movimento chegou", iMove >= 0, lines.toString())
        check("TCP: o 'parar' chegou depois do movimento (ordem mantida)", iMove >= 0 && iStop > iMove)

        tcp.send(Visca.absolutePanTilt(8, 8, 500, -300))
        tcp.send(Visca.zoomDirect(0x2000))
        val pos = Visca.parsePanTilt(tcp.inquire(Visca.inqPanTilt()))
        check("TCP: posição lida de volta (500, -300)", pos != null && pos[0] == 500 && pos[1] == -300, pos?.toList().toString())
        val zoom = Visca.parseZoom(tcp.inquire(Visca.inqZoom()))
        check("TCP: zoom lido de volta", zoom == 0x2000, zoom.toString())
        check("TCP: aparece online", tcp.online)

        val badA = AtomicInteger()
        val badB = AtomicInteger()
        val ta = thread { repeat(25) { if (Visca.parsePanTilt(tcp.inquire(Visca.inqPanTilt(), 2000L)) == null) badA.incrementAndGet() } }
        val tb = thread { repeat(25) { if (Visca.parseZoom(tcp.inquire(Visca.inqZoom(), 2000L)) == null) badB.incrementAndGet() } }
        ta.join(20000)
        tb.join(20000)
        check("TCP: duas threads perguntando ao mesmo tempo não misturam as respostas", badA.get() == 0 && badB.get() == 0, "erros A=${badA.get()} B=${badB.get()}")
        tcp.close()

        // ---- UDP
        val udp = ViscaLink("127.0.0.1", m.udp, LinkKind.UDP_RAW, heartbeatMs = 0L)
        val up = udp.inquire(Visca.inqPower())
        check("UDP: responde 'ligada'", hex(up) == "90 50 02 FF", hex(up))
        udp.send(Visca.home())
        Thread.sleep(200)
        check("UDP: comando chegou", m.lines().contains("UDP 81 01 06 04 FF"))
        udp.close()

        // ---- Sony
        val sony = ViscaLink("127.0.0.1", m.sony, LinkKind.UDP_SONY, heartbeatMs = 0L)
        val sp = sony.inquire(Visca.inqPower())
        check("Sony: responde 'ligada'", hex(sp) == "90 50 02 FF", hex(sp))
        sony.send(Visca.panTilt(4, 4, -1, 1))
        sony.send(Visca.panTiltStop())
        Thread.sleep(250)
        lines = m.lines()
        check("Sony: a contagem foi zerada ao abrir", lines.contains("SONY RESET seq=0"))
        check("Sony: 1º pacote tem contagem 1", lines.contains("SONY seq=1 81 09 04 00 FF"), lines.filter { it.startsWith("SONY") }.toString())
        check(
            "Sony: pacotes seguintes contam 2 e 3",
            lines.contains("SONY seq=2 81 01 06 01 04 04 01 01 FF") && lines.contains("SONY seq=3 81 01 06 01 01 01 03 03 FF"),
        )
        sony.close()

        // ---- fechar esperando a fila
        val g = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        g.send(Visca.focusOnePush())
        g.send(Visca.focusStop())
        g.closeGracefully(800L)
        Thread.sleep(200)
        lines = m.lines()
        check("closeGracefully: o que estava na fila saiu antes de fechar", lines.contains("TCP 81 01 04 18 01 FF") && lines.contains("TCP 81 01 04 08 00 FF"))

        // ---- batimento
        val hb = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 300L)
        hb.start()
        Thread.sleep(1500)
        check("batimento: a câmera aparece online sozinha", hb.online, hb.stats())
        hb.close()
    } finally {
        m.stop()
    }

    // ---- porta fechada
    val dead = ViscaLink("127.0.0.1", freePort(), LinkKind.TCP_RAW, heartbeatMs = 0L)
    val t0 = System.nanoTime()
    val r = dead.inquire(Visca.inqPower(), 3000L)
    val dt = (System.nanoTime() - t0) / 1_000_000
    check("porta fechada: devolve null sem esperar o tempo todo", r == null && dt < 1500, "demorou $dt ms")
    check("porta fechada: guarda o erro", dead.lastError.isNotEmpty(), "erro='${dead.lastError}'")
    check("porta fechada: não aparece online", !dead.online)
    dead.close()

    // ---- câmera some e volta
    val port = freePort()
    val b1 = Mock(script, File(tmp, "b1.log"), tcp = port)
    val link = ViscaLink("127.0.0.1", port, LinkKind.TCP_RAW, heartbeatMs = 300L)
    link.start()
    Thread.sleep(1200)
    check("câmera ligada: online", link.online, link.stats())
    b1.stop()
    Thread.sleep(5000)
    check("câmera desligada: fica offline", !link.online, link.stats())
    val b2 = Mock(script, File(tmp, "b2.log"), tcp = port)
    try {
        Thread.sleep(1800)
        check("câmera volta: reconecta sozinha e fica online", link.online, link.stats())
        link.send(Visca.home())
        Thread.sleep(300)
        check("câmera volta: comandos chegam de novo", b2.lines().contains("TCP 81 01 06 04 FF"), b2.lines().toString())
    } finally {
        link.close()
        b2.stop()
    }
}

// ---------------------------------------------------------------------- 4. detecção

private fun testProbes(script: String, tmp: File) {
    section("Detecção automática (controle e vídeo)")
    val closed = freePort()
    val mu = Mock(script, File(tmp, "probe1.log"), udp = freePort(), rtsp = freePort())
    try {
        val tried = ArrayList<String>()
        val found = ControlProbe.find("127.0.0.1", listOf(LinkKind.TCP_RAW to closed, LinkKind.UDP_RAW to mu.udp), 600L) { tried.add(it) }
        check("controle: acha o UDP quando o TCP não existe", found != null && found.kind == LinkKind.UDP_RAW && found.port == mu.udp, found?.kind.toString())
        check("controle: avisou o que estava tentando", tried.size == 2, tried.toString())
        val none = ControlProbe.find("127.0.0.1", listOf(LinkKind.TCP_RAW to closed), 500L)
        check("controle: não acha nada se ninguém responde", none == null)

        val rep = RtspProbe.findStreams("127.0.0.1", port = mu.rtsp, timeoutMs = 800)
        check("vídeo: alcançou a câmera", rep.reachable, rep.note)
        check("vídeo: escolheu o fluxo secundário /live/av1", rep.pick?.path == "/live/av1" && rep.pick?.isSub == true, rep.pick?.path ?: "nenhum")
        check("vídeo: reconheceu H.264", rep.pick?.codec == "H.264", rep.pick?.codec ?: "")
        check("vídeo: viu que o principal /live/av0 também existe", rep.results.any { it.path == "/live/av0" && it.ok })
        check("vídeo: caminhos que não existem dão 404", rep.results.any { it.path == "/2" && it.code == 404 })

        val auth = RtspProbe.findStreams("127.0.0.1", port = mu.rtsp, paths = listOf("/auth" to true), timeoutMs = 800)
        check("vídeo: câmera com senha e sem senha informada → avisa", auth.pick == null && auth.note.contains("pede usuário e senha"), auth.note)

        fun withPass(path: String, pass: String) =
            RtspProbe.findStreams("127.0.0.1", port = mu.rtsp, paths = listOf(path to true), timeoutMs = 800, user = "admin", pass = pass)
        check("vídeo: senha Basic aceita", withPass("/basic", "1234").pick?.authUsed == "Basic", withPass("/basic", "1234").note)
        check("vídeo: senha Digest aceita", withPass("/digest", "1234").pick?.authUsed == "Digest", withPass("/digest", "1234").note)
        check("vídeo: senha Digest com qop aceita", withPass("/digestqop", "1234").pick?.authUsed == "Digest", withPass("/digestqop", "1234").note)
        val bad = withPass("/digest", "errada")
        check("vídeo: senha errada → avisa que recusou", bad.pick == null && bad.note.contains("recusou"), bad.note)
        val needs = RtspProbe.findStreams("127.0.0.1", port = mu.rtsp, paths = listOf("/basic" to true), timeoutMs = 800)
        check("vídeo: Basic sem senha informada → avisa que precisa", needs.pick == null && needs.note.contains("pede usuário e senha"), needs.note)
    } finally {
        mu.stop()
    }

    val ms = Mock(script, File(tmp, "probe2.log"), sony = freePort(), rtsp = freePort(), rtspPaths = "/live/av0")
    try {
        val f = ControlProbe.find(
            "127.0.0.1",
            listOf(LinkKind.TCP_RAW to closed, LinkKind.UDP_RAW to freePort(), LinkKind.UDP_SONY to ms.sony),
            600L,
        )
        check("controle: acha o jeito Sony", f != null && f.kind == LinkKind.UDP_SONY, f?.kind.toString())
        val rep = RtspProbe.findStreams("127.0.0.1", port = ms.rtsp, timeoutMs = 800)
        check("vídeo: só existe o principal → usa o principal", rep.pick?.path == "/live/av0" && rep.pick?.isSub == false, rep.pick?.path ?: "nenhum")
    } finally {
        ms.stop()
    }

    val t0 = System.nanoTime()
    val off = RtspProbe.findStreams("127.0.0.1", port = freePort(), timeoutMs = 500)
    val dt = (System.nanoTime() - t0) / 1_000_000
    check("vídeo: porta fechada → avisa e não insiste nos outros caminhos", !off.reachable && off.pick == null && off.note.isNotEmpty() && dt < 1500, "demorou $dt ms")
}

// ---------------------------------------------------------------------- 5. tudo junto

private fun testIntegration(script: String, tmp: File) {
    section("Do dedo até a câmera: motor + conexão juntos (tempo real)")
    val m = Mock(script, File(tmp, "integ.log"), tcp = freePort())
    try {
        val link = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        val engine = PtzEngine()

        fun loop(ms: Long) {
            val end = System.nanoTime() + ms * 1_000_000
            var next = System.nanoTime()
            while (System.nanoTime() < end) {
                val now = ViscaLink.now()
                for (o in engine.tick(now)) link.send(o.bytes, if (o.important) 0L else 300L)
                next += PtzEngine.TICK_MS * 1_000_000
                val wait = (next - System.nanoTime()) / 1_000_000
                if (wait > 0) Thread.sleep(wait)
            }
        }

        engine.stick(1f, 0f)
        loop(1800)
        engine.releaseStick()
        loop(1500)
        link.closeGracefully(600L)
        Thread.sleep(200)

        val lines = m.lines().filter { it.startsWith("TCP 81 01 06 01") }
        val speeds = lines.filter { it != "TCP 81 01 06 01 01 01 03 03 FF" }.map { it.split(" ")[5].toInt(16) }
        val stops = lines.count { it == "TCP 81 01 06 01 01 01 03 03 FF" }
        check("a câmera recebeu a partida suave (1º comando lento)", speeds.isNotEmpty() && speeds.first() <= 8, speeds.toString())
        check("a câmera chegou na velocidade máxima", speeds.contains(Visca.PAN_MAX), speeds.toString())
        check("a câmera recebeu a parada 3 vezes", stops == 3, "paradas=$stops")
        check("o último comando que a câmera recebeu foi PARAR", lines.isNotEmpty() && lines.last() == "TCP 81 01 06 01 01 01 03 03 FF", lines.lastOrNull() ?: "")
    } finally {
        m.stop()
    }
}

// ---------------------------------------------------------------------- 5. Tracking

private fun testTracking(script: String, tmp: File) {
    section("Tracking: comandos, leitura do estado e detecção do tipo")

    check("tipo A: liga e desliga", hex(Tracking.command(TrackSetup(TrackKind.A), true)) == "81 0A 11 54 02 FF" &&
        hex(Tracking.command(TrackSetup(TrackKind.A), false)) == "81 0A 11 54 03 FF")
    check("tipo B: liga e desliga", hex(Tracking.command(TrackSetup(TrackKind.B), true)) == "81 0A 11 A3 01 FF" &&
        hex(Tracking.command(TrackSetup(TrackKind.B), false)) == "81 0A 11 A3 00 FF")
    val custom = TrackSetup(TrackKind.CUSTOM, "81 0a 01 32 00 00 02 00 ff", "0x81, 0x0A, 0x01, 0x32, 0x00, 0x00, 0x03, 0x00, 0xFF")
    check("outro: aceita minúsculas, vírgulas e 0x", hex(Tracking.command(custom, true)) == "81 0A 01 32 00 00 02 00 FF" &&
        hex(Tracking.command(custom, false)) == "81 0A 01 32 00 00 03 00 FF")
    check("outro: aceita tudo junto, sem espaços", hex(Tracking.parseHex("810A115402FF")) == "81 0A 11 54 02 FF")
    check("outro: rejeita sem FF no fim", Tracking.parseHex("81 0A 11 54 02") == null)
    check("outro: rejeita sem 81 no começo", Tracking.parseHex("01 0A 11 54 02 FF") == null)
    check("outro: rejeita FF no meio", Tracking.parseHex("81 0A FF 54 02 FF") == null)
    check("outro: rejeita vazio e texto", Tracking.parseHex("") == null && Tracking.parseHex("ligar tracking") == null)
    check("outro: rejeita número de dígitos quebrado", Tracking.parseHex("81 0A 115 FF") == null)
    check("outro sem comando preenchido: não existe comando", Tracking.command(TrackSetup(TrackKind.CUSTOM), true) == null)
    check("tipo C: liga e desliga", hex(Tracking.command(TrackSetup(TrackKind.C), true)) == "81 0A 01 32 00 00 02 01 FF" &&
        hex(Tracking.command(TrackSetup(TrackKind.C), false)) == "81 0A 01 32 00 00 02 00 FF")
    check("pergunta de estado: A e B iguais, C diferente, Outro não tem",
        hex(Tracking.stateInquiry(TrackKind.A)) == "81 09 7E 11 54 FF" && hex(Tracking.stateInquiry(TrackKind.B)) == "81 09 7E 11 54 FF" &&
            hex(Tracking.stateInquiry(TrackKind.C)) == "81 09 01 32 FF" && Tracking.stateInquiry(TrackKind.CUSTOM) == null)
    check("estado A/B: ligado e desligado", Tracking.parseState(TrackKind.A, bytes(0x90, 0x50, 0x02, 0xFF)) == true &&
        Tracking.parseState(TrackKind.B, bytes(0x90, 0x50, 0x03, 0xFF)) == false)
    check("estado A/B: erro, lixo ou nada = não sei", Tracking.parseState(TrackKind.A, bytes(0x90, 0x60, 0x02, 0xFF)) == null &&
        Tracking.parseState(TrackKind.A, null) == null && Tracking.parseState(TrackKind.A, bytes(0x90, 0x50, 0x07, 0xFF)) == null)
    check("estado C: 0 = desligado, 1 a 4 = ligado, 5 = não sei", Tracking.parseState(TrackKind.C, bytes(0x90, 0x50, 0x00, 0xFF)) == false &&
        Tracking.parseState(TrackKind.C, bytes(0x90, 0x50, 0x01, 0xFF)) == true && Tracking.parseState(TrackKind.C, bytes(0x90, 0x50, 0x04, 0xFF)) == true &&
        Tracking.parseState(TrackKind.C, bytes(0x90, 0x50, 0x05, 0xFF)) == null)
    check("o mesmo byte quer dizer coisas diferentes: 03 = desligado no A, ligado (modo 3) no C",
        Tracking.parseState(TrackKind.A, bytes(0x90, 0x50, 0x03, 0xFF)) == false && Tracking.parseState(TrackKind.C, bytes(0x90, 0x50, 0x03, 0xFF)) == true)
    check("estado: resposta de pan/tilt (maior) não vale como estado", Tracking.parseState(TrackKind.C, bytes(0x90, 0x50, 0x00, 0x01, 0xFF)) == null)
    check("outro: nunca tem leitura de estado", Tracking.parseState(TrackKind.CUSTOM, bytes(0x90, 0x50, 0x02, 0xFF)) == null)

    // ---- câmera tipo A que informa o estado
    run {
        val m = Mock(script, File(tmp, "trk_a.log"), tcp = freePort(), track = "A")
        val l = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        try {
            val s = TrackSetup(TrackKind.A)
            val on = Tracking.apply(l, s, true)
            check("tipo A: liga e a câmera confirma", on.ok && on.verified && on.state == true, on.message)
            val st = Tracking.parseState(TrackKind.A, l.inquire(Tracking.stateInquiry(TrackKind.A)!!))
            check("tipo A: a leitura do estado diz ligado", st == true)
            val off = Tracking.apply(l, s, false)
            check("tipo A: desliga e a câmera confirma", off.ok && off.verified && off.state == false, off.message)
            val lines = m.lines()
            val iOn = lines.indexOf("TCP 81 0A 11 54 02 FF")
            val iOff = lines.indexOf("TCP 81 0A 11 54 03 FF")
            check("tipo A: os comandos certos chegaram, na ordem", iOn >= 0 && iOff > iOn, lines.toString())
            val wrong = Tracking.apply(l, TrackSetup(TrackKind.B), true)
            check("tipo B numa câmera tipo A: recusado, e o texto explica", !wrong.ok && !wrong.silent && wrong.notUnderstood && wrong.message.contains("não entendeu"), wrong.message)
            val bad = Tracking.apply(l, TrackSetup(TrackKind.CUSTOM, "", ""), true)
            check("comando 'Outro' vazio: nem chega a mandar", !bad.ok && bad.message.contains("não está escrito certo"), bad.message)
            check("conexão segue boa depois dos testes", l.inquire(Visca.inqPower()) != null)
        } finally {
            l.close()
            m.stop()
        }
    }

    // ---- UDP e Sony também confirmam
    run {
        val m = Mock(script, File(tmp, "trk_udp.log"), udp = freePort(), sony = freePort(), track = "A")
        val u = ViscaLink("127.0.0.1", m.udp, LinkKind.UDP_RAW, heartbeatMs = 0L)
        val y = ViscaLink("127.0.0.1", m.sony, LinkKind.UDP_SONY, heartbeatMs = 0L)
        try {
            val a = Tracking.apply(u, TrackSetup(TrackKind.A), true)
            check("UDP: liga e confirma", a.ok && a.verified && a.state == true, a.message)
            val b = Tracking.apply(y, TrackSetup(TrackKind.A), false)
            check("Sony: desliga e confirma", b.ok && b.verified && b.state == false, b.message)
        } finally {
            u.close()
            y.close()
            m.stop()
        }
    }

    // ---- detecção: tipo A, câmera desligada no começo
    run {
        val m = Mock(script, File(tmp, "trk_det_a.log"), tcp = freePort(), track = "A")
        val l = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        try {
            val d = Tracking.detect(l)
            check("detecção A: achou o tipo A, confirmado", d.kind == TrackKind.A && d.verified, d.text())
            val lines = m.lines()
            check("detecção A: voltou o tracking para desligado", lines.contains("TCP 81 0A 11 54 03 FF"), lines.toString())
            check("detecção A: nem tentou os tipos B e C", lines.none { it.contains("11 A3") || it.contains("0A 01 32") }, lines.toString())
            check("detecção A: a câmera terminou desligada", Tracking.parseState(TrackKind.A, l.inquire(Tracking.stateInquiry(TrackKind.A)!!)) == false)
        } finally {
            l.close()
            m.stop()
        }
    }

    // ---- detecção: tipo B, câmera JÁ com tracking ligado (não pode desligar)
    run {
        val m = Mock(script, File(tmp, "trk_det_b.log"), tcp = freePort(), track = "B", trackStart = "on")
        val l = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        try {
            val d = Tracking.detect(l)
            check("detecção B: achou o tipo B, confirmado", d.kind == TrackKind.B && d.verified, d.text())
            val lines = m.lines()
            check("detecção B: tentou o A antes e foi recusado", lines.contains("TCP 81 0A 11 54 02 FF") && lines.contains("TCP 81 0A 11 A3 01 FF"), lines.toString())
            check("detecção B: não desligou o que já estava ligado", lines.none { it.endsWith("11 A3 00 FF") || it.endsWith("11 54 03 FF") }, lines.toString())
            check("detecção B: a câmera continua com tracking ligado", Tracking.parseState(TrackKind.B, l.inquire(Tracking.stateInquiry(TrackKind.B)!!)) == true)
        } finally {
            l.close()
            m.stop()
        }
    }

    // ---- câmera tipo C ("Real-time Tracking"): a detecção acha só PERGUNTANDO, sem testar os outros tipos
    run {
        val m = Mock(script, File(tmp, "trk_c.log"), tcp = freePort(), track = "C")
        val l = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        try {
            val s = TrackSetup(TrackKind.C)
            val on = Tracking.apply(l, s, true)
            check("tipo C: liga e a câmera confirma", on.ok && on.verified && on.state == true, on.message)
            val off = Tracking.apply(l, s, false)
            check("tipo C: desliga e a câmera confirma", off.ok && off.verified && off.state == false, off.message)
            val before = m.lines().size
            val d = Tracking.detect(l)
            check("detecção C: achou o tipo C, confirmado", d.kind == TrackKind.C && d.verified, d.text())
            val tried = m.lines().drop(before)
            check("detecção C: não mandou comandos dos tipos A e B (só perguntou)", tried.none { it.contains("0A 11 54") || it.contains("0A 11 A3") }, tried.toString())
            check("detecção C: voltou o tracking para desligado", Tracking.parseState(TrackKind.C, l.inquire(Tracking.stateInquiry(TrackKind.C)!!)) == false)
        } finally {
            l.close()
            m.stop()
        }
    }
    run {
        val m = Mock(script, File(tmp, "trk_c_on.log"), tcp = freePort(), track = "C", trackStart = "on")
        val l = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        try {
            val d = Tracking.detect(l)
            check("detecção C com tracking já ligado: achou o tipo C", d.kind == TrackKind.C && d.verified, d.text())
            check("detecção C com tracking já ligado: não desligou", m.lines().none { it.endsWith("32 00 00 02 00 FF") }, m.lines().toString())
            check("detecção C com tracking já ligado: continua ligado", Tracking.parseState(TrackKind.C, l.inquire(Tracking.stateInquiry(TrackKind.C)!!)) == true)
        } finally {
            l.close()
            m.stop()
        }
    }

    // ---- câmera que aceita mas não informa o estado
    run {
        val m = Mock(script, File(tmp, "trk_nostate.log"), tcp = freePort(), track = "A-nostate")
        val l = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        try {
            val a = Tracking.apply(l, TrackSetup(TrackKind.A), true)
            check("sem leitura de estado: aceita, mas não 'confirma'", a.ok && !a.verified && a.state == true && a.message.contains("não informa"), a.message)
            val d = Tracking.detect(l)
            check("detecção sem leitura: acha o tipo A, sem confirmação", d.kind == TrackKind.A && !d.verified, d.text())
            check("detecção sem leitura: deixa o tracking desligado", m.lines().filter { !it.startsWith("TCP 81 09") }.last().endsWith("11 54 03 FF"), m.lines().toString())
        } finally {
            l.close()
            m.stop()
        }
    }

    // ---- câmera que não conhece tracking
    run {
        val m = Mock(script, File(tmp, "trk_none.log"), tcp = freePort(), track = "none")
        val l = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        try {
            val d = Tracking.detect(l)
            check("sem tracking: detecção não acha nada e explica o que fazer", d.kind == null && d.text().contains("Outro"), d.text())
            val lines = m.lines()
            check("sem tracking: só tentou LIGAR (nunca mandou desligar)", lines.none { it.endsWith("11 54 03 FF") || it.endsWith("11 A3 00 FF") || it.endsWith("32 00 00 02 00 FF") }, lines.toString())
            check("sem tracking: tentou os 3 tipos", lines.contains("TCP 81 0A 11 54 02 FF") && lines.contains("TCP 81 0A 11 A3 01 FF") && lines.contains("TCP 81 0A 01 32 00 00 02 01 FF"), lines.toString())
        } finally {
            l.close()
            m.stop()
        }
    }

    // ---- câmera muda
    run {
        val m = Mock(script, File(tmp, "trk_silent.log"), tcp = freePort(), track = "silent")
        val l = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        try {
            val a = Tracking.apply(l, TrackSetup(TrackKind.A), true)
            check("câmera muda: avisa que não respondeu", !a.ok && a.silent && a.state == null && !a.notUnderstood, a.message)
            check("câmera muda: depois do prazo a conexão recomeça limpa e responde", l.inquire(Visca.inqPower(), 900L) != null)
        } finally {
            l.close()
            m.stop()
        }
    }

    // ---- regressão: a resposta de uma PERGUNTA não pode vazar para o COMANDO seguinte
    run {
        val m = Mock(script, File(tmp, "trk_race.log"), tcp = freePort(), track = "A-nostate")
        val l = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        try {
            var bad = 0
            var first = ""
            val inq = Tracking.stateInquiry(TrackKind.A)!!
            val cmd = Tracking.command(TrackSetup(TrackKind.A), true)!!
            for (i in 1..150) {
                l.inquire(inq, 800L) // esta câmera responde "erro" à pergunta de estado (é o caso mais traiçoeiro)
                val r = l.transact(cmd, 1200L) // logo em seguida: tem que enxergar SÓ a resposta dele
                if (!r.accepted || r.errorCode >= 0) {
                    bad++
                    if (first.isEmpty()) first = "rodada $i: ${r.describe()}"
                }
            }
            check("150x pergunta seguida de comando: nenhuma resposta vazou para o comando errado", bad == 0, "$bad falhas; primeira: $first")
        } finally {
            l.close()
            m.stop()
        }
    }

    // ---- câmera que só diz "aceitei" (nunca "terminei"): não pode esperar o prazo inteiro
    run {
        val m = Mock(script, File(tmp, "trk_ackonly.log"), tcp = freePort(), track = "A-ackonly")
        val l = ViscaLink("127.0.0.1", m.tcp, LinkKind.TCP_RAW, heartbeatMs = 0L)
        try {
            val t0 = System.nanoTime()
            val r = l.transact(Tracking.command(TrackSetup(TrackKind.A), true)!!, 1200L)
            val ms = (System.nanoTime() - t0) / 1_000_000
            check("só 'aceitei': vale como aceito", r.accepted && r.acked && !r.completed, r.describe())
            check("só 'aceitei': não espera o prazo inteiro (${ms} ms)", ms < 900, "levou $ms ms")
            val a = Tracking.apply(l, TrackSetup(TrackKind.A), false)
            check("só 'aceitei': o app diz que não deu para confirmar o estado", a.ok && !a.verified && a.message.contains("não informa"), a.message)
        } finally {
            l.close()
            m.stop()
        }
    }

    // ---- câmera desligada / porta fechada
    run {
        val l = ViscaLink("127.0.0.1", freePort(), LinkKind.TCP_RAW, heartbeatMs = 0L)
        try {
            val a = Tracking.apply(l, TrackSetup(TrackKind.A), true)
            check("porta fechada: não trava e não finge que deu certo", !a.ok && a.state == null, a.message)
        } finally {
            l.close()
        }
    }
}

fun main(args: Array<String>) {
    if (args.size < 2) {
        println("uso: CoreTests <mock_camera.py> <pasta temporária>")
        exitProcess(2)
    }
    val tmp = File(args[1])
    tmp.mkdirs()
    try {
        testVisca()
        testEngine()
        testLinks(args[0], tmp)
        testProbes(args[0], tmp)
        testIntegration(args[0], tmp)
        testTracking(args[0], tmp)
    } catch (e: Throwable) {
        failed++
        failures.add("erro inesperado: $e")
        e.printStackTrace()
    }
    println("\n$passed ok, $failed com problema")
    if (failed > 0) {
        failures.forEach { println("  - $it") }
        exitProcess(1)
    }
    exitProcess(0)
}
