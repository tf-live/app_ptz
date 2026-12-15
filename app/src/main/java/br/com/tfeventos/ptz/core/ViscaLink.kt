package br.com.tfeventos.ptz.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

/** Jeitos de falar VISCA pela rede. As câmeras "estilo PTZOptics" (inclui as Runpu) usam TCP 5678 ou UDP 1259. */
enum class LinkKind(val label: String, val defaultPort: Int) {
    /** VISCA puro dentro de uma conexão TCP (porta 5678 na maioria). */
    TCP_RAW("VISCA TCP", 5678),

    /** VISCA puro em pacotes UDP (porta 1259 na maioria). */
    UDP_RAW("VISCA UDP", 1259),

    /** VISCA "estilo Sony": UDP com cabeçalho de 8 bytes (porta 52381). */
    UDP_SONY("VISCA UDP (Sony)", 52381),
}

/** O que a câmera respondeu a um comando (veja [ViscaLink.transact]). */
class ViscaReply(val packets: List<ByteArray>) {
    private fun cls(p: ByteArray): Int = if (p.size >= 3) p[1].toInt() and 0xF0 else -1

    /** Código do erro VISCA: 02 = não entendeu o comando, 41 = não dá para executar agora. -1 = não houve erro. */
    val errorCode: Int = packets.firstOrNull { cls(it) == 0x60 }
        ?.let { if (it.size >= 4) it[2].toInt() and 0xFF else 0 } ?: -1

    /** "Aceitei o comando" (90 4z FF). */
    val acked: Boolean = packets.any { it.size == 3 && cls(it) == 0x40 }

    /** "Terminei" (90 5z FF). */
    val completed: Boolean = packets.any { it.size == 3 && cls(it) == 0x50 }

    /** A câmera não disse nada. */
    val silent: Boolean get() = packets.isEmpty()

    /** A câmera entendeu e aceitou o comando. */
    val accepted: Boolean get() = errorCode < 0 && (acked || completed)
    val syntaxError: Boolean get() = errorCode == 0x02
    val notExecutable: Boolean get() = errorCode == 0x41

    fun describe(): String = if (packets.isEmpty()) "sem resposta" else packets.joinToString("  ") { Visca.hex(it) }
}

/**
 * Conexão com UMA câmera. Quem usa só chama [send] (não trava nunca), [inquire] (trava até a resposta) e
 * [transact] (manda um comando e confere se a câmera aceitou).
 *
 *  - Os comandos de movimento podem ter "prazo" ([send] com maxAgeMs): se ficarem velhos na fila (rede ruim),
 *    são jogados fora, para a câmera nunca receber um movimento atrasado.
 *  - Comandos importantes (parar!) nunca são descartados e têm algumas tentativas.
 *  - A conexão é aberta sozinha na primeira mensagem e refeita sozinha se cair.
 *  - Enquanto está parada, a conexão "pergunta se a câmera está ligada" de tempos em tempos: é o que acende a
 *    bolinha verde ([online]).
 */
