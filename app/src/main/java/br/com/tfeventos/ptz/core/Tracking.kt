package br.com.tfeventos.ptz.core

/**
 * Tracking = a câmera seguir uma pessoa sozinha (IA). Cada família de câmeras liga e desliga isso com um comando VISCA
 * diferente, e a Runpu não publica o dela. Por isso o app traz os jeitos que aparecem nos manuais de câmeras com IA,
 * sabe descobrir qual a câmera entende ([Tracking.detect]) e deixa digitar o comando do manual ([TrackKind.CUSTOM]).
 */
enum class TrackKind(val label: String) {
    /** 81 0A 11 54 02 (liga) / 03 (desliga). Estado: 81 09 7E 11 54 FF -> 90 50 02 (ligado) / 03 (desligado). */
    A("Tipo A"),

    /** 81 0A 11 A3 01 (liga) / 00 (desliga). Mesma pergunta de estado do tipo A. */
    B("Tipo B"),

    /**
     * 81 0A 01 32 00 00 02 01 (liga, "Real-time Tracking") / 00 (desliga). Estado: 81 09 01 32 FF -> 90 50 0p FF
     * (0 = desligado, 1 a 4 = um dos modos de tracking). É a família cujos manuais falam em "Real-time Tracking".
     */
    C("Tipo C"),

    /** Os comandos vêm do manual da câmera (o usuário digita). */
    CUSTOM("Outro"),
}

/** Como o tracking de uma câmera é ligado e desligado. */
class TrackSetup(
    val kind: TrackKind = TrackKind.C,
    val customOn: String = "",
    val customOff: String = "",
)

/** Resultado de uma tentativa de ligar ou desligar o tracking. */
class TrackAttempt(
    /** A câmera aceitou e, se ela sabe informar, o estado ficou como foi pedido. */
    val ok: Boolean,
    /** Estado do tracking depois da tentativa: true = ligado, false = desligado, null = não deu para saber. */
    val state: Boolean?,
    /** O estado foi LIDO da câmera (e não apenas suposto a partir do que foi mandado). */
    val verified: Boolean,
    /** A câmera não respondeu nada. */
    val silent: Boolean,
    /** Frase pronta para mostrar ao usuário. */
    val message: String,
    /** A câmera disse que não entende esse comando (erro de sintaxe): o tipo de tracking escolhido não é o dela. */
    val notUnderstood: Boolean = false,
)

/** Resultado de [Tracking.detect]. */
class TrackDetection(
    /** O tipo que a câmera aceitou (null = nenhum). */
    val kind: TrackKind?,
    /** A câmera confirmou pela leitura do estado (e não só aceitou o comando). */
    val verified: Boolean,
    val lines: List<String>,
) {
    fun text(): String = lines.joinToString("\n")
}

object Tracking {

    private fun bytesOf(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }

    /** Tipos A e B: "o tracking está ligado?" -> 90 50 02 FF (ligado) ou 90 50 03 FF (desligado). */
    private val INQ_AB = bytesOf(0x81, 0x09, 0x7E, 0x11, 0x54, 0xFF)

    /** Tipo C: "qual o modo de tracking?" -> 90 50 0p FF (0 = desligado, 1 a 4 = ligado num dos modos). */
    private val INQ_C = bytesOf(0x81, 0x09, 0x01, 0x32, 0xFF)

    /** Os tipos que a detecção automática tenta (o "Outro" depende do manual). */
    val AUTO_KINDS: List<TrackKind> = listOf(TrackKind.A, TrackKind.B, TrackKind.C)

    /** O comando para ligar ([on] = true) ou desligar o tracking; null se o texto digitado em "Outro" não vale. */
    fun command(setup: TrackSetup, on: Boolean): ByteArray? = when (setup.kind) {
        TrackKind.A -> bytesOf(0x81, 0x0A, 0x11, 0x54, if (on) 0x02 else 0x03, 0xFF)
        TrackKind.B -> bytesOf(0x81, 0x0A, 0x11, 0xA3, if (on) 0x01 else 0x00, 0xFF)
        TrackKind.C -> bytesOf(0x81, 0x0A, 0x01, 0x32, 0x00, 0x00, 0x02, if (on) 0x01 else 0x00, 0xFF)
        TrackKind.CUSTOM -> parseHex(if (on) setup.customOn else setup.customOff)
    }

