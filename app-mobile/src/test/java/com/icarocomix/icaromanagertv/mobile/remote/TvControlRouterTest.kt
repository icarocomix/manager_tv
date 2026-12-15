package com.icarocomix.icaromanagertv.mobile.remote

import com.icarocomix.icaromanagertv.common.atv.AtvKeys
import com.icarocomix.icaromanagertv.common.protocol.ClientMessage
import com.icarocomix.icaromanagertv.common.protocol.Protocol
import com.icarocomix.icaromanagertv.common.protocol.RemoteKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TvControlRouterTest {

    private class FakeCompanion(
        override var connected: Boolean = false,
        override var playbackActive: Boolean = false,
        var accepts: Boolean = true,
        override var launchesApps: Boolean = false,
        override var uiCovered: Boolean = false,
    ) : CompanionPort {
        val sent = mutableListOf<ClientMessage>()
        override fun send(message: ClientMessage): Boolean {
            if (!connected || !accepts) return false
            sent += message
            return true
        }
    }

    private class FakeSystem(
        override var availability: SystemAvailability = SystemAvailability.READY,
        override var foregroundApp: String? = null,
        var outcome: SendOutcome = SendOutcome.SENT,
    ) : SystemPort {
        val keys = mutableListOf<Int>()
        val links = mutableListOf<String>()
        override suspend fun press(keyCode: Int): SendOutcome = outcome.also { if (it == SendOutcome.SENT) keys += keyCode }
        override suspend fun openLink(link: String): SendOutcome = outcome.also { if (it == SendOutcome.SENT) links += link }
    }

    @Test
    fun companionFailureFallsBackToSystem() = runBlocking {
        // Il companion risulta collegato ma il socket è appena caduto: il tasto non va perso.
        val companion = FakeCompanion(connected = true, accepts = false)
        val system = FakeSystem(foregroundApp = Protocol.TV_PACKAGE)
        val router = TvControlRouter(companion, system, this, appCheckDelayMs = 0)
        assertEquals(CommandResult.Sent(Route.SYSTEM), router.send(TvCommand.Nav(NavKey.LEFT)))
        assertEquals(listOf(AtvKeys.DPAD_LEFT), system.keys)
    }

    @Test
    fun companionReceivesItsOwnSemantics() = runBlocking {
        val companion = FakeCompanion(connected = true)
        val system = FakeSystem(foregroundApp = Protocol.TV_PACKAGE)
        val router = TvControlRouter(companion, system, this, appCheckDelayMs = 0)
        assertEquals(CommandResult.Sent(Route.COMPANION), router.send(TvCommand.Nav(NavKey.LEFT)))
        assertEquals(listOf<ClientMessage>(ClientMessage.Key(RemoteKey.LEFT)), companion.sent)
        assertEquals(emptyList<Int>(), system.keys)
    }

    @Test
    fun coveredManagerTvSendsPadToSystemOrAsksForPairing() = runBlocking {
        // Conferma di installazione sopra Manager TV: il pad va al servizio di sistema.
        val companion = FakeCompanion(connected = true, uiCovered = true)
        val system = FakeSystem(foregroundApp = Protocol.TV_PACKAGE)
        val router = TvControlRouter(companion, system, this, appCheckDelayMs = 0)
        assertEquals(CommandResult.Sent(Route.SYSTEM), router.send(TvCommand.Nav(NavKey.OK)))
        assertEquals(listOf(AtvKeys.DPAD_CENTER), system.keys)
        assertEquals(emptyList<ClientMessage>(), companion.sent)
        // Senza abbinamento il motivo è l'abbinamento mancante, non Manager TV scollegata.
        val unpaired = TvControlRouter(companion, FakeSystem(availability = SystemAvailability.UNPAIRED), this, appCheckDelayMs = 0)
        assertEquals(CommandResult.NotSent(CommandResult.Reason.NOT_PAIRED), unpaired.send(TvCommand.Nav(NavKey.OK)))
    }

    @Test
    fun systemUnreachableFallsBackToCompanionForVolume() = runBlocking {
        val companion = FakeCompanion(connected = true)
        val system = FakeSystem(availability = SystemAvailability.PAIRED, outcome = SendOutcome.UNAVAILABLE)
        val router = TvControlRouter(companion, system, this, appCheckDelayMs = 0)
        assertEquals(CommandResult.Sent(Route.COMPANION), router.send(TvCommand.Volume(VolumeKey.DOWN)))
    }

    @Test
    fun reasonsWhenNothingCanDeliver() = runBlocking {
        val companion = FakeCompanion(connected = false)
        val unpaired = FakeSystem(availability = SystemAvailability.UNPAIRED)
        val router = TvControlRouter(companion, unpaired, this, appCheckDelayMs = 0)
        assertEquals(CommandResult.NotSent(CommandResult.Reason.NOT_PAIRED), router.send(TvCommand.Power))
        assertEquals(CommandResult.NotSent(CommandResult.Reason.NOT_PAIRED), router.send(TvCommand.Nav(NavKey.OK)))

        val offline = FakeSystem(availability = SystemAvailability.PAIRED, outcome = SendOutcome.UNAVAILABLE)
        val router2 = TvControlRouter(companion, offline, this, appCheckDelayMs = 0)
        assertEquals(CommandResult.NotSent(CommandResult.Reason.UNREACHABLE), router2.send(TvCommand.Power))
    }

    @Test
    fun launchAppFallsBackToPackageWhenAnotherAppStaysInFront() = runBlocking {
        val system = FakeSystem(foregroundApp = "com.google.android.tvlauncher")
        val router = TvControlRouter(FakeCompanion(), system, this, appCheckDelayMs = 0)
        assertEquals(CommandResult.Sent(Route.SYSTEM), router.send(TvCommand.LaunchApp(QuickApp.DISNEY_PLUS)))
        // Attendo la verifica lanciata nello scope del test.
        kotlinx.coroutines.yield()
        assertEquals(listOf(QuickApp.DISNEY_PLUS.link, QuickApp.DISNEY_PLUS.storeLink), system.links)
    }

    @Test
    fun palinsestoOpensThroughManagerTvLinkThenStoreAndReportsFailure() = runBlocking {
        // Palinsesto non dichiara link: il sistema apre il trampolino di Manager TV; se la TV
        // resta sul launcher (Manager TV assente o vecchia) ripiego sullo Store e lo segnalo.
        val system = FakeSystem(foregroundApp = "com.google.android.tvlauncher")
        val problems = mutableListOf<QuickApp>()
        val router = TvControlRouter(FakeCompanion(), system, this, appCheckDelayMs = 0, onLaunchProblem = { problems += it })
        assertEquals(CommandResult.Sent(Route.SYSTEM), router.send(TvCommand.LaunchApp(QuickApp.PALINSESTO)))
        kotlinx.coroutines.yield()
        assertEquals(
            listOf("icaromanagertv://launch?pkg=com.icarocomix.icarotube.tv", "market://launch?id=com.icarocomix.icarotube.tv"),
            system.links,
        )
        assertEquals(listOf(QuickApp.PALINSESTO), problems)
    }

    @Test
    fun palinsestoOpenedThroughManagerTvNeedsNoFallback() = runBlocking {
        val system = FakeSystem(foregroundApp = "com.icarocomix.icarotube.tv")
        val problems = mutableListOf<QuickApp>()
        val router = TvControlRouter(FakeCompanion(), system, this, appCheckDelayMs = 0, onLaunchProblem = { problems += it })
        router.send(TvCommand.LaunchApp(QuickApp.PALINSESTO))
        kotlinx.coroutines.yield()
        assertEquals(listOf("icaromanagertv://launch?pkg=com.icarocomix.icarotube.tv"), system.links)
        assertEquals(emptyList<QuickApp>(), problems)
    }

    @Test
    fun launchAppFallsBackToManagerTvWhenNotPaired() = runBlocking {
        val companion = FakeCompanion(connected = true, launchesApps = true)
        val unpaired = FakeSystem(availability = SystemAvailability.UNPAIRED)
        val router = TvControlRouter(companion, unpaired, this, appCheckDelayMs = 0)
        assertEquals(CommandResult.Sent(Route.COMPANION), router.send(TvCommand.LaunchApp(QuickApp.NETFLIX)))

        // TV precedente alla 1.13: non sa aprire app, quindi manca l'abbinamento (non il companion).
        val old = TvControlRouter(FakeCompanion(connected = true), unpaired, this, appCheckDelayMs = 0)
        assertEquals(CommandResult.NotSent(CommandResult.Reason.NOT_PAIRED), old.send(TvCommand.LaunchApp(QuickApp.PALINSESTO)))
    }

    @Test
    fun launchAppDoesNotRetryWhenAppOpened() = runBlocking {
        val system = FakeSystem(foregroundApp = QuickApp.NETFLIX.packageName)
        val router = TvControlRouter(FakeCompanion(), system, this, appCheckDelayMs = 0)
        router.send(TvCommand.LaunchApp(QuickApp.NETFLIX))
        kotlinx.coroutines.yield()
        assertEquals(listOf(QuickApp.NETFLIX.link), system.links)
    }
}
