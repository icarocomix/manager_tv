package com.icarocomix.icaromanagertv.mobile.watch

import android.os.SystemClock
import com.icarocomix.icaromanagertv.common.protocol.Protocol
import com.icarocomix.icaromanagertv.common.protocol.SyncSnapshot
import com.icarocomix.icaromanagertv.mobile.discovery.TvEndpoint
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Canale HTTP della visione sincronizzata (v1.15) verso il server della TV. È separato dal
 * WebSocket del file manager di proposito: il player del telefono vive in un task proprio e deve
 * restare agganciato anche quando la schermata principale è in background da tempo (lì il
 * collegamento si chiude dopo il periodo di grazia per non consumare batteria).
 *
 * Chiamate bloccanti e brevi: vanno eseguite fuori dal main thread.
 */
class TvSyncClient(private val http: OkHttpClient = sharedHttp) {

    /**
     * Stato della TV con il tempo di andata e ritorno [rttMs] della richiesta e l'istante di
     * ricezione [receivedAtMs] (`SystemClock.elapsedRealtime()`): servono a riportare la posizione
     * della TV all'istante in cui il telefono la usa.
     */
    data class Sample(val snapshot: SyncSnapshot, val rttMs: Long, val receivedAtMs: Long)

    /** Esito di un comando: eseguito, superato (la TV riproduce un altro file) o non consegnato. */
    enum class CommandResult { DONE, STALE, FAILED }

    /** @throws IOException se la TV non risponde o risponde in modo non valido */
    fun fetch(tv: TvEndpoint): Sample {
        val url = base(tv, Protocol.STREAM_SYNC_PATH).build()
        val sentAt = SystemClock.elapsedRealtime()
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("la TV ha risposto ${response.code}")
            val body = response.body?.string().orEmpty()
            val receivedAt = SystemClock.elapsedRealtime()
            val snapshot = SyncSnapshot.decode(body) ?: throw IOException("stato della TV non valido")
            return Sample(snapshot, receivedAt - sentAt, receivedAt)
        }
    }

    /** Comando play/pausa/salto sul file [token] della TV. Non lancia: l'esito è nel risultato. */
    fun command(tv: TvEndpoint, token: String, command: String, positionMs: Long? = null): CommandResult {
        val url = base(tv, Protocol.STREAM_CONTROL_PATH)
            .addQueryParameter(Protocol.TOKEN_PARAM, token)
            .addQueryParameter(Protocol.COMMAND_PARAM, command)
            .apply { positionMs?.let { addQueryParameter(Protocol.POSITION_PARAM, it.coerceAtLeast(0).toString()) } }
            .build()
        val request = Request.Builder().url(url).post(ByteArray(0).toRequestBody(null)).build()
        return try {
            http.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> CommandResult.DONE
                    response.code == 409 -> CommandResult.STALE
                    else -> CommandResult.FAILED
                }
            }
        } catch (_: IOException) {
            CommandResult.FAILED
        }
    }

    private fun base(tv: TvEndpoint, path: String): HttpUrl.Builder = HttpUrl.Builder()
        .scheme("http")
        // OkHttp accetta gli IPv6 senza parentesi quadre e le aggiunge da sé.
        .host(tv.host.removePrefix("[").removeSuffix("]"))
        .port(tv.port)
        .encodedPath(path)
        .addQueryParameter(Protocol.LOGS_ID_PARAM, tv.id)

    companion object {
        /**
         * Timeout brevi: una risposta che arriva dopo secondi non serve più alla sincronizzazione
         * (la posizione sarebbe vecchia); meglio saltare un giro e riprovare al successivo.
         */
        private val sharedHttp: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(2, TimeUnit.SECONDS)
                .writeTimeout(2, TimeUnit.SECONDS)
                .build()
        }
    }
}