    /** A pergunta "o tracking está ligado?" de cada tipo. Em "Outro" não existe: o app só sabe o que mandou por último. */
    fun stateInquiry(kind: TrackKind): ByteArray? = when (kind) {
        TrackKind.A, TrackKind.B -> INQ_AB
        TrackKind.C -> INQ_C
        TrackKind.CUSTOM -> null
    }

    /** Lê a resposta de [stateInquiry] do tipo [kind]: true = ligado, false = desligado, null = não deu para entender. */
    fun parseState(kind: TrackKind, r: ByteArray?): Boolean? {
        if (r == null || r.size != 4) return null
        if ((r[1].toInt() and 0xFF) != 0x50 || (r[3].toInt() and 0xFF) != 0xFF) return null
        val v = r[2].toInt() and 0xFF
        return when (kind) {
            TrackKind.A, TrackKind.B -> when (v) {
                0x02 -> true
                0x03 -> false
                else -> null
            }
            TrackKind.C -> when (v) {
                0x00 -> false
                in 0x01..0x04 -> true
                else -> null
            }
            TrackKind.CUSTOM -> null
        }
    }

    /**
     * Lê um comando escrito em hexadecimal: "81 0A 11 54 02 FF", "81,0a,11,54,02,ff", "810A115402FF" ou "0x81 0x0A ...".
     * Devolve null se não for um comando VISCA válido (começa com 81 a 88, termina em FF, de 3 a 16 bytes).
     */
    fun parseHex(text: String): ByteArray? {
        val cleaned = text.replace(Regex("0[xX]"), " ")
        val tokens = cleaned.split(Regex("[^0-9A-Fa-f]+")).filter { it.isNotEmpty() }
        val out = ArrayList<Int>()
        for (t in tokens) {
            if (t.length <= 2) {
                out.add(t.toInt(16))
            } else if (t.length % 2 == 0) {
                var i = 0
                while (i < t.length) {
                    out.add(t.substring(i, i + 2).toInt(16))
                    i += 2
                }
            } else {
                return null
            }
        }
        if (out.size < 3 || out.size > 16) return null
        if (out[0] < 0x81 || out[0] > 0x88) return null
        if (out[out.size - 1] != 0xFF) return null
        for (i in 0 until out.size - 1) if (out[i] == 0xFF) return null
        return ByteArray(out.size) { out[it].toByte() }
    }

    /** Resumo dos comandos de uma configuração, para mostrar na tela. */
    fun summary(setup: TrackSetup): String {
        val on = command(setup, true)
        val off = command(setup, false)
        val a = if (on != null) Visca.hex(on) else "(não preenchido)"
        val b = if (off != null) Visca.hex(off) else "(não preenchido)"
        val tail = if (stateInquiry(setup.kind) != null) {
            "O app lê na câmera se o tracking está ligado."
        } else {
            "Esse jeito não informa o estado: o app mostra o que você mandou por último."
        }
        return "Liga: $a\nDesliga: $b\n$tail"
    }

