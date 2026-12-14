package com.icarocomix.icaromanagertv.tv.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import androidx.recyclerview.widget.RecyclerView

/**
 * Elenco dei file della TV che trattiene il focus durante la navigazione verticale.
 *
 * RecyclerView, quando non trova la riga successiva tra quelle disposte, ripiega sulla ricerca
 * del focus dell'intera finestra (`super.focusSearch`). Succede proprio scorrendo veloce un elenco
 * lungo con il telecomando: la riga successiva non è ancora disposta perché la lista sta
 * scorrendo, ha aggiornamenti in sospeso (selezione, barre di avanzamento) o un layout in corso.
 * La ricerca dell'intera finestra trova allora un pulsante del pannello laterale che sta "più in
 * basso" (o "più in alto") della riga, e il focus esce dall'elenco senza che l'utente abbia
 * premuto SINISTRA.
 *
 * Qui SU e GIÙ restano nell'elenco: se RecyclerView propone una vista esterna, il focus resta
 * sulla riga attuale e porto in vista la riga successiva, focalizzandola appena è disposta.
 * Escono dall'elenco solo SU dalla prima riga (verso ricerca e percorso, navigazione esplicita) e
 * le direzioni orizzontali (SINISTRA verso il pannello laterale).
 */
class FileListView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : RecyclerView(context, attrs, defStyleAttr) {

    /** Riga che deve ricevere il focus appena disposta; [NO_POSITION] se nessuna. */
    private var pendingFocusPosition = NO_POSITION

    override fun focusSearch(focused: View?, direction: Int): View? {
        val found = super.focusSearch(focused, direction)
        if (focused == null || (direction != View.FOCUS_UP && direction != View.FOCUS_DOWN)) return found
        // Focus "parcheggiato" sulla lista durante un cambio di elenco: le righe stanno per
        // arrivare e il ripristino lo porterà sulla voce giusta; non lascio uscire SU/GIÙ.
        if (focused === this) return if (found != null && isInside(found)) found else this
        if (found != null && found !== this && isInside(found)) return found
        val item = findContainingItemView(focused) ?: return found
        val position = getChildAdapterPosition(item)
        if (position == NO_POSITION) return focused
        // SU dalla prima riga: l'utente va verso ricerca e percorso, è una scelta esplicita.
        if (direction == View.FOCUS_UP && position == 0) return found
        val target = position + if (direction == View.FOCUS_DOWN) 1 else -1
        val count = adapter?.itemCount ?: 0
        // GIÙ dall'ultima riga: nessuna destinazione, il focus resta dov'è.
        if (target !in 0 until count) return focused
        focusWhenLaidOut(target)
        return focused
    }

    /**
     * Porta in vista la riga [position] e le dà il focus al primo layout utile, purché nel
     * frattempo il focus sia ancora nell'elenco (l'utente potrebbe essere andato altrove).
     */
    private fun focusWhenLaidOut(position: Int) {
        pendingFocusPosition = position
        scrollToPosition(position)
        tryFocus(position, FOCUS_ATTEMPTS)
    }

    /**
     * Il layout dopo lo scroll avviene al passaggio di disegno successivo, non subito: riprovo per
     * un numero limitato di passaggi del main thread. Una nuova richiesta annulla la precedente.
     */
    private fun tryFocus(position: Int, attemptsLeft: Int) {
        post {
            if (pendingFocusPosition != position) return@post
            if (!hasFocus()) {
                pendingFocusPosition = NO_POSITION
                return@post
            }
            val ready = !hasPendingAdapterUpdates() && !isLayoutRequested
            val row = if (ready) findViewHolderForAdapterPosition(position)?.itemView else null
            when {
                row != null -> {
                    pendingFocusPosition = NO_POSITION
                    row.requestFocus()
                }
                attemptsLeft > 1 -> tryFocus(position, attemptsLeft - 1)
                else -> pendingFocusPosition = NO_POSITION
            }
        }
    }

    private fun isInside(view: View): Boolean {
        var current: View? = view
        while (current != null) {
            if (current === this) return true
            current = current.parent as? View
        }
        return false
    }

    private companion object {
        /** Passaggi del main thread entro cui la riga portata in vista deve essere disposta. */
        const val FOCUS_ATTEMPTS = 10
    }
}
