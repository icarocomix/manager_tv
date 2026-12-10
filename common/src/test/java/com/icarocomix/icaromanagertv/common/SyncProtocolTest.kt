package com.icarocomix.icaromanagertv.common

import com.icarocomix.icaromanagertv.common.protocol.AppVersions
import com.icarocomix.icaromanagertv.common.protocol.EntryKind
import com.icarocomix.icaromanagertv.common.protocol.StreamTicket
import com.icarocomix.icaromanagertv.common.protocol.SyncSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Visione sincronizzata (v1.15): istantanea del player della TV e soglia di versione. */
class SyncProtocolTest {

    private val ticket = StreamTicket("0123456789abcdef0123456789abcdef", "Film.mkv", EntryKind.VIDEO, 5_000_000_000L, "video/x-matroska", 600_000, 7_200_000)

    @Test
    fun snapshotRoundTrip() {
        val snap = SyncSnapshot(true, ticket, 600_000, playing = true, advancing = true, speed = 1.25f)
        assertEquals(snap, SyncSnapshot.decode(snap.encode()))
    }

    @Test
    fun idleRoundTrip() {
        assertEquals(SyncSnapshot.IDLE, SyncSnapshot.decode(SyncSnapshot.IDLE.encode()))
    }

    @Test
    fun activeWithoutValidTicketIsIdle() {
        assertFalse(SyncSnapshot.decode("""{"active":true,"pos":10}""")!!.active)
        assertFalse(SyncSnapshot.decode("""{"active":true,"ticket":{"token":"xx","kind":"video"}}""")!!.active)
        assertNull(SyncSnapshot.decode("non json"))
    }

    @Test
    fun badValuesAreSanitized() {
        val json = """{"active":true,"ticket":${ticket.encode()},"pos":-4,"playing":false,"advancing":true,"speed":1000}"""
        val snap = SyncSnapshot.decode(json)!!
        assertEquals(0L, snap.positionMs)
        // In pausa la posizione non può avanzare, qualunque cosa dica il campo.
        assertFalse(snap.advancing)
        assertEquals(1f, snap.speed)
    }

    @Test
    fun syncNeedsTv115() {
        assertFalse(AppVersions.atLeast("1.14.0", AppVersions.PHONE_SYNC))
        assertTrue(AppVersions.atLeast("1.15.0-debug", AppVersions.PHONE_SYNC))
    }
}
