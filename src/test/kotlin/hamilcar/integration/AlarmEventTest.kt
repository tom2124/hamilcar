package hamilcar.integration

import hamilcar.server.HamilcarServer
import hamilcar.state.Db
import hamilcar.state.ServerRepository
import org.eclipse.milo.opcua.sdk.client.OpcUaClient
import org.eclipse.milo.opcua.sdk.client.subscriptions.OpcUaMonitoredItem
import org.eclipse.milo.opcua.sdk.client.subscriptions.OpcUaSubscription
import org.eclipse.milo.opcua.stack.core.NodeIds
import org.eclipse.milo.opcua.stack.core.types.builtin.QualifiedName
import org.eclipse.milo.opcua.stack.core.types.builtin.Variant
import org.eclipse.milo.opcua.stack.core.AttributeId
import org.eclipse.milo.opcua.stack.core.types.structured.ContentFilter
import org.eclipse.milo.opcua.stack.core.types.structured.EventFilter
import org.eclipse.milo.opcua.stack.core.types.structured.SimpleAttributeOperand
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AlarmEventTest {
    @TempDir lateinit var tmp: Path

    @Test
    fun alarmFiresEvent() {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        System.setProperty("HAMILCAR_SERVER_PORT", "4854")
        Db.connect(); Db.initSchema(); Db.seedServer()
        ServerRepository.updateConfig("default", 4854, """{"policies":["None"]}""",
            """{"folders":{"app":"Application"},"vars":{"app/temp":{"type":"double","initial":21.5}},"methods":{}}""",
            """{"app/temp":{"type":"exclusive-level","highLimit":5.0}}""")
        val srv = HamilcarServer(
            port = 4854, serverName = "default", securityPolicies = listOf("None"), users = emptyList(),
            certDir = "$tmp/certs/server",
            modelJson = """{"folders":{"app":"Application"},"vars":{"app/temp":{"type":"double","initial":21.5}},"methods":{}}""",
            alarmsJson = """{"app/temp":{"type":"exclusive-level","highLimit":5.0}}""",
            onValueWritten = { _, _ -> }
        )
        srv.startup().get(30, TimeUnit.SECONDS)

        val client = OpcUaClient.create("opc.tcp://127.0.0.1:4854/default")
        client.connect()

        val events = ConcurrentLinkedQueue<Array<Variant>>()
        val latch = CountDownLatch(1)

        val eventFilter = EventFilter(
            arrayOf(
                SimpleAttributeOperand(org.eclipse.milo.opcua.stack.core.NodeIds.BaseEventType,
                    arrayOf(QualifiedName(0, "EventId")), AttributeId.Value.uid(), null),
                SimpleAttributeOperand(org.eclipse.milo.opcua.stack.core.NodeIds.BaseEventType,
                    arrayOf(QualifiedName(0, "EventType")), AttributeId.Value.uid(), null),
                SimpleAttributeOperand(org.eclipse.milo.opcua.stack.core.NodeIds.BaseEventType,
                    arrayOf(QualifiedName(0, "Severity")), AttributeId.Value.uid(), null),
                SimpleAttributeOperand(org.eclipse.milo.opcua.stack.core.NodeIds.BaseEventType,
                    arrayOf(QualifiedName(0, "Message")), AttributeId.Value.uid(), null)
            ),
            ContentFilter(null)
        )

        val subscription = OpcUaSubscription(client, 500.0)
        client.addSubscription(subscription)
        val item = OpcUaMonitoredItem.newEventItem(NodeIds.Server, eventFilter)
        item.setEventValueListener { _, values ->
            events.add(values)
            latch.countDown()
        }
        subscription.addMonitoredItem(item)
        subscription.create()
        try { subscription.synchronizeMonitoredItems() } catch (_: Exception) {}

        // wait for alarm to fire (sampling every 1s, temp=21.5 > 5.0)
        val received = latch.await(10, TimeUnit.SECONDS)
        client.disconnect()
        srv.shutdown().get(10, TimeUnit.SECONDS)

        assertTrue(received, "Expected at least one alarm event within 10s")
        assertTrue(events.isNotEmpty())
    }
}