package br.com.tfeventos.ptz.core

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Base64

/** Resultado do "detectar controle": qual jeito de falar VISCA a câmera respondeu. */
class ControlFound(val kind: LinkKind, val port: Int, val millis: Long)

/**
 * Descobre sozinho COMO falar com a câmera: testa os jeitos e portas mais comuns de VISCA pela rede e
 * fica com o primeiro que responder uma pergunta simples ("você está ligada?").
 */
object ControlProbe {
    /** Ordem de teste. PTZOptics e parecidas (Runpu, FoMaKo...): TCP 5678 e UDP 1259; Sony: UDP 52381. */
    val DEFAULT_CANDIDATES: List<Pair<LinkKind, Int>> = listOf(
        LinkKind.TCP_RAW to 5678,
        LinkKind.UDP_RAW to 1259,
        LinkKind.UDP_RAW to 5678,
        LinkKind.UDP_SONY to 52381,
    )

    fun find(
        host: String,
        candidates: List<Pair<LinkKind, Int>> = DEFAULT_CANDIDATES,
        timeoutMs: Long = 900L,
        onTry: (String) -> Unit = {},
    ): ControlFound? {
        for ((kind, port) in candidates) {
            onTry("${kind.label} porta $port…")
            val link = ViscaLink(host, port, kind, heartbeatMs = 0L)
            val t0 = ViscaLink.now()
            try {
                // UDP pode perder um pacote: pergunta duas vezes antes de desistir deste jeito
                for (attempt in 1..2) {
                    val r = link.inquire(Visca.inqPower(), timeoutMs)
                    if (r != null) return ControlFound(kind, port, ViscaLink.now() - t0)
                    if (link.lastError.isNotEmpty()) break // recusou a conexão: não adianta repetir
                }
            } finally {
                link.close()
            }
        }
        return null
    }
}

/** Um caminho de vídeo (RTSP) testado na câmera. */
class StreamFound(
    val path: String,
    val isSub: Boolean,
    val code: Int,
    val codec: String,
    val millis: Long,
    /** "", "Basic" ou "Digest": como a senha foi enviada, se foi preciso. */
    val authUsed: String = "",
) {
    val ok: Boolean get() = code == 200
}

/**
 * Descobre o endereço do vídeo (RTSP) da câmera: pergunta "DESCRIBE" para os caminhos mais comuns e vê qual responde 200.
 * Prefere o fluxo secundário (menor, mais leve para o Wi-Fi do celular). Se a câmera pedir senha (401) e houver
 * usuário e senha, responde ao pedido (Basic ou Digest).
 */
object RtspProbe {
    /** (caminho, é secundário?) */
    val DEFAULT_PATHS: List<Pair<String, Boolean>> = listOf(
        "/live/av1" to true,
        "/2" to true,
        "/stream/sub" to true,
        "/stream2" to true,
        "/live/av0" to false,
        "/1" to false,
        "/stream/main" to false,
        "/stream1" to false,
    )

    class Report(val reachable: Boolean, val results: List<StreamFound>, val pick: StreamFound?, val note: String)

    private class Response(val code: Int, val headers: List<String>, val body: String)

    fun findStreams(
        host: String,
        port: Int = 554,
        paths: List<Pair<String, Boolean>> = DEFAULT_PATHS,
        timeoutMs: Int = 1500,
        user: String = "",
        pass: String = "",
        onTry: (String) -> Unit = {},
    ): Report {
        val results = ArrayList<StreamFound>()
        var needAuth = false
        var refused = false
        for ((i, p) in paths.withIndex()) {
            onTry("rtsp://$host:$port${p.first}…")
            val r = describe(host, port, p.first, p.second, timeoutMs, user, pass)
            if (r == null) {
                // nem conectou: se foi no primeiro teste, não adianta insistir nos outros caminhos
                if (i == 0) {
                    return Report(false, emptyList(), null, "Não consegui falar com a câmera na porta $port (RTSP). Confira o IP e se o RTSP está ligado.")
                }
                continue
            }
            if (r.code == 401) {
                if (user.isEmpty()) needAuth = true else refused = true
            }
            results.add(r)
        }
        val oks = results.filter { it.ok }
        val pick = oks.firstOrNull { it.isSub } ?: oks.firstOrNull()
        val note = when {
            pick != null -> ""
            refused -> "A câmera recusou o usuário e a senha do vídeo. Confira os dois (diferencia maiúsculas de minúsculas)."
            needAuth -> "A câmera pede usuário e senha no vídeo (RTSP). Preencha os dois campos e detecte de novo."
            else -> "A câmera respondeu, mas nenhum dos caminhos comuns existe. Veja o endereço RTSP na página web da câmera."
        }
        return Report(true, results, pick, note)
    }

