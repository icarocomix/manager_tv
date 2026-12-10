package com.icarocomix.icaromanagertv.common.protocol

import org.json.JSONException
import org.json.JSONObject

/**
 * Risposta di [Protocol.STREAM_OPEN_PATH] (v1.14): il gettone con cui il telefono legge il file
 * da [Protocol.STREAM_PATH] e i dati per mostrarlo.
 *
 * - [startMs]: posizione da cui iniziare. Agganciando il file della TV è la posizione attuale
 *   della TV; aprendo una voce dell'elenco è il punto salvato dalla TV (0 se assente);
 * - [durationMs]: durata nota alla TV, -1 se ignota (la ricava comunque il player del telefono).
 *
 * Il gettone non è legato alla playlist né all'elenco della TV: la visione del telefono continua
 * anche se la TV naviga altrove o chiude il proprio player.
 */
data class StreamTicket(
    val token: String,
    val name: String,
    val kind: EntryKind,
    val size: Long,
    val mime: String,
    val startMs: Long = 0,
    val durationMs: Long = -1,
) {
    fun encode(): String = JSONObject()
        .put("token", token)
        .put("name", name)
        .put("kind", kind.wire)
        .put("size", size)
        .put("mime", mime)
        .put("start", startMs)
        .put("dur", durationMs)
        .toString()

    companion object {

        /** Gettone ben formato: esadecimale, lunghezza fissa. Rifiuto subito tutto il resto. */
        private val TOKEN_PATTERN = Regex("^[0-9a-f]{32}$")

        fun isValidToken(token: String?): Boolean = token != null && TOKEN_PATTERN.matches(token)

        /**
         * Decodifica difensiva: null se il JSON è malformato, il gettone non è valido o il file
         * non è riproducibile (cartelle, immagini, altri file).
         */
        fun decode(text: String): StreamTicket? = try {
            val o = JSONObject(text)
            val token = o.optString("token")
            val kind = EntryKind.fromWire(o.optString("kind"))
            if (!isValidToken(token) || !isPlayable(kind)) {
                null
            } else {
                StreamTicket(
                    token = token,
                    name = o.optString("name").ifBlank { "?" },
                    kind = kind,
                    size = o.optLong("size", -1),
                    mime = o.optString("mime").ifBlank { "application/octet-stream" },
                    startMs = o.optLong("start", 0).coerceAtLeast(0),
                    durationMs = o.optLong("dur", -1),
                )
            }
        } catch (_: JSONException) {
            null
        }

        /** Famiglie che il telefono sa riprodurre in streaming. */
        fun isPlayable(kind: EntryKind): Boolean = kind == EntryKind.VIDEO || kind == EntryKind.AUDIO
    }
}
