package com.icarocomix.icaromanagertv.tv.stream

import com.icarocomix.icaromanagertv.common.protocol.StreamTicket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Gettoni della visione sul telefono: indipendenti dal player della TV, scadenza, limite di
 * voci, ritiro per disco scollegato, accesso concorrente dai thread del server.
 */
class StreamRegistryTest {

    /** File di prova: il percorso fa da chiave, come `ProgressStore.keyOf` per i nodi POSIX. */
    private data class FakeFile(val path: String)

    private var now = 1_000_000L
    private fun registry(max: Int = 32, ttl: Long = 60_000) =
        StreamRegistry<FakeFile>(keyOf = { it.path }, maxEntries = max, ttlMs = ttl, clock = { now })

    @Test
    fun tokensHaveTheWireFormat() {
        val token = registry().issue(FakeFile("/mnt/usb/a.mkv"))
        assertTrue(StreamTicket.isValidToken(token))
    }

    @Test
    fun sameFileSameTokenDifferentFileDifferentToken() {
        val r = registry()
        val a = r.issue(FakeFile("/mnt/usb/a.mkv"))
        assertEquals(a, r.issue(FakeFile("/mnt/usb/a.mkv")))
        assertNotEquals(a, r.issue(FakeFile("/mnt/usb/b.mkv")))
        assertEquals(2, r.size)
    }

    /**
     * La TV ferma il proprio player o passa a un altro file: il registro non ne sa nulla, il
     * gettone del telefono resta valido (visione del telefono che prosegue).
     */
    @Test
    fun tokenSurvivesTvActivityAndIsRenewedByUse() {
        val r = registry(ttl = 60_000)
        val film = FakeFile("/mnt/usb/film.mkv")
        val token = r.issue(film)
        // La TV apre altri file: altri gettoni, il primo resta.
        r.issue(FakeFile("/mnt/usb/altro.mkv"))
        now += 50_000
        assertEquals(film, r.resolve(token))
        // L'uso rinnova: 50 s dopo l'ultima lettura è ancora valido anche se emesso 100 s fa.
        now += 50_000
        assertEquals(film, r.resolve(token))
    }

    @Test
    fun unusedTokenExpires() {
        val r = registry(ttl = 60_000)
        val token = r.issue(FakeFile("/mnt/usb/a.mkv"))
        now += 60_001
        assertNull(r.resolve(token))
        assertEquals(0, r.size)
    }

    @Test
    fun leastRecentlyUsedIsEvictedBeyondTheLimit() {
        val r = registry(max = 2)
        val a = r.issue(FakeFile("a"))
        val b = r.issue(FakeFile("b"))
        r.resolve(a) // a usato più di recente di b
        val c = r.issue(FakeFile("c"))
        assertEquals(FakeFile("a"), r.resolve(a))
        assertNull(r.resolve(b))
        assertEquals(FakeFile("c"), r.resolve(c))
        // b riaperto: nuovo gettone, il vecchio resta invalido.
        val b2 = r.issue(FakeFile("b"))
        assertNotEquals(b, b2)
    }

    @Test
    fun unknownOrMalformedTokensResolveToNull() {
        val r = registry()
        r.issue(FakeFile("a"))
        assertNull(r.resolve(null))
        assertNull(r.resolve("0123456789abcdef0123456789abcdef"))
        assertNull(r.resolve("../../etc/passwd"))
    }

    @Test
    fun unpluggedDiskRevokesOnlyItsTokens() {
        val r = registry()
        val usb = r.issue(FakeFile("/mnt/media_rw/USB1/film.mkv"))
        val other = r.issue(FakeFile("/mnt/media_rw/USB10/film.mkv"))
        val revoked = r.revokeWhere { it.path.startsWith("/mnt/media_rw/USB1/") }
        assertEquals(1, revoked)
        assertNull(r.resolve(usb))
        assertEquals(FakeFile("/mnt/media_rw/USB10/film.mkv"), r.resolve(other))
        // Revoca esplicita (file illeggibile): idempotente.
        r.revoke(other)
        r.revoke(other)
        assertNull(r.resolve(other))
    }

    @Test
    fun concurrentIssueOfTheSameFileYieldsOneToken() {
        // Limite ampio: qui verifico l'atomicità, non lo scarto delle voci vecchie.
        val r = StreamRegistry<FakeFile>(keyOf = { it.path }, maxEntries = 1_000)
        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        val tokens = java.util.Collections.synchronizedSet(HashSet<String>())
        repeat(200) { i ->
            pool.execute {
                start.await()
                tokens += r.issue(FakeFile("/mnt/usb/same.mkv"))
                r.resolve(r.issue(FakeFile("/mnt/usb/f$i.mkv")))
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals(1, tokens.size)
        assertEquals(201, r.size)
    }
}
