package com.icarocomix.icaromanagertv.common.protocol

/**
 * Funzioni dell'app TV introdotte senza cambiare `Protocol.VERSION` (aggiunte retrocompatibili):
 * il telefono le usa solo se la versione annunciata dalla TV nel saluto è abbastanza recente,
 * invece di inviare comandi che una TV precedente eseguirebbe in parte.
 */
object AppVersions {

    /** Copia, taglio ed eliminazione di più voci insieme. */
    const val MULTI_FILE_OPS = "1.12.0"

    /** Apertura di un'app per pacchetto tramite Manager TV (messaggio `launch`). */
    const val APP_LAUNCH = "1.13.0"

    /** Visione sul telefono con flusso HTTP dal disco della TV, indipendente dal player della TV. */
    const val PHONE_VIEWING = "1.14.0"

    /** Visione sul telefono sincronizzata con il player della TV (stato e comandi via HTTP). */
    const val PHONE_SYNC = "1.15.0"

    /**
     * true se [version] (es. "1.12.0", anche con suffissi come "1.12.0-debug") è almeno
     * [minimum]. Una versione illeggibile vale come precedente: meglio un avviso in più che un
     * comando eseguito a metà.
     */
    fun atLeast(version: String?, minimum: String): Boolean {
        val have = parse(version) ?: return false
        val need = parse(minimum) ?: return true
        for (i in 0 until maxOf(have.size, need.size)) {
            val a = have.getOrElse(i) { 0 }
            val b = need.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return true
    }

    private fun parse(version: String?): List<Int>? {
        val core = version?.trim()?.takeWhile { it.isDigit() || it == '.' }?.trim('.') ?: return null
        if (core.isEmpty()) return null
        return core.split('.').map { it.toIntOrNull() ?: return null }
    }
}
