package com.droidbeaver.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.sql.SQLTimeoutException
import java.util.Locale
import javax.net.ssl.SSLException

data class NetworkSnapshot(
    val airplaneModeOn: Boolean,
    val hasActiveNetwork: Boolean,
    val hasWifiOrEthernet: Boolean,
    val hasCellular: Boolean,
    val hasVpn: Boolean,
    val hasInternetCapability: Boolean,
    val isValidated: Boolean,
    val isCaptivePortal: Boolean,
    val hasUsbOrBluetooth: Boolean = false
) {
    val isCompletelyOffline: Boolean
        get() = !hasActiveNetwork || (airplaneModeOn && !hasWifiOrEthernet && !hasVpn && !hasUsbOrBluetooth)

    val hasAnyTransport: Boolean
        get() = hasWifiOrEthernet || hasCellular || hasVpn || hasUsbOrBluetooth
}

object NetworkDiagnostics {

    private val SINGLE_LABEL_HOST_REGEX = Regex("^[a-z0-9](?:[a-z0-9_-]{0,61}[a-z0-9])?$")
    private val IPV4_MAPPED_HEX_REGEX = Regex("""^(?:0*:)*ffff:([0-9a-f]{1,4}):([0-9a-f]{1,4})$""")
    private val IPV4_MAPPED_DOTTED_REGEX = Regex("""^(?:0*:)*ffff:(\d{1,3}(?:\.\d{1,3}){3})$""")
    private val PRIVATE_HOST_SUFFIXES = listOf(
        ".local",
        ".lan",
        ".home",
        ".internal",
        ".corp",
        ".home.arpa",
        ".ts.net"
    )

    fun readSnapshot(context: Context): NetworkSnapshot {
        val airplaneModeOn = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        }.getOrDefault(false)

        val cm = runCatching {
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull() ?: return NetworkSnapshot(
            airplaneModeOn = airplaneModeOn,
            hasActiveNetwork = false,
            hasWifiOrEthernet = false,
            hasCellular = false,
            hasVpn = false,
            hasInternetCapability = false,
            isValidated = false,
            isCaptivePortal = false,
            hasUsbOrBluetooth = false
        )

        val activeNetwork = runCatching { cm.activeNetwork }.getOrNull()
        val caps = activeNetwork?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
        if (caps == null) {
            return NetworkSnapshot(
                airplaneModeOn = airplaneModeOn,
                hasActiveNetwork = false,
                hasWifiOrEthernet = false,
                hasCellular = false,
                hasVpn = false,
                hasInternetCapability = false,
                isValidated = false,
                isCaptivePortal = false,
                hasUsbOrBluetooth = false
            )
        }

        val hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val hasEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        val hasVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val hasUsb = caps.hasTransport(NetworkCapabilities.TRANSPORT_USB)
        val hasBluetooth = caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)

