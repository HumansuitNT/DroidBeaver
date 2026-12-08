package com.droidbeaver.app.engine

import com.droidbeaver.app.model.ConnectionConfig
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import java.util.Properties

class SshTunnelManager {
    private var sshSession: Session? = null
    var localPort: Int? = null
        private set

    fun openTunnel(config: ConnectionConfig): Int {
        closeTunnel()
        val jsch = JSch()
        if (config.sshPrivateKey.isNotBlank()) {
            val passphrase = config.sshPassword.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
            jsch.addIdentity(
                "droidbeaver_key",
                config.sshPrivateKey.trim().toByteArray(Charsets.UTF_8),
                null,
                passphrase
            )
        }
        val session = jsch.getSession(
            config.sshUsername.trim(),
            config.sshHost.trim(),
            config.sshPort
        )
        if (config.sshPrivateKey.isBlank() && config.sshPassword.isNotEmpty()) {
            session.setPassword(config.sshPassword)
        }
        val props = Properties().apply {
            put("StrictHostKeyChecking", "no")
        }
        session.setConfig(props)
        session.connect(10_000)

        val assignedPort = session.setPortForwardingL(0, config.host.trim(), config.port)
        sshSession = session
        localPort = assignedPort
        return assignedPort
    }

    fun closeTunnel() {
        runCatching { sshSession?.disconnect() }
        sshSession = null
        localPort = null
    }
}
