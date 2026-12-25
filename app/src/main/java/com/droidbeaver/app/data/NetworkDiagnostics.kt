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
    val isCaptivePortal: Boolean
) {
    val isCompletelyOffline: Boolean
        get() = !hasActiveNetwork || (airplaneModeOn && !hasWifiOrEthernet && !hasVpn)

    val hasAnyTransport: Boolean
        get() = hasWifiOrEthernet || hasCellular || hasVpn
}

object NetworkDiagnostics {

    fun readSnapshot(context: Context): NetworkSnapshot {
        val airplaneModeOn = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        }.getOrDefault(false)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkSnapshot(
                airplaneModeOn = airplaneModeOn,
                hasActiveNetwork = false,
                hasWifiOrEthernet = false,
                hasCellular = false,
                hasVpn = false,
                hasInternetCapability = false,
                isValidated = false,
                isCaptivePortal = false
            )

        val activeNetwork = cm.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (caps == null) {
            return NetworkSnapshot(
                airplaneModeOn = airplaneModeOn,
                hasActiveNetwork = false,
                hasWifiOrEthernet = false,
                hasCellular = false,
                hasVpn = false,
                hasInternetCapability = false,
                isValidated = false,
                isCaptivePortal = false
            )
        }

        val hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val hasEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        val hasVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)

        return NetworkSnapshot(
            airplaneModeOn = airplaneModeOn,
            hasActiveNetwork = true,
            hasWifiOrEthernet = hasWifi || hasEthernet,
            hasCellular = hasCellular,
            hasVpn = hasVpn,
            hasInternetCapability = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            isCaptivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        )
    }

    internal fun isLoopbackOrEmulatorHost(host: String): Boolean {
        val clean = host.trim().trim('[', ']').lowercase(Locale.ROOT)
        return clean == "localhost" ||
            clean == "127.0.0.1" ||
            clean.startsWith("127.") ||
            clean == "::1" ||
            clean == "0:0:0:0:0:0:0:1" ||
            clean == "10.0.2.2"
    }

    internal fun isPrivateLanHost(host: String): Boolean {
        val clean = host.trim().trim('[', ']').lowercase(Locale.ROOT)
        if (isLoopbackOrEmulatorHost(clean)) return true
        if (clean.endsWith(".local") || clean.endsWith(".lan") || clean.endsWith(".home")) return true
        if (clean.contains(':') && (clean.startsWith("fe80:") || clean.startsWith("fc") || clean.startsWith("fd"))) {
            return true
        }
        val parts = clean.split('.')
        if (parts.size == 4 && parts.all { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) }) {
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            val a = octets[0]
            val b = octets[1]
            return a == 10 ||
                (a == 192 && b == 168) ||
                (a == 172 && b in 16..31) ||
                (a == 169 && b == 254)
        }
        return false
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
        if (snapshot.airplaneModeOn && !snapshot.hasWifiOrEthernet && !snapshot.hasVpn) {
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
        if (snapshot.isCaptivePortal) {
            return if (isRu) {
                "Сеть требует авторизации (captive portal). Откройте браузер и войдите в сеть."
            } else {
                "This network requires sign-in (captive portal). Open a browser to log in."
            }
        }
        val isLan = host.isNotBlank() && isPrivateLanHost(host)
        if ((requireInternet || !isLan) && !snapshot.hasInternetCapability) {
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
            snapshot.airplaneModeOn && !snapshot.hasWifiOrEthernet && !snapshot.hasVpn ->
                if (isRu) "Режим полёта — удалённые БД недоступны" else "Airplane mode — remote DBs unavailable"
            !snapshot.hasActiveNetwork ->
                if (isRu) "Нет интернета — доступны только локальные SQLite" else "No internet — only local SQLite available"
            snapshot.isCaptivePortal ->
                if (isRu) "Сеть требует входа (captive portal)" else "Network requires sign-in (captive portal)"
            !snapshot.hasInternetCapability ->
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
        if (chain.any { it is SecurityException || it is IllegalArgumentException }) return false
        val combinedMsg = chain
            .mapNotNull { it.message?.lowercase(Locale.ROOT) }
            .joinToString(" | ")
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
            combinedMsg.contains("eai_nodata")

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
            return if (isRu) {
                "Ошибка защищённого соединения (TLS/SSL) с «$endpoint». Проверьте сертификат и режим TLS."
            } else {
                "TLS/SSL error connecting to '$endpoint'. Check the server certificate and TLS mode."
            }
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
        if (error == null) return if (isRu) "Ошибка подключения" else "Connection error"
        return PinSecurityHelper.redactSecrets(
            buildString {
                append(error::class.java.simpleName)
                val msg = error.localizedMessage
                val causeMsg = error.cause?.localizedMessage
                if (!msg.isNullOrBlank()) append(": ").append(msg)
                if (!causeMsg.isNullOrBlank() && causeMsg != msg) {
                    append(if (isRu) "\nПричина: " else "\nCause: ").append(causeMsg)
                }
            }
        )
    }
}
