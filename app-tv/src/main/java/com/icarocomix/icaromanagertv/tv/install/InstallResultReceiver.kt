package com.icarocomix.icaromanagertv.tv.install

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import com.icarocomix.icaromanagertv.tv.R
import com.icarocomix.icaromanagertv.tv.TvApp

/**
 * Esito delle sessioni di [ApkInstaller], inviato dal sistema. Mostra la conferma quando il
 * sistema la richiede e annuncia il risultato finale con un toast che arriva a TV e telefono.
 * Non esportato: lo raggiunge solo il PendingIntent creato dall'app.
 */
class InstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = TvApp.instance
        val name = intent.getStringExtra(EXTRA_FILE_NAME) ?: context.getString(R.string.apk_unknown_name)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Log.i(TAG, "Esito installazione di $name: stato $status ${detail.orEmpty()}")
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = confirmationIntent(intent)
                if (confirm == null) {
                    app.controller.announce(context.getString(R.string.apk_failed, name, context.getString(R.string.apk_err_generic)))
                    return
                }
                app.apkInstaller.showConfirmation(confirm)
                app.controller.announce(context.getString(R.string.apk_confirm_on_tv, name))
            }
            PackageInstaller.STATUS_SUCCESS -> app.controller.announce(context.getString(R.string.apk_installed, name))
            PackageInstaller.STATUS_FAILURE_ABORTED -> app.controller.announce(context.getString(R.string.apk_aborted, name))
            else -> app.controller.announce(context.getString(R.string.apk_failed, name, describe(context, status)))
        }
    }

    private fun confirmationIntent(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }

    /** Cause più comuni in parole semplici; il messaggio tecnico resta nel log. */
    private fun describe(context: Context, status: Int): String = context.getString(
        when (status) {
            PackageInstaller.STATUS_FAILURE_CONFLICT -> R.string.apk_err_conflict
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> R.string.apk_err_incompatible
            PackageInstaller.STATUS_FAILURE_INVALID -> R.string.apk_err_invalid
            PackageInstaller.STATUS_FAILURE_STORAGE -> R.string.apk_err_storage
            PackageInstaller.STATUS_FAILURE_BLOCKED -> R.string.apk_err_blocked
            else -> R.string.apk_err_generic
        },
    )

    companion object {
        private const val TAG = "InstallResultReceiver"
        const val EXTRA_FILE_NAME = "com.icarocomix.icaromanagertv.tv.extra.APK_NAME"
    }
}
