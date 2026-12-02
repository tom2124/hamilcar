package hamilcar.state

import hamilcar.Config
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant

object Db {
    @Volatile private var conn: Connection? = null

    /**
     * One shared connection serves Ktor request threads, the UA server's simulation
     * thread and client status pollers. JDBC connections are not thread-safe, so every
     * statement runs under this lock.
     */
    private val lock = Any()

    fun connect() {
        synchronized(lock) {
            try { conn?.close() } catch (_: Exception) {}
            val f = File(Config.dbPath())
            f.parentFile?.mkdirs()
            Class.forName("org.sqlite.JDBC")
            val c = DriverManager.getConnection("jdbc:sqlite:${Config.dbPath()}")
            c.createStatement().use {
                it.execute("PRAGMA journal_mode=WAL;")
                it.execute("PRAGMA busy_timeout=5000;")
            }
            conn = c
        }
    }

    fun connection(): Connection = synchronized(lock) { conn ?: run { connect(); conn!! } }

    fun exec(sql: String, vararg params: Any?) {
        synchronized(lock) {
            connection().prepareStatement(sql).use { ps ->
                params.forEachIndexed { i, v -> ps.setObject(i + 1, v) }
                ps.execute()
            }
        }
    }

    fun query(sql: String, vararg params: Any?): List<Map<String, Any?>> {
        synchronized(lock) {
            connection().prepareStatement(sql).use { ps ->
                params.forEachIndexed { i, v -> ps.setObject(i + 1, v) }
                ps.executeQuery().use { rs ->
                    val md = rs.metaData
                    val cols = (1..md.columnCount).map { md.getColumnLabel(it) }
                    val rows = mutableListOf<Map<String, Any?>>()
                    while (rs.next()) {
                        rows += cols.associateWith { rs.getObject(it) }
                    }
                    return rows
                }
            }
        }
    }

    fun initSchema() {
        val schema = Db::class.java.getResourceAsStream("/schemas.sql")?.bufferedReader()?.readText()
            ?: error("schemas.sql not found")
        schema.split(";").map { it.trim() }.filter { it.isNotEmpty() }.forEach { exec(it) }
        // CREATE TABLE IF NOT EXISTS leaves older DBs untouched: add the self-client flag.
        val clientColumns = query("PRAGMA table_info(clients)").map { it["name"] as? String }
        if ("managed" !in clientColumns) {
            exec("ALTER TABLE clients ADD COLUMN managed INTEGER NOT NULL DEFAULT 0")
        }
    }

    fun clearLogs() {
        exec("DELETE FROM logs")
    }

    fun seedServer() {
        val rows = query("SELECT id FROM server WHERE id = 1")
        if (rows.isEmpty()) {
            exec(
                "INSERT INTO server (id, name, port, security, namespaces, status, alarms, created_at, updated_at) VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?)",
                "default", Config.serverPort, "{}", Config.defaultNamespaces, "created", "{}",
                Instant.now().toString(), Instant.now().toString()
            )
        }
    }
}