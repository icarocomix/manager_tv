package com.icarocomix.icaromanagertv.mobile.watch

import com.icarocomix.icaromanagertv.common.protocol.EntryKind
import com.icarocomix.icaromanagertv.common.protocol.StreamTicket
import com.icarocomix.icaromanagertv.mobile.discovery.TvEndpoint
import com.icarocomix.icaromanagertv.mobile.watch.PhoneWatchSession.State
import com.icarocomix.icaromanagertv.mobile.watch.PhoneWatchSession.StreamError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sessione di visione del telefono: indipendenza dalla TV, ritentativi, riconnessione a un
 * nuovo indirizzo, errori definitivi, chiusura solo locale.
 */
class PhoneWatchSessionTest {

    private val token = "00112233445566778899aabbccddeeff"
    private val ticket = StreamTicket(token, "film.mkv", EntryKind.VIDEO, 1_000_000, "video/x-matroska", startMs = 60_000)
    private val tv = TvEndpoint("tv-1", "Soggiorno", "192.168.1.20", 47810)

    private fun session() = PhoneWatchSession(ticket, tv)

    @Test
    fun streamUrlCarriesTvIdAndToken() {
        assertEquals("http://192.168.1.20:47810/api/stream?id=tv-1&t=$token", session().streamUrl())
        val v6 = PhoneWatchSession.buildUrl(tv.copy(host = "fe80::1"), token)
        assertTrue(v6.startsWith("http://[fe80::1]:47810/"))
    }

    /**
     * Visione contemporanea: la sessione parte dalla posizione indicata dalla TV (aggancio) e
     * da lì vive per conto suo. Nessun evento del player della TV la raggiunge: la TV può
     * fermarsi, cambiare file o mettere in pausa e lo stato del telefono non cambia.
     */
    @Test
    fun startsFromTicketPositionAndStaysActiveWithoutStreamErrors() {
        val s = session()
        assertEquals(60_000L, s.positionMs)
        s.onPlaying(61_000)
        // Nel frattempo la TV si ferma: nessuna chiamata alla sessione, il flusso continua.
        s.updatePosition(65_000)
        assertEquals(State.Active, s.state)
        assertEquals(65_000L, s.positionMs)
    }

    @Test
    fun networkErrorsRetryWithGrowingDelayThenAskTheUser() {
        val s = session()
        val delays = (1..5).map { (s.onError(StreamError.NETWORK) as State.Retrying).delayMs.also { s.onRetryStarted() } }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L), delays)
        val failed = s.onError(StreamError.NETWORK) as State.Failed
        assertTrue(failed.retryable)
        // «Riprova» dell'utente: nuovo ciclo completo di tentativi.
        assertTrue(s.retryNow())
        assertEquals(State.Active, s.state)
        assertEquals(State.Retrying(1, 1_000), s.onError(StreamError.NETWORK))
    }

    @Test
    fun playingAgainResetsTheAttempts() {
        val s = session()
        repeat(4) { s.onError(StreamError.SERVER); s.onRetryStarted() }
        s.onPlaying(70_000)
        assertEquals(State.Retrying(1, 1_000), s.onError(StreamError.SERVER))
    }

    @Test
    fun definitiveErrorsDoNotRetry() {
        for (error in listOf(StreamError.GONE, StreamError.FORBIDDEN, StreamError.UNSUPPORTED)) {
            val s = session()
            assertEquals(State.Failed(error, retryable = false), s.onError(error))
            assertFalse(s.retryNow())
        }
    }

    /** Riconnessione: la TV torna con un altro IP; si riparte dal punto raggiunto, non da capo. */
    @Test
    fun reconnectionFollowsTheSameTvAndKeepsThePosition() {
        val s = session()
        s.onPlaying(61_000)
        s.updatePosition(3_600_000)
        s.onError(StreamError.NETWORK)
        assertTrue(s.onTvEndpoint(tv.copy(host = "192.168.1.77", port = 47900)))
        s.onRetryStarted()
        assertEquals("http://192.168.1.77:47900/api/stream?id=tv-1&t=$token", s.streamUrl())
        assertEquals(3_600_000L, s.positionMs)
        assertEquals(State.Active, s.state)
    }

    @Test
    fun otherTvsOrUnchangedAddressesAreIgnored() {
        val s = session()
        assertFalse(s.onTvEndpoint(null))
        assertFalse(s.onTvEndpoint(TvEndpoint("tv-2", "Camera", "192.168.1.30", 47810)))
        assertFalse(s.onTvEndpoint(tv.copy(name = "Rinominata")))
        assertEquals("192.168.1.20", s.tv.host)
    }

    /** Stop sul telefono: stato finale, nessun ritentativo né ripresa successiva. */
    @Test
    fun phoneStopIsFinalAndLocal() {
        val s = session()
        s.onPlaying(61_000)
        s.stop()
        assertEquals(State.Stopped, s.onError(StreamError.NETWORK))
        s.onPlaying(62_000)
        s.updatePosition(99_000)
        assertEquals(State.Stopped, s.state)
        assertEquals(61_000L, s.positionMs)
        assertFalse(s.retryNow())
    }

    /** Aggancio di un altro file della TV con la visione già aperta: stesso player, stato nuovo. */
    @Test
    fun replacingTheFileResetsTheSession() {
        val s = session()
        repeat(6) { s.onError(StreamError.NETWORK) }
        val other = ticket.copy(token = "ffeeddccbbaa99887766554433221100", name = "altro.mp4", startMs = 5_000)
        s.replace(other, tv)
        assertEquals(State.Active, s.state)
        assertEquals(5_000L, s.positionMs)
        assertTrue(s.streamUrl().endsWith("t=ffeeddccbbaa99887766554433221100"))
        assertEquals(State.Retrying(1, 1_000), s.onError(StreamError.NETWORK))
    }

    @Test
    fun errorClassification() {
        assertEquals(StreamError.GONE, PhoneWatchSession.classify(2004, 410))
        assertEquals(StreamError.GONE, PhoneWatchSession.classify(2004, 416))
        assertEquals(StreamError.FORBIDDEN, PhoneWatchSession.classify(2004, 403))
        assertEquals(StreamError.NETWORK, PhoneWatchSession.classify(2004, 503))
        assertEquals(StreamError.SERVER, PhoneWatchSession.classify(2004, 500))
        // Connessione fallita / timeout di rete (2001, 2002) e timeout generico (1003).
        assertEquals(StreamError.NETWORK, PhoneWatchSession.classify(2001, null))
        assertEquals(StreamError.NETWORK, PhoneWatchSession.classify(2002, null))
        assertEquals(StreamError.NETWORK, PhoneWatchSession.classify(1003, null))
        // Contenitore illeggibile, decoder, uscita audio: formato non supportato dal telefono.
        assertEquals(StreamError.UNSUPPORTED, PhoneWatchSession.classify(3001, null))
        assertEquals(StreamError.UNSUPPORTED, PhoneWatchSession.classify(4003, null))
        assertEquals(StreamError.UNSUPPORTED, PhoneWatchSession.classify(5001, null))
        assertEquals(StreamError.SERVER, PhoneWatchSession.classify(1000, null))
    }
}
