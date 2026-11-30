package com.icarocomix.icaromanagertv.tv.install

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.icarocomix.icaromanagertv.tv.storage.FileOperations
import com.icarocomix.icaromanagertv.tv.storage.Node
import com.icarocomix.icaromanagertv.tv.ui.UiLauncher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Installazione sulla TV di un APK presente sui dischi (v1.12), con l'installer di sistema
 * ([PackageInstaller]) e non con `ACTION_VIEW`: la sessione riceve il file come flusso (vale sia
 * per i percorsi POSIX sia per gli alberi SAF, senza URI da esporre) e l'esito arriva come
 * broadcast ([InstallResultReceiver]), così TV e telefono sanno se l'installazione è riuscita.
 *
 * Android chiede sempre all'utente la conferma a schermo: quando la sessione è pronta il sistema
 * restituisce l'Intent della conferma, che porto in primo piano anche con l'app in background.
 */
class ApkInstaller(private val context: Context, private val files: FileOperations, private val ui: UiLauncher) {

    /** Permesso «Installa app sconosciute» per Manager TV (concesso dall'utente o da ADB). */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Apre sulla TV l'impostazione «Installa app sconosciute» di Manager TV. */
    fun requestPermission() {
        ui.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
    }

    /** Mostra la conferma di installazione chiesta dal sistema. */
    fun showConfirmation(confirm: Intent) {
        ui.startActivity(confirm)
    }

    /**
     * Copia l'APK in una nuova sessione e la conferma; l'esito arriva a [InstallResultReceiver].
     * Bloccante sull'I/O: va chiamata da un thread di I/O. Annullabile tra un blocco e l'altro:
     * la sessione abbandonata non lascia nulla sulla TV.
     */
    suspend fun install(node: Node, onProgress: (permille: Int) -> Unit) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            if (node.size > 0) setSize(node.size)
            // Da Android 13 il sistema distingue la provenienza: un file locale, non uno store.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE)
            }
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                files.openRead(node).use { input ->
                    session.openWrite(BASE_APK, 0, if (node.size > 0) node.size else -1).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        var written = 0L
                        var lastPermille = -1
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            written += n
                            if (node.size > 0) {
                                val permille = (written * 1000 / node.size).toInt().coerceIn(0, 999)
                                if (permille != lastPermille) {
                                    lastPermille = permille
                                    onProgress(permille)
                                }
                            }
                        }
                        session.fsync(output)
                    }
                }
                // PendingIntent mutabile: il sistema vi aggiunge stato ed eventuale Intent di
                // conferma. Esplicito verso il nostro ricevitore non esportato.
                val result = Intent(context, InstallResultReceiver::class.java)
                    .setPackage(context.packageName)
                    .putExtra(InstallResultReceiver.EXTRA_FILE_NAME, node.name)
                val pending = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    result,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pending.intentSender)
                Log.i(TAG, "Sessione di installazione $sessionId per ${node.name} confermata")
            }
        } catch (e: Throwable) {
            // Annullamento o errore di lettura/scrittura: abbandono la sessione, altrimenti
            // resterebbe sulla TV con i byte già copiati.
            runCatching { installer.abandonSession(sessionId) }
            if (e !is CancellationException) Log.w(TAG, "Installazione di ${node.name} non avviata", e)
            throw e
        }
    }

    private companion object {
        const val TAG = "ApkInstaller"
        const val BASE_APK = "base.apk"
        const val BUFFER_SIZE = 256 * 1024
    }
}
