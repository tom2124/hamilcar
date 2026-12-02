package hamilcar.integration

import hamilcar.client.ClientManager
import hamilcar.server.ServerManager
import hamilcar.state.ClientRepository
import hamilcar.state.Db
import hamilcar.state.ServerRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * The managed client mirrors the embedded server: it is created automatically, carries
 * the server's name, follows name/port/security changes and cannot be edited or deleted.
 *
 * Ports 4861/4862 stay outside the 4841-4860 range owned by the other integration classes.
 */
class SelfClientTest {
    @TempDir lateinit var tmp: Path

    private val model = """{"folders":{"app":"A"},"vars":{"app/temp":{"type":"double","initial":5.0}},"methods":{}}"""

    private fun config(name: String, port: Int, security: String) {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        System.setProperty("HAMILCAR_SERVER_PORT", port.toString())
        ServerRepository.updateConfig(name, port, security, model, "{}")
    }

    @AfterEach
    fun tearDown() {
        ServerManager.stop()
    }

    @Test
    fun managedClientFollowsServerAndIsProtected() {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        Db.connect(); Db.initSchema(); Db.seedServer()
        config("default", 4861, """{"policies":["None"]}""")

        assertTrue(ServerManager.start().ok)

        val managed = ClientRepository.getManaged()
        assertNotNull(managed)
        assertEquals("default", managed!!.name)
        assertTrue(managed.managed)
        assertEquals("opc.tcp://127.0.0.1:4861/default", managed.endpoint)
        assertEquals("running", managed.status)
        assertEquals("None", Json.parseToJsonElement(managed.config).jsonObject["securityPolicy"]!!.jsonPrimitive.content)
        assertEquals("5.0", ClientManager.read("default", "ns=2;s=app/temp"))

        // Not editable, not deletable, name not reusable by a user client.
        assertThrows(IllegalArgumentException::class.java) {
            ClientManager.update("default", "opc.tcp://127.0.0.1:4861/default", """{"securityPolicy":"None"}""")
        }
        val deleted = ClientManager.delete("default")
        assertFalse(deleted.ok)
        assertNotNull(ClientRepository.get("default"))
        assertThrows(IllegalArgumentException::class.java) {
            ClientManager.create("default", "opc.tcp://127.0.0.1:9/x", "{}")
        }

        // Rename + port change + security tightened to a single secured policy.
        config("lab", 4862, """{"policies":["Basic256Sha256"]}""")
        assertTrue(ServerManager.restart().ok)

        val renamed = ClientRepository.getManaged()
        assertNotNull(renamed)
        assertEquals("lab", renamed!!.name)
        assertEquals("opc.tcp://127.0.0.1:4862/lab", renamed.endpoint)
        assertEquals("Basic256Sha256", Json.parseToJsonElement(renamed.config).jsonObject["securityPolicy"]!!.jsonPrimitive.content)
        assertEquals("running", renamed.status)
        assertNull(ClientRepository.get("default"))
        // The secured session is usable: the embedded server trusts Hamilcar's client cert.
        assertEquals("5.0", ClientManager.read("lab", "ns=2;s=app/temp"))

        ServerManager.stop()
        assertEquals("stopped", ClientRepository.getManaged()!!.status)
        assertFalse(ClientManager.isConnected("lab"))
    }

    @Test
    fun managedClientTracksStoppedServerConfigChanges() {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        Db.connect(); Db.initSchema(); Db.seedServer()
        config("default", 4863, """{"policies":["None"]}""")
        assertTrue(ServerManager.start().ok)
        ServerManager.stop()

        // While stopped, saving a new name/port moves the row immediately.
        config("staging", 4864, """{"policies":["None"]}""")
        hamilcar.client.SelfClient.syncRow()

        val managed = ClientRepository.getManaged()
        assertEquals("staging", managed!!.name)
        assertEquals("opc.tcp://127.0.0.1:4864/staging", managed.endpoint)
        assertEquals("stopped", managed.status)

        // A user client cannot squat on the name the server will take.
        assertThrows(IllegalArgumentException::class.java) {
            ClientManager.create("staging", "opc.tcp://127.0.0.1:9/x", "{}")
        }
    }
}
