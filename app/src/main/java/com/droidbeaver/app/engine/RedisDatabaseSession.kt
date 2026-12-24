package com.droidbeaver.app.engine

import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.model.ColumnInfo
import com.droidbeaver.app.model.ColumnStats
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.IndexInfo
import com.droidbeaver.app.model.InsertResult
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.RedisKeyMeta
import com.droidbeaver.app.model.SearchOperator
import com.droidbeaver.app.model.ServerMonitorData
import com.droidbeaver.app.model.ServerProcessInfo
import com.droidbeaver.app.model.SslMode
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.model.TableSizeInfo
import com.droidbeaver.app.model.TableType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import android.annotation.SuppressLint
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * Pure-Kotlin RESP2 Redis client (zero external dependencies, 100% Android compatible).
 * Uses separate sockets for console commands and background data browsing so browsing
 * db1 never switches the SQL Console's SELECT db0 state (#5).
 */
class RedisDatabaseSession(
    override val config: ConnectionConfig,
    private val knownHostStore: KnownHostStore? = null
) : DatabaseSession {

    companion object {
        private const val MAX_RESP_LINE_BYTES = 64 * 1024
        private const val MAX_RESP_BULK_BYTES = 16 * 1024 * 1024
        private const val MAX_RESP_ARRAY_ELEMENTS = 100_000
        private const val MAX_RESP_DEPTH = 16
        private const val MAX_SCAN_ELEMENTS = 100_000
    }

    private data class RespError(val message: String) {
        override fun toString(): String = "ERROR: $message"
    }

    private class RedisChannel(initialDb: Int) {
        val lock = Any()
        @Volatile
        var socket: Socket? = null
        var input: BufferedInputStream? = null
        var output: OutputStream? = null
        @Volatile
        var dbIndex: Int = initialDb
    }

    private val initialDbIndex: Int = parseDbIndex(config.database) ?: 0
    private val consoleChannel = RedisChannel(initialDbIndex)
    private val dataChannel = RedisChannel(initialDbIndex)
    private val tunnelLock = Any()
    private val sshTunnel = SshTunnelManager(knownHostStore)
    @Volatile
    private var activeOperationId: String? = null
    private var connectTimeoutMs = 10_000
    private var queryTimeoutMs = 45_000

    override val currentDbIndex: Int
        get() = consoleChannel.dbIndex

    private fun parseDbIndex(raw: String?): Int? {
        val cleaned = raw?.trim()?.lowercase()?.removePrefix("db") ?: return null
        if (cleaned.isEmpty()) return null
        val parsed = cleaned.toIntOrNull() ?: return null
        return if (parsed >= 0) parsed else null
    }

    override fun applyRuntimeSettings(connectTimeoutSec: Int, queryTimeoutSec: Int, maxRows: Int) {
        connectTimeoutMs = connectTimeoutSec.coerceIn(3, 60) * 1000
        queryTimeoutMs = queryTimeoutSec.coerceIn(5, 300) * 1000
        runCatching { consoleChannel.socket?.soTimeout = queryTimeoutMs }
        runCatching { dataChannel.socket?.soTimeout = queryTimeoutMs }
    }

    private fun isIpLiteral(host: String): Boolean {
        val trimmed = host.trim().removePrefix("[").removeSuffix("]")
        if (trimmed.isEmpty()) return false
        if (trimmed.contains(':')) return true // IPv6 literal
        val parts = trimmed.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            val num = part.toIntOrNull()
            num != null && num in 0..255
        }
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun createTrustAllSslSocketFactory(): SSLSocketFactory {
        val trustAll = arrayOf<javax.net.ssl.TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        )
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, trustAll, SecureRandom())
        return ctx.socketFactory
    }

    private fun connectPlainTcp(connectHost: String, connectPort: Int): Socket {
        val raw = Socket()
        try {
            raw.connect(InetSocketAddress(connectHost, connectPort), connectTimeoutMs)
            raw.soTimeout = queryTimeoutMs
            return raw
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw e
        }
    }

    private fun connectTlsSocket(
        connectHost: String,
        connectPort: Int,
        targetHost: String,
        sslMode: SslMode
    ): Socket {
        val raw = connectPlainTcp(connectHost, connectPort)
        val factory = when (sslMode) {
            SslMode.VERIFY_FULL, SslMode.VERIFY_CA -> SSLSocketFactory.getDefault() as SSLSocketFactory
            SslMode.REQUIRE, SslMode.PREFER -> createTrustAllSslSocketFactory()
            SslMode.DISABLE -> return raw
        }
        val sslSocket = try {
            factory.createSocket(raw, targetHost, config.port, true) as SSLSocket
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw e
        }
        try {
            sslSocket.soTimeout = queryTimeoutMs
            val params = sslSocket.sslParameters
            if (targetHost.isNotBlank() && !isIpLiteral(targetHost)) {
                params.serverNames = listOf(SNIHostName(targetHost))
            }
            params.endpointIdentificationAlgorithm = if (sslMode == SslMode.VERIFY_FULL) "HTTPS" else null
            sslSocket.sslParameters = params
            sslSocket.startHandshake()
            return sslSocket
        } catch (e: IOException) {
            runCatching { sslSocket.close() }
            throw IOException(
                "Ошибка TLS-рукопожатия Redis (автоматический откат на открытый TCP запрещён для защиты AUTH): ${e.message}",
                e
            )
        } catch (e: Exception) {
            runCatching { sslSocket.close() }
            throw e
        }
    }

    private fun openTransportSocket(
        connectHost: String,
        connectPort: Int,
        targetHost: String,
        sslMode: SslMode
    ): Socket = when (sslMode) {
        SslMode.DISABLE -> connectPlainTcp(connectHost, connectPort)
        else -> connectTlsSocket(connectHost, connectPort, targetHost, sslMode)
    }

    private fun openSocket(
        dbIndex: Int,
        tunnel: SshTunnelManager = sshTunnel
    ): Triple<Socket, BufferedInputStream, OutputStream> {
        val targetHost = config.host.trim()
        require(DataImporter.isValidHost(targetHost)) { "Некорректный хост Redis: $targetHost" }
        val sslMode = config.effectiveSslMode()
        val sock: Socket = if (config.useSsh) {
            val port = synchronized(tunnelLock) {
                tunnel.ensureTunnelOpen(config, connectTimeoutMs / 1000)
            }
            try {
                openTransportSocket("127.0.0.1", port, targetHost, sslMode)
            } catch (firstErr: IOException) {
                // Reopen SSH tunnel once in case the forwarded port died while idle
                val freshPort = synchronized(tunnelLock) {
                    tunnel.openTunnel(config, connectTimeoutMs / 1000)
                }
                openTransportSocket("127.0.0.1", freshPort, targetHost, sslMode)
            }
        } else {
            openTransportSocket(targetHost, config.port, targetHost, sslMode)
        }
        try {
            sock.soTimeout = queryTimeoutMs
            val inp = BufferedInputStream(sock.getInputStream())
            val out = sock.getOutputStream()

            if (config.password.isNotEmpty()) {
                if (config.username.isNotBlank()) {
                    sendCommandOn(inp, out, listOf("AUTH", config.username.trim(), config.password))
                } else {
                    sendCommandOn(inp, out, listOf("AUTH", config.password))
                }
            }
            if (dbIndex > 0) {
                sendCommandOn(inp, out, listOf("SELECT", dbIndex.toString()))
            }
            return Triple(sock, inp, out)
        } catch (e: Exception) {
            runCatching { sock.close() }
            throw e
        }
    }

    private fun ensureConnectedLocked(channel: RedisChannel) {
        val s = channel.socket
        if (s != null && !s.isClosed && s.isConnected) return
        val (sock, inp, out) = openSocket(channel.dbIndex)
        channel.socket = sock
        channel.input = inp
        channel.output = out
    }

    private fun closeChannelLocked(channel: RedisChannel) {
        runCatching { channel.socket?.close() }
        channel.socket = null
        channel.input = null
        channel.output = null
    }

    private fun sendCommandOnChannelLocked(channel: RedisChannel, args: List<String>): Any? {
        ensureConnectedLocked(channel)
        return try {
            sendCommandOn(channel.input!!, channel.output!!, args)
        } catch (e: IOException) {
            closeChannelLocked(channel)
            throw e
        }
    }

    private fun <T> withDataDbLock(schema: String?, block: (Int) -> T): T = synchronized(dataChannel.lock) {
        ensureConnectedLocked(dataChannel)
        val targetDb = parseDbIndex(schema) ?: dataChannel.dbIndex
        if (targetDb != dataChannel.dbIndex) {
            sendCommandOnChannelLocked(dataChannel, listOf("SELECT", targetDb.toString()))
            dataChannel.dbIndex = targetDb
        }
        block(dataChannel.dbIndex)
    }

    private fun sendDataLocked(args: List<String>): Any? =
        sendCommandOnChannelLocked(dataChannel, args)

    private fun sendCommandOn(inp: BufferedInputStream, out: OutputStream, args: List<String>): Any? {
        val sb = StringBuilder("*").append(args.size).append("\r\n")
        args.forEach { arg ->
            val bytes = arg.toByteArray(Charsets.UTF_8)
            sb.append("$").append(bytes.size).append("\r\n")
            out.write(sb.toString().toByteArray(Charsets.UTF_8))
            sb.clear()
            out.write(bytes)
            out.write("\r\n".toByteArray(Charsets.UTF_8))
        }
        if (sb.isNotEmpty()) out.write(sb.toString().toByteArray(Charsets.UTF_8))
        out.flush()
        return readResp(inp, insideArray = false, depth = 0)
    }

    private fun readLine(inp: BufferedInputStream): String {
        val baos = ByteArrayOutputStream()
        var prev = -1
        var count = 0
        while (true) {
            val b = inp.read()
            if (b == -1) throw IOException("Соединение с Redis закрыто")
            if (prev == '\r'.code && b == '\n'.code) {
                val arr = baos.toByteArray()
                return String(arr, 0, (arr.size - 1).coerceAtLeast(0), Charsets.UTF_8)
            }
            if (++count > MAX_RESP_LINE_BYTES) {
                throw IOException("Ответ Redis превышает лимит длины строки ($MAX_RESP_LINE_BYTES байт)")
            }
            baos.write(b)
            prev = b
        }
    }

    private fun readResp(inp: BufferedInputStream, insideArray: Boolean, depth: Int = 0): Any? {
        if (depth > MAX_RESP_DEPTH) {
            throw IOException("Превышена максимальная глубина вложенности RESP ($MAX_RESP_DEPTH)")
        }
        val prefix = inp.read()
        if (prefix == -1) throw IOException("Соединение с Redis закрыто")
        return when (prefix.toChar()) {
            '+' -> readLine(inp)
            '-' -> {
                val msg = readLine(inp)
                if (insideArray) RespError(msg) else throw IllegalStateException("Redis error: $msg")
            }
            ':' -> readLine(inp).toLongOrNull() ?: 0L
            '$' -> {
                val len = readLine(inp).toIntOrNull() ?: -1
                if (len < 0) return null
                if (len > MAX_RESP_BULK_BYTES) {
                    throw IOException("Ответ Redis превышает лимит bulk string (16 МБ): $len байт")
                }
                val buf = ByteArray(len)
                var readTotal = 0
                while (readTotal < len) {
                    val r = inp.read(buf, readTotal, len - readTotal)
                    if (r == -1) throw IOException("Неполный ответ Redis (bulk string)")
                    readTotal += r
                }
                val cr = inp.read()
                val lf = inp.read()
                if (cr == -1 || lf == -1) throw IOException("Неполный ответ Redis (CRLF)")
                String(buf, 0, readTotal, Charsets.UTF_8)
            }
            '*' -> {
                val count = readLine(inp).toIntOrNull() ?: -1
                if (count < 0) return null
                if (count > MAX_RESP_ARRAY_ELEMENTS) {
                    throw IOException("Ответ Redis превышает лимит элементов массива ($MAX_RESP_ARRAY_ELEMENTS): $count")
                }
                val list = ArrayList<Any?>(count.coerceAtMost(1024))
                for (i in 0 until count) {
                    list.add(readResp(inp, insideArray = true, depth = depth + 1))
                }
                list
            }
            else -> readLine(inp)
        }
    }

    private fun setStringPreservingTtlLocked(key: String, value: String) {
        try {
            sendDataLocked(listOf("SET", key, value, "KEEPTTL"))
        } catch (e: IllegalStateException) {
            val msg = e.message.orEmpty()
            if (msg.contains("syntax error", ignoreCase = true) || msg.contains("ERR", ignoreCase = true)) {
                val pttl = (sendDataLocked(listOf("PTTL", key)) as? Number)?.toLong() ?: -1L
                if (pttl > 0L) {
                    sendDataLocked(listOf("SET", key, value, "PX", pttl.toString()))
                } else {
                    sendDataLocked(listOf("SET", key, value))
                }
            } else {
                throw e
            }
        }
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val tempTunnel = SshTunnelManager(knownHostStore)
            var sock: Socket? = null
            try {
                val (s, i, o) = openSocket(initialDbIndex, tempTunnel)
                sock = s
                val pong = sendCommandOn(i, o, listOf("PING"))?.toString() ?: "PONG"
                val info = sendCommandOn(i, o, listOf("INFO", "server"))?.toString().orEmpty()
                val ver = info.lines().firstOrNull { it.startsWith("redis_version:") }?.substringAfter(":") ?: ""
                "Redis $ver ($pong)".trim()
            } finally {
                runCatching { sock?.close() }
                tempTunnel.closeTunnel()
            }
        }
    }

    override suspend fun connect(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val targetDb = parseDbIndex(config.database) ?: 0
            synchronized(consoleChannel.lock) {
                consoleChannel.dbIndex = targetDb
                ensureConnectedLocked(consoleChannel)
                sendCommandOnChannelLocked(consoleChannel, listOf("SELECT", targetDb.toString()))
                sendCommandOnChannelLocked(consoleChannel, listOf("PING"))
            }
            synchronized(dataChannel.lock) {
                dataChannel.dbIndex = targetDb
            }
            Unit
        }
    }

    override fun disconnect() {
        runCatching { consoleChannel.socket?.close() }
        runCatching { dataChannel.socket?.close() }
        synchronized(consoleChannel.lock) { closeChannelLocked(consoleChannel) }
        synchronized(dataChannel.lock) { closeChannelLocked(dataChannel) }
        synchronized(tunnelLock) { sshTunnel.closeTunnel() }
    }

    override fun isConnected(): Boolean =
        (consoleChannel.socket != null && consoleChannel.socket?.isClosed == false) ||
            (dataChannel.socket != null && dataChannel.socket?.isClosed == false)

    override suspend fun getSchemas(): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val configured = parseDbIndex(config.database) ?: 0
            val base = (0..15).map { "db$it" }
            when {
                configured > 15 -> listOf("db$configured") + base
                configured in 1..15 -> listOf("db$configured") + base.filterNot { it == "db$configured" }
                else -> base
            }
        }
    }

    override suspend fun getTables(schema: String?): Result<List<TableInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            val ctx = currentCoroutineContext()
            withDataDbLock(schema) { activeDb ->
                val keys = linkedSetOf<String>()
                var cursor = "0"
                do {
                    ctx.ensureActive()
                    val resp = sendDataLocked(listOf("SCAN", cursor, "COUNT", "500")) as? List<*> ?: break
                    cursor = resp.getOrNull(0)?.toString() ?: "0"
                    val batch = resp.getOrNull(1) as? List<*> ?: emptyList<Any>()
                    for (k in batch) {
                        if (keys.size >= MAX_SCAN_ELEMENTS) break
                        k?.toString()?.let { keys.add(it) }
                    }
                } while (cursor != "0" && keys.size < MAX_SCAN_ELEMENTS)

                val activeSchema = "db$activeDb"
                keys.sorted().map { key ->
                    TableInfo(schema = activeSchema, name = key, type = TableType.TABLE)
                }
            }
        }
    }

    override suspend fun getTableColumns(schema: String?, table: String): Result<List<ColumnInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                withDataDbLock(schema) {
                    val type = sendDataLocked(listOf("TYPE", table))?.toString() ?: "string"
                    when (type.lowercase()) {
                        "hash" -> listOf(
                            ColumnInfo("field", "TEXT", nullable = false, isPrimaryKey = true),
                            ColumnInfo("value", "TEXT", nullable = true, isPrimaryKey = false)
                        )
                        "list" -> listOf(
                            ColumnInfo("index", "INTEGER", nullable = false, isPrimaryKey = true),
                            ColumnInfo("value", "TEXT", nullable = true, isPrimaryKey = false)
                        )
                        "set" -> listOf(
                            ColumnInfo("member", "TEXT", nullable = false, isPrimaryKey = true)
                        )
                        "zset" -> listOf(
                            ColumnInfo("member", "TEXT", nullable = false, isPrimaryKey = true),
                            ColumnInfo("score", "REAL", nullable = false, isPrimaryKey = false)
                        )
                        else -> listOf(
                            ColumnInfo("key", "TEXT", nullable = false, isPrimaryKey = true),
                            ColumnInfo("type", "TEXT", nullable = false, isPrimaryKey = false),
                            ColumnInfo("ttl_sec", "INTEGER", nullable = false, isPrimaryKey = false),
                            ColumnInfo("value", "TEXT", nullable = true, isPrimaryKey = false)
                        )
                    }
                }
            }
        }

    override suspend fun getTableIndexes(schema: String?, table: String): Result<List<IndexInfo>> =
        Result.success(emptyList())

    override suspend fun getTableDdl(schema: String?, table: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                withDataDbLock(schema) { activeDb ->
                    val type = sendDataLocked(listOf("TYPE", table))?.toString() ?: "unknown"
                    val ttl = sendDataLocked(listOf("TTL", table))?.toString() ?: "-1"
                    "-- Redis Key (db$activeDb)\n-- Key: $table\n-- Type: $type\n-- TTL: ${if (ttl == "-1") "No expiry" else "$ttl sec"}"
                }
            }
        }

    override suspend fun getTableData(
        schema: String?,
        table: String,
        limit: Int,
        offset: Int,
        orderBy: String?,
        ascending: Boolean,
        filterWhere: String?,
        searchQuery: String?,
        searchColumns: List<String>,
        searchOperator: SearchOperator
    ): Result<QueryResult> = withContext(Dispatchers.IO) {
        runCatching {
            val ctx = currentCoroutineContext()
            withDataDbLock(schema) { activeDb ->
                val start = System.currentTimeMillis()
                val type = sendDataLocked(listOf("TYPE", table))?.toString() ?: "none"
                val ttl = sendDataLocked(listOf("TTL", table))?.toString() ?: "-1"
                val q = searchQuery?.trim().orEmpty()
                var prePaginated = false
                var knownTotal: Long? = null

                val (cols, rawRows) = when (type.lowercase()) {
                    "string" -> {
                        val v = sendDataLocked(listOf("GET", table))?.toString()
                        listOf("key", "type", "ttl_sec", "value") to listOf(listOf(table, "string", ttl, v))
                    }
                    "hash" -> {
                        val fields = linkedMapOf<String, String?>()
                        var cursor = "0"
                        do {
                            ctx.ensureActive()
                            val resp = sendDataLocked(listOf("HSCAN", table, cursor, "COUNT", "500")) as? List<*> ?: break
                            cursor = resp.getOrNull(0)?.toString() ?: "0"
                            val arr = resp.getOrNull(1) as? List<*> ?: emptyList<Any>()
                            var i = 0
                            while (i + 1 < arr.size && fields.size < MAX_SCAN_ELEMENTS) {
                                val f = arr[i]?.toString()
                                if (f != null) {
                                    fields[f] = arr[i + 1]?.toString()
                                }
                                i += 2
                            }
                        } while (cursor != "0" && fields.size < MAX_SCAN_ELEMENTS)
                        listOf("field", "value") to fields.entries.map { listOf(it.key, it.value) }
                    }
                    "list" -> {
                        if (q.isEmpty()) {
                            prePaginated = true
                            knownTotal = (sendDataLocked(listOf("LLEN", table)) as? Number)?.toLong()
                            val arr = sendDataLocked(
                                listOf("LRANGE", table, offset.toString(), (offset + limit - 1).toString())
                            ) as? List<*> ?: emptyList<Any>()
                            listOf("index", "value") to arr.mapIndexed { idx, v ->
                                listOf((offset + idx).toString(), v?.toString())
                            }
                        } else {
                            // Full scan in chunks until end of list (#21), bounded by MAX_SCAN_ELEMENTS
                            val rows = mutableListOf<List<String?>>()
                            var pos = 0L
                            val chunkSize = 1000L
                            while (rows.size < MAX_SCAN_ELEMENTS) {
                                ctx.ensureActive()
                                val arr = sendDataLocked(
                                    listOf("LRANGE", table, pos.toString(), (pos + chunkSize - 1).toString())
                                ) as? List<*> ?: break
                                if (arr.isEmpty()) break
                                for ((idx, v) in arr.withIndex()) {
                                    if (rows.size >= MAX_SCAN_ELEMENTS) break
                                    rows.add(listOf((pos + idx).toString(), v?.toString()))
                                }
                                if (arr.size < chunkSize) break
                                pos += arr.size
                            }
                            listOf("index", "value") to rows
                        }
                    }
                    "set" -> {
                        val members = linkedSetOf<String>()
                        var cursor = "0"
                        do {
                            ctx.ensureActive()
                            val resp = sendDataLocked(listOf("SSCAN", table, cursor, "COUNT", "500")) as? List<*> ?: break
                            cursor = resp.getOrNull(0)?.toString() ?: "0"
                            val arr = resp.getOrNull(1) as? List<*> ?: emptyList<Any>()
                            for (m in arr) {
                                if (members.size >= MAX_SCAN_ELEMENTS) break
                                m?.toString()?.let { members.add(it) }
                            }
                        } while (cursor != "0" && members.size < MAX_SCAN_ELEMENTS)
                        listOf("member") to members.map { listOf(it) }
                    }
                    "zset" -> {
                        if (q.isEmpty()) {
                            prePaginated = true
                            knownTotal = (sendDataLocked(listOf("ZCARD", table)) as? Number)?.toLong()
                            val arr = sendDataLocked(
                                listOf("ZRANGE", table, offset.toString(), (offset + limit - 1).toString(), "WITHSCORES")
                            ) as? List<*> ?: emptyList<Any>()
                            val rows = mutableListOf<List<String?>>()
                            var i = 0
                            while (i + 1 < arr.size) {
                                rows.add(listOf(arr[i]?.toString(), arr[i + 1]?.toString()))
                                i += 2
                            }
                            listOf("member", "score") to rows
                        } else {
                            // Full scan in chunks until end of zset (#21), bounded by MAX_SCAN_ELEMENTS
                            val rows = mutableListOf<List<String?>>()
                            var pos = 0L
                            val chunkSize = 1000L
                            while (rows.size < MAX_SCAN_ELEMENTS) {
                                ctx.ensureActive()
                                val arr = sendDataLocked(
                                    listOf("ZRANGE", table, pos.toString(), (pos + chunkSize - 1).toString(), "WITHSCORES")
                                ) as? List<*> ?: break
                                if (arr.isEmpty()) break
                                var i = 0
                                while (i + 1 < arr.size && rows.size < MAX_SCAN_ELEMENTS) {
                                    rows.add(listOf(arr[i]?.toString(), arr[i + 1]?.toString()))
                                    i += 2
                                }
                                if (arr.size < chunkSize * 2) break
                                pos += chunkSize
                            }
                            listOf("member", "score") to rows
                        }
                    }
                    else -> listOf("key", "type", "ttl_sec", "value") to emptyList()
                }

                val targetColIndices = if (searchColumns.isNotEmpty()) {
                    searchColumns.mapNotNull { sc ->
                        cols.indexOfFirst { it.equals(sc, ignoreCase = true) }.takeIf { it >= 0 }
                    }.ifEmpty { cols.indices.toList() }
                } else {
                    cols.indices.toList()
                }

                val filtered = if (q.isEmpty()) rawRows else rawRows.filter { r ->
                    targetColIndices.any { idx ->
                        val s = r.getOrNull(idx).orEmpty()
                        when (searchOperator) {
                            SearchOperator.CONTAINS -> s.contains(q, ignoreCase = true)
                            SearchOperator.EQUALS -> s.equals(q, ignoreCase = true)
                            SearchOperator.STARTS_WITH -> s.startsWith(q, ignoreCase = true)
                        }
                    }
                }

                val pageRows = if (prePaginated) filtered else filtered.drop(offset).take(limit)
                val totalCount = knownTotal ?: filtered.size.toLong()

                QueryResult(
                    columns = cols,
                    rows = pageRows,
                    affectedRows = pageRows.size,
                    totalCount = totalCount,
                    executionTimeMs = System.currentTimeMillis() - start,
                    isTabular = true,
                    message = "Redis $type (db$activeDb, TTL: $ttl) • $totalCount элементов"
                )
            }
        }
    }

    override suspend fun executeQuery(
        sql: String,
        operationId: String?,
        maxRows: Int
    ): Result<QueryResult> = withContext(Dispatchers.IO) {
        runCatching {
            val start = System.currentTimeMillis()
            val trimmed = sql.trim()
            if (config.readOnly && DataImporter.isWriteRedisCommand(trimmed)) {
                throw SecurityException("Режим только для чтения (Read-Only): команда изменения Redis запрещена.")
            }
            val tokens = tokenizeCommand(trimmed)
            if (tokens.isEmpty()) {
                return@runCatching QueryResult(emptyList(), emptyList(), emptyList(), isTabular = false, message = "Пустая команда")
            }
            val resp = synchronized(consoleChannel.lock) {
                activeOperationId = operationId
                try {
                    val result = sendCommandOnChannelLocked(consoleChannel, tokens)
                    if (tokens.size >= 2 && tokens[0].equals("SELECT", ignoreCase = true)) {
                        parseDbIndex(tokens[1])?.let { consoleChannel.dbIndex = it }
                    }
                    result
                } finally {
                    if (activeOperationId == operationId) {
                        activeOperationId = null
                    }
                }
            }
            val elapsed = System.currentTimeMillis() - start
            when (resp) {
                is List<*> -> {
                    val effectiveMax = if (maxRows > 0) maxRows else Int.MAX_VALUE
                    val truncated = resp.size > effectiveMax
                    val slice = if (truncated) resp.take(effectiveMax) else resp
                    QueryResult(
                        columns = listOf("index", "value"),
                        rows = slice.mapIndexed { idx, v -> listOf(idx.toString(), v?.toString()) },
                        affectedRows = slice.size,
                        executionTimeMs = elapsed,
                        isTabular = true,
                        message = if (truncated) "Показаны первые ${slice.size} из ${resp.size} (усечено)" else "Элементов: ${slice.size}",
                        truncated = truncated
                    )
                }
                else -> QueryResult(
                    columns = listOf("result"),
                    rows = listOf(listOf(resp?.toString())),
                    affectedRows = 1,
                    executionTimeMs = elapsed,
                    isTabular = true,
                    message = resp?.toString() ?: "OK"
                )
            }
        }
    }

    internal fun tokenizeCommand(cmd: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuote = false
        var quoteChar = '"'
        var hasToken = false
        var i = 0
        while (i < cmd.length) {
            val ch = cmd[i]
            when {
                inQuote -> {
                    if (ch == '\\' && i + 1 < cmd.length) {
                        val next = cmd[++i]
                        when (next) {
                            'n' -> cur.append('\n')
                            'r' -> cur.append('\r')
                            't' -> cur.append('\t')
                            else -> cur.append(next)
                        }
                    } else if (ch == quoteChar) {
                        inQuote = false
                    } else {
                        cur.append(ch)
                    }
                }
                ch == '\\' && i + 1 < cmd.length -> {
                    hasToken = true
                    cur.append(cmd[++i])
                }
                ch == '"' || ch == '\'' -> {
                    inQuote = true
                    hasToken = true
                    quoteChar = ch
                }
                ch.isWhitespace() -> {
                    if (hasToken) {
                        out.add(cur.toString())
                        cur.clear()
                        hasToken = false
                    }
                }
                else -> {
                    hasToken = true
                    cur.append(ch)
                }
            }
            i++
        }
        if (hasToken) out.add(cur.toString())
        return out
    }

    override suspend fun explainQuery(sql: String): Result<QueryResult> =
        Result.success(QueryResult(listOf("info"), rows = listOf(listOf("Redis не использует SQL EXPLAIN — используйте INFO или MEMORY USAGE <key>")), isTabular = true))

    override fun cancelCurrentQuery(operationId: String?) {
        if (operationId == null || operationId == activeOperationId) {
            runCatching { consoleChannel.socket?.close() }
        }
    }

    override suspend fun getColumnStats(schema: String?, table: String, column: String): Result<ColumnStats> =
        Result.success(ColumnStats(column, 1, 1, 0, 1, null, null, null))

    override suspend fun getServerMonitorData(): Result<ServerMonitorData> = withContext(Dispatchers.IO) {
        runCatching {
            synchronized(dataChannel.lock) {
                val info = sendDataLocked(listOf("INFO"))?.toString().orEmpty()
                val version = info.lines().firstOrNull { it.startsWith("redis_version:") }?.substringAfter(":") ?: ""
                val memBytes = info.lines().firstOrNull { it.startsWith("used_memory:") }?.substringAfter(":")?.trim()?.toDoubleOrNull()
                val memMb = memBytes?.div(1024.0 * 1024.0)
                val clientsRaw = runCatching { sendDataLocked(listOf("CLIENT", "LIST"))?.toString().orEmpty() }.getOrDefault("")
                val processes = clientsRaw.lines().filter { it.isNotBlank() }.map { line ->
                    val map = line.split(" ").mapNotNull { kv ->
                        val idx = kv.indexOf('=')
                        if (idx > 0) kv.substring(0, idx) to kv.substring(idx + 1) else null
                    }.toMap()
                    ServerProcessInfo(
                        id = map["id"] ?: "",
                        user = map["user"] ?: "default",
                        host = map["addr"] ?: "",
                        db = "db${map["db"] ?: "0"}",
                        state = map["flags"] ?: "N",
                        timeSec = map["age"] ?: "0",
                        query = map["cmd"] ?: ""
                    )
                }
                val dbSizes = info.lines().filter { it.startsWith("db") && it.contains(":keys=") }.map { line ->
                    val dbName = line.substringBefore(":")
                    val keysCount = line.substringAfter("keys=").substringBefore(",").toLongOrNull()
                    TableSizeInfo(tableName = dbName, sizeMb = 0.0, rowCount = keysCount)
                }
                ServerMonitorData(
                    serverInfo = "Redis $version",
                    totalSizeMb = memMb,
                    processes = processes,
                    largestTables = dbSizes
                )
            }
        }
    }

    override suspend fun killProcess(processId: String): Result<Unit> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return withContext(Dispatchers.IO) {
            runCatching {
                synchronized(dataChannel.lock) {
                    sendDataLocked(listOf("CLIENT", "KILL", "ID", processId))
                }
                Unit
            }
        }
    }

    override suspend fun updateCell(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>,
        column: String,
        newValue: String?
    ): Result<Int> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return updateRow(schema, table, pkValues, mapOf(column to newValue))
    }

    suspend fun inspectKeyMeta(
        schema: String?,
        key: String,
        pkValues: Map<String, String?> = emptyMap(),
        fullRow: Map<String, String?> = emptyMap()
    ): RedisKeyMeta? = withContext(Dispatchers.IO) {
        runCatching {
            withDataDbLock(schema) { activeDb ->
                val realType = sendDataLocked(listOf("TYPE", key))?.toString()?.lowercase() ?: "none"
                if (realType == "none") return@withDataDbLock null
                val pttlMs = (sendDataLocked(listOf("PTTL", key)) as? Number)?.toLong() ?: -1L
                val member = when (realType) {
                    "hash" -> pkValues["field"] ?: fullRow["field"] ?: fullRow["__redis_member"]
                    "set", "zset" -> pkValues["member"] ?: fullRow["member"] ?: fullRow["__redis_member"]
                    else -> null
                }
                val score = if (realType == "zset") {
                    (fullRow["score"] ?: fullRow["__redis_score"])?.toDoubleOrNull()
                        ?: member?.let { (sendDataLocked(listOf("ZSCORE", key, it)) as? String)?.toDoubleOrNull() }
                } else {
                    null
                }
                val listIndex = if (realType == "list") {
                    (pkValues["index"] ?: fullRow["index"])?.toLongOrNull()
                } else {
                    null
                }
                RedisKeyMeta(
                    dbIndex = activeDb,
                    key = key,
                    keyType = realType,
                    member = member,
                    score = score,
                    listIndex = listIndex,
                    pttlMs = pttlMs
                )
            }
        }.getOrNull()
    }

    private fun scoreMatches(currentRaw: String?, expectedRaw: String?): Boolean {
        if (currentRaw == null) return false
        val curDouble = currentRaw.trim().toDoubleOrNull()
        val expDouble = expectedRaw?.trim()?.toDoubleOrNull()
        return if (curDouble != null && expDouble != null) {
            curDouble == expDouble
        } else {
            currentRaw == expectedRaw
        }
    }

    override suspend fun updateRow(
        schema: String?,
        table: String,
        primaryKeys: Map<String, String?>,
        updates: Map<String, String?>
    ): Result<Int> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return updateRow(schema, table, primaryKeys, updates, expectedValues = null, binaryUpdates = emptyMap())
    }

    override suspend fun updateRow(
        schema: String?,
        table: String,
        primaryKeys: Map<String, String?>,
        updates: Map<String, String?>,
        expectedValues: Map<String, String?>?,
        binaryUpdates: Map<String, ByteArray?>
    ): Result<Int> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return withContext(Dispatchers.IO) {
            runCatching {
                if (updates.isEmpty()) return@runCatching 0
                withDataDbLock(schema) {
                    val type = sendDataLocked(listOf("TYPE", table))?.toString()?.lowercase() ?: "none"
                    when (type) {
                        "string" -> {
                            if (expectedValues != null && "value" in expectedValues) {
                                val currentVal = sendDataLocked(listOf("GET", table))?.toString()
                                if (currentVal != expectedValues["value"]) return@withDataDbLock 0
                            }
                            for ((column, newValue) in updates) {
                                when (column) {
                                    "ttl_sec" -> {
                                        val sec = newValue?.toIntOrNull() ?: -1
                                        if (sec < 0) sendDataLocked(listOf("PERSIST", table))
                                        else sendDataLocked(listOf("EXPIRE", table, sec.toString()))
                                    }
                                    "value" -> setStringPreservingTtlLocked(table, newValue ?: "")
                                    else -> error("Для строкового ключа Redis можно редактировать только 'value' или 'ttl_sec'")
                                }
                            }
                            1
                        }
                        "hash" -> {
                            val field = primaryKeys["field"] ?: error("Не найдено поле hash")
                            if (expectedValues != null) {
                                val exists = (sendDataLocked(listOf("HEXISTS", table, field)) as? Number)?.toLong() ?: 0L
                                if (exists == 0L) return@withDataDbLock 0
                                if ("value" in expectedValues) {
                                    val currentVal = sendDataLocked(listOf("HGET", table, field))?.toString()
                                    if (currentVal != expectedValues["value"]) return@withDataDbLock 0
                                }
                            }
                            val newField = updates["field"] ?: field
                            val newValue = if ("value" in updates) {
                                updates["value"] ?: ""
                            } else {
                                sendDataLocked(listOf("HGET", table, field))?.toString() ?: ""
                            }
                            if (newField != field) {
                                // Never overwrite an existing target field during rename (#3)
                                val inserted = (sendDataLocked(listOf("HSETNX", table, newField, newValue)) as? Number)?.toLong() ?: 0L
                                if (inserted == 0L) {
                                    error("Поле «$newField» уже существует в hash «$table»")
                                }
                                sendDataLocked(listOf("HDEL", table, field))
                            } else {
                                sendDataLocked(listOf("HSET", table, field, newValue))
                            }
                            1
                        }
                        "list" -> {
                            val idx = primaryKeys["index"]?.toIntOrNull()
                                ?: error("Не найден индекс элемента списка")
                            if (updates.keys.any { it != "value" }) {
                                error("Для списка Redis можно редактировать только поле 'value'")
                            }
                            if (expectedValues != null && "value" in expectedValues) {
                                val currentVal = sendDataLocked(listOf("LINDEX", table, idx.toString()))?.toString()
                                if (currentVal != expectedValues["value"]) return@withDataDbLock 0
                            }
                            val newValue = updates["value"] ?: ""
                            sendDataLocked(listOf("LSET", table, idx.toString(), newValue))
                            1
                        }
                        "zset" -> {
                            val member = primaryKeys["member"] ?: error("Не найден участник zset")
                            if (updates.keys.any { it != "score" }) {
                                error("Для zset можно редактировать только поле 'score'")
                            }
                            if (expectedValues != null && "score" in expectedValues) {
                                val currentScore = sendDataLocked(listOf("ZSCORE", table, member))?.toString()
                                if (!scoreMatches(currentScore, expectedValues["score"])) return@withDataDbLock 0
                            }
                            val scoreStr = updates["score"]?.trim()
                            val score = scoreStr?.toDoubleOrNull()
                                ?: error("Некорректное числовое значение score: $scoreStr")
                            sendDataLocked(listOf("ZADD", table, score.toString(), member))
                            1
                        }
                        "set" -> {
                            error("Элементы Redis Set нельзя редактировать на месте — удалите старый элемент и добавьте новый")
                        }
                        else -> {
                            error("Ключ «$table» не найден или тип «$type» не поддерживает редактирование")
                        }
                    }
                }
            }
        }
    }

    override suspend fun insertRow(schema: String?, table: String, values: Map<String, String?>): Result<Int> =
        insertRowReturningKeys(schema, table, values, emptyMap()).map { it.affectedRows }

    override suspend fun insertRowReturningKeys(
        schema: String?,
        table: String,
        values: Map<String, String?>
    ): Result<InsertResult> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return insertRowReturningKeys(schema, table, values, emptyMap())
    }

    override suspend fun insertRowReturningKeys(
        schema: String?,
        table: String,
        values: Map<String, String?>,
        binaryValues: Map<String, ByteArray>
    ): Result<InsertResult> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return withContext(Dispatchers.IO) {
            runCatching {
                withDataDbLock(schema) { activeDb ->
                    val actualType = sendDataLocked(listOf("TYPE", table))?.toString()?.lowercase() ?: "none"
                    val explicitType = (values["__redis_type"] ?: values["type"])?.trim()?.lowercase()
                    val effectiveType = if (actualType == "none" && !explicitType.isNullOrBlank()) explicitType else actualType
                    val pttlMs = values["__redis_pttl_ms"]?.toLongOrNull() ?: -1L
                    val targetKey = values["key"]?.takeIf { it.isNotBlank() } ?: table

                    val generated = linkedMapOf<String, String?>()
                    val meta = when (effectiveType) {
                        "hash" -> {
                            val f = values["field"] ?: error("Укажите field")
                            val v = values["value"] ?: ""
                            val added = (sendDataLocked(listOf("HSETNX", targetKey, f, v)) as? Number)?.toLong() ?: 0L
                            if (added == 0L) error("Поле «$f» уже существует в hash «$targetKey»")
                            generated["field"] = f
                            generated["__redis_db"] = activeDb.toString()
                            generated["__redis_key"] = targetKey
                            generated["__redis_type"] = "hash"
                            generated["__redis_member"] = f
                            RedisKeyMeta(dbIndex = activeDb, key = targetKey, keyType = "hash", member = f, pttlMs = pttlMs)
                        }
                        "list" -> {
                            val v = values["value"] ?: error("Укажите value")
                            val newLen = (sendDataLocked(listOf("RPUSH", targetKey, v)) as? Number)?.toLong() ?: 1L
                            val newIdx = (newLen - 1L).coerceAtLeast(0L)
                            generated["index"] = newIdx.toString()
                            generated["__redis_db"] = activeDb.toString()
                            generated["__redis_key"] = targetKey
                            generated["__redis_type"] = "list"
                            RedisKeyMeta(dbIndex = activeDb, key = targetKey, keyType = "list", listIndex = newIdx, pttlMs = pttlMs)
                        }
                        "set" -> {
                            val m = values["member"] ?: values["value"] ?: error("Укажите member")
                            val added = (sendDataLocked(listOf("SADD", targetKey, m)) as? Number)?.toLong() ?: 0L
                            if (added == 0L) error("Элемент «$m» уже существует в set «$targetKey»")
                            generated["member"] = m
                            generated["__redis_db"] = activeDb.toString()
                            generated["__redis_key"] = targetKey
                            generated["__redis_type"] = "set"
                            generated["__redis_member"] = m
                            RedisKeyMeta(dbIndex = activeDb, key = targetKey, keyType = "set", member = m, pttlMs = pttlMs)
                        }
                        "zset" -> {
                            val m = values["member"] ?: error("Укажите member")
                            val scoreStr = values["score"]?.trim() ?: "0"
                            val score = scoreStr.toDoubleOrNull()
                                ?: error("Некорректное числовое значение score: $scoreStr")
                            val added = (sendDataLocked(listOf("ZADD", targetKey, "NX", score.toString(), m)) as? Number)?.toLong() ?: 0L
                            if (added == 0L) error("Участник «$m» уже существует в zset «$targetKey»")
                            generated["member"] = m
                            generated["__redis_db"] = activeDb.toString()
                            generated["__redis_key"] = targetKey
                            generated["__redis_type"] = "zset"
                            generated["__redis_member"] = m
                            generated["__redis_score"] = score.toString()
                            RedisKeyMeta(dbIndex = activeDb, key = targetKey, keyType = "zset", member = m, score = score, pttlMs = pttlMs)
                        }
                        "string", "none" -> {
                            val v = values["value"] ?: ""
                            val res = sendDataLocked(listOf("SET", targetKey, v, "NX"))
                            if (res == null) error("Ключ «$targetKey» уже существует")
                            generated["key"] = targetKey
                            generated["__redis_db"] = activeDb.toString()
                            generated["__redis_key"] = targetKey
                            generated["__redis_type"] = "string"
                            RedisKeyMeta(dbIndex = activeDb, key = targetKey, keyType = "string", pttlMs = pttlMs)
                        }
                        else -> error("Вставка не поддерживается для Redis типа «$effectiveType»")
                    }

                    if (pttlMs > 0L) {
                        runCatching { sendDataLocked(listOf("PEXPIRE", targetKey, pttlMs.toString())) }
                    }

                    InsertResult(affectedRows = 1, generatedKeys = generated, redisKeyMeta = meta)
                }
            }
        }
    }

    override suspend fun deleteRow(schema: String?, table: String, pkValues: Map<String, String?>): Result<Int> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return deleteRow(schema, table, pkValues, expectedValues = null)
    }

    override suspend fun deleteRow(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>,
        expectedValues: Map<String, String?>?
    ): Result<Int> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return withContext(Dispatchers.IO) {
            runCatching {
                withDataDbLock(schema) {
                    val type = sendDataLocked(listOf("TYPE", table))?.toString()?.lowercase() ?: "none"
                    when (type) {
                        "hash" -> {
                            val field = pkValues["field"]
                            if (field != null) {
                                if (expectedValues != null && "value" in expectedValues) {
                                    val currentVal = sendDataLocked(listOf("HGET", table, field))?.toString()
                                    if (currentVal != expectedValues["value"]) return@withDataDbLock 0
                                }
                                ((sendDataLocked(listOf("HDEL", table, field)) as? Number)?.toInt() ?: 0)
                            } else if (pkValues["key"] == table) {
                                ((sendDataLocked(listOf("DEL", table)) as? Number)?.toInt() ?: 0)
                            } else {
                                error("Укажите поле 'field' для удаления из hash")
                            }
                        }
                        "list" -> {
                            if (pkValues["index"] != null) {
                                throw UnsupportedOperationException(
                                    "Удаление элемента List по индексу не поддерживается"
                                )
                            } else if (pkValues["key"] == table) {
                                ((sendDataLocked(listOf("DEL", table)) as? Number)?.toInt() ?: 0)
                            } else {
                                throw UnsupportedOperationException(
                                    "Удаление элемента List по индексу не поддерживается"
                                )
                            }
                        }
                        "set" -> {
                            val member = pkValues["member"]
                            if (member != null) {
                                if (expectedValues != null) {
                                    val isMember = (sendDataLocked(listOf("SISMEMBER", table, member)) as? Number)?.toLong() ?: 0L
                                    if (isMember == 0L) return@withDataDbLock 0
                                }
                                ((sendDataLocked(listOf("SREM", table, member)) as? Number)?.toInt() ?: 0)
                            } else if (pkValues["key"] == table) {
                                ((sendDataLocked(listOf("DEL", table)) as? Number)?.toInt() ?: 0)
                            } else {
                                error("Укажите 'member' для удаления из set")
                            }
                        }
                        "zset" -> {
                            val member = pkValues["member"]
                            if (member != null) {
                                if (expectedValues != null && "score" in expectedValues) {
                                    val currentScore = sendDataLocked(listOf("ZSCORE", table, member))?.toString()
                                    if (!scoreMatches(currentScore, expectedValues["score"])) return@withDataDbLock 0
                                }
                                ((sendDataLocked(listOf("ZREM", table, member)) as? Number)?.toInt() ?: 0)
                            } else if (pkValues["key"] == table) {
                                ((sendDataLocked(listOf("DEL", table)) as? Number)?.toInt() ?: 0)
                            } else {
                                error("Укажите 'member' для удаления из zset")
                            }
                        }
                        "string" -> {
                            if (expectedValues != null && "value" in expectedValues) {
                                val currentVal = sendDataLocked(listOf("GET", table))?.toString()
                                if (currentVal != expectedValues["value"]) return@withDataDbLock 0
                            }
                            ((sendDataLocked(listOf("DEL", table)) as? Number)?.toInt() ?: 0)
                        }
                        "none" -> 0
                        else -> error("Удаление не поддерживается для Redis типа «$type»")
                    }
                }
            }
        }
    }
}
