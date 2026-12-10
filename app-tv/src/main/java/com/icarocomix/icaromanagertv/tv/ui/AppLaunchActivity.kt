package com.icarocomix.icaromanagertv.tv.ui

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.icarocomix.icaromanagertv.common.protocol.LaunchableApps
import com.icarocomix.icaromanagertv.common.protocol.Protocol
import com.icarocomix.icaromanagertv.tv.TvApp

/**
 * Trampolino invisibile per aprire un'app della TV su richiesta del telefono (v1.13).
 *
 * Il telefono apre [Protocol.APP_LAUNCH_LINK] tramite il servizio di sistema della TV: il sistema
 * avvia questa activity in primo piano (anche con Manager TV chiusa), quindi l'avvio dell'app
 * richiesta non incorre nel blocco degli avvii da background di Android 10+, che invece colpisce
 * il messaggio companion quando Manager TV è solo un servizio. Tema NoDisplay: nessuna finestra,
 * l'activity deve chiudersi entro onCreate.
 *
 * L'activity è esportata (deve esserlo per il link): accetto solo i pacchetti di
 * [LaunchableApps], quindi nessun'altra app della TV può usarla per avviare app arbitrarie.
 */
class AppLaunchActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val packageName = intent?.data?.getQueryParameter(Protocol.APP_LAUNCH_PARAM)
        if (!LaunchableApps.isAllowed(packageName)) {
            Log.w(TAG, "Link di avvio rifiutato: pacchetto non ammesso ($packageName)")
            finish()
            return
        }
        val app = TvApp.instance
        // Sono in primo piano: nessun avviso sull'avvio da background.
        val result = app.launcher.launchApp(packageName!!, fromForeground = true)
        // L'esito negativo (app non installata, avvio negato) arriva anche al telefono.
        result.message?.let(app.controller::announce)
        finish()
    }

    private companion object {
        const val TAG = "AppLaunchActivity"
    }
}
