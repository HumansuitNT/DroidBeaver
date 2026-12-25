package com.droidbeaver.app

import com.droidbeaver.app.data.NetworkDiagnostics
import com.droidbeaver.app.data.NetworkSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class NetworkDiagnosticsTest {

    private val onlineValidated = NetworkSnapshot(
        airplaneModeOn = false,
        hasActiveNetwork = true,
        hasWifiOrEthernet = true,
        hasCellular = false,
        hasVpn = false,
        hasInternetCapability = true,
        isValidated = true,
        isCaptivePortal = false
    )

    private val airplaneNoWifi = NetworkSnapshot(
        airplaneModeOn = true,
        hasActiveNetwork = false,
        hasWifiOrEthernet = false,
        hasCellular = false,
        hasVpn = false,
        hasInternetCapability = false,
        isValidated = false,
        isCaptivePortal = false
    )

    private val airplaneWithWifi = onlineValidated.copy(airplaneModeOn = true)

    private val offline = NetworkSnapshot(
        airplaneModeOn = false,
        hasActiveNetwork = false,
        hasWifiOrEthernet = false,
        hasCellular = false,
        hasVpn = false,
        hasInternetCapability = false,
        isValidated = false,
        isCaptivePortal = false
    )

    private val captivePortal = onlineValidated.copy(
        isValidated = false,
        isCaptivePortal = true
    )

    private val wifiNoInternet = onlineValidated.copy(
        hasInternetCapability = false,
        isValidated = false
    )

    private val wifiUnvalidated = onlineValidated.copy(
        isValidated = false
    )

    @Test
    fun loopbackAndEmulatorHostDetection() {
        assertTrue(NetworkDiagnostics.isLoopbackOrEmulatorHost("localhost"))
        assertTrue(NetworkDiagnostics.isLoopbackOrEmulatorHost("127.0.0.1"))
        assertTrue(NetworkDiagnostics.isLoopbackOrEmulatorHost("127.0.1.1"))
        assertTrue(NetworkDiagnostics.isLoopbackOrEmulatorHost("[::1]"))
        assertTrue(NetworkDiagnostics.isLoopbackOrEmulatorHost("10.0.2.2"))
        assertFalse(NetworkDiagnostics.isLoopbackOrEmulatorHost("db.example.com"))
        assertFalse(NetworkDiagnostics.isLoopbackOrEmulatorHost("192.168.1.10"))
    }

    @Test
    fun privateLanHostDetectionDoesNotMatchPublicDomains() {
        assertTrue(NetworkDiagnostics.isPrivateLanHost("192.168.1.50"))
        assertTrue(NetworkDiagnostics.isPrivateLanHost("10.0.0.5"))
        assertTrue(NetworkDiagnostics.isPrivateLanHost("172.16.4.2"))
        assertTrue(NetworkDiagnostics.isPrivateLanHost("172.31.255.1"))
        assertTrue(NetworkDiagnostics.isPrivateLanHost("169.254.1.1"))
        assertTrue(NetworkDiagnostics.isPrivateLanHost("postgres.local"))
        assertTrue(NetworkDiagnostics.isPrivateLanHost("nas.lan"))
        assertTrue(NetworkDiagnostics.isPrivateLanHost("[fd00::1]"))
        assertTrue(NetworkDiagnostics.isPrivateLanHost("fe80::1"))

        assertFalse(NetworkDiagnostics.isPrivateLanHost("fcloud.example.com"))
        assertFalse(NetworkDiagnostics.isPrivateLanHost("fc-db.prod.io"))
        assertFalse(NetworkDiagnostics.isPrivateLanHost("172.32.0.1"))
        assertFalse(NetworkDiagnostics.isPrivateLanHost("10.999.1.1"))
        assertFalse(NetworkDiagnostics.isPrivateLanHost("8.8.8.8"))
    }

    @Test
    fun preConnectBlocksAirplaneModeAndOfflineForRemoteHosts() {
        val ruAirplane = NetworkDiagnostics.checkPreConnectIssue(airplaneNoWifi, "db.example.com", false, true)
        assertNotNull(ruAirplane)
        assertTrue(ruAirplane!!.contains("режим полёта", ignoreCase = true))

        val enAirplane = NetworkDiagnostics.checkPreConnectIssue(airplaneNoWifi, "db.example.com", false, false)
        assertNotNull(enAirplane)
        assertTrue(enAirplane!!.contains("airplane mode", ignoreCase = true))

        val ruOffline = NetworkDiagnostics.checkPreConnectIssue(offline, "db.example.com", false, true)
        assertNotNull(ruOffline)
        assertTrue(ruOffline!!.contains("интернет", ignoreCase = true))
    }

    @Test
    fun preConnectAllowsLoopbackOfflineAndWifiDuringAirplaneMode() {
        assertNull(NetworkDiagnostics.checkPreConnectIssue(airplaneNoWifi, "127.0.0.1", false, true))
        assertNull(NetworkDiagnostics.checkPreConnectIssue(offline, "10.0.2.2", false, false))
        assertNotNull(NetworkDiagnostics.checkPreConnectIssue(airplaneNoWifi, "github.com", true, true))
        assertNull(NetworkDiagnostics.checkPreConnectIssue(airplaneWithWifi, "db.example.com", false, true))
    }

    @Test
    fun preConnectHandlesCaptivePortalAndNoInternetCapability() {
        val portal = NetworkDiagnostics.checkPreConnectIssue(captivePortal, "db.example.com", false, true)
        assertNotNull(portal)
        assertTrue(portal!!.contains("captive portal", ignoreCase = true))

        // Public host blocked when network lacks NET_CAPABILITY_INTERNET
        val pubNoNet = NetworkDiagnostics.checkPreConnectIssue(wifiNoInternet, "db.example.com", false, true)
        assertNotNull(pubNoNet)
        assertTrue(pubNoNet!!.contains("интернет", ignoreCase = true))

        // LAN host still allowed on Wi-Fi without internet capability
        assertNull(NetworkDiagnostics.checkPreConnectIssue(wifiNoInternet, "192.168.1.20", false, true))

        // Unvalidated Wi-Fi is allowed to attempt (avoid false-positive blocks behind firewalls)
        assertNull(NetworkDiagnostics.checkPreConnectIssue(wifiUnvalidated, "db.example.com", false, true))
    }

    @Test
    fun statusChipMessageReflectsState() {
        assertNull(NetworkDiagnostics.statusChipMessage(onlineValidated, true))
        assertNull(NetworkDiagnostics.statusChipMessage(airplaneWithWifi, true))
        assertTrue(NetworkDiagnostics.statusChipMessage(airplaneNoWifi, true)!!.contains("Режим полёта"))
        assertTrue(NetworkDiagnostics.statusChipMessage(offline, false)!!.contains("No internet"))
        assertTrue(NetworkDiagnostics.statusChipMessage(captivePortal, true)!!.contains("captive portal"))
        assertTrue(NetworkDiagnostics.statusChipMessage(wifiNoInternet, false)!!.contains("No internet access"))
    }

    @Test
    fun classifyNetworkFailureProducesClearLocalizedMessages() {
        // Airplane mode overrides raw DNS error
        val airplaneDns = NetworkDiagnostics.classifyNetworkFailure(
            airplaneNoWifi,
            UnknownHostException("Unable to resolve host \"db.example.com\""),
            "db.example.com",
            5432,
            isRu = true
        )
        assertTrue(airplaneDns.contains("режим полёта", ignoreCase = true))

        // Unvalidated Wi-Fi + DNS hints at missing internet
        val unvalDns = NetworkDiagnostics.classifyNetworkFailure(
            wifiUnvalidated,
            UnknownHostException("db.example.com"),
            "db.example.com",
            5432,
            isRu = false
        )
        assertTrue(unvalDns.contains("No internet access", ignoreCase = true))

        // Normal DNS failure
        val normalDns = NetworkDiagnostics.classifyNetworkFailure(
            onlineValidated,
            RuntimeException("wrapper", UnknownHostException("bad.host")),
            "bad.host",
            5432,
            isRu = true
        )
        assertTrue(normalDns.contains("DNS", ignoreCase = true))
        assertTrue(normalDns.contains("bad.host"))

        // No route to host
        val unreachable = NetworkDiagnostics.classifyNetworkFailure(
            onlineValidated,
            NoRouteToHostException("ENETUNREACH"),
            "10.5.5.5",
            3306,
            isRu = false
        )
        assertTrue(unreachable.contains("unreachable", ignoreCase = true))

        // Timeout
        val timeout = NetworkDiagnostics.classifyNetworkFailure(
            onlineValidated,
            SocketTimeoutException("connect timed out"),
            "db.example.com",
            5432,
            isRu = true
        )
        assertTrue(timeout.contains("ожидания", ignoreCase = true))

        // Connection refused
        val refused = NetworkDiagnostics.classifyNetworkFailure(
            onlineValidated,
            ConnectException("Connection refused"),
            "192.168.1.10",
            5432,
            isRu = true
        )
        assertTrue(refused.contains("отклонил", ignoreCase = true))

        // TLS / SSL
        val ssl = NetworkDiagnostics.classifyNetworkFailure(
            onlineValidated,
            SSLHandshakeException("Chain validation failed"),
            "db.example.com",
            5432,
            isRu = false
        )
        assertTrue(ssl.contains("TLS/SSL"))

        // Socket drop / MySQL communications link failure
        val drop = NetworkDiagnostics.classifyNetworkFailure(
            onlineValidated,
            SocketException("Connection reset"),
            "db.example.com",
            3306,
            isRu = true
        )
        assertTrue(drop.contains("прервано", ignoreCase = true))

        val mysqlLink = NetworkDiagnostics.classifyNetworkFailure(
            onlineValidated,
            RuntimeException("Communications link failure"),
            "db.example.com",
            3306,
            isRu = false
        )
        assertTrue(mysqlLink.contains("interrupted", ignoreCase = true))
    }

    @Test
    fun securityAndValidationErrorsAreNotMaskedByOfflineState() {
        val secErr = SecurityException("SSH host key changed!")
        val msg = NetworkDiagnostics.classifyNetworkFailure(
            airplaneNoWifi,
            secErr,
            "db.example.com",
            22,
            isRu = true
        )
        assertTrue(msg.contains("SSH host key changed!"))
        assertFalse(msg.contains("режим полёта", ignoreCase = true))
        assertFalse(NetworkDiagnostics.isLikelyNetworkError(secErr))
        assertFalse(NetworkDiagnostics.isLikelyNetworkError(IllegalArgumentException("bad uri")))
    }

    @Test
    fun isLikelyNetworkErrorRejectsSqlSyntaxErrors() {
        assertFalse(NetworkDiagnostics.isLikelyNetworkError(RuntimeException("ERROR: syntax error at or near \"FROM\"")))
        assertTrue(NetworkDiagnostics.isLikelyNetworkError(SocketTimeoutException("read timed out")))
        assertEquals(true, NetworkDiagnostics.isLikelyNetworkError(RuntimeException("wrapped", UnknownHostException("x"))))
    }
}
