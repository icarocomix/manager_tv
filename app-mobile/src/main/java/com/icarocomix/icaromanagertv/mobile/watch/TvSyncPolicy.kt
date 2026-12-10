package com.icarocomix.icaromanagertv.mobile.watch

import kotlin.math.abs

/**
 * Regole della visione sincronizzata (v1.15): il player del telefono segue quello della TV, così
 * spostarsi dalla TV al telefono (e tornare) non fa ricominciare né perdere il punto. Funzione
 * di decisione pura, senza Android né player, verificabile con test JVM; l'activity le passa le
 * osservazioni e ne esegue le azioni.
 *
 * Strategia, sullo scarto `telefono − TV` (positivo: il telefono è avanti):
 * - TV ferma (pausa, caricamento, domanda di ripresa): il telefono si ferma e, se lo scarto
 *   supera [Config.pausedToleranceMs], si porta sulla posizione della TV;
 * - TV in avanzamento, scarto entro [Config.deadBandMs]: velocità della TV;
 * - scarto fino a [Config.seekThresholdMs]: correzione morbida della velocità, proporzionale allo
 *   scarto e limitata a ±[Config.maxCorrection] (impercettibile, l'altezza del suono resta);
 * - scarto oltre: salto alla posizione della TV più un anticipo che compensa il tempo di
 *   caricamento del telefono dopo il salto, imparato dall'esito dei salti precedenti.
 *
 * Nessuna correzione mentre il telefono carica (la posizione è ferma per motivi suoi), per
 * [Config.seekCooldownMs] dopo un salto e per [Config.localHoldMs] dopo un comando dato dal
 * telefono, finché la TV non lo ha applicato e lo riporta nel suo stato.
 */
class TvSyncPolicy(private val config: Config = Config()) {

    data class Config(
        val deadBandMs: Long = 120,
        val seekThresholdMs: Long = 2_000,
        /** Scarto che produce la correzione massima: lo scarto si recupera in circa questo tempo. */
        val catchUpMs: Long = 10_000,
        val maxCorrection: Float = 0.08f,
        val pausedToleranceMs: Long = 400,
        val seekCooldownMs: Long = 3_000,
        val localHoldMs: Long = 1_500,
        val initialSeekLeadMs: Long = 500,
        val maxSeekLeadMs: Long = 4_000,
        /** Oltre questo tempo di andata e ritorno la posizione stimata della TV non è affidabile. */
        val maxRttMs: Long = 800,
    )

    /**
     * Osservazione a un istante [nowMs] (orologio monotono del telefono):
     * - [tvPositionMs]: posizione della TV già riportata a [nowMs] (latenza e tempo trascorso);
     * - [tvAdvancing]: la posizione della TV avanza; [tvSpeed]: sua velocità;
     * - [phonePositionMs]: posizione del player del telefono; [phoneReady]: il telefono ha dati
     *   e non sta caricando;
     * - [rttMs]: andata e ritorno della richiesta da cui viene la posizione della TV.
     */
    data class Observation(
        val nowMs: Long,
        val tvPositionMs: Long,
        val tvAdvancing: Boolean,
        val tvSpeed: Float,
        val phonePositionMs: Long,
        val phoneReady: Boolean,
        val rttMs: Long,
    )

    /** Cosa fare sul player del telefono: riproduzione, velocità ed eventuale salto. */
    data class Action(val play: Boolean, val speed: Float, val seekToMs: Long? = null)

    /** Anticipo attuale dei salti (ms di posizione della TV a velocità 1). */
    var seekLeadMs: Long = config.initialSeekLeadMs
        private set

    private var lastSeekAt = Long.MIN_VALUE / 2
    private var holdUntil = Long.MIN_VALUE / 2

    /** Salto in attesa di verifica: alla prima osservazione stabile ne misuro l'esito. */
    private var pendingSeekCheck = false

    /**
     * Comando dato dal telefono (play, pausa, salto) e inviato alla TV: per un breve tratto non
     * correggo, altrimenti la risposta precedente della TV annullerebbe il comando appena dato.
     */
    fun onLocalCommand(nowMs: Long, seeked: Boolean) {
        holdUntil = nowMs + config.localHoldMs
        if (seeked) {
            lastSeekAt = nowMs
            pendingSeekCheck = false
        }
    }

    /** Nuovo file (la TV è passata ad altro): l'anticipo imparato resta, le attese no. */
    fun onFileChanged(nowMs: Long) {
        lastSeekAt = nowMs
        holdUntil = Long.MIN_VALUE / 2
        pendingSeekCheck = true
    }

    /** Azione per l'osservazione [o]; null = lasciare il player com'è. */
    fun decide(o: Observation): Action? {
        val speed = o.tvSpeed.takeIf { it.isFinite() && it > 0f } ?: 1f
        // Comando appena dato dal telefono: lascio il player com'è, la TV si sta adeguando.
        if (o.nowMs < holdUntil) return null
        val drift = o.phonePositionMs - o.tvPositionMs
        val reliable = o.rttMs in 0..config.maxRttMs

        if (!o.tvAdvancing) {
            val seek = if (reliable && o.phoneReady && abs(drift) > config.pausedToleranceMs && cooledDown(o.nowMs)) {
                lastSeekAt = o.nowMs
                pendingSeekCheck = false
                o.tvPositionMs
            } else {
                null
            }
            return Action(play = false, speed = speed, seekToMs = seek)
        }

        // Il telefono sta caricando o la stima non è affidabile: solo riproduzione e velocità.
        if (!o.phoneReady || !reliable) return Action(play = true, speed = speed)

        if (pendingSeekCheck) {
            // Primo dato stabile dopo un salto: lo scarto residuo dice quanto anticipo serviva.
            pendingSeekCheck = false
            seekLeadMs = (seekLeadMs - (drift / speed).toLong()).coerceIn(0, config.maxSeekLeadMs)
        }

        if (abs(drift) > config.seekThresholdMs) {
            if (!cooledDown(o.nowMs)) return Action(play = true, speed = speed)
            lastSeekAt = o.nowMs
            pendingSeekCheck = true
            return Action(play = true, speed = speed, seekToMs = o.tvPositionMs + (seekLeadMs * speed).toLong())
        }
        if (abs(drift) <= config.deadBandMs) return Action(play = true, speed = speed)
        val correction = (drift.toFloat() / config.catchUpMs).coerceIn(-config.maxCorrection, config.maxCorrection)
        // Telefono avanti (drift > 0) → più lento; indietro → più veloce.
        return Action(play = true, speed = speed * (1f - correction))
    }

    private fun cooledDown(nowMs: Long) = nowMs - lastSeekAt >= config.seekCooldownMs
}
