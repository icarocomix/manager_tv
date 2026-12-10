package com.icarocomix.icaromanagertv.common.protocol

import org.json.JSONException
import org.json.JSONObject

/**
 * Risposta di [Protocol.STREAM_SYNC_PATH] (v1.15): lo stato del player della TV che il telefono
 * segue nella visione sincronizzata.
 *
 * - [active] false: la TV non riproduce nulla (player chiuso); gli altri campi non contano;
 * - [ticket]: il file in riproduzione con il suo gettone (stesso file → stesso gettone), con
 *   `startMs` uguale a [positionMs];
 * - [positionMs]: posizione della TV estrapolata all'istante in cui la TV ha scritto la risposta;
 * - [playing]: intenzione di riproduzione (play/pausa) della TV;
 * - [advancing]: la posizione della TV sta avanzando (in riproduzione e non in caricamento):
 *   solo in questo caso il telefono aggiunge il tempo trascorso alla posizione ricevuta;
 * - [speed]: velocità di riproduzione della TV (1 = normale).
 */
data class SyncSnapshot(
    val active: Boolean,
    val ticket: StreamTicket? = null,
    val positionMs: Long = 0,
    val playing: Boolean = false,
    val advancing: Boolean = false,
    val speed: Float = 1f,
) {
    fun encode(): String {
        val o = JSONObject().put("active", active)
        if (active && ticket != null) {
            o.put("ticket", JSONObject(ticket.encode()))
                .put("pos", positionMs)
                .put("playing", playing)
                .put("advancing", advancing)
                .put("speed", speed.toDouble())
        }
        return o.toString()
    }

    companion object {
        val IDLE = SyncSnapshot(active = false)

        /** Velocità accettate: fuori da questo intervallo il valore è sicuramente errato. */
        private const val MIN_SPEED = 0.1f
        private const val MAX_SPEED = 8f

        /**
         * Decodifica difensiva: null se il JSON è malformato; un'istantanea «attiva» senza un
         * gettone valido vale come TV inattiva (il telefono non ha un file da seguire).
         */
        fun decode(text: String): SyncSnapshot? = try {
            val o = JSONObject(text)
            val ticket = o.optJSONObject("ticket")?.let { StreamTicket.decode(it.toString()) }
            if (!o.optBoolean("active", false) || ticket == null) {
                IDLE
            } else {
                val speed = o.optDouble("speed", 1.0).toFloat()
                val playing = o.optBoolean("playing", false)
                SyncSnapshot(
                    active = true,
                    ticket = ticket,
                    positionMs = o.optLong("pos", 0).coerceAtLeast(0),
                    playing = playing,
                    advancing = playing && o.optBoolean("advancing", false),
                    speed = if (speed.isFinite() && speed in MIN_SPEED..MAX_SPEED) speed else 1f,
                )
            }
        } catch (_: JSONException) {
            null
        }
    }
}
