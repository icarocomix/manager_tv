package com.icarocomix.icaromanagertv.mobile.ui

import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import com.icarocomix.icaromanagertv.common.protocol.EntryKind
import com.icarocomix.icaromanagertv.common.protocol.StreamTicket
import com.icarocomix.icaromanagertv.common.protocol.Listing
import com.icarocomix.icaromanagertv.common.ui.EntryAdapter
import com.icarocomix.icaromanagertv.mobile.R

/**
 * Selezione multipla del file manager del telefono (v1.12): voci spuntate dell'elenco mostrato e
 * barra delle azioni. Lo stato è solo locale (la TV non ne sa nulla finché non parte
 * un'operazione) e vale per un solo elenco: se la TV cambia elenco (altra cartella, ricerca) la
 * selezione si azzera, perché gli indici non indicherebbero più le stesse voci.
 *
 * Le azioni le esegue l'activity tramite [Actions]: dialog, selettori di sistema e messaggi.
 */
class FileSelection(
    private val bar: View,
    private val adapter: EntryAdapter,
    private val listing: () -> Listing?,
    private val actions: Actions,
) {

    interface Actions {
        fun copy(seq: Int, indices: List<Int>, move: Boolean)
        fun rename(seq: Int, index: Int)
        fun delete(seq: Int, indices: List<Int>)
        fun download(seq: Int, indices: List<Int>)

        /** Guarda sul telefono la voce [index] (v1.14): solo un video o un audio. */
        fun watch(seq: Int, index: Int)

        /** La TV collegata gestisce la visione sul telefono. */
        fun canWatch(): Boolean

        /** Indici delle voci visibili ora (filtro di ricerca compreso), per «Seleziona tutto». */
        fun visibleIndices(): IntArray
        fun message(text: String)
    }

    private val count: TextView = bar.findViewById(R.id.sel_count)
    private val rename: ImageButton = bar.findViewById(R.id.sel_rename)
    private val selectAllButton: View = bar.findViewById(R.id.sel_all)
    private val watch: View = bar.findViewById(R.id.sel_watch)
    private val checked = LinkedHashSet<Int>()
    private var seq = -1

    val active: Boolean get() = checked.isNotEmpty()

    init {
        bar.findViewById<View>(R.id.sel_close).setOnClickListener { clear() }
        selectAllButton.setOnClickListener { selectAll() }
        watch.setOnClickListener { act { s, items -> if (items.size == 1) actions.watch(s, items.first()) } }
        bar.findViewById<View>(R.id.sel_copy).setOnClickListener { act { s, items -> actions.copy(s, items, move = false) } }
        bar.findViewById<View>(R.id.sel_cut).setOnClickListener { act { s, items -> actions.copy(s, items, move = true) } }
        rename.setOnClickListener { act { s, items -> if (items.size == 1) actions.rename(s, items.first()) } }
        // Eliminazione e scaricamento chiedono ancora qualcosa (conferma, destinazione): la
        // selezione si chiude solo a operazione avviata, dall'activity.
        bar.findViewById<View>(R.id.sel_delete).setOnClickListener { act(close = false) { s, items -> actions.delete(s, items) } }
        bar.findViewById<View>(R.id.sel_download).setOnClickListener { act(close = false) { s, items -> actions.download(s, items) } }
    }

    /** Tocco lungo: entra in selezione con la voce, o la aggiunge/toglie se già in selezione. */
    fun onLongPress(index: Int) {
        bar.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        toggle(index)
    }

    /** Tocco semplice in selezione: aggiunge o toglie la voce. false se la selezione non è attiva. */
    fun onTap(index: Int): Boolean {
        if (!active) return false
        toggle(index)
        return true
    }

    /** Nuovo elenco dalla TV: se è un altro elenco la selezione non vale più. */
    fun onListing(newSeq: Int) {
        if (active && newSeq != seq) clear()
    }

    fun clear() {
        if (checked.isEmpty() && bar.visibility == View.GONE) return
        checked.clear()
        render()
    }

    private fun toggle(index: Int) {
        val current = listing() ?: return
        val entry = current.entries.getOrNull(index) ?: return
        if (entry.kind == EntryKind.VOLUME) {
            actions.message(bar.context.getString(R.string.sel_volumes_skipped))
            return
        }
        if (checked.isEmpty()) seq = current.seq
        if (current.seq != seq) {
            // Elenco cambiato tra l'ultimo rendering e il tocco: riparto da questa voce.
            checked.clear()
            seq = current.seq
        }
        if (!checked.remove(index)) checked += index
        render()
    }

    private fun selectAll() {
        val current = listing() ?: return
        if (checked.isEmpty()) seq = current.seq
        actions.visibleIndices()
            .filter { current.entries.getOrNull(it)?.kind?.let { kind -> kind != EntryKind.VOLUME } == true }
            .forEach { checked += it }
        render()
    }

    /** Esegue un'azione sulle voci spuntate, nell'ordine dell'elenco. */
    private fun act(close: Boolean = true, block: (seq: Int, items: List<Int>) -> Unit) {
        if (checked.isEmpty()) return
        val items = checked.sorted()
        block(seq, items)
        if (close) clear()
    }

    private fun render() {
        val n = checked.size
        bar.visibility = if (n > 0) View.VISIBLE else View.GONE
        count.text = bar.resources.getQuantityString(R.plurals.sel_count, n, n)
        rename.isEnabled = n == 1
        rename.alpha = if (n == 1) 1f else DISABLED_ALPHA
        // «Guarda sul telefono» solo per un singolo video o audio. Prende il posto di «Seleziona
        // tutto», così la barra resta larga uguale sui telefoni da 360 dp; «Seleziona tutto»
        // ricompare appena si spunta una seconda voce.
        val single = checked.singleOrNull()?.let { listing()?.takeIf { l -> l.seq == seq }?.entries?.getOrNull(it) }
        val canWatch = single != null && StreamTicket.isPlayable(single.kind) && actions.canWatch()
        watch.visibility = if (canWatch) View.VISIBLE else View.GONE
        selectAllButton.visibility = if (canWatch) View.GONE else View.VISIBLE
        adapter.setChecked(checked.toSet())
    }

    private companion object {
        const val DISABLED_ALPHA = 0.35f
    }
}
