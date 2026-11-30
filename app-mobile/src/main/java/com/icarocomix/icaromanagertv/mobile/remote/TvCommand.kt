package com.icarocomix.icaromanagertv.mobile.remote

import com.icarocomix.icaromanagertv.common.atv.AtvKeys
import com.icarocomix.icaromanagertv.common.protocol.ClientMessage
import com.icarocomix.icaromanagertv.common.protocol.PlayerAction
import com.icarocomix.icaromanagertv.common.protocol.RemoteKey

/** Tasti di navigazione: stesso significato del telecomando fisico, due rappresentazioni. */
enum class NavKey(val keyCode: Int, val companion: RemoteKey) {
    UP(AtvKeys.DPAD_UP, RemoteKey.UP),
    DOWN(AtvKeys.DPAD_DOWN, RemoteKey.DOWN),
    LEFT(AtvKeys.DPAD_LEFT, RemoteKey.LEFT),
    RIGHT(AtvKeys.DPAD_RIGHT, RemoteKey.RIGHT),
    OK(AtvKeys.DPAD_CENTER, RemoteKey.OK),
    BACK(AtvKeys.BACK, RemoteKey.BACK),
}

enum class VolumeKey(val keyCode: Int, val companion: PlayerAction) {
    UP(AtvKeys.VOLUME_UP, PlayerAction.VOLUME_UP),
    DOWN(AtvKeys.VOLUME_DOWN, PlayerAction.VOLUME_DOWN),
    MUTE(AtvKeys.VOLUME_MUTE, PlayerAction.MUTE),
}

enum class MediaKey(val keyCode: Int, val companion: PlayerAction) {
    PLAY_PAUSE(AtvKeys.MEDIA_PLAY_PAUSE, PlayerAction.PLAY_PAUSE),
    REWIND(AtvKeys.MEDIA_REWIND, PlayerAction.REWIND),
    FAST_FORWARD(AtvKeys.MEDIA_FAST_FORWARD, PlayerAction.FORWARD),
    PREVIOUS(AtvKeys.MEDIA_PREVIOUS, PlayerAction.PREVIOUS),
    NEXT(AtvKeys.MEDIA_NEXT, PlayerAction.NEXT),
}

/**
 * App apribili dal telecomando. Il link è quello che l'app dichiara per i propri contenuti (lo
 * stesso usato dai telecomandi Android TV più diffusi; per Palinsesto il suo deep link); se la
 * TV non lo gestisce si ripiega sull'apertura per pacchetto tramite il Play Store ([storeLink]),
 * che avvia l'app se è installata. [packageName] è il pacchetto della versione per Android TV,
 * [phonePackage] quello della versione per telefono, da cui la UI prende l'icona se installata.
 */
enum class QuickApp(val packageName: String, val link: String, val phonePackage: String?) {
    NETFLIX("com.netflix.ninja", "https://www.netflix.com/title", "com.netflix.mediaclient"),
    DISNEY_PLUS("com.disney.disneyplus", "https://www.disneyplus.com", "com.disney.disneyplus"),
    PRIME_VIDEO("com.amazon.amazonvideo.livingroom", "https://app.primevideo.com", "com.amazon.avod.thirdpartyclient"),

    /** Palinsesto (IcaroComix), variante TV dell'app con suffisso `.tv`; icona inclusa nell'app. */
    PALINSESTO("com.icarocomix.icarotube.tv", "palinsesto://open", null),
    ;

    val storeLink: String get() = "market://launch?id=$packageName"
}

/**
 * Comando del telefono verso la TV, indipendente dal canale: il [TvControlRouter] sceglie se
 * consegnarlo al companion (Manager TV) o al servizio di sistema della TV.
 */
sealed interface TvCommand {

    /** Messaggio per il companion equivalente, se esiste. */
    val companionMessage: ClientMessage? get() = null

    /** Codice del tasto per il servizio di sistema, se il comando è un tasto. */
    val systemKeyCode: Int? get() = null

    data class Nav(val key: NavKey) : TvCommand {
        override val companionMessage get() = ClientMessage.Key(key.companion)
        override val systemKeyCode get() = key.keyCode
    }

    data class Volume(val key: VolumeKey) : TvCommand {
        override val companionMessage get() = ClientMessage.Player(key.companion)
        override val systemKeyCode get() = key.keyCode
    }

    data class Media(val key: MediaKey) : TvCommand {
        override val companionMessage get() = ClientMessage.Player(key.companion)
        override val systemKeyCode get() = key.keyCode
    }

    /** Home di sistema della TV (schermata principale di Android TV / Google TV). */
    data object SystemHome : TvCommand {
        override val systemKeyCode get() = AtvKeys.HOME
    }

    /** Accensione/spegnimento (standby), come il tasto rosso del telecomando. */
    data object Power : TvCommand {
        override val systemKeyCode get() = AtvKeys.POWER
    }

    /** Altri tasti di sistema (impostazioni, sorgente, canali…), solo via servizio di sistema. */
    data class SystemKey(val keyCode: Int) : TvCommand {
        override val systemKeyCode get() = keyCode
    }

    data class LaunchApp(val app: QuickApp) : TvCommand
}
