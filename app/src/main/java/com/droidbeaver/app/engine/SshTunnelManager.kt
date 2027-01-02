package com.droidbeaver.app.engine

import android.util.Base64
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.KnownHostEntry
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.Provider
import java.security.Security
import java.util.Locale
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

interface KnownHostStore {
    fun getKnownHostFingerprint(host: String, port: Int): String?
    fun saveKnownHostFingerprint(host: String, port: Int, keyType: String, sha256: String)
    fun removeKnownHostFingerprint(host: String, port: Int)
    fun getAllKnownHosts(): List<KnownHostEntry>

    /**
     * Looks up a host key fingerprint indexed by (normalizedHost, port, keyType), falling back
     * to legacy (host, port) entries only when no keyType-specific entries exist for that endpoint.
     */
    fun getKnownHostFingerprint(host: String, port: Int, keyType: String): String? {
        val norm = SshTunnelManager.normalizeHost(host)
        val all = getAllKnownHosts()
        val exact = all.firstOrNull {
            SshTunnelManager.normalizeHost(it.host) == norm &&
                it.port == port &&
                it.keyType == keyType
        }
        if (exact != null) return exact.fingerprint
        val hasTypedForEndpoint = all.any {
            SshTunnelManager.normalizeHost(it.host) == norm &&
                it.port == port &&
                it.keyType.isNotBlank() &&
                it.keyType != "unknown"
        }
        return if (!hasTypedForEndpoint) getKnownHostFingerprint(host, port) else null
    }
}

sealed class SshHostKeyException(message: String) : SecurityException(message) {
    class UnknownHost(
        val host: String,
        val port: Int,
        val keyType: String,
        val fingerprint: String
    ) : SshHostKeyException("Неизвестный SSH-хост $host:$port ($keyType $fingerprint)")

    class KeyMismatch(
        val host: String,
        val port: Int,
        val keyType: String,
        val expectedFingerprint: String,
        val actualFingerprint: String
    ) : SshHostKeyException(
        "ВНИМАНИЕ: ключ SSH-хоста $host:$port изменился! Ожидался $expectedFingerprint, получен $actualFingerprint"
    )
}