    /** Pergunta DESCRIBE para um caminho. Devolve null se não conseguiu conectar. */
    fun describe(
        host: String,
        port: Int,
        path: String,
        isSub: Boolean,
        timeoutMs: Int,
        user: String = "",
        pass: String = "",
    ): StreamFound? {
        val t0 = ViscaLink.now()
        val url = "rtsp://$host:$port$path"
        var authHeader: String? = null
        var authKind = ""
        for (attempt in 0..1) {
            val resp = request(host, port, url, timeoutMs, authHeader) ?: return null
            if (resp.code == 401 && attempt == 0 && user.isNotEmpty()) {
                val challenge = pickChallenge(resp.headers)
                val h = if (challenge != null) authorizationFor(challenge, "DESCRIBE", url, user, pass) else null
                if (h != null) {
                    authHeader = h
                    authKind = if (h.startsWith("Digest")) "Digest" else "Basic"
                    continue
                }
            }
            val upper = resp.body.uppercase()
            val codec = when {
                upper.contains("H265") || upper.contains("HEVC") -> "H.265"
                upper.contains("H264") -> "H.264"
                upper.contains("JPEG") -> "MJPEG"
                else -> ""
            }
            return StreamFound(path, isSub, resp.code, codec, ViscaLink.now() - t0, if (resp.code == 200) authKind else "")
        }
        return null
    }

    private fun request(host: String, port: Int, url: String, timeoutMs: Int, authorization: String?): Response? {
        val s = Socket()
        try {
            s.connect(InetSocketAddress(host, port), timeoutMs)
            s.soTimeout = timeoutMs
            val sb = StringBuilder()
            sb.append("DESCRIBE ").append(url).append(" RTSP/1.0\r\n")
            sb.append("CSeq: 1\r\nUser-Agent: TFPTZ\r\nAccept: application/sdp\r\n")
            if (authorization != null) sb.append("Authorization: ").append(authorization).append("\r\n")
            sb.append("\r\n")
            val out = s.getOutputStream()
            out.write(sb.toString().toByteArray(Charsets.US_ASCII))
            out.flush()

            val buf = ByteArray(8192)
            var total = 0
            val ins = s.getInputStream()
            while (total < buf.size) {
                val n = try {
                    ins.read(buf, total, buf.size - total)
                } catch (e: SocketTimeoutException) {
                    -1
                }
                if (n <= 0) break
                total += n
                if (isComplete(buf, total)) break
            }
            val text = String(buf, 0, total, Charsets.ISO_8859_1)
            val end = text.indexOf("\r\n\r\n")
            val head = if (end >= 0) text.substring(0, end) else text
            val body = if (end >= 0) text.substring(end + 4) else ""
            val lines = head.split("\r\n")
            val code = Regex("""RTSP/1\.\d\s+(\d{3})""").find(lines.firstOrNull() ?: "")?.groupValues?.get(1)?.toIntOrNull() ?: -1
            return Response(code, lines.drop(1), body)
        } catch (e: IOException) {
            return null
        } finally {
            try {
                s.close()
            } catch (_: IOException) {
            }
        }
    }

    /** Já chegou a resposta inteira (cabeçalho + corpo, se o cabeçalho disser o tamanho)? */
    private fun isComplete(buf: ByteArray, total: Int): Boolean {
        val text = String(buf, 0, total, Charsets.ISO_8859_1)
        val end = text.indexOf("\r\n\r\n")
        if (end < 0) return false
        val m = Regex("""(?i)content-length:\s*(\d+)""").find(text.substring(0, end))
        val len = m?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return total >= end + 4 + len
    }

    /** Entre os "WWW-Authenticate" da resposta, prefere Digest (mais seguro) e, se não houver, Basic. */
    private fun pickChallenge(headers: List<String>): String? {
        val all = headers.filter { it.startsWith("www-authenticate:", ignoreCase = true) }
            .map { it.substring(it.indexOf(':') + 1).trim() }
        return all.firstOrNull { it.startsWith("Digest", ignoreCase = true) }
            ?: all.firstOrNull { it.startsWith("Basic", ignoreCase = true) }
    }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.ISO_8859_1))
        return d.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun params(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        for (m in Regex("""(\w+)=("([^"]*)"|[^,\s]*)""").findAll(text)) {
            val v = if (m.groupValues[3].isNotEmpty() || m.groupValues[2].startsWith("\"")) m.groupValues[3] else m.groupValues[2]
            out[m.groupValues[1].lowercase()] = v
        }
        return out
    }

    /** Monta o cabeçalho "Authorization" que responde ao pedido de senha da câmera (Digest ou Basic). */
    internal fun authorizationFor(challenge: String, method: String, uri: String, user: String, pass: String): String? {
        val c = challenge.trim()
        if (c.startsWith("Digest", ignoreCase = true)) {
            val p = params(c.substring(6))
            val realm = p["realm"] ?: return null
            val nonce = p["nonce"] ?: return null
            val qop = p["qop"]?.split(",")?.map { it.trim() }?.firstOrNull { it == "auth" }
            val ha1 = md5("$user:$realm:$pass")
            val ha2 = md5("$method:$uri")
            val opaque = p["opaque"]?.let { ", opaque=\"$it\"" } ?: ""
            return if (qop != null) {
                val nc = "00000001"
                val cnonce = md5(System.nanoTime().toString()).take(16)
                val resp = md5("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
                "Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", response=\"$resp\", qop=$qop, nc=$nc, cnonce=\"$cnonce\"$opaque"
            } else {
                val resp = md5("$ha1:$nonce:$ha2")
                "Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", response=\"$resp\"$opaque"
            }
        }
        if (c.startsWith("Basic", ignoreCase = true)) {
            val token = Base64.getEncoder().encodeToString("$user:$pass".toByteArray(Charsets.ISO_8859_1))
            return "Basic $token"
        }
        return null
    }
}
