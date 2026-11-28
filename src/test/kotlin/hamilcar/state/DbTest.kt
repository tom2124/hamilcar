package hamilcar.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class DbTest {
    @TempDir lateinit var tmp: Path

    @Test
    fun schemaCreatesTables() {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        Db.connect()
        Db.initSchema()
        val tables = Db.query("SELECT name FROM sqlite_master WHERE type = 'table'")
            .map { it["name"] as String }
        assertTrue(tables.containsAll(listOf("server", "clients", "logs", "node_history", "server_presets")))
    }

    @Test
    fun seedCreatesSingletonServerRow() {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        Db.connect()
        Db.initSchema()
        Db.seedServer()
        Db.seedServer()
        assertEquals(1, Db.query("SELECT id FROM server").size)
        assertEquals("default", ServerRepository.get().name)
    }
}