class ViscaLink(
    val host: String,
    val port: Int,
    val kind: LinkKind,
    private val heartbeatMs: Long = 2500L,
    private val log: (String) -> Unit = {},
) {
    private class Out(val data: ByteArray, val createdAt: Long, val maxAgeMs: Long)

    private val queue = LinkedBlockingQueue<Out>()

    /** Quantas mensagens ainda não foram entregues (na fila ou em envio): é o que [closeGracefully] espera zerar. */
    private val pending = AtomicInteger(0)
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)

    @Volatile private var lastRxAt = NEVER
    @Volatile private var lastErr = ""
    @Volatile private var txCount = 0L
    @Volatile private var rxCount = 0L
    @Volatile private var failedSends = 0L

    /** Só uma pergunta ([inquire]) ou um comando conferido ([transact]) de cada vez. */
    private val inquiryLock = ReentrantLock()
    private val inquiryBox = ArrayBlockingQueue<ByteArray>(8)

    /** Usado por [transact]: junta TUDO que a câmera responde (aceitou, terminou, erro) enquanto um comando é testado. */
    private val tapBox = ArrayBlockingQueue<ByteArray>(16)

    /**
     * Quem está esperando resposta agora. Tudo que decide para onde um pacote vai (e a limpeza das caixas) acontece
     * dentro desta trava, de uma vez: assim a resposta de uma pergunta que acabou de terminar nunca "vaza" para o
     * comando seguinte, mesmo que a thread de leitura demore a ser atendida pelo aparelho.
     */
    private val routeLock = Any()
    private var routeInquiry = false // guardado por routeLock
    private var routeTap = false // guardado por routeLock

    @Volatile private var tcp: Socket? = null
    @Volatile private var udp: DatagramSocket? = null
    @Volatile private var addr: InetAddress? = null
    private var sonySeq = 1L

    private var sender: Thread? = null
    private var monitor: Thread? = null

    /** A câmera respondeu alguma coisa há pouco tempo. */
    val online: Boolean
        get() = now() - lastRxAt < maxOf(heartbeatMs * 2, 4000L)

    /** Último erro de rede (vazio = nenhum). */
    val lastError: String get() = lastErr

    fun describe(): String = "${kind.label} $host:$port"

    fun stats(): String = "${describe()}: enviados=$txCount recebidos=$rxCount falhas=$failedSends" +
        (if (lastErr.isNotEmpty()) " último erro: $lastErr" else "")

    fun start() {
        if (closed.get() || !started.compareAndSet(false, true)) return
        sender = Thread({ senderLoop() }, "visca-tx-$host").also { it.isDaemon = true; it.start() }
        if (heartbeatMs > 0) {
            monitor = Thread({ monitorLoop() }, "visca-mon-$host").also { it.isDaemon = true; it.start() }
        }
    }

    /**
     * Manda um comando e volta na hora. [maxAgeMs] > 0: se o comando esperar mais que isso na fila, é descartado
     * (use nos movimentos). 0 = nunca descartar (use em parar, presets, foco...).
     */
    fun send(bytes: ByteArray, maxAgeMs: Long = 0L) {
        if (closed.get()) return
        start()
        enqueue(Out(bytes, now(), maxAgeMs))
    }

    /**
     * Faz uma pergunta e espera a resposta (trava a thread que chamou: use fora da tela principal).
     * Devolve o pacote de resposta (90 50 ... FF, ou 90 6x ... FF se a câmera não entendeu) ou null se nada voltou.
     */
    fun inquire(cmd: ByteArray, timeoutMs: Long = 900L): ByteArray? {
        if (closed.get()) return null
        start()
        val locked = try {
            inquiryLock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            false
        }
        if (!locked) return null
        try {
            val startedAt = now()
            val failsBefore = failedSends
            arm(inquiry = true)
            // Pergunta velha não adianta: se ficar na fila mais que o prazo, é descartada (e sem tentativas extras).
            enqueue(Out(cmd, startedAt, maxOf(timeoutMs, 100L)))
            val deadline = startedAt + timeoutMs
            while (true) {
                val r = inquiryBox.poll(40, TimeUnit.MILLISECONDS)
                if (r != null) return r
                if (failedSends != failsBefore) return null // não conseguiu nem enviar: não adianta esperar
                if (now() >= deadline || closed.get()) {
                    dropLineIfSilent(startedAt)
                    return null
                }
            }
        } catch (e: InterruptedException) {
            return null
        } finally {
            disarm()
            inquiryLock.unlock()
        }
    }

    /**
     * Manda um COMANDO (não uma pergunta) e espera o que a câmera responde: "aceitei" (90 4z FF), "terminei"
     * (90 5z FF) ou erro (90 6z ee FF). Serve para saber se a câmera entendeu um comando que o app não conhece de
     * antemão (como o do tracking). Trava a thread que chamou: use fora da tela principal.
     * O comando é enviado uma vez só; se ficar velho na fila, é descartado (assim nunca "dispara depois").
     */
    fun transact(cmd: ByteArray, timeoutMs: Long = 1200L): ViscaReply {
        if (closed.get()) return ViscaReply(emptyList())
        start()
        val locked = try {
            inquiryLock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            false
        }
        if (!locked) return ViscaReply(emptyList())
        val got = ArrayList<ByteArray>()
        try {
            val startedAt = now()
            val failsBefore = failedSends
            arm(inquiry = false)
            enqueue(Out(cmd, startedAt, maxOf(timeoutMs, 100L)))
            var deadline = startedAt + timeoutMs
            while (true) {
                val r = tapBox.poll(40, TimeUnit.MILLISECONDS)
                if (r != null) {
                    got.add(r)
                    val c = if (r.size >= 3) r[1].toInt() and 0xF0 else -1
                    if (c == 0x60 || (c == 0x50 && r.size == 3)) break // erro ou "terminei": não tem mais o que esperar
                    // Aceitou: o "terminei" costuma vir em milissegundos, e algumas câmeras nem mandam. Não vale esperar o prazo todo.
                    if (c == 0x40 && r.size == 3) deadline = minOf(deadline, now() + ACK_GRACE_MS)
                    continue
                }
                if (failedSends != failsBefore) break // nem saiu do aparelho
                if (now() >= deadline || closed.get()) break
            }
            if (got.isEmpty()) dropLineIfSilent(startedAt)
        } catch (e: InterruptedException) {
            // devolve o que deu para ler
        } finally {
            disarm()
            inquiryLock.unlock()
        }
        return ViscaReply(got)
    }

    /** Passa a valer como "esperando": a partir daqui, e só daqui, as respostas que chegam são entregues. */
    private fun arm(inquiry: Boolean) {
        synchronized(routeLock) {
            inquiryBox.clear()
            tapBox.clear()
            routeInquiry = inquiry
            routeTap = !inquiry
        }
    }

    private fun disarm() {
        synchronized(routeLock) {
            routeInquiry = false
            routeTap = false
        }
    }

    /**
     * A câmera não disse NADA desde que a pergunta/comando saiu: larga a conexão, que pode estar "meio aberta". Assim,
     * uma resposta que ainda estivesse a caminho morre junto com a conexão velha e nunca é confundida com a resposta
     * da próxima pergunta. A próxima mensagem abre a conexão de novo sozinha.
     */
    private fun dropLineIfSilent(startedAt: Long) {
        if (!closed.get() && lastRxAt < startedAt) resetSockets()
    }

    /** Espera tudo que está na fila sair (para o "parar" chegar) e só então fecha. Chame de uma thread de fundo. */
    fun closeGracefully(waitMs: Long = 400L) {
        val end = now() + waitMs
        while (pending.get() > 0 && now() < end && !closed.get()) {
            try {
                Thread.sleep(10)
            } catch (e: InterruptedException) {
                break
            }
        }
        try {
            Thread.sleep(20) // o último pacote ainda pode estar saindo da placa de rede
        } catch (_: InterruptedException) {
        }
        close()
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        queue.clear()
        sender?.interrupt()
        monitor?.interrupt()
        resetSockets()
    }

    private fun enqueue(o: Out) {
        pending.incrementAndGet()
        queue.add(o)
    }

    // ------------------------------------------------------------------ thread de envio

    private fun senderLoop() {
        try {
            while (!closed.get()) {
                val msg: Out = try {
                    queue.poll(300, TimeUnit.MILLISECONDS) ?: continue
                } catch (e: InterruptedException) {
                    break
                }
                try {
                    deliver(msg)
                } finally {
                    pending.decrementAndGet()
                }
            }
        } catch (e: Exception) {
            lastErr = e.message ?: e.javaClass.simpleName // nunca derrubar o app por causa da rede
        } finally {
            resetSockets()
        }
    }

    private fun deliver(msg: Out) {
        if (msg.maxAgeMs > 0 && now() - msg.createdAt > msg.maxAgeMs) return // velho demais: descarta
        var attempts = if (msg.maxAgeMs > 0) 1 else 3
        var sent = false
        while (attempts > 0 && !closed.get()) {
            attempts--
            try {
                transmit(msg.data)
                txCount++
                sent = true
                break
            } catch (e: Exception) {
                lastErr = e.message ?: e.javaClass.simpleName
                log("envio falhou (${describe()}): $lastErr")
                resetSockets()
                if (attempts > 0) {
                    try {
                        Thread.sleep(120)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }
        if (!sent) failedSends++
    }

    private fun transmit(data: ByteArray) {
        when (kind) {
            LinkKind.TCP_RAW -> {
                val s = tcp ?: openTcp()
                val out = s.getOutputStream()
                out.write(data)
                out.flush()
            }
            LinkKind.UDP_RAW -> {
                val s = udp ?: openUdp()
                s.send(DatagramPacket(data, data.size, addr, port))
            }
            LinkKind.UDP_SONY -> {
                val s = udp ?: openUdp()
                val type = if (data.size > 1 && (data[1].toInt() and 0xFF) == 0x09) 0x0110 else 0x0100
                val frame = sonyFrame(type, data)
                s.send(DatagramPacket(frame, frame.size, addr, port))
            }
        }
    }

    private fun openTcp(): Socket {
        val s = Socket()
        try {
            s.tcpNoDelay = true
            s.keepAlive = true
            s.connect(InetSocketAddress(host, port), 1500)
            s.soTimeout = 400
        } catch (e: Exception) {
            try {
                s.close()
            } catch (_: IOException) {
            }
            throw e
        }
        tcp = s
        Thread({ tcpReader(s) }, "visca-rx-$host").also { it.isDaemon = true; it.start() }
        return s
    }

    private fun openUdp(): DatagramSocket {
        val a = addr ?: InetAddress.getByName(host).also { addr = it }
        val s = DatagramSocket()
        s.soTimeout = 400
        udp = s
        Thread({ udpReader(s) }, "visca-rx-$host").also { it.isDaemon = true; it.start() }
        if (kind == LinkKind.UDP_SONY) {
            // "zera a contagem": 02 00 | tamanho 0001 | contagem 0 | 01
            val reset = byteArrayOf(0x02, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x01)
            s.send(DatagramPacket(reset, reset.size, a, port))
            sonySeq = 1L
        }
        return s
    }

    private fun sonyFrame(type: Int, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        out[0] = (type shr 8).toByte()
        out[1] = (type and 0xFF).toByte()
        out[2] = (payload.size shr 8).toByte()
        out[3] = (payload.size and 0xFF).toByte()
        val s = sonySeq++
        out[4] = (s shr 24).toByte()
        out[5] = (s shr 16).toByte()
        out[6] = (s shr 8).toByte()
        out[7] = (s and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    private fun resetSockets() {
        val t = tcp
        val u = udp
        tcp = null
        udp = null
        try {
            t?.close()
        } catch (_: IOException) {
        }
        try {
            u?.close()
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ leitura

    private fun tcpReader(s: Socket) {
        val buf = ByteArray(1024)
        val acc = ByteArrayOutputStream()
        try {
            val ins = s.getInputStream()
            while (!closed.get() && !s.isClosed) {
                val n = try {
                    ins.read(buf)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                if (n < 0) break
                for (i in 0 until n) {
                    acc.write(buf[i].toInt())
                    if (buf[i] == 0xFF.toByte()) {
                        val p = acc.toByteArray()
                        acc.reset()
                        onPacket(p)
                    } else if (acc.size() > 64) {
                        acc.reset() // lixo: recomeça
                    }
                }
            }
        } catch (e: Exception) {
            if (!closed.get() && !s.isClosed) lastErr = e.message ?: e.javaClass.simpleName
        } finally {
            if (tcp === s) tcp = null
            try {
                s.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun udpReader(s: DatagramSocket) {
        val buf = ByteArray(1500)
        val pkt = DatagramPacket(buf, buf.size)
        try {
            while (!closed.get() && !s.isClosed) {
                pkt.length = buf.size
                try {
                    s.receive(pkt)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                var off = 0
                var len = pkt.length
                if (kind == LinkKind.UDP_SONY) {
                    if (len < 9) continue
                    val type = ((buf[0].toInt() and 0xFF) shl 8) or (buf[1].toInt() and 0xFF)
                    if (type == 0x0201) { // resposta do "zerar contagem"
                        lastRxAt = now()
                        continue
                    }
                    off = 8
                    len -= 8
                }
                var start = off
                for (i in off until off + len) {
                    if (buf[i] == 0xFF.toByte()) {
                        onPacket(buf.copyOfRange(start, i + 1))
                        start = i + 1
                    }
                }
            }
        } catch (e: Exception) {
            if (!closed.get() && !s.isClosed) lastErr = e.message ?: e.javaClass.simpleName
        } finally {
            if (udp === s) udp = null
            try {
                s.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun onPacket(p: ByteArray) {
        lastRxAt = now()
        rxCount++
        if (p.size < 3) return
        val second = p[1].toInt() and 0xFF
        val isInquiryReply = second == 0x50 && p.size > 3
        val isError = (second and 0xF0) == 0x60
        // Um pacote vai para UMA espera só, decidido dentro da trava (veja routeLock).
        synchronized(routeLock) {
            if (routeTap) {
                tapBox.offer(p)
            } else if (routeInquiry && (isInquiryReply || isError)) {
                inquiryBox.offer(p)
            }
        }
    }

    // ------------------------------------------------------------------ "está viva?"

    private fun monitorLoop() {
        try {
            while (!closed.get()) {
                try {
                    Thread.sleep(heartbeatMs)
                } catch (e: InterruptedException) {
                    return
                }
                if (closed.get()) return
                if (now() - lastRxAt < heartbeatMs) continue // já ouvimos a câmera há pouco: está viva
                if (inquiryLock.isLocked) continue // o app está perguntando outra coisa agora: não atrapalha
                val r = inquire(Visca.inqPower(), 700L)
                // Sem resposta: larga a conexão (pode ter ficado "meio aberta" se a câmera reiniciou) e recomeça no próximo batimento.
                if (r == null && !closed.get() && now() - lastRxAt > 700L) resetSockets()
            }
        } catch (e: Exception) {
            lastErr = e.message ?: e.javaClass.simpleName
        }
    }

    companion object {
        private const val NEVER = -1_000_000_000_000L

        /** Depois de um "aceitei" (90 4z FF), quanto tempo mais vale esperar pelo "terminei" (90 5z FF). */
        private const val ACK_GRACE_MS = 400L

        fun now(): Long = System.nanoTime() / 1_000_000L
    }
}
