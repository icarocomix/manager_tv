package com.icarocomix.icaromanagertv.common.protocol

/**
 * App che il telefono può chiedere a Manager TV di aprire per pacchetto (messaggio `launch`, v1.13).
 *
 * Elenco chiuso e condiviso: il telefono lo usa per i riquadri dell'avvio rapido, la TV per
 * rifiutare qualunque altro pacchetto. Un client in rete non deve poter avviare app arbitrarie
 * sulla TV, anche se il canale companion è già limitato alla rete locale.
 */
object LaunchableApps {

    /** Versioni per Android TV dei servizi di streaming. */
    const val NETFLIX = "com.netflix.ninja"
    const val DISNEY_PLUS = "com.disney.disneyplus"
    const val PRIME_VIDEO = "com.amazon.amazonvideo.livingroom"

    /** Palinsesto (IcaroComix): variante TV dell'app, con suffisso `.tv` sull'applicationId. */
    const val PALINSESTO = "com.icarocomix.icarotube.tv"

    val ALL: Set<String> = setOf(NETFLIX, DISNEY_PLUS, PRIME_VIDEO, PALINSESTO)

    fun isAllowed(packageName: String?): Boolean = packageName != null && packageName in ALL
}
