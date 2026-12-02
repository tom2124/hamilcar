package hamilcar.integration

import hamilcar.client.ClientManager
import hamilcar.client.MiloClient
import hamilcar.model.ClientConfig
import hamilcar.server.HamilcarServer
import hamilcar.state.ClientRepository
import hamilcar.state.Db
import hamilcar.state.ServerRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class ClientIntegrationTest {
    @TempDir lateinit var tmp: Path

    private fun startServer(port: Int): HamilcarServer {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        System.setProperty("HAMILCAR_SERVER_PORT", port.toString())
        Db.connect(); Db.initSchema(); Db.seedServer()
        ServerRepository.updateConfig("default", port, """{"policies":["None"]}""",
            """{"folders":{"app":"A"},"vars":{"app/temp":{"type":"double","initial":5.0},"app/mode":{"type":"string","initial":"idle"},"app/u64":{"type":"uint64","initial":"18446744073709551615"},"app/u32":{"type":"uint","initial":4000000000},"app/pressures":{"type":"double[]","initial":[1.01,0.99]}},"methods":{"app/echo":{"description":"echo","params":[{"name":"msg","type":"string"},{"name":"count","type":"int"},{"name":"flag","type":"bool"},{"name":"values","type":"double[]"}]}}}""", "{}")
        val srv = HamilcarServer(port, "default", listOf("None"), emptyList(), "$tmp/certs/server",
            """{"folders":{"app":"A"},"vars":{"app/temp":{"type":"double","initial":5.0},"app/mode":{"type":"string","initial":"idle"},"app/u64":{"type":"uint64","initial":"18446744073709551615"},"app/u32":{"type":"uint","initial":4000000000},"app/pressures":{"type":"double[]","initial":[1.01,0.99]}},"methods":{"app/echo":{"description":"echo","params":[{"name":"msg","type":"string"},{"name":"count","type":"int"},{"name":"flag","type":"bool"},{"name":"values","type":"double[]"}]}}}""", "{}", { _, _ -> })
        srv.startup().get(30, TimeUnit.SECONDS)
        return srv
    }

    @Test
    fun clientReadsAndWrites() {
        val srv = startServer(4850)
        val cfg = ClientConfig(name = "c", endpoint = "opc.tcp://127.0.0.1:4850/default", config = """{"securityPolicy":"None"}""")
        val mc = MiloClient(cfg)
        mc.connect()
        assertEquals("5.0", mc.read("ns=2;s=app/temp"))
        mc.write("ns=2;s=app/temp", "9.25")
        assertEquals("9.25", mc.read("ns=2;s=app/temp"))
        mc.disconnect()
        srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun clientBrowses() {
        val srv = startServer(4851)
        val cfg = ClientConfig(name = "c", endpoint = "opc.tcp://127.0.0.1:4851/default", config = """{"securityPolicy":"None"}""")
        val mc = MiloClient(cfg)
        mc.connect()
        val top = mc.browse(null)
        assertTrue(top.any { it["browseName"] == "Hamilcar" })
        // Non-Variable nodes must not carry a dataType
        assertTrue(top.none { it.containsKey("dataType") })
        // The root area advertises SubscribeToEvents.
        assertTrue(top.first { it["browseName"] == "Hamilcar" }["eventNotifier"] == "1")
        // Expandability is probed (ground truth), not guessed from node class:
        assertTrue(top.first { it["browseName"] == "Hamilcar" }["hasChildren"] == "true")
        val hamilcarChildren = mc.browse("ns=2;s=Hamilcar")
        // app folder should be there
        assertTrue(hamilcarChildren.any { it["browseName"] == "app" && it["hasChildren"] == "true" })
        val appChildren = mc.browse("ns=2;s=app")
        assertTrue(appChildren.any { it["browseName"] == "temp" && it["dataType"] == "Double" && it["valueRank"] == "-1" })
        assertTrue(appChildren.any { it["browseName"] == "mode" && it["dataType"] == "String" })
        assertTrue(appChildren.any { it["browseName"] == "pressures" && it["dataType"] == "Double[]" && it["valueRank"] == "1" })
        // A leaf variable must NOT be expandable
        assertTrue(appChildren.first { it["browseName"] == "temp" }["hasChildren"] == "false")
        // A Variable with children (ServerStatus) must be expandable — the motivating case;
        // also exercises custom (non-builtin) DataType resolution
        val serverChildren = mc.browse("ns=0;i=2253")
        assertTrue(serverChildren.any { it["browseName"] == "ServerStatus" && it["hasChildren"] == "true" && it["dataType"] == "ServerStatusDataType" })
        mc.disconnect()
        srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun clientSubscribesAndReceivesUpdates() {
        val srv = startServer(4852)
        val cfg = ClientConfig(name = "c", endpoint = "opc.tcp://127.0.0.1:4852/default", config = """{"securityPolicy":"None"}""")
        val mc = MiloClient(cfg)
        mc.connect()
        mc.subscribeData("ns=2;s=app/temp")
        Thread.sleep(500)
        // write via a second client
        val c2 = org.eclipse.milo.opcua.sdk.client.OpcUaClient.create("opc.tcp://127.0.0.1:4852/default")
        c2.connect()
        c2.writeValues(listOf(NodeId.parse("ns=2;s=app/temp")), listOf(org.eclipse.milo.opcua.stack.core.types.builtin.DataValue(org.eclipse.milo.opcua.stack.core.types.builtin.Variant(77.0))))
        c2.disconnect()
        // wait for subscription update
        Thread.sleep(2000)
        assertEquals("77.0", mc.latestValue("ns=2;s=app/temp"))
        mc.disconnect()
        srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun clientCallsMethodWithTypedArguments() {
        val srv = startServer(4855)
        val cfg = ClientConfig(name = "c", endpoint = "opc.tcp://127.0.0.1:4855/default", config = """{"securityPolicy":"None"}""")
        val mc = MiloClient(cfg)
        mc.connect()

        val signature = mc.methodArguments("ns=2;s=app/echo")
        assertEquals(listOf("msg", "count", "flag", "values"), signature.map { it["name"] })
        assertEquals(listOf("String", "Int32", "Boolean", "Double[]"), signature.map { it["dataType"] })

        val outputs = mc.callMethod(
            "ns=2;s=app", "ns=2;s=app/echo",
            listOf(
                JsonPrimitive("hi"),
                JsonPrimitive(7),
                JsonPrimitive(true),
                JsonArray(listOf(JsonPrimitive(1.5), JsonPrimitive(2.5)))
            )
        )
        assertEquals(4, outputs.size)
        assertEquals("hi", outputs[0])
        assertEquals("7", outputs[1])
        assertEquals("true", outputs[2])

        mc.disconnect()
        srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun clientSupportsMultipleSubscriptions() {
        val srv = startServer(4856)
        val cfg = ClientConfig(name = "c", endpoint = "opc.tcp://127.0.0.1:4856/default", config = """{"securityPolicy":"None"}""")
        val mc = MiloClient(cfg)
        mc.connect()

        mc.subscribeData("ns=2;s=app/temp", 500)
        mc.subscribeData("ns=2;s=app/mode", 750)
        val subscriptions = mc.subscriptions().associateBy { it["nodeId"] }
        assertEquals(2, subscriptions.size)
        assertEquals("500", subscriptions["ns=2;s=app/temp"]?.get("publishingIntervalMs"))
        assertEquals("750", subscriptions["ns=2;s=app/mode"]?.get("publishingIntervalMs"))

        mc.unsubscribe("ns=2;s=app/temp")
        assertEquals(listOf("ns=2;s=app/mode"), mc.subscriptions().map { it["nodeId"] })

        mc.subscribeData("ns=2;s=app/echo.InputArguments", 500)
        val arguments = mc.latestValue("ns=2;s=app/echo.InputArguments")!!
        assertTrue(arguments.contains("msg: String"), arguments)
        assertTrue(arguments.contains("values: Double[]"), arguments)

        mc.disconnect()
        srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun clientWritesUnsignedTypes() {
        val srv = startServer(4857)
        val cfg = ClientConfig(name = "c", endpoint = "opc.tcp://127.0.0.1:4857/default", config = """{"securityPolicy":"None"}""")
        val mc = MiloClient(cfg)
        mc.connect()

        assertEquals("18446744073709551615", mc.read("ns=2;s=app/u64"))
        mc.write("ns=2;s=app/u64", "9007199254740993")
        assertEquals("9007199254740993", mc.read("ns=2;s=app/u64"))
        mc.write("ns=2;s=app/u64", "18446744073709551615")
        assertEquals("18446744073709551615", mc.read("ns=2;s=app/u64"))

        assertEquals("4000000000", mc.read("ns=2;s=app/u32"))
        mc.write("ns=2;s=app/u32", "4294967295")
        assertEquals("4294967295", mc.read("ns=2;s=app/u32"))

        mc.disconnect()
        srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun clientDiagnostics() {
        val srv = startServer(4853)
        val cfg = ClientConfig(name = "c", endpoint = "opc.tcp://127.0.0.1:4853/default", config = """{"securityPolicy":"None"}""")
        val mc = MiloClient(cfg)
        mc.connect()
        val d = mc.diagnostics()
        assertEquals("true", d["connected"])
        mc.disconnect()
        srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun clientSubscribesToStandardAlarmEvents() {
        val port = 4860
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        System.setProperty("HAMILCAR_SERVER_PORT", port.toString())
        Db.connect(); Db.initSchema(); Db.seedServer()
        val model = """{"folders":{"app":"A"},"vars":{"app/temp":{"type":"double","initial":21.5}},"methods":{}}"""
        val alarms = """{"app/temp":{"type":"exclusive-level","highLimit":5.0,"highSeverity":600}}"""
        ServerRepository.updateConfig("default", port, """{"policies":["None"]}""", model, alarms)
        val srv = HamilcarServer(port, "default", listOf("None"), emptyList(), "$tmp/certs/server",
            model, alarms, { _, _ -> })
        srv.startup().get(30, TimeUnit.SECONDS)

        val mc = MiloClient(ClientConfig(
            name = "events",
            endpoint = "opc.tcp://127.0.0.1:$port/default",
            config = """{"securityPolicy":"None"}"""
        ))
        mc.connect()

        // EventNotifier is advisory: the node is attempted and the server's rejection is
        // surfaced (a client-side guess used to hide what the server actually said).
        val rejection = assertThrows(IllegalStateException::class.java) {
            mc.subscribeEvents("ns=2;s=app/temp", 500)
        }
        assertTrue(rejection.message!!.contains("Server rejected"), rejection.message)

        // Server Object is the root notifier, so this works against any event-capable server.
        assertThrows(RuntimeException::class.java) { mc.subscribeEvents("i=2253", 50) }
        mc.subscribeEvents("i=2253", 200)

        // Subscribing triggers a ConditionRefresh so existing conditions are replayed; the
        // server brackets the replay with RefreshStart/RefreshEnd (i=2787/i=2788).
        val refreshDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var refreshed = false
        while (System.nanoTime() < refreshDeadline && !refreshed) {
            refreshed = mc.eventsSince(0, 200).events.any {
                it.eventType == "i=2787" || it.eventType == "i=2788"
            }
            if (!refreshed) Thread.sleep(100)
        }
        assertTrue(refreshed, "expected a condition refresh after subscribing")
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        var alarm: hamilcar.model.ClientEvent? = null
        while (System.nanoTime() < deadline && alarm == null) {
            alarm = mc.eventsSince(0, 100).events.firstOrNull { it.conditionName != null }
            if (alarm == null) Thread.sleep(200)
        }
        val event = alarm
        assertNotNull(event, "expected an alarm condition event")
        assertTrue(event!!.conditionName!!.isNotBlank())
        assertTrue(event.severity >= 600)
        assertNotNull(event.sourceNode)
        assertNotNull(event.time)
        mc.unsubscribeEvents("i=2253")
        assertTrue(mc.eventSubscriptions().isEmpty())
        mc.disconnect()
        srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun clientEventDisplayPreferencePersists() {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        Db.connect(); Db.initSchema(); Db.seedServer()
        ClientRepository.create("pref", "opc.tcp://localhost:1/default", """{"securityPolicy":"None"}""")

        val hidden = ClientManager.updateEventPreferences("pref", false)
        val hiddenConfig = Json.parseToJsonElement(hidden.config).jsonObject
        assertEquals("None", hiddenConfig["securityPolicy"]?.jsonPrimitive?.content)
        assertEquals("false", hiddenConfig["hideRefreshEvents"]?.jsonPrimitive?.content)

        val shown = ClientManager.updateEventPreferences("pref", true)
        assertEquals("true", Json.parseToJsonElement(shown.config)
            .jsonObject["hideRefreshEvents"]?.jsonPrimitive?.content)
    }

    @Test
    fun clientIdentifiesAsHamilcar() {
        val srv = startServer(4855)
        val mc = MiloClient(ClientConfig(
            name = "ident", endpoint = "opc.tcp://127.0.0.1:4855/default",
            config = """{"securityPolicy":"None"}"""
        ))
        mc.connect()

        val description = srv.getServer().sessionManager.allSessions.first().clientDescription
        assertEquals("hamilcar", description.applicationName.text)
        assertEquals("urn:hamilcar:client", description.applicationUri)

        mc.disconnect()
        srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun clientConnectionConfigUpdates() {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        Db.connect(); Db.initSchema(); Db.seedServer()
        ClientRepository.create("cfg", "opc.tcp://localhost:1/default",
            """{"securityPolicy":"None","hideRefreshEvents":false}""")

        val updated = ClientManager.update("cfg", "opc.tcp://localhost:2/default",
            """{"securityPolicy":"None","requestTimeoutMs":5000,"hideRefreshEvents":false}""")
        assertEquals("opc.tcp://localhost:2/default", updated.endpoint)
        val root = Json.parseToJsonElement(updated.config).jsonObject
        assertEquals("5000", root["requestTimeoutMs"]?.jsonPrimitive?.content)
        assertEquals("false", root["hideRefreshEvents"]?.jsonPrimitive?.content)

        assertThrows(IllegalArgumentException::class.java) {
            ClientManager.update("cfg", "opc.tcp://localhost:2/default", """{"securityPolicy":"NoSuchPolicy"}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ClientManager.update("missing", "opc.tcp://localhost/default", "{}")
        }
    }

    @Test
    fun clientConfigLockedWhileConnected() {
        val srv = startServer(4856)
        ClientRepository.create("live", "opc.tcp://127.0.0.1:4856/default", """{"securityPolicy":"None"}""")
        assertTrue(ClientManager.connect("live").ok)

        val error = assertThrows(IllegalArgumentException::class.java) {
            ClientManager.update("live", "opc.tcp://127.0.0.1:4856/default", """{"securityPolicy":"None"}""")
        }
        assertTrue(error.message!!.contains("connected"))

        ClientManager.disconnect("live")
        srv.shutdown().get(10, TimeUnit.SECONDS)
    }
}