    /**
     * Liga ou desliga o tracking de uma câmera e confere o resultado. Trava a thread que chamou (use fora da tela).
     * Se a câmera sabe informar o estado, o app lê de volta para ter certeza.
     */
    fun apply(link: ViscaLink, setup: TrackSetup, on: Boolean): TrackAttempt {
        val verb = if (on) "ligar" else "desligar"
        val cmd = command(setup, on)
            ?: return TrackAttempt(
                false, null, false, false,
                "O comando para $verb não está escrito certo. Use o formato do manual, por exemplo 81 0A 11 54 02 FF (começa com 81 e termina com FF).",
            )
        val r = link.transact(cmd, 1200L)
        if (r.silent) {
            return TrackAttempt(false, null, false, true, "A câmera não respondeu ao comando de $verb. Confira o IP e se ela está ligada.")
        }
        if (r.syntaxError) {
            return TrackAttempt(
                false, null, false, false,
                "A câmera não entendeu o comando de $verb (erro de sintaxe). Esse tipo de comando não é o dela.",
                notUnderstood = true,
            )
        }
        if (r.notExecutable) {
            return TrackAttempt(
                false, null, false, false,
                "A câmera recusou o comando de $verb agora (\"não executável\"). Veja se o tracking não está bloqueado no menu da câmera.",
            )
        }
        if (r.errorCode >= 0) {
            return TrackAttempt(false, null, false, false, "A câmera respondeu com erro (${r.describe()}).")
        }
        if (!r.accepted) {
            return TrackAttempt(false, null, false, false, "A câmera respondeu algo que o app não entendeu (${r.describe()}).")
        }
        val inq = stateInquiry(setup.kind)
        if (inq != null) {
            sleepQuietly(250L)
            val s = parseState(setup.kind, link.inquire(inq, 700L))
            if (s != null) {
                return if (s == on) {
                    TrackAttempt(true, s, true, false, "Tracking ${if (on) "ligado" else "desligado"} (a câmera confirmou).")
                } else {
                    TrackAttempt(
                        false, s, true, false,
                        "A câmera aceitou o comando, mas diz que o tracking continua ${if (s) "ligado" else "desligado"}.",
                    )
                }
            }
        }
        return TrackAttempt(
            true, on, false, false,
            "A câmera aceitou o comando de $verb. Ela não informa o estado do tracking: confira olhando a imagem.",
        )
    }

    /**
     * Descobre qual tipo de comando a câmera aceita. Primeiro só PERGUNTA o estado do tracking de cada jeito (isso não
     * muda nada na câmera) e testa antes os tipos que a câmera soube responder. Para testar, liga o tracking com o
     * tipo, confere e devolve ao jeito que estava (se a câmera não informou o estado antes, deixa desligado).
     * Trava a thread que chamou. [onStep] recebe o nome do passo em andamento.
     */
    fun detect(link: ViscaLink, onStep: (String) -> Unit = {}): TrackDetection {
        val lines = ArrayList<String>()
        onStep("leitura do estado")
        val readAB = parseState(TrackKind.A, link.inquire(INQ_AB, 800L))
        val readC = parseState(TrackKind.C, link.inquire(INQ_C, 800L))
        fun before(k: TrackKind): Boolean? = if (k == TrackKind.C) readC else readAB
        fun said(s: Boolean?): String = when (s) {
            true -> "ligado"
            false -> "desligado"
            null -> "não respondeu"
        }
        lines.add("Leitura do estado (sem mexer na câmera): tipos A/B ${said(readAB)}, tipo C ${said(readC)}.")
        // quem soube responder a pergunta vai na frente (é quase certo que é o jeito dela)
        val order = AUTO_KINDS.filter { before(it) != null } + AUTO_KINDS.filter { before(it) == null }
        var found: TrackKind? = null
        var verified = false
        for (k in order) {
            onStep(k.label)
            val setup = TrackSetup(k)
            val on = apply(link, setup, true)
            lines.add("${k.label}: ${on.message}")
            if (on.ok) {
                found = k
                verified = on.verified
                val was = before(k)
                if (was != true) {
                    val off = apply(link, setup, false)
                    lines.add(
                        if (off.ok) {
                            if (was == false) "Voltei o tracking para desligado." else "Deixei o tracking desligado."
                        } else {
                            "Não consegui desligar de volta: ${off.message}"
                        },
                    )
                }
                break
            }
        }
        val chosen = found
        if (chosen == null) {
            lines.add(
                "Nenhum dos tipos automáticos funcionou. Escolha \"Outro\" e digite o comando de tracking do manual da câmera " +
                    "(procure por \"tracking\" na lista de comandos VISCA) ou peça ao suporte da Runpu.",
            )
        } else if (verified) {
            lines.add("Escolhi o ${chosen.label}: a câmera confirmou pela leitura do estado.")
        } else {
            lines.add(
                "Escolhi o ${chosen.label}: a câmera aceitou o comando, mas não informa o estado. " +
                    "Use Testar LIGAR e Testar DESLIGAR olhando a câmera para confirmar.",
            )
        }
        return TrackDetection(chosen, verified, lines)
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