        return NetworkSnapshot(
            airplaneModeOn = airplaneModeOn,
            hasActiveNetwork = true,
            hasWifiOrEthernet = hasWifi || hasEthernet,
            hasCellular = hasCellular,
            hasVpn = hasVpn,
            hasInternetCapability = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            isCaptivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            hasUsbOrBluetooth = hasUsb || hasBluetooth
        )
    }

    private fun parseIpv4Octets(clean: String): IntArray? {
        val parts = clean.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            octets[i] = value
        }
        return octets
    }

    private fun isPrivateOrLoopbackIpv4(octets: IntArray): Boolean {
        val a = octets[0]
        val b = octets[1]
        return a == 127 ||
            a == 10 ||
            (a == 192 && b == 168) ||
            (a == 172 && b in 16..31) ||
            (a == 169 && b == 254) ||
            (a == 100 && b in 64..127)
    }

    internal fun isLoopbackOrEmulatorHost(host: String): Boolean {
        val clean = host.trim().trim('[', ']').lowercase(Locale.ROOT)
        if (clean == "localhost" || clean == "::1" || clean == "0:0:0:0:0:0:0:1") return true
        val octets = parseIpv4Octets(clean) ?: return false
        return octets[0] == 127 ||
            (octets[0] == 10 && octets[1] == 0 && octets[2] == 2 && octets[3] == 2)
    }

    internal fun isPrivateLanHost(host: String): Boolean {
        val clean = host.trim().trim('[', ']').lowercase(Locale.ROOT)
        if (clean.isEmpty()) return false
        if (isLoopbackOrEmulatorHost(clean)) return true
        if (PRIVATE_HOST_SUFFIXES.any { clean.endsWith(it) }) return true
        if (clean.contains(':')) {
            val mappedDotted = IPV4_MAPPED_DOTTED_REGEX.matchEntire(clean)
            if (mappedDotted != null) {
                val octets = parseIpv4Octets(mappedDotted.groupValues[1]) ?: return false
                return isPrivateOrLoopbackIpv4(octets)
            }
            val mappedHex = IPV4_MAPPED_HEX_REGEX.matchEntire(clean)
            if (mappedHex != null) {
                val hi = mappedHex.groupValues[1].toIntOrNull(16) ?: return false
                val lo = mappedHex.groupValues[2].toIntOrNull(16) ?: return false
                val octets = intArrayOf(hi ushr 8, hi and 0xFF, lo ushr 8, lo and 0xFF)
                return isPrivateOrLoopbackIpv4(octets)
            }
            val firstGroup = clean.substringBefore(':').toIntOrNull(16)
            if (firstGroup != null && (firstGroup in 0xFE80..0xFEBF || firstGroup in 0xFC00..0xFDFF)) {
                return true
            }
            return false
        }
        val octets = parseIpv4Octets(clean)
        if (octets != null) {
            return isPrivateOrLoopbackIpv4(octets)
        }
        return !clean.contains('.') && SINGLE_LABEL_HOST_REGEX.matches(clean)
    }

    /**
     * Checks whether the current network state clearly prevents reaching [host].
     * Returns a localized user-facing message when blocked, or null if the attempt should proceed.
     */
    internal fun checkPreConnectIssue(
        snapshot: NetworkSnapshot,
        host: String,
        requireInternet: Boolean,
        isRu: Boolean
    ): String? {
        if (host.isNotBlank() && isLoopbackOrEmulatorHost(host) && !requireInternet) {
            return null
        }
        if (snapshot.airplaneModeOn && !snapshot.hasWifiOrEthernet && !snapshot.hasVpn && !snapshot.hasUsbOrBluetooth) {
            return if (isRu) {
                "Включён режим полёта. Отключите его или подключитесь к Wi-Fi."
            } else {
                "Airplane mode is enabled. Turn it off or connect to Wi-Fi."
            }
        }
        if (!snapshot.hasActiveNetwork) {
            return if (isRu) {
                "Нет подключения к интернету. Проверьте Wi-Fi или мобильную сеть."
            } else {
                "No internet connection. Check Wi-Fi or mobile data."
            }
        }
        if (snapshot.isCaptivePortal && (requireInternet || !snapshot.hasVpn)) {
            return if (isRu) {
                "Сеть требует авторизации (captive portal). Откройте браузер и войдите в сеть."
            } else {
                "This network requires sign-in (captive portal). Open a browser to log in."
            }
        }
        val isLan = host.isNotBlank() && isPrivateLanHost(host)
        if ((requireInternet || (!isLan && !snapshot.hasVpn)) && !snapshot.hasInternetCapability) {
            return if (isRu) {
                "Подключение к сети есть, но доступ в интернет отсутствует."
            } else {
                "Connected to a network, but there is no internet access."
            }
        }
        return null
    }

    fun checkInternetForUpdates(context: Context, isRu: Boolean): String? {
        return checkPreConnectIssue(
            snapshot = readSnapshot(context),
            host = "github.com",
            requireInternet = true,
            isRu = isRu
        )
    }

    fun checkConnectionConfig(context: Context, config: ConnectionConfig, isRu: Boolean): String? {
        if (config.type == DatabaseType.SQLITE) return null
        val targetHost = if (config.useSsh) config.sshHost.trim() else config.host.trim()
        if (targetHost.isBlank()) return null
        return checkPreConnectIssue(
            snapshot = readSnapshot(context),
            host = targetHost,
            requireInternet = false,
            isRu = isRu
        )
    }

    fun statusChipMessage(snapshot: NetworkSnapshot, isRu: Boolean): String? {
        return when {
            snapshot.airplaneModeOn && !snapshot.hasWifiOrEthernet && !snapshot.hasVpn && !snapshot.hasUsbOrBluetooth ->
                if (isRu) "Режим полёта — удалённые БД недоступны" else "Airplane mode — remote DBs unavailable"
            !snapshot.hasActiveNetwork ->
                if (isRu) "Нет интернета — доступны только локальные SQLite" else "No internet — only local SQLite available"
            snapshot.isCaptivePortal ->
                if (isRu) "Сеть требует входа (captive portal)" else "Network requires sign-in (captive portal)"
            !snapshot.hasInternetCapability && !snapshot.hasVpn ->
                if (isRu) "Нет доступа в интернет в текущей сети" else "No internet access on current network"
            else -> null
        }
    }

    fun describeError(
        context: Context,
        error: Throwable?,
        host: String? = null,
        port: Int? = null,
        isRu: Boolean = true
    ): String {
        val snapshot = readSnapshot(context)
        return PinSecurityHelper.redactSecrets(
            classifyNetworkFailure(snapshot, error, host, port, isRu)
        )
    }

    fun describeConnectionError(
        context: Context,
        config: ConnectionConfig?,
        error: Throwable?,
        isRu: Boolean
    ): String {
        if (config == null || config.type == DatabaseType.SQLITE) {
            return formatFallbackError(error, isRu)
        }
        val host = if (config.useSsh) config.sshHost.trim() else config.host.trim()
        val port = if (config.useSsh) config.sshPort else config.port
        return describeError(context, error, host, port, isRu)
    }

    fun isLikelyNetworkError(error: Throwable?): Boolean {
        if (error == null) return false
        val chain = generateSequence(error) { it.cause }.take(8).toList()
        if (chain.any { it is SecurityException || it is IllegalArgumentException || it is SQLTimeoutException }) {
            return false
        }
        val combinedMsg = chain
            .mapNotNull { it.message?.lowercase(Locale.ROOT) }
            .joinToString(" | ")
        if (combinedMsg.contains("statement timeout") || combinedMsg.contains("canceling statement")) {
            return false
        }
        return chain.any {
            it is UnknownHostException ||
                it::class.java.simpleName.equals("GaiException", ignoreCase = true) ||
                it is NoRouteToHostException ||
                it is SocketTimeoutException ||
                it is ConnectException ||
                it is SSLException ||
                it is CertPathValidatorException ||
                it is SocketException
        } || combinedMsg.contains("unable to resolve host") ||
            combinedMsg.contains("unknown host") ||
            combinedMsg.contains("no address associated") ||
            combinedMsg.contains("eai_nodata") ||
            combinedMsg.contains("eai_again") ||
            combinedMsg.contains("network is unreachable") ||
            combinedMsg.contains("enetunreach") ||
            combinedMsg.contains("ehostunreach") ||
            combinedMsg.contains("no route to host") ||
            combinedMsg.contains("timed out") ||
            combinedMsg.contains("etimedout") ||
            combinedMsg.contains("connect timeout") ||
            combinedMsg.contains("connection refused") ||
            combinedMsg.contains("econnrefused") ||
            combinedMsg.contains("connection reset") ||
            combinedMsg.contains("broken pipe") ||
            combinedMsg.contains("econnreset") ||
            combinedMsg.contains("communications link failure")
    }

    /**
     * Returns a localized network diagnostic message only when [error] looks like a connectivity
     * failure or the device is offline for a remote connection; returns null otherwise so DB/SQL
     * errors (syntax, constraints, permissions, security) keep their exact wording.
     */
    fun describeIfNetworkError(
        context: Context,
        config: ConnectionConfig?,
        error: Throwable?,
        isRu: Boolean
    ): String? {
        if (error == null || config == null || config.type == DatabaseType.SQLITE) return null
        val chain = generateSequence(error) { it.cause }.take(8).toList()
        if (chain.any { it is SecurityException || it is IllegalArgumentException }) return null
        val snapshot = readSnapshot(context)
        val host = if (config.useSsh) config.sshHost.trim() else config.host.trim()
        val port = if (config.useSsh) config.sshPort else config.port
        val preIssue = checkPreConnectIssue(snapshot, host, requireInternet = false, isRu = isRu)
        if (!isLikelyNetworkError(error) && preIssue == null) return null
        return PinSecurityHelper.redactSecrets(
            classifyNetworkFailure(snapshot, error, host, port, isRu)
        )
    }

    internal fun classifyNetworkFailure(
        snapshot: NetworkSnapshot,
        error: Throwable?,
        host: String? = null,
        port: Int? = null,
        isRu: Boolean = true
    ): String {
        if (error == null) {
            return if (isRu) "Ошибка подключения" else "Connection error"
        }

        val chain = generateSequence(error) { it.cause }.take(8).toList()
        // Never mask security (e.g., SSH host key mismatch, Read-Only) or validation errors.
        val passthrough = chain.firstOrNull { it is SecurityException || it is IllegalArgumentException }
        if (passthrough != null) {
            return formatFallbackError(passthrough, isRu)
        }

        val targetHost = host?.trim().orEmpty()
        val endpoint = when {
            targetHost.isNotEmpty() && port != null && port > 0 -> "$targetHost:$port"
            targetHost.isNotEmpty() -> targetHost
            else -> if (isRu) "серверу" else "server"
        }
        val isLan = targetHost.isNotEmpty() && isPrivateLanHost(targetHost)

        val combinedMsg = chain
            .mapNotNull { it.message?.lowercase(Locale.ROOT) }
            .joinToString(" | ")

        // Never misclassify SQL query / statement / read timeouts as "no internet"
        val isQueryTimeout = chain.any { it is SQLTimeoutException } ||
            combinedMsg.contains("statement timeout") ||
            combinedMsg.contains("canceling statement") ||
            combinedMsg.contains("query timeout") ||
            combinedMsg.contains("query timed out") ||
            combinedMsg.contains("read timed out")
        if (isQueryTimeout) {
            return if (isRu) {
                "Превышено время выполнения запроса к «$endpoint» (timeout). Увеличьте лимит ожидания запросов в настройках или упростите запрос."
            } else {
                "Query to '$endpoint' timed out. Increase the query timeout in Settings or simplify the query."
            }
        }

        // If the device is clearly offline / in airplane mode, prioritize that clear explanation
        val preIssue = checkPreConnectIssue(
            snapshot = snapshot,
            host = targetHost,
            requireInternet = false,
            isRu = isRu
        )

        val hasDnsError = chain.any {
            it is UnknownHostException ||
                it::class.java.simpleName.equals("GaiException", ignoreCase = true)
        } || combinedMsg.contains("unable to resolve host") ||
            combinedMsg.contains("unknown host") ||
            combinedMsg.contains("no address associated") ||
            combinedMsg.contains("eai_nodata") ||
            combinedMsg.contains("eai_again")

        if (hasDnsError) {
            if (preIssue != null) return preIssue
            return if (!snapshot.isValidated && !isLan) {
                if (isRu) {
                    "Нет доступа к интернету или не работает DNS — не удалось найти «$targetHost»."
                } else {
                    "No internet access or DNS failure — could not resolve '$targetHost'."
                }
            } else {
                if (isRu) {
                    "Не удалось найти сервер «$targetHost» (ошибка DNS). Проверьте адрес и интернет."
                } else {
                    "Could not resolve server '$targetHost' (DNS error). Check the host address and internet."
                }
            }
        }

        val hasUnreachable = chain.any { it is NoRouteToHostException } ||
            combinedMsg.contains("network is unreachable") ||
            combinedMsg.contains("enetunreach") ||
            combinedMsg.contains("ehostunreach") ||
            combinedMsg.contains("no route to host")

        if (hasUnreachable) {
            if (preIssue != null) return preIssue
            return if (isRu) {
                "Сеть недоступна (нет маршрута к «$endpoint»). Проверьте Wi-Fi, мобильную сеть или VPN."
            } else {
                "Network unreachable (no route to '$endpoint'). Check Wi-Fi, mobile data, or VPN."
            }
        }

        val hasTimeout = chain.any { it is SocketTimeoutException } ||
            combinedMsg.contains("timed out") ||
            combinedMsg.contains("etimedout") ||
            combinedMsg.contains("connect timeout")

        if (hasTimeout) {
            if (preIssue != null) return preIssue
            return if (!snapshot.isValidated && !isLan) {
                if (isRu) {
                    "Превышено время ожидания: похоже, в текущей сети нет доступа в интернет."
                } else {
                    "Connection timed out: the current network appears to have no internet access."
                }
            } else {
                if (isRu) {
                    "Превышено время ожидания ответа от «$endpoint». Проверьте интернет, фаервол или VPN."
                } else {
                    "Connection to '$endpoint' timed out. Check your internet, firewall, or VPN."
                }
            }
        }

        val hasRefused = chain.any { it is ConnectException } &&
            (combinedMsg.contains("refused") || combinedMsg.contains("econnrefused"))

        if (hasRefused) {
            if (preIssue != null && !isLan) return preIssue
            return if (isRu) {
                "Сервер «$endpoint» отклонил подключение (порт закрыт или служба БД не запущена)."
            } else {
                "Server '$endpoint' refused the connection (port closed or DB service not running)."
            }
        }

        val hasSslError = chain.any { it is SSLException || it is CertPathValidatorException }
        if (hasSslError) {
            if (preIssue != null) return preIssue
            val sslDetail = chain
                .firstOrNull { it is SSLException || it is CertPathValidatorException }
                ?.localizedMessage
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { PinSecurityHelper.redactSecrets(it) }
            val base = if (isRu) {
                "Ошибка защищённого соединения (TLS/SSL) с «$endpoint». Проверьте сертификат и режим TLS."
            } else {
                "TLS/SSL error connecting to '$endpoint'. Check the server certificate and TLS mode."
            }
            return if (sslDetail != null) "$base\n$sslDetail" else base
        }

        val hasSocketDrop = chain.any { it is SocketException } ||
            combinedMsg.contains("connection reset") ||
            combinedMsg.contains("broken pipe") ||
            combinedMsg.contains("econnreset") ||
            combinedMsg.contains("communications link failure")

        if (hasSocketDrop) {
            if (preIssue != null) return preIssue
            return if (isRu) {
                "Соединение с «$endpoint» прервано. Проверьте стабильность сети."
            } else {
                "Connection to '$endpoint' was interrupted. Check network stability."
            }
        }

        if (preIssue != null) {
            return preIssue
        }

        return formatFallbackError(error, isRu)
    }

    private fun formatFallbackError(error: Throwable?, isRu: Boolean): String {
        val fallback = if (isRu) "Ошибка подключения" else "Connection error"
        if (error == null) return fallback
        val msg = error.localizedMessage?.trim()?.takeIf { it.isNotEmpty() }
        val causeMsg = error.cause?.localizedMessage?.trim()?.takeIf { it.isNotEmpty() && it != msg }
        val raw = when {
            msg != null && causeMsg != null ->
                if (isRu) "$msg\nПричина: $causeMsg" else "$msg\nCause: $causeMsg"
            msg != null -> msg
            causeMsg != null -> causeMsg
            else -> fallback
        }
        return PinSecurityHelper.redactSecrets(raw)
    }
}
