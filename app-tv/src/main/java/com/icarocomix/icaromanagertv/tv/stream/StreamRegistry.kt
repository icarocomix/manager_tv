package com.icarocomix.icaromanagertv.tv.stream

import java.security.SecureRandom

/**
 * Gettoni di flusso per la visione sul telefono (v1.14). Ogni gettone identifica un file e
 * nient'altro: non è legato alla playlist né all'elenco della TV, quindi la visione del telefono
 * sopravvive alla navigazione della TV e alla chiusura del suo player.
 *
 * - Lo stesso file (stessa [keyOf]) riceve lo stesso gettone: riaprire non accumula voci.
 * - Al più [maxEntries] gettoni: oltre, scarto quello usato meno di recente.
 * - Un gettone non usato da [ttlMs] scade; ogni lettura del flusso ne rinnova la validità.
 *
 * Accesso concorrente dai thread di NanoHTTPD: tutto sotto un unico lock, operazioni brevi.
 * Generico sul valore per i test JVM, senza dipendere dai nodi Android.
 */
class StreamRegistry<T : Any>(
    private val keyOf: (T) -> String,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    private class Slot<T>(val value: T, val key: String, var lastUsed: Long)

    // LinkedHashMap in ordine di accesso: la testa è la voce usata meno di recente.
    private val byToken = LinkedHashMap<String, Slot<T>>(16, 0.75f, true)
    private val tokenByKey = HashMap<String, String>()
    private val lock = Any()

    /** Gettone per [value]: quello già emesso se il file è lo stesso, altrimenti uno nuovo. */
    fun issue(value: T): String = synchronized(lock) {
        val now = clock()
        purgeExpired(now)
        val key = keyOf(value)
        tokenByKey[key]?.let { existing ->
            byToken[existing]?.let { slot ->
                slot.lastUsed = now
                return existing
            }
        }
        val token = newToken()
        byToken[token] = Slot(value, key, now)
        tokenByKey[key] = token
        while (byToken.size > maxEntries) {
            val eldest = byToken.entries.iterator().next()
            remove(eldest.key)
        }
        token
    }

    /** File del gettone, rinnovandone la validità; null se sconosciuto o scaduto. */
    fun resolve(token: String?): T? = synchronized(lock) {
        if (token == null) return null
        val now = clock()
        purgeExpired(now)
        val slot = byToken[token] ?: return null
        slot.lastUsed = now
        slot.value
    }

    /** Ritira il gettone (file non più leggibile): il telefono riceverà 410. */
    fun revoke(token: String) {
        synchronized(lock) { remove(token) }
    }

    /** Ritira i gettoni dei file per cui [predicate] è vero (es. disco scollegato). */
    fun revokeWhere(predicate: (T) -> Boolean): Int = synchronized(lock) {
        val doomed = byToken.filterValues { predicate(it.value) }.keys.toList()
        doomed.forEach(::remove)
        doomed.size
    }

    val size: Int get() = synchronized(lock) { byToken.size }

    private fun purgeExpired(now: Long) {
        val doomed = byToken.filterValues { now - it.lastUsed > ttlMs }.keys.toList()
        doomed.forEach(::remove)
    }

    private fun remove(token: String) {
        val slot = byToken.remove(token) ?: return
        if (tokenByKey[slot.key] == token) tokenByKey.remove(slot.key)
    }

    /** 128 bit casuali in esadecimale minuscolo: lo stesso formato che il telefono convalida. */
    private fun newToken(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 32
        const val DEFAULT_TTL_MS = 6 * 60 * 60 * 1000L
    }
}
