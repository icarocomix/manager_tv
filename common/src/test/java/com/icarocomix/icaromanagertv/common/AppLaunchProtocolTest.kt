package com.icarocomix.icaromanagertv.common

import com.icarocomix.icaromanagertv.common.protocol.AppVersions
import com.icarocomix.icaromanagertv.common.protocol.ClientMessage
import com.icarocomix.icaromanagertv.common.protocol.LaunchableApps
import com.icarocomix.icaromanagertv.common.protocol.Protocol
import com.icarocomix.icaromanagertv.common.protocol.ProtocolCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Messaggio `launch` della v1.13: apertura di un'app della TV per pacchetto. */
class AppLaunchProtocolTest {

    @Test
    fun launchRoundTripForEveryAllowedApp() {
        for (pkg in LaunchableApps.ALL) {
            val message = ClientMessage.LaunchApp(pkg)
            assertEquals(message, ProtocolCodec.decodeClient(ProtocolCodec.encode(message)))
        }
    }

    @Test
    fun launchOfUnknownPackageIsDropped() {
        assertNull(ProtocolCodec.decodeClient("""{"t":"launch","pkg":"com.example.malware"}"""))
        assertNull(ProtocolCodec.decodeClient("""{"t":"launch"}"""))
        assertNull(ProtocolCodec.decodeClient("""{"t":"launch","pkg":""}"""))
    }

    @Test
    fun palinsestoIsTheTvVariant() {
        assertEquals("com.icarocomix.icarotube.tv", LaunchableApps.PALINSESTO)
        assertTrue(LaunchableApps.isAllowed(LaunchableApps.PALINSESTO))
        assertFalse(LaunchableApps.isAllowed(null))
    }

    @Test
    fun appLaunchNeedsTv113() {
        assertFalse(AppVersions.atLeast("1.12.0", AppVersions.APP_LAUNCH))
        assertTrue(AppVersions.atLeast("1.13.0-debug", AppVersions.APP_LAUNCH))
    }

    @Test
    fun managerTvLaunchLinkCarriesThePackage() {
        // Il link deve corrispondere all'intent-filter del trampolino (schema icaromanagertv, host launch).
        assertEquals("icaromanagertv://launch?pkg=com.icarocomix.icarotube.tv", Protocol.appLaunchLink(LaunchableApps.PALINSESTO))
    }
}
