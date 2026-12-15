package com.icarocomix.icaromanagertv.mobile.remote

import com.icarocomix.icaromanagertv.common.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutingPolicyTest {

    private val ok = TvCommand.Nav(NavKey.OK)

    private fun ctx(
        companion: Boolean = false,
        playback: Boolean = false,
        system: SystemAvailability = SystemAvailability.READY,
        front: String? = null,
    ) = RoutingContext(companion, playback, system, front)

    @Test
    fun navGoesToCompanionWhenManagerTvIsInFront() {
        val routes = RoutingPolicy.routes(ok, ctx(companion = true, front = Protocol.TV_PACKAGE))
        assertEquals(listOf(Route.COMPANION, Route.SYSTEM), routes)
    }

    @Test
    fun navGoesToSystemWhenAnotherAppIsInFront() {
        // Netflix in primo piano: i tasti non devono finire nell'elenco nascosto di Manager TV.
        val routes = RoutingPolicy.routes(ok, ctx(companion = true, front = "com.netflix.ninja"))
        assertEquals(listOf(Route.SYSTEM), routes)
    }

    @Test
    fun navWithUnknownForegroundPrefersCompanionThenSystem() {
        assertEquals(listOf(Route.COMPANION, Route.SYSTEM), RoutingPolicy.routes(ok, ctx(companion = true, system = SystemAvailability.PAIRED)))
    }

    @Test
    fun navWithoutPairingUsesOnlyCompanion() {
        // Comportamento storico: senza abbinamento il pad funziona solo con Manager TV collegata.
        assertEquals(listOf(Route.COMPANION), RoutingPolicy.routes(ok, ctx(companion = true, system = SystemAvailability.UNPAIRED)))
        assertTrue(RoutingPolicy.routes(ok, ctx(companion = false, system = SystemAvailability.UNPAIRED)).isEmpty())
    }

    @Test
    fun navGoesToSystemWhenAnExternalWindowCoversManagerTv() {
        // Conferma di installazione sopra Manager TV: l'app in primo piano risulta ancora Manager
        // TV, ma solo il sistema può consegnare i tasti a quella finestra.
        val covered = ctx(companion = true, front = Protocol.TV_PACKAGE).copy(companionUiCovered = true)
        assertEquals(listOf(Route.SYSTEM), RoutingPolicy.routes(ok, covered))
        assertEquals(listOf(Route.SYSTEM), RoutingPolicy.routes(TvCommand.Media(MediaKey.PLAY_PAUSE), covered.copy(companionPlaybackActive = true)))
        // Senza abbinamento nessun canale può farlo.
        assertTrue(RoutingPolicy.routes(ok, covered.copy(system = SystemAvailability.UNPAIRED)).isEmpty())
    }

    @Test
    fun navWithoutCompanionUsesSystem() {
        assertEquals(listOf(Route.SYSTEM), RoutingPolicy.routes(ok, ctx(companion = false, system = SystemAvailability.PAIRED)))
    }

    @Test
    fun volumePrefersSystemWithCompanionFallback() {
        val volume = TvCommand.Volume(VolumeKey.UP)
        assertEquals(listOf(Route.SYSTEM, Route.COMPANION), RoutingPolicy.routes(volume, ctx(companion = true, front = Protocol.TV_PACKAGE)))
        assertEquals(listOf(Route.COMPANION), RoutingPolicy.routes(volume, ctx(companion = true, system = SystemAvailability.UNPAIRED)))
    }

    @Test
    fun mediaGoesToCompanionOnlyWithIntegratedPlayerInFront() {
        val play = TvCommand.Media(MediaKey.PLAY_PAUSE)
        assertEquals(
            listOf(Route.COMPANION, Route.SYSTEM),
            RoutingPolicy.routes(play, ctx(companion = true, playback = true, front = Protocol.TV_PACKAGE)),
        )
        assertEquals(listOf(Route.SYSTEM), RoutingPolicy.routes(play, ctx(companion = true, playback = false, front = Protocol.TV_PACKAGE)))
        assertEquals(listOf(Route.SYSTEM), RoutingPolicy.routes(play, ctx(companion = true, playback = true, front = "com.google.android.youtube.tv")))
    }

    @Test
    fun systemOnlyCommandsNeverUseCompanion() {
        val connected = ctx(companion = true, front = Protocol.TV_PACKAGE)
        for (command in listOf(TvCommand.SystemHome, TvCommand.Power, TvCommand.LaunchApp(QuickApp.NETFLIX), TvCommand.SystemKey(176))) {
            assertEquals(listOf(Route.SYSTEM), RoutingPolicy.routes(command, connected))
            assertTrue(RoutingPolicy.routes(command, connected.copy(system = SystemAvailability.UNPAIRED)).isEmpty())
        }
    }

    @Test
    fun launchGoesToSystemThenManagerTv() {
        val launcher = ctx(companion = true).copy(companionLaunchesApps = true)
        assertEquals(listOf(Route.SYSTEM, Route.COMPANION), RoutingPolicy.routes(TvCommand.LaunchApp(QuickApp.NETFLIX), launcher))
        assertEquals(listOf(Route.SYSTEM, Route.COMPANION), RoutingPolicy.routes(TvCommand.LaunchApp(QuickApp.PALINSESTO), launcher))
        // TV precedente alla 1.13: il companion non apre app.
        assertEquals(listOf(Route.SYSTEM), RoutingPolicy.routes(TvCommand.LaunchApp(QuickApp.PALINSESTO), ctx(companion = true)))
    }
}
