package com.icarocomix.icaromanagertv.mobile.watch

import com.icarocomix.icaromanagertv.mobile.watch.TvSyncPolicy.Observation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Visione sincronizzata: il telefono segue la TV (pausa, posizione, velocità) correggendo lo
 * scarto con la velocità o con un salto, senza oscillare dopo i salti o i comandi del telefono.
 */
class TvSyncPolicyTest {

    private fun obs(
        now: Long,
        tv: Long,
        phone: Long,
        advancing: Boolean = true,
        ready: Boolean = true,
        speed: Float = 1f,
        rtt: Long = 30,
    ) = Observation(now, tv, advancing, speed, phone, ready, rtt)

    @Test
    fun inSyncKeepsTvSpeed() {
        val a = TvSyncPolicy().decide(obs(10_000, tv = 600_000, phone = 600_080))!!
        assertTrue(a.play)
        assertEquals(1f, a.speed)
        assertNull(a.seekToMs)
    }

    @Test
    fun smallDriftIsCorrectedWithSpeedInTheRightDirection() {
        val p = TvSyncPolicy()
        val behind = p.decide(obs(10_000, tv = 600_000, phone = 599_500))!!
        assertTrue("telefono indietro → più veloce", behind.speed > 1f)
        assertNull(behind.seekToMs)
        val ahead = p.decide(obs(11_000, tv = 600_000, phone = 600_500))!!
        assertTrue("telefono avanti → più lento", ahead.speed < 1f)
        // Correzione limitata anche con scarto vicino alla soglia del salto.
        val near = p.decide(obs(12_000, tv = 600_000, phone = 598_100))!!
        assertEquals(1.08f, near.speed, 0.001f)
    }

    @Test
    fun correctionFollowsTvSpeed() {
        val a = TvSyncPolicy().decide(obs(10_000, tv = 600_000, phone = 600_000, speed = 1.5f))!!
        assertEquals(1.5f, a.speed)
    }

    @Test
    fun largeDriftSeeksAheadByLeadAndLearnsFromOutcome() {
        val p = TvSyncPolicy()
        val a = p.decide(obs(10_000, tv = 600_000, phone = 590_000))!!
        assertEquals(600_500L, a.seekToMs)
        // Dopo il salto il telefono carica: nessun nuovo salto durante l'attesa.
        assertNull(p.decide(obs(11_000, tv = 601_000, phone = 600_500, ready = false))!!.seekToMs)
        // Primo dato stabile: il telefono è 700 ms indietro → l'anticipo cresce di 700 ms.
        val settled = p.decide(obs(12_500, tv = 603_000, phone = 602_300))!!
        assertEquals(1_200L, p.seekLeadMs)
        assertNull(settled.seekToMs)
        assertTrue(settled.speed > 1f)
    }

    @Test
    fun noRepeatedSeeksWithinCooldown() {
        val p = TvSyncPolicy()
        assertNotNull(p.decide(obs(10_000, tv = 600_000, phone = 590_000))!!.seekToMs)
        // Ancora lontano ma il salto precedente è recente: aspetto.
        assertNull(p.decide(obs(11_000, tv = 601_000, phone = 591_000))!!.seekToMs)
        assertNotNull(p.decide(obs(13_100, tv = 603_100, phone = 593_000))!!.seekToMs)
    }

    @Test
    fun tvPausedPausesPhoneAndAlignsPosition() {
        val p = TvSyncPolicy()
        val a = p.decide(obs(10_000, tv = 600_000, phone = 601_200, advancing = false))!!
        assertFalse(a.play)
        assertEquals(600_000L, a.seekToMs)
        // Entro la tolleranza: solo pausa, nessun salto.
        val b = TvSyncPolicy().decide(obs(10_000, tv = 600_000, phone = 600_300, advancing = false))!!
        assertFalse(b.play)
        assertNull(b.seekToMs)
    }

    @Test
    fun phoneBufferingOrSlowNetworkOnlyFollowsPlayState() {
        val p = TvSyncPolicy()
        val loading = p.decide(obs(10_000, tv = 600_000, phone = 580_000, ready = false))!!
        assertTrue(loading.play)
        assertNull(loading.seekToMs)
        val slow = p.decide(obs(10_000, tv = 600_000, phone = 580_000, rtt = 2_000))!!
        assertTrue(slow.play)
        assertNull(slow.seekToMs)
        assertEquals(1f, slow.speed)
    }

    @Test
    fun localCommandIsNotUndoneByStaleTvState() {
        val p = TvSyncPolicy()
        // Pausa data sul telefono: la TV risponde ancora «in avanzamento» per un attimo.
        p.onLocalCommand(10_000, seeked = false)
        assertNull(p.decide(obs(10_500, tv = 600_000, phone = 599_000)))
        // Passata l'attesa, lo stato della TV (ormai in pausa) torna a comandare.
        val after = p.decide(obs(11_600, tv = 599_100, phone = 599_000, advancing = false))!!
        assertFalse(after.play)
    }

    @Test
    fun fileChangeWaitsForStartupAndLearnsLead() {
        val p = TvSyncPolicy()
        p.onFileChanged(10_000)
        // Il telefono è partito 1,5 s indietro: nessun salto subito, ma l'anticipo si adegua.
        val a = p.decide(obs(11_000, tv = 1_500, phone = 0, ready = true))!!
        assertNull(a.seekToMs)
        assertEquals(2_000L, p.seekLeadMs)
    }

    @Test
    fun seekLeadIsBounded() {
        val p = TvSyncPolicy()
        p.onFileChanged(0)
        p.decide(obs(1_000, tv = 60_000, phone = 0))
        assertEquals(4_000L, p.seekLeadMs)
        p.onFileChanged(10_000)
        p.decide(obs(11_000, tv = 0, phone = 60_000))
        assertEquals(0L, p.seekLeadMs)
    }
}
