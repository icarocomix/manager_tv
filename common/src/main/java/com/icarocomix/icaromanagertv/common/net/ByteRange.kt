package com.icarocomix.icaromanagertv.common.net

/**
 * Interpretazione dell'intestazione HTTP `Range` per il flusso dei file della TV (v1.14),
 * secondo RFC 9110 §14 limitatamente a ciò che serve a un player: un solo intervallo in byte.
 *
 * Le forme non supportate o sintatticamente errate si ignorano (risposta completa 200), come
 * prevede la RFC; un intervallo ben formato ma che inizia oltre la fine del file è
 * [Unsatisfiable] (416).
 */
sealed class ByteRange {

    /** Nessun intervallo utilizzabile: si invia il file intero con 200. */
    data object Full : ByteRange()

    /** Intervallo [start]..[endInclusive] di un file di [total] byte: risposta 206. */
    data class Partial(val start: Long, val endInclusive: Long, val total: Long) : ByteRange() {
        val length: Long get() = endInclusive - start + 1
        val contentRange: String get() = "bytes $start-$endInclusive/$total"
    }

    /** Intervallo fuori dal file: risposta 416 con `Content-Range: bytes * /total`. */
    data class Unsatisfiable(val total: Long) : ByteRange() {
        val contentRange: String get() = "bytes */$total"
    }

    companion object {

        private const val UNIT = "bytes="

        /**
         * Intervallo richiesto da [header] su un file di [total] byte. Con [total] ignoto (< 0)
         * non posso calcolare né suffissi né limiti: rispondo sempre con il file intero.
         */
        fun parse(header: String?, total: Long): ByteRange {
            if (header == null || total < 0) return Full
            val value = header.trim()
            if (!value.startsWith(UNIT, ignoreCase = true)) return Full
            val spec = value.substring(UNIT.length).trim()
            // Più intervalli (multipart/byteranges): non li gestisco, invio il file intero.
            if (spec.isEmpty() || spec.contains(',')) return Full
            val dash = spec.indexOf('-')
            if (dash < 0) return Full
            val first = spec.substring(0, dash).trim()
            val last = spec.substring(dash + 1).trim()
            if (first.isEmpty()) return suffix(last, total)
            val start = first.toStrictLong() ?: return Full
            val end = if (last.isEmpty()) null else (last.toStrictLong() ?: return Full)
            if (end != null && end < start) return Full
            if (start >= total) return Unsatisfiable(total)
            val clampedEnd = minOf(end ?: (total - 1), total - 1)
            return Partial(start, clampedEnd, total)
        }

        /** `bytes=-n`: gli ultimi n byte (tutto il file se n supera la lunghezza). */
        private fun suffix(last: String, total: Long): ByteRange {
            val n = last.toStrictLong() ?: return Full
            if (n == 0L || total == 0L) return Unsatisfiable(total)
            val start = maxOf(0L, total - n)
            return Partial(start, total - 1, total)
        }

        /** Solo cifre decimali: niente segni, spazi interni o numeri oltre Long. */
        private fun String.toStrictLong(): Long? =
            if (isEmpty() || !all { it in '0'..'9' }) null else toLongOrNull()
    }
}
