package com.icarocomix.icaromanagertv.mobile.launch

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Accoppiamento salvato: indirizzo, nome mDNS e impronta del certificato della TV. */
data class Pairing(val host: String, val serviceName: String?, val fingerprint: String, val tvName: String)

/**
 * Persistenza dell'accoppiamento con il servizio di controllo remoto della TV (nessun segreto:
 * la chiave privata resta nell'AndroidKeyStore). Unica istanza condivisa tra l'apertura dell'app
 * ([TvStarter]) e il telecomando generale: espongo lo stato come flusso perché la sessione
 * persistente deve accorgersi subito di un nuovo abbinamento o di un cambio di indirizzo.
 */
class PairingStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _pairing = MutableStateFlow(load())

    val pairing: StateFlow<Pairing?> = _pairing.asStateFlow()

    fun current(): Pairing? = _pairing.value

    fun save(pairing: Pairing) {
        prefs.edit()
            .putString(KEY_HOST, pairing.host)
            .putString(KEY_SERVICE, pairing.serviceName)
            .putString(KEY_FINGERPRINT, pairing.fingerprint)
            .putString(KEY_NAME, pairing.tvName)
            .apply()
        _pairing.value = pairing
    }

    /** Aggiorno solo l'indirizzo (TV ritrovata via mDNS con un IP diverso), se è cambiato. */
    fun updateHost(host: String) {
        val saved = _pairing.value ?: return
        if (saved.host != host) save(saved.copy(host = host))
    }

    private fun load(): Pairing? {
        val host = prefs.getString(KEY_HOST, null) ?: return null
        val fingerprint = prefs.getString(KEY_FINGERPRINT, null) ?: return null
        return Pairing(host, prefs.getString(KEY_SERVICE, null), fingerprint, prefs.getString(KEY_NAME, null) ?: host)
    }

    private companion object {
        const val PREFS = "atv_pairing"
        const val KEY_HOST = "host"
        const val KEY_SERVICE = "service"
        const val KEY_FINGERPRINT = "fingerprint"
        const val KEY_NAME = "name"
    }
}
