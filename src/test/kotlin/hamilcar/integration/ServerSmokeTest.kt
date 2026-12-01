package hamilcar.integration

import hamilcar.server.HamilcarServer
import hamilcar.state.Db
import hamilcar.state.ServerRepository
import org.eclipse.milo.opcua.sdk.client.OpcUaClient
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.eclipse.milo.opcua.stack.core.types.builtin.DataValue
import org.eclipse.milo.opcua.stack.core.types.enumerated.TimestampsToReturn
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class ServerSmokeTest {
    @TempDir
    lateinit var tmp: Path

    @Test
    fun serverStartsAndClientCanReadWrite() {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        System.setProperty("HAMILCAR_SERVER_PORT", "4841")
        Db.connect()
        Db.initSchema()
        Db.seedServer()
        ServerRepository.updateConfig(
            "default", 4841,
            """{"policies":["None"]}""",
            """{"folders":{"app":"Application"},"vars":{"app/temp":{"type":"double","initial":21.5}},"methods":{}}""",
            "{}"
        )

        val srv = HamilcarServer(
            port = 4841,
            serverName = "default",
            securityPolicies = listOf("None"),
            users = emptyList(),
            certDir = "${tmp}/certs/server",
            modelJson = """{"folders":{"app":"Application"},"vars":{"app/temp":{"type":"double","initial":21.5}},"methods":{}}""",
            alarmsJson = "{}",
            onValueWritten = { _, _ -> }
        )
        srv.startup().get(30, TimeUnit.SECONDS)

        val urls = srv.endpointsAsStrings()
        assertTrue(urls.any { it.endsWith("/default") }, "missing main endpoint: $urls")
        assertTrue(urls.any { it.endsWith("/discovery") }, "missing discovery endpoint: $urls")
        assertTrue(urls.none { it.endsWith("/default/discovery") }, "discovery must be server-wide: $urls")

        // The discovery endpoint answers GetEndpoints and yields a usable session.
        val discoveryClient = OpcUaClient.create("opc.tcp://127.0.0.1:4841/discovery")
        discoveryClient.connect()
        val raw = discoveryClient.readValue(0.0, TimestampsToReturn.Both, NodeId.parse("i=2256")).value.value
        val status = (raw as org.eclipse.milo.opcua.stack.core.types.builtin.ExtensionObject)
            .decode(discoveryClient.getStaticEncodingContext())
            as org.eclipse.milo.opcua.stack.core.types.structured.ServerStatusDataType
        assertEquals(org.eclipse.milo.opcua.stack.core.types.enumerated.ServerState.Running, status.state)
        discoveryClient.disconnect()

        val client = OpcUaClient.create("opc.tcp://127.0.0.1:4841/default")
        client.connect()
        val nid = NodeId.parse("ns=2;s=app/temp")
        val v1 = client.readValue(0.0, TimestampsToReturn.Both, nid).value.value
        assertEquals(21.5, (v1 as Number).toDouble(), 0.001)

        client.writeValues(listOf(nid), listOf(DataValue(org.eclipse.milo.opcua.stack.core.types.builtin.Variant(99.5))))
        val v2 = client.readValue(0.0, TimestampsToReturn.Both, nid).value.value
        assertEquals(99.5, (v2 as Number).toDouble(), 0.001)

        client.disconnect()
        srv.shutdown().get(15, TimeUnit.SECONDS)
    }
}