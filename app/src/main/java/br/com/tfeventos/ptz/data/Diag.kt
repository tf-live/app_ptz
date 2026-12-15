package br.com.tfeventos.ptz.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Registro curto do que o app fez (conexões, erros). Serve para o "Copiar diagnóstico" nos Ajustes. */
object Diag {
    private const val MAX_LINES = 200
    private val lines = ArrayDeque<String>()
    private val format = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun add(text: String) {
        if (lines.size >= MAX_LINES) lines.removeFirst()
        lines.addLast(format.format(Date()) + "  " + text)
    }

    @Synchronized
    fun dump(): String = lines.joinToString("\n")
}
