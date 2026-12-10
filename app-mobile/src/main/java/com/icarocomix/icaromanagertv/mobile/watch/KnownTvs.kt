package com.icarocomix.icaromanagertv.mobile.watch

import com.icarocomix.icaromanagertv.mobile.discovery.TvEndpoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Ultimo indirizzo noto della TV collegata, condiviso a livello di processo (v1.14). Lo scrive
 * il client WebSocket a ogni saluto della TV; lo legge il player del telefono, che vive in
 * un'activity separata, per seguire la TV se cambia indirizzo durante una visione.
 */
object KnownTvs {
    private val _latest = MutableStateFlow<TvEndpoint?>(null)
    val latest: StateFlow<TvEndpoint?> = _latest.asStateFlow()

    fun update(endpoint: TvEndpoint) {
        _latest.value = endpoint
    }
}
