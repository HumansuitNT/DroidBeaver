package com.droidbeaver.app.engine

import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.model.ColumnInfo
import com.droidbeaver.app.model.ColumnStats
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.IndexInfo
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.SearchOperator
import com.droidbeaver.app.model.ServerMonitorData
import com.droidbeaver.app.model.ServerProcessInfo
import com.droidbeaver.app.model.SslMode
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.model.TableSizeInfo
import com.droidbeaver.app.model.TableType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocketFactory

/**
 * Pure-Kotlin RESP2 Redis client (zero external dependencies, 100% Android compatible).
 * Supports AUTH, SELECT db0..db15, SCAN, GET/SET/DEL, HGETALL/HSET/HDEL, LRANGE/LSET/RPUSH,
 * SMEMBERS/SADD/SREM, ZRANGE/ZADD/ZREM, TTL/PTTL/KEEPTTL, INFO, and raw commands.
 */
class RedisDatabaseSession(
    override val config: ConnectionConfig,
    private val knownHostStore: KnownHostStore? = null
) : DatabaseSession {

    private val socketLock = Any()
    @Volatile
    private var socket: Socket? = null
    private var input: BufferedInputStream? = null
    private var output: OutputStream? = null
    private val sshTunnel = SshTunnelManager(knownHostStore)
    @Volatile
    private var currentDbIndex: Int = parseDbIndex(config.database) ?: 0
    @Volatile
    private var activeOperationId: String? = null
    private var connectTimeoutMs = 10_000
    private var queryTimeoutMs = 45_000

    private fun parseDbIndex(raw: String?): Int? {
        val cleaned = raw?.trim()?.lowercase()?.removePrefix("db") ?: return null
        if (cleaned.isEmpty()) return null
        return cleaned.toIntOrNull()?.coerceIn(0, 15)
    }

    override fun applyRuntimeSettings(connectTimeoutSec: Int, queryTimeoutSec: Int, maxRows: Int) {
        connectTimeoutMs = connectTimeoutSec.coerceIn(3, 60) * 1000
        queryTimeoutMs = queryTimeoutSec.coerceIn(5, 300) * 1000
        runCatching { socket?.soTimeout = queryTimeoutMs }
    }

    private fun openSocket(tunnel: SshTunnelManager = sshTunnel): Triple<Socket, BufferedInputStream, OutputStream> {
        val host: String
        val port: Int
        if (config.useSsh) {
            host = "127.0.0.1"
            port = tunnel.openTunnel(config, connectTimeoutMs / 1000)
        } else {
            host = config.host.trim()
            port = config.port
        }

        val useTls = config.effectiveSslMode() != SslMode.DISABLE
        val sock = if (useTls) {
            SSLSocketFactory.getDefault().createSocket().apply {
                connect(InetSocketAddress(host, port), connectTimeoutMs)
            }
        } else {
            Socket().apply { connect(InetSocketAddress(host, port), connectTimeoutMs) }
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
            if (currentDbIndex > 0) {
                sendCommandOn(inp, out, listOf("SELECT", currentDbIndex.toString()))
            }
            return Triple(sock, inp, out)
        } catch (e: Exception) {
            runCatching { sock.close() }
            throw e
        }
    }

    private fun ensureConnectedLocked() {
        if (socket != null && socket?.isClosed == false && socket?.isConnected == true) return
        val (s, i, o) = openSocket()
        socket = s
        input = i
        output = o
    }

    private fun closeSocketLocked() {
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
        sshTunnel.closeTunnel()
    }

    private fun sendCommandLocked(args: List<String>): Any? {
        ensureConnectedLocked()
        return try {
            sendCommandOn(input!!, output!!, args)
        } catch (e: IOException) {
            closeSocketLocked()
            throw e
        }
    }

    private fun <T> withDbLock(schema: String?, block: () -> T): T = synchronized(socketLock) {
        ensureConnectedLocked()
        val targetDb = parseDbIndex(schema) ?: currentDbIndex
        if (targetDb != currentDbIndex) {
            sendCommandLocked(listOf("SELECT", targetDb.toString()))
            currentDbIndex = targetDb
        }
        block()
    }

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
        return readResp(inp)
    }

    private fun readLine(inp: BufferedInputStream): String {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = inp.read()
            if (b == -1) break
            if (prev == '\r'.code && b == '\n'.code) {
                val arr = baos.toByteArray()
                return String(arr, 0, (arr.size - 1).coerceAtLeast(0), Charsets.UTF_8)
            }
            baos.write(b)
            prev = b
        }
        return baos.toString("UTF-8")
    }

    private fun readResp(inp: BufferedInputStream): Any? {
        val prefix = inp.read()
        if (prefix == -1) throw IOException("Соединение с Redis закрыто")
        return when (prefix.toChar()) {
            '+' -> readLine(inp)
            '-' -> throw IllegalStateException("Redis error: ${readLine(inp)}")
            ':' -> readLine(inp).toLongOrNull() ?: 0L
            '$' -> {
                val len = readLine(inp).toIntOrNull() ?: -1
                if (len < 0) return null
                val buf = ByteArray(len)
                var readTotal = 0
                while (readTotal < len) {
                    val r = inp.read(buf, readTotal, len - readTotal)
                    if (r == -1) break
                    readTotal += r
                }
                inp.read(); inp.read() // \r\n
                String(buf, 0, readTotal, Charsets.UTF_8)
            }
            '*' -> {
                val count = readLine(inp).toIntOrNull() ?: -1
                if (count < 0) return null
                (0 until count).map { readResp(inp) }
            }
            else -> readLine(inp)
        }
    }

    private fun setStringPreservingTtlLocked(key: String, value: String) {
        try {
            sendCommandLocked(listOf("SET", key, value, "KEEPTTL"))
        } catch (e: IllegalStateException) {
            // Fallback for Redis < 6.0 where KEEPTTL is not supported
            val msg = e.message.orEmpty()
            if (msg.contains("syntax error", ignoreCase = true) || msg.contains("ERR", ignoreCase = true)) {
                val pttl = (sendCommandLocked(listOf("PTTL", key)) as? Number)?.toLong() ?: -1L
                if (pttl > 0L) {
                    sendCommandLocked(listOf("SET", key, value, "PX", pttl.toString()))
                } else {
                    sendCommandLocked(listOf("SET", key, value))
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
                val (s, i, o) = openSocket(tempTunnel)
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
            synchronized(socketLock) {
                currentDbIndex = parseDbIndex(config.database) ?: 0
                ensureConnectedLocked()
                sendCommandLocked(listOf("SELECT", currentDbIndex.toString()))
                sendCommandLocked(listOf("PING"))
            }
            Unit
        }
    }

    override fun disconnect() {
        runCatching { socket?.close() }
        synchronized(socketLock) {
            closeSocketLocked()
        }
    }

    override fun isConnected(): Boolean = socket != null && socket?.isClosed == false

    override suspend fun getSchemas(): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val configured = parseDbIndex(config.database) ?: 0
            val all = (0..15).map { "db$it" }
            if (configured in 1..15) {
                listOf("db$configured") + all.filterNot { it == "db$configured" }
            } else {
                all
            }
        }
    }

    override suspend fun getTables(schema: String?): Result<List<TableInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            withDbLock(schema) {
                val keys = mutableListOf<String>()
                var cursor = "0"
                var safety = 0
                do {
                    val resp = sendCommandLocked(listOf("SCAN", cursor, "COUNT", "200")) as? List<*> ?: break
                    cursor = resp.getOrNull(0)?.toString() ?: "0"
                    val batch = resp.getOrNull(1) as? List<*> ?: emptyList<Any>()
                    batch.forEach { k -> k?.toString()?.let { keys.add(it) } }
                    safety++
                } while (cursor != "0" && keys.size < 500 && safety < 20)

                val activeSchema = "db$currentDbIndex"
                keys.sorted().map { key ->
                    TableInfo(schema = activeSchema, name = key, type = TableType.TABLE)
                }
            }
        }
    }

    override suspend fun getTableColumns(schema: String?, table: String): Result<List<ColumnInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                withDbLock(schema) {
                    val type = sendCommandLocked(listOf("TYPE", table))?.toString() ?: "string"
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
                withDbLock(schema) {
                    val type = sendCommandLocked(listOf("TYPE", table))?.toString() ?: "unknown"
                    val ttl = sendCommandLocked(listOf("TTL", table))?.toString() ?: "-1"
                    "-- Redis Key (db$currentDbIndex)\n-- Key: $table\n-- Type: $type\n-- TTL: ${if (ttl == "-1") "No expiry" else "$ttl sec"}"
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
            withDbLock(schema) {
                val start = System.currentTimeMillis()
                val type = sendCommandLocked(listOf("TYPE", table))?.toString() ?: "none"
                val ttl = sendCommandLocked(listOf("TTL", table))?.toString() ?: "-1"
                val q = searchQuery?.trim().orEmpty()
                var prePaginated = false
                var knownTotal: Long? = null

                val (cols, rawRows) = when (type.lowercase()) {
                    "string" -> {
                        val v = sendCommandLocked(listOf("GET", table))?.toString()
                        listOf("key", "type", "ttl_sec", "value") to listOf(listOf(table, "string", ttl, v))
                    }
                    "hash" -> {
                        val arr = sendCommandLocked(listOf("HGETALL", table)) as? List<*> ?: emptyList<Any>()
                        val rows = mutableListOf<List<String?>>()
                        var i = 0
                        while (i + 1 < arr.size) {
                            rows.add(listOf(arr[i]?.toString(), arr[i + 1]?.toString()))
                            i += 2
                        }
                        listOf("field", "value") to rows
                    }
                    "list" -> {
                        if (q.isEmpty()) {
                            prePaginated = true
                            knownTotal = (sendCommandLocked(listOf("LLEN", table)) as? Number)?.toLong()
                            val arr = sendCommandLocked(
                                listOf("LRANGE", table, offset.toString(), (offset + limit - 1).toString())
                            ) as? List<*> ?: emptyList<Any>()
                            listOf("index", "value") to arr.mapIndexed { idx, v ->
                                listOf((offset + idx).toString(), v?.toString())
                            }
                        } else {
                            val arr = sendCommandLocked(listOf("LRANGE", table, "0", "4999")) as? List<*> ?: emptyList<Any>()
                            listOf("index", "value") to arr.mapIndexed { idx, v ->
                                listOf(idx.toString(), v?.toString())
                            }
                        }
                    }
                    "set" -> {
                        val arr = sendCommandLocked(listOf("SMEMBERS", table)) as? List<*> ?: emptyList<Any>()
                        listOf("member") to arr.map { listOf(it?.toString()) }
                    }
                    "zset" -> {
                        if (q.isEmpty()) {
                            prePaginated = true
                            knownTotal = (sendCommandLocked(listOf("ZCARD", table)) as? Number)?.toLong()
                            val arr = sendCommandLocked(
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
                            val arr = sendCommandLocked(listOf("ZRANGE", table, "0", "4999", "WITHSCORES")) as? List<*> ?: emptyList<Any>()
                            val rows = mutableListOf<List<String?>>()
                            var i = 0
                            while (i + 1 < arr.size) {
                                rows.add(listOf(arr[i]?.toString(), arr[i + 1]?.toString()))
                                i += 2
                            }
                            listOf("member", "score") to rows
                        }
                    }
                    else -> listOf("key", "type", "ttl_sec", "value") to emptyList()
                }

                val filtered = if (q.isEmpty()) rawRows else rawRows.filter { r ->
                    r.any { cell ->
                        val s = cell.orEmpty()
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
                    message = "Redis $type (db$currentDbIndex, TTL: $ttl) • $totalCount элементов"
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
            val resp = synchronized(socketLock) {
                activeOperationId = operationId
                try {
                    val result = sendCommandLocked(tokens)
                    if (tokens.size >= 2 && tokens[0].equals("SELECT", ignoreCase = true)) {
                        parseDbIndex(tokens[1])?.let { currentDbIndex = it }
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
            runCatching { socket?.close() }
        }
    }

    override suspend fun getColumnStats(schema: String?, table: String, column: String): Result<ColumnStats> =
        Result.success(ColumnStats(column, 1, 1, 0, 1, null, null, null))

    override suspend fun getServerMonitorData(): Result<ServerMonitorData> = withContext(Dispatchers.IO) {
        runCatching {
            synchronized(socketLock) {
                val info = sendCommandLocked(listOf("INFO"))?.toString().orEmpty()
                val version = info.lines().firstOrNull { it.startsWith("redis_version:") }?.substringAfter(":") ?: ""
                val memBytes = info.lines().firstOrNull { it.startsWith("used_memory:") }?.substringAfter(":")?.trim()?.toDoubleOrNull()
                val memMb = memBytes?.div(1024.0 * 1024.0)
                val clientsRaw = runCatching { sendCommandLocked(listOf("CLIENT", "LIST"))?.toString().orEmpty() }.getOrDefault("")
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

    override suspend fun killProcess(processId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            synchronized(socketLock) {
                sendCommandLocked(listOf("CLIENT", "KILL", "ID", processId))
            }
            Unit
        }
    }

    override suspend fun updateCell(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>,
        column: String,
        newValue: String?
    ): Result<Int> = updateRow(schema, table, pkValues, mapOf(column to newValue))

    override suspend fun updateRow(
        schema: String?,
        table: String,
        primaryKeys: Map<String, String?>,
        updates: Map<String, String?>
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            if (updates.isEmpty()) return@runCatching 0
            withDbLock(schema) {
                val type = sendCommandLocked(listOf("TYPE", table))?.toString()?.lowercase() ?: "none"
                when (type) {
                    "string" -> {
                        for ((column, newValue) in updates) {
                            when (column) {
                                "ttl_sec" -> {
                                    val sec = newValue?.toIntOrNull() ?: -1
                                    if (sec < 0) sendCommandLocked(listOf("PERSIST", table))
                                    else sendCommandLocked(listOf("EXPIRE", table, sec.toString()))
                                }
                                "value" -> setStringPreservingTtlLocked(table, newValue ?: "")
                                else -> error("Для строкового ключа Redis можно редактировать только 'value' или 'ttl_sec'")
                            }
                        }
                        1
                    }
                    "hash" -> {
                        val field = primaryKeys["field"] ?: error("Не найдено поле hash")
                        val newField = updates["field"] ?: field
                        val newValue = if ("value" in updates) {
                            updates["value"] ?: ""
                        } else {
                            sendCommandLocked(listOf("HGET", table, field))?.toString() ?: ""
                        }
                        sendCommandLocked(listOf("HSET", table, newField, newValue))
                        if (newField != field) {
                            sendCommandLocked(listOf("HDEL", table, field))
                        }
                        1
                    }
                    "list" -> {
                        val idx = primaryKeys["index"]?.toIntOrNull()
                            ?: error("Не найден индекс элемента списка")
                        if (updates.keys.any { it != "value" }) {
                            error("Для списка Redis можно редактировать только поле 'value'")
                        }
                        val newValue = updates["value"] ?: ""
                        sendCommandLocked(listOf("LSET", table, idx.toString(), newValue))
                        1
                    }
                    "zset" -> {
                        val member = primaryKeys["member"] ?: error("Не найден участник zset")
                        if (updates.keys.any { it != "score" }) {
                            error("Для zset можно редактировать только поле 'score'")
                        }
                        val scoreStr = updates["score"]?.trim()
                        val score = scoreStr?.toDoubleOrNull()
                            ?: error("Некорректное числовое значение score: $scoreStr")
                        sendCommandLocked(listOf("ZADD", table, score.toString(), member))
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

    override suspend fun insertRow(schema: String?, table: String, values: Map<String, String?>): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                withDbLock(schema) {
                    val type = sendCommandLocked(listOf("TYPE", table))?.toString()?.lowercase() ?: "none"
                    when (type) {
                        "hash" -> {
                            val f = values["field"] ?: error("Укажите field")
                            sendCommandLocked(listOf("HSET", table, f, values["value"] ?: ""))
                        }
                        "list" -> {
                            val v = values["value"] ?: error("Укажите value")
                            sendCommandLocked(listOf("RPUSH", table, v))
                        }
                        "set" -> {
                            val m = values["member"] ?: values["value"] ?: error("Укажите member")
                            sendCommandLocked(listOf("SADD", table, m))
                        }
                        "zset" -> {
                            val m = values["member"] ?: error("Укажите member")
                            val scoreStr = values["score"]?.trim() ?: "0"
                            val score = scoreStr.toDoubleOrNull()
                                ?: error("Некорректное числовое значение score: $scoreStr")
                            sendCommandLocked(listOf("ZADD", table, score.toString(), m))
                        }
                        "string", "none" -> {
                            val k = values["key"]?.takeIf { it.isNotBlank() } ?: table
                            sendCommandLocked(listOf("SET", k, values["value"] ?: ""))
                        }
                        else -> error("Вставка не поддерживается для Redis типа «$type»")
                    }
                    1
                }
            }
        }

    override suspend fun deleteRow(schema: String?, table: String, pkValues: Map<String, String?>): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                withDbLock(schema) {
                    val type = sendCommandLocked(listOf("TYPE", table))?.toString()?.lowercase() ?: "none"
                    when (type) {
                        "hash" -> {
                            val field = pkValues["field"]
                            if (field != null) {
                                ((sendCommandLocked(listOf("HDEL", table, field)) as? Number)?.toInt() ?: 0)
                            } else if (pkValues["key"] == table) {
                                ((sendCommandLocked(listOf("DEL", table)) as? Number)?.toInt() ?: 0)
                            } else {
                                error("Укажите поле 'field' для удаления из hash")
                            }
                        }
                        "list" -> {
                            if (pkValues["index"] != null) {
                                throw UnsupportedOperationException(
                                    "Удаление отдельного элемента списка по индексу небезопасно в Redis — используйте команду LREM или явное удаление всего ключа"
                                )
                            } else if (pkValues["key"] == table) {
                                ((sendCommandLocked(listOf("DEL", table)) as? Number)?.toInt() ?: 0)
                            } else {
                                throw UnsupportedOperationException(
                                    "Нельзя удалить элемент списка без явного удаления ключа"
                                )
                            }
                        }
                        "set" -> {
                            val member = pkValues["member"]
                            if (member != null) {
                                ((sendCommandLocked(listOf("SREM", table, member)) as? Number)?.toInt() ?: 0)
                            } else if (pkValues["key"] == table) {
                                ((sendCommandLocked(listOf("DEL", table)) as? Number)?.toInt() ?: 0)
                            } else {
                                error("Укажите 'member' для удаления из set")
                            }
                        }
                        "zset" -> {
                            val member = pkValues["member"]
                            if (member != null) {
                                ((sendCommandLocked(listOf("ZREM", table, member)) as? Number)?.toInt() ?: 0)
                            } else if (pkValues["key"] == table) {
                                ((sendCommandLocked(listOf("DEL", table)) as? Number)?.toInt() ?: 0)
                            } else {
                                error("Укажите 'member' для удаления из zset")
                            }
                        }
                        "string" -> {
                            ((sendCommandLocked(listOf("DEL", table)) as? Number)?.toInt() ?: 0)
                        }
                        "none" -> 0
                        else -> error("Удаление не поддерживается для Redis типа «$type»")
                    }
                }
            }
        }
}