class SshTunnelManager(
    private val knownHostStore: KnownHostStore? = null
) {
    private data class HostKeyId(val normalizedHost: String, val port: Int, val keyType: String)

    private val lock = Any()
    private val openGeneration = AtomicLong(0L)
    @Volatile
    private var connectingSession: Session? = null
    @Volatile
    private var sshSession: Session? = null
    @Volatile
    var localPort: Int? = null
        private set

    fun ensureTunnelOpen(config: ConnectionConfig, connectTimeoutSec: Int = 10): Int {
        synchronized(lock) {
            val currentSession = sshSession
            val currentPort = localPort
            if (currentSession != null && currentSession.isConnected && currentPort != null && currentPort > 0) {
                return currentPort
            }
        }
        return openTunnel(config, connectTimeoutSec)
    }

    fun openTunnel(config: ConnectionConfig, connectTimeoutSec: Int = 10): Int {
        ensureBouncyCastleProvider()
        val (gen, oldSession, oldConnecting) = synchronized(lock) {
            val nextGen = openGeneration.incrementAndGet()
            val prev = sshSession
            val prevConn = connectingSession
            sshSession = null
            connectingSession = null
            localPort = null
            Triple(nextGen, prev, prevConn)
        }
        runCatching { oldConnecting?.disconnect() }
        runCatching { oldSession?.disconnect() }

        val rawSshHost = config.sshHost.trim()
        val rawTargetHost = config.host.trim()
        require(DataImporter.isValidHost(rawSshHost)) { "Некорректный SSH-хост: $rawSshHost" }
        require(DataImporter.isValidHost(rawTargetHost)) { "Некорректный хост БД: $rawTargetHost" }

        val sshHost = normalizeHost(rawSshHost)
        val sshPort = config.sshPort
        val targetHost = normalizeHost(rawTargetHost)

        val jsch = JSch()
        val verifiedHostKeys = ConcurrentHashMap<HostKeyId, HostKey>()
        var hostKeyError: SshHostKeyException? = null

        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String?, key: ByteArray?): Int {
                if (key == null || key.isEmpty()) {
                    return HostKeyRepository.NOT_INCLUDED
                }
                val fingerprint = computeSha256Fingerprint(key)
                val keyType = parseSshKeyType(key)
                val expected = knownHostStore?.getKnownHostFingerprint(sshHost, sshPort, keyType)
                return when {
                    expected == null -> {
                        hostKeyError = SshHostKeyException.UnknownHost(
                            host = sshHost,
                            port = sshPort,
                            keyType = keyType,
                            fingerprint = fingerprint
                        )
                        HostKeyRepository.NOT_INCLUDED
                    }
                    expected != fingerprint -> {
                        hostKeyError = SshHostKeyException.KeyMismatch(
                            host = sshHost,
                            port = sshPort,
                            keyType = keyType,
                            expectedFingerprint = expected,
                            actualFingerprint = fingerprint
                        )
                        HostKeyRepository.CHANGED
                    }
                    else -> {
                        val hkHost = normalizeHost(host ?: sshHost)
                        runCatching {
                            verifiedHostKeys[HostKeyId(sshHost, sshPort, keyType)] = HostKey(hkHost, key)
                        }
                        HostKeyRepository.OK
                    }
                }
            }

            override fun add(hostkey: HostKey?, ui: UserInfo?) {}
            override fun remove(host: String?, type: String?) {}
            override fun remove(host: String?, type: String?, key: ByteArray?) {}
            override fun getKnownHostsRepositoryID(): String = "DroidBeaverKnownHosts"
            override fun getHostKey(): Array<HostKey> = verifiedHostKeys.values.toTypedArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> {
                val target = host?.let { normalizeHost(it) }
                return verifiedHostKeys.entries
                    .filter { (id, _) ->
                        (target == null || id.normalizedHost == target) &&
                            (type == null || id.keyType == type)
                    }
                    .map { it.value }
                    .toTypedArray()
            }
        }

        var keyBytes: ByteArray? = null
        var passphraseBytes: ByteArray? = null
        var sshPasswordBytes: ByteArray? = null
        val session: Session
        try {
            if (config.sshPrivateKey.isNotBlank()) {
                keyBytes = config.sshPrivateKey.trim().toByteArray(Charsets.UTF_8)
                passphraseBytes = config.sshPassword.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
                jsch.addIdentity(
                    "droidbeaver_key",
                    keyBytes,
                    null,
                    passphraseBytes
                )
            }

            session = jsch.getSession(
                config.sshUsername.trim(),
                sshHost,
                sshPort
            )
            if (config.sshPrivateKey.isBlank() && config.sshPassword.isNotEmpty()) {
                sshPasswordBytes = config.sshPassword.toByteArray(Charsets.UTF_8)
                session.setPassword(sshPasswordBytes)
            }
            val props = Properties().apply {
                put("StrictHostKeyChecking", "yes")
            }
            session.setConfig(props)
            session.serverAliveInterval = 30_000
            session.serverAliveCountMax = 3

            synchronized(lock) {
                if (openGeneration.get() != gen) {
                    throw IOException("SSH-подключение отменено")
                }
                connectingSession = session
            }

            val timeoutMs = connectTimeoutSec.coerceIn(3, 60) * 1000
            try {
                // Connect outside lock so closeTunnel() can immediately interrupt an in-flight handshake
                session.connect(timeoutMs)
            } catch (e: Exception) {
                synchronized(lock) {
                    if (connectingSession === session) connectingSession = null
                }
                runCatching { session.disconnect() }
                hostKeyError?.let { throw it }
                throw e
            }
        } finally {
            keyBytes?.fill(0)
            passphraseBytes?.fill(0)
            sshPasswordBytes?.fill(0)
        }

        if (openGeneration.get() != gen) {
            synchronized(lock) {
                if (connectingSession === session) connectingSession = null
            }
            runCatching { session.disconnect() }
            throw IOException("SSH-подключение отменено")
        }

        try {
            val assignedPort = session.setPortForwardingL("127.0.0.1", 0, targetHost, config.port)
            synchronized(lock) {
                if (connectingSession === session) connectingSession = null
                if (openGeneration.get() != gen) {
                    runCatching { session.disconnect() }
                    throw IOException("SSH-подключение отменено")
                }
                sshSession = session
                localPort = assignedPort
            }
            return assignedPort
        } catch (e: Exception) {
            synchronized(lock) {
                if (connectingSession === session) connectingSession = null
            }
            runCatching { session.disconnect() }
            throw e
        }
    }

    fun closeTunnel() {
        val (toClose, toAbort) = synchronized(lock) {
            openGeneration.incrementAndGet()
            val pair = sshSession to connectingSession
            sshSession = null
            connectingSession = null
            localPort = null
            pair
        }
        runCatching { toAbort?.disconnect() }
        runCatching { toClose?.disconnect() }
    }

    companion object {
        private val bcLock = Any()

        internal fun normalizeHost(host: String): String =
            host.trim().removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)

        private fun ensureBouncyCastleProvider() {
            if (Security.getProvider("BC") != null) return
            synchronized(bcLock) {
                if (Security.getProvider("BC") != null) return
                runCatching {
                    val clazz = Class.forName("org.bouncycastle.jce.provider.BouncyCastleProvider")
                    val provider = clazz.getDeclaredConstructor().newInstance() as Provider
                    Security.addProvider(provider)
                }
            }
        }

        internal fun computeSha256Fingerprint(keyBytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)
            val b64 = Base64.encodeToString(digest, Base64.NO_WRAP).trimEnd('=')
            return "SHA256:$b64"
        }

        internal fun parseSshKeyType(keyBytes: ByteArray): String {
            if (keyBytes.size < 4) return "unknown"
            return runCatching {
                val len = ByteBuffer.wrap(keyBytes, 0, 4).int
                if (len in 1..(keyBytes.size - 4)) {
                    String(keyBytes, 4, len, Charsets.US_ASCII)
                } else {
                    "unknown"
                }
            }.getOrDefault("unknown")
        }
    }
}
