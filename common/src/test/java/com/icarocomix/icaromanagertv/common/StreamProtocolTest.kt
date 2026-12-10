package com.icarocomix.icaromanagertv.common

import com.icarocomix.icaromanagertv.common.net.ByteRange
import com.icarocomix.icaromanagertv.common.protocol.AppVersions
import com.icarocomix.icaromanagertv.common.protocol.EntryKind
import com.icarocomix.icaromanagertv.common.protocol.StreamTicket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Flusso per la visione sul telefono (v1.14): gettone, intervalli `Range` e compatibilità. */
class StreamProtocolTest {

    private val token = "0123456789abcdef0123456789abcdef"

    @Test
    fun ticketRoundTrip() {
        val ticket = StreamTicket(token, "Film è bello.mkv", EntryKind.VIDEO, 21_000_000_000L, "video/x-matroska", 754_000, 7_200_000)
        assertEquals(ticket, StreamTicket.decode(ticket.encode()))
    }

    @Test
    fun ticketWithBadTokenOrKindIsRejected() {
        assertNull(StreamTicket.decode("""{"token":"../../etc/passwd","name":"x","kind":"video"}"""))
        assertNull(StreamTicket.decode("""{"token":"${token.uppercase()}","name":"x","kind":"video"}"""))
        assertNull(StreamTicket.decode("""{"token":"$token","name":"x","kind":"dir"}"""))
        assertNull(StreamTicket.decode("""{"token":"$token","name":"x","kind":"image"}"""))
        assertNull(StreamTicket.decode("non json"))
    }

    @Test
    fun ticketDefaultsAreSafe() {
        val t = StreamTicket.decode("""{"token":"$token","kind":"audio","start":-5}""")!!
        assertEquals("?", t.name)
        assertEquals(0L, t.startMs)
        assertEquals(-1L, t.durationMs)
        assertEquals("application/octet-stream", t.mime)
    }

    @Test
    fun noOrForeignRangeMeansFullFile() {
        assertEquals(ByteRange.Full, ByteRange.parse(null, 1000))
        assertEquals(ByteRange.Full, ByteRange.parse("items=0-10", 1000))
        assertEquals(ByteRange.Full, ByteRange.parse("bytes=0-10,20-30", 1000))
        assertEquals(ByteRange.Full, ByteRange.parse("bytes=abc-", 1000))
        assertEquals(ByteRange.Full, ByteRange.parse("bytes=+5-10", 1000))
        assertEquals(ByteRange.Full, ByteRange.parse("bytes=10-5", 1000))
        assertEquals(ByteRange.Full, ByteRange.parse("bytes=99999999999999999999-", 1000))
        // Lunghezza ignota: nessun intervallo calcolabile.
        assertEquals(ByteRange.Full, ByteRange.parse("bytes=0-10", -1))
    }

    @Test
    fun openAndClosedRanges() {
        assertEquals(ByteRange.Partial(0, 999, 1000), ByteRange.parse("bytes=0-", 1000))
        assertEquals(ByteRange.Partial(100, 199, 1000), ByteRange.parse("Bytes= 100-199", 1000))
        // Fine oltre il file: si ferma all'ultimo byte.
        val clamped = ByteRange.parse("bytes=900-5000", 1000) as ByteRange.Partial
        assertEquals(999L, clamped.endInclusive)
        assertEquals(100L, clamped.length)
        assertEquals("bytes 900-999/1000", clamped.contentRange)
    }

    @Test
    fun suffixRanges() {
        assertEquals(ByteRange.Partial(900, 999, 1000), ByteRange.parse("bytes=-100", 1000))
        assertEquals(ByteRange.Partial(0, 999, 1000), ByteRange.parse("bytes=-5000", 1000))
        assertEquals(ByteRange.Unsatisfiable(1000), ByteRange.parse("bytes=-0", 1000))
    }

    @Test
    fun rangeBeyondTheEndIsUnsatisfiable() {
        val r = ByteRange.parse("bytes=1000-", 1000)
        assertEquals(ByteRange.Unsatisfiable(1000), r)
        assertEquals("bytes */1000", (r as ByteRange.Unsatisfiable).contentRange)
        assertEquals(ByteRange.Unsatisfiable(0), ByteRange.parse("bytes=0-", 0))
    }

    @Test
    fun hugeFilesKeepLongPrecision() {
        val total = 25L * 1024 * 1024 * 1024
        val r = ByteRange.parse("bytes=${total - 10}-", total) as ByteRange.Partial
        assertEquals(10L, r.length)
    }

    @Test
    fun phoneViewingNeedsTv114() {
        assertTrue(AppVersions.atLeast("1.14.0", AppVersions.PHONE_VIEWING))
        assertTrue(AppVersions.atLeast("1.14.2-debug", AppVersions.PHONE_VIEWING))
        assertFalse(AppVersions.atLeast("1.13.1", AppVersions.PHONE_VIEWING))
        assertTrue(StreamTicket.isValidToken(token))
        assertFalse(StreamTicket.isValidToken(null))
    }
}
