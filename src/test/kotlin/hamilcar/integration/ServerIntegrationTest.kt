package hamilcar.integration

import hamilcar.server.HamilcarServer
import hamilcar.state.Db
import hamilcar.state.ServerRepository
import org.eclipse.milo.opcua.sdk.client.OpcUaClient
import org.eclipse.milo.opcua.stack.core.NodeIds
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.eclipse.milo.opcua.stack.core.types.builtin.DataValue
import org.eclipse.milo.opcua.stack.core.types.builtin.Variant
import org.eclipse.milo.opcua.stack.core.types.enumerated.TimestampsToReturn
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class ServerIntegrationTest {
    @TempDir lateinit var tmp: Path

    private fun setup(model: String, alarms: String = "{}", port: Int = 4842): HamilcarServer {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        System.setProperty("HAMILCAR_SERVER_PORT", port.toString())
        Db.connect(); Db.initSchema(); Db.seedServer()
        ServerRepository.updateConfig("default", port, """{"policies":["None"]}""", model, alarms)
        val srv = HamilcarServer(
            port = port, serverName = "default", securityPolicies = listOf("None"), users = emptyList(),
            certDir = "$tmp/certs/server", modelJson = model, alarmsJson = alarms,
            onValueWritten = { nodeId: String, value: String ->
                Db.exec("INSERT INTO node_history (server_id, node_id, value, created_at) VALUES (1, ?, ?, ?)",
                    nodeId, value, java.time.Instant.now().toString())
            }
        )
        srv.startup().get(30, TimeUnit.SECONDS)
        return srv
    }

    @Test
    fun readsInitialScalarValues() {
        val model = """{"folders":{"app":"Application"},"vars":{"app/temp":{"type":"double","initial":21.5},"app/mode":{"type":"string","initial":"idle"},"app/flag":{"type":"bool","initial":true}},"methods":{}}"""
        val srv = setup(model, port = 4842)
        val client = OpcUaClient.create("opc.tcp://127.0.0.1:4842/default"); client.connect()
        assertEquals(21.5, client.readValue(0.0, TimestampsToReturn.Both, NodeId.parse("ns=2;s=app/temp")).value.value as Double, 0.001)
        assertEquals("idle", client.readValue(0.0, TimestampsToReturn.Both, NodeId.parse("ns=2;s=app/mode")).value.value)
        assertEquals(true, client.readValue(0.0, TimestampsToReturn.Both, NodeId.parse("ns=2;s=app/flag")).value.value)
        client.disconnect(); srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun writesAndReadsBack() {
        val model = """{"folders":{},"vars":{"v":{"type":"int","initial":0}},"methods":{}}"""
        val srv = setup(model, port = 4843)
        val client = OpcUaClient.create("opc.tcp://127.0.0.1:4843/default"); client.connect()
        val nid = NodeId.parse("ns=2;s=v")
        client.writeValues(listOf(nid), listOf(DataValue(Variant(42))))
        assertEquals(42, client.readValue(0.0, TimestampsToReturn.Both, nid).value.value)
        client.disconnect(); srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun historyRecordedOnWrite() {
        val model = """{"folders":{},"vars":{"v":{"type":"double","initial":1.0}},"methods":{}}"""
        val srv = setup(model, port = 4844)
        val client = OpcUaClient.create("opc.tcp://127.0.0.1:4844/default"); client.connect()
        val nid = NodeId.parse("ns=2;s=v")
        client.writeValues(listOf(nid), listOf(DataValue(Variant(7.25))))
        Thread.sleep(200)
        client.disconnect(); srv.shutdown().get(10, TimeUnit.SECONDS)
        // history row should exist
        val c = java.sql.DriverManager.getConnection("jdbc:sqlite:${tmp}/hamilcar.db")
        val rs = c.createStatement().executeQuery("SELECT value FROM node_history")
        assertTrue(rs.next())
        assertEquals("7.25", rs.getString("value"))
        rs.close(); c.close()
    }

    @Test
    fun browsesTree() {
        val model = """{"folders":{"a":"A","a/b":"B"},"vars":{"a/x":{"type":"double","initial":1.0},"a/b/y":{"type":"string","initial":"hi"}},"methods":{}}"""
        val srv = setup(model, port = 4845)
        val client = OpcUaClient.create("opc.tcp://127.0.0.1:4845/default"); client.connect()
        val hamilcar = client.addressSpace.browse(NodeIds.ObjectsFolder).first { it.browseName.name == "Hamilcar" }
        val hId = hamilcar.nodeId.toNodeIdOrThrow(client.namespaceTable)
        val aFolder = client.addressSpace.browse(hId).first { it.browseName.name == "a" }
        val aId = aFolder.nodeId.toNodeIdOrThrow(client.namespaceTable)
        val aChildren = client.addressSpace.browse(aId).map { it.browseName.name }
        assertTrue(aChildren.contains("x"))
        assertTrue(aChildren.contains("b"))
        client.disconnect(); srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun dynamicNodeAddAndRemove() {
        val model = """{"folders":{},"vars":{},"methods":{}}"""
        val srv = setup(model, port = 4846)
        hamilcar.server.ServerManager // ensure loaded
        // add via namespace
        srv.getNamespace().addVariableNode("dyn/v", "double", kotlinx.serialization.json.JsonPrimitive(5.0))
        val client = OpcUaClient.create("opc.tcp://127.0.0.1:4846/default"); client.connect()
        val v = client.readValue(0.0, TimestampsToReturn.Both, NodeId.parse("ns=2;s=dyn/v")).value.value
        assertEquals(5.0, (v as Number).toDouble(), 0.001)
        client.disconnect()
        assertTrue(srv.getNamespace().removeNode("dyn/v"))
        srv.shutdown().get(10, TimeUnit.SECONDS)
    }

    @Test
    fun arrayVariable() {
        val model = """{"folders":{},"vars":{"arr":{"type":"double[]","initial":[1.0,2.0,3.0]}},"methods":{}}"""
        val srv = setup(model, port = 4847)
        val client = OpcUaClient.create("opc.tcp://127.0.0.1:4847/default"); client.connect()
        val v = client.readValue(0.0, TimestampsToReturn.Both, NodeId.parse("ns=2;s=arr")).value.value
        assertTrue(v != null && v.javaClass.isArray)
        assertEquals(3, java.lang.reflect.Array.getLength(v))
        assertEquals(2.0, (java.lang.reflect.Array.get(v, 1) as Number).toDouble(), 0.001)
        client.disconnect(); srv.shutdown().get(10, TimeUnit.SECONDS)
    }
}