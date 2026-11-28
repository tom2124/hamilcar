package hamilcar.api

import hamilcar.model.ServerConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ServerUpdateTest {
    private val current = ServerConfig(
        name = "my-server", port = 4841,
        security = """{"policies":["None"]}""",
        namespaces = """{"folders":{},"vars":{},"methods":{}}""",
        alarms = """{"app/temp":{"highLimit":50}}"""
    )

    private fun body(json: String): Map<String, JsonElement> =
        Json.parseToJsonElement(json).jsonObject

    @Test
    fun `omitted fields keep current values`() {
        val m = ServerUpdate.merge(current, body("""{"port":5000}"""))
        assertEquals("my-server", m.name)
        assertEquals(5000, m.port)
        assertEquals(current.security, m.security)
        assertEquals(current.alarms, m.alarms)
    }

    @Test
    fun `empty body is a no-op`() {
        val m = ServerUpdate.merge(current, body("{}"))
        assertEquals(current.name, m.name)
        assertEquals(current.port, m.port)
    }

    @Test
    fun `name is applied and trimmed`() {
        val m = ServerUpdate.merge(current, body("""{"name":"  lab-a  "}"""))
        assertEquals("lab-a", m.name)
    }

    @Test
    fun `blank name is rejected`() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            ServerUpdate.merge(current, body("""{"name":"   "}"""))
        }
        assertTrue(e.message!!.contains("name"))
    }

    @Test
    fun `name with slash is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            ServerUpdate.merge(current, body("""{"name":"a/b"}"""))
        }
    }

    @Test
    fun `invalid port is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            ServerUpdate.merge(current, body("""{"port":"not-a-port"}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerUpdate.merge(current, body("""{"port":70000}"""))
        }
    }

    @Test
    fun `json fields accept string-encoded objects`() {
        val m = ServerUpdate.merge(current, body("""{"security":"{\"policies\":[\"Basic256Sha256\"]}"}"""))
        assertEquals(Json.parseToJsonElement("""{"policies":["Basic256Sha256"]}"""), Json.parseToJsonElement(m.security))
    }

    @Test
    fun `json fields accept embedded objects`() {
        val m = ServerUpdate.merge(current, body("""{"namespaces":{"folders":{"a":"A"},"vars":{},"methods":{}}}"""))
        assertEquals(Json.parseToJsonElement("""{"folders":{"a":"A"},"vars":{},"methods":{}}"""), Json.parseToJsonElement(m.namespaces))
    }

    @Test
    fun `malformed json field is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            ServerUpdate.merge(current, body("""{"alarms":"{not json"}"""))
        }
    }

    @Test
    fun `non-object json field is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            ServerUpdate.merge(current, body("""{"namespaces":[1,2,3]}"""))
        }
    }

    @Test
    fun `valid simulated variables are accepted`() {
        val m = ServerUpdate.merge(current, body(
            """{"namespaces":{"vars":{"app/temp":{"type":"double","function":"sin(0, 100, 10)"}}}}"""
        ))
        assertTrue(m.namespaces.contains("sin(0, 100, 10)"))
    }

    @Test
    fun `invalid or mistyped simulated variables are rejected`() {
        val badPeriod = assertThrows(IllegalArgumentException::class.java) {
            ServerUpdate.merge(current, body(
                """{"namespaces":{"vars":{"app/temp":{"type":"double","function":"sin(0, 100, 0)"}}}}"""
            ))
        }
        assertTrue(badPeriod.message!!.contains("app/temp"))

        assertThrows(IllegalArgumentException::class.java) {
            ServerUpdate.merge(current, body(
                """{"namespaces":{"vars":{"app/label":{"type":"string","function":"sin(0, 100, 10)"}}}}"""
            ))
        }
    }
}
