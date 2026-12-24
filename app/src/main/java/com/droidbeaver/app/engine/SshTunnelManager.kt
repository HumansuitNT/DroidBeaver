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
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Properties

interface KnownHostStore {
    fun getKnownHostFingerprint(host: String, port: Int): String?
    fun saveKnownHostFingerprint(host: String, port: Int, keyType: String, sha256: String)
    fun removeKnownHostFingerprint(host: String, port: Int)
    fun getAllKnownHosts(): List<KnownHostEntry>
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
    private val lock = Any()
    private var sshSession: Session? = null
    @Volatile
    var localPort: Int? = null
        private set

    fun ensureTunnelOpen(config: ConnectionConfig, connectTimeoutSec: Int = 10): Int = synchronized(lock) {
        val currentSession = sshSession
        val currentPort = localPort
        if (currentSession != null && currentSession.isConnected && currentPort != null && currentPort > 0) {
            return currentPort
        }
        openTunnel(config, connectTimeoutSec)
    }

    fun openTunnel(config: ConnectionConfig, connectTimeoutSec: Int = 10): Int = synchronized(lock) {
        closeTunnel()
        val jsch = JSch()
        val sshHost = config.sshHost.trim()
        val sshPort = config.sshPort
        val targetHost = config.host.trim()
        require(DataImporter.isValidHost(sshHost)) { "Некорректный SSH-хост: $sshHost" }
        require(DataImporter.isValidHost(targetHost)) { "Некорректный хост БД: $targetHost" }

        var hostKeyError: SshHostKeyException? = null
        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String?, key: ByteArray?): Int {
                if (key == null || key.isEmpty()) {
                    return HostKeyRepository.NOT_INCLUDED
                }
                val fingerprint = computeSha256Fingerprint(key)
                val keyType = parseSshKeyType(key)
                val expected = knownHostStore?.getKnownHostFingerprint(sshHost, sshPort)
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
                    else -> HostKeyRepository.OK
                }
            }

            override fun add(hostkey: HostKey?, ui: UserInfo?) {}
            override fun remove(host: String?, type: String?) {}
            override fun remove(host: String?, type: String?, key: ByteArray?) {}
            override fun getKnownHostsRepositoryID(): String = "DroidBeaverKnownHosts"
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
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

            val timeoutMs = connectTimeoutSec.coerceIn(3, 60) * 1000
            try {
                session.connect(timeoutMs)
            } catch (e: Exception) {
                runCatching { session.disconnect() }
                hostKeyError?.let { throw it }
                throw e
            }
        } finally {
            keyBytes?.fill(0)
            passphraseBytes?.fill(0)
            sshPasswordBytes?.fill(0)
        }

        try {
            val assignedPort = session.setPortForwardingL("127.0.0.1", 0, targetHost, config.port)
            sshSession = session
            localPort = assignedPort
            return assignedPort
        } catch (e: Exception) {
            runCatching { session.disconnect() }
            throw e
        }
    }

    fun closeTunnel() = synchronized(lock) {
        runCatching { sshSession?.disconnect() }
        sshSession = null
        localPort = null
    }

    companion object {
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
