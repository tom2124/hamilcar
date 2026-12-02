package hamilcar.client

import hamilcar.model.ClientConfig
import hamilcar.model.ClientEvent
import hamilcar.model.ClientEventBatch
import hamilcar.model.ClientEventSubscription
import hamilcar.model.EventTypeInfo
import hamilcar.security.SecurityPolicies
import org.eclipse.milo.opcua.sdk.client.OpcUaClient
import org.eclipse.milo.opcua.sdk.client.identity.AnonymousProvider
import org.eclipse.milo.opcua.sdk.client.identity.UsernameProvider
import org.eclipse.milo.opcua.sdk.client.subscriptions.OpcUaMonitoredItem
import org.eclipse.milo.opcua.sdk.client.subscriptions.OpcUaSubscription
import org.eclipse.milo.opcua.stack.core.AttributeId
import org.eclipse.milo.opcua.stack.core.NodeIds
import org.eclipse.milo.opcua.stack.core.types.builtin.*
import org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned
import org.eclipse.milo.opcua.stack.core.types.enumerated.BrowseDirection
import org.eclipse.milo.opcua.stack.core.types.enumerated.BrowseResultMask
import org.eclipse.milo.opcua.stack.core.types.enumerated.NodeClass
import org.eclipse.milo.opcua.stack.core.types.enumerated.TimestampsToReturn
import org.eclipse.milo.opcua.stack.core.types.structured.BrowseDescription
import org.eclipse.milo.opcua.stack.core.types.structured.CallMethodRequest
import org.eclipse.milo.opcua.stack.core.types.structured.ReadValueId
import org.eclipse.milo.opcua.stack.core.types.structured.Argument
import org.eclipse.milo.opcua.stack.core.types.structured.ReferenceDescription
import org.eclipse.milo.opcua.stack.core.types.structured.ContentFilter
import org.eclipse.milo.opcua.stack.core.types.structured.EventFilter
import org.eclipse.milo.opcua.stack.core.types.structured.SimpleAttributeOperand
import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.time.Instant
import java.util.Base64

class MiloClient(val dbConfig: ClientConfig) {
    private val log = org.slf4j.LoggerFactory.getLogger("hamilcar.client")
    @Volatile var client: OpcUaClient? = null
        private set
    private data class SubscriptionEntry(
        val subscription: OpcUaSubscription,
        val publishingIntervalMs: Long
    )

    private val subscriptions = ConcurrentHashMap<String, SubscriptionEntry>()
    private val latestValues = ConcurrentHashMap<String, String>()

    private data class EventSubscriptionEntry(
        val subscription: OpcUaSubscription,
        val publishingIntervalMs: Long,
        val received: AtomicLong,
        val declaredEventTypes: List<EventTypeInfo>
    )

    private val eventSubscriptions = ConcurrentHashMap<String, EventSubscriptionEntry>()
    private val eventLock = Any()
    private val eventBuffer = ArrayDeque<ClientEvent>()
    private var eventSequence = 0L
    private var droppedEvents = 0L
    private val serverStatusPoller = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "client-status-poller").apply { isDaemon = true }
    }

    val config: JsonObject by lazy {
        try { Json.parseToJsonElement(dbConfig.config).jsonObject } catch (_: Exception) { JsonObject(emptyMap()) }
    }

    private fun endpointUrl(): String = dbConfig.endpoint

    private fun securityPolicy(): org.eclipse.milo.opcua.stack.core.security.SecurityPolicy =
        config["securityPolicy"]?.jsonPrimitive?.content?.let { SecurityPolicies.parse(it) }
            ?: org.eclipse.milo.opcua.stack.core.security.SecurityPolicy.None
    private fun username(): String? = config["username"]?.jsonPrimitive?.contentOrNull
    private fun password(): String = config["password"]?.jsonPrimitive?.contentOrNull ?: ""

    fun connect() {
        if (client != null) return
        val sp = securityPolicy()
        val ua = OpcUaClient.create(
            endpointUrl(),
            { endpoints -> endpoints.stream().filter { it.securityPolicyUri == sp.uri }.findFirst() },
            { _ -> },
            { builder ->
                // Servers surface this name in their session list; distinct from generic
                // Milo clients so a target server can identify Hamilcar sessions.
                builder.setApplicationName(LocalizedText.english("hamilcar"))
                builder.setApplicationUri(hamilcar.security.ClientCertificates.APPLICATION_URI)
                builder.setProductUri("urn:hamilcar:client")
                // Secured endpoints require an application instance certificate; the
                // embedded server trusts this one, so Basic*/Aes* need no user setup.
                if (sp != org.eclipse.milo.opcua.stack.core.security.SecurityPolicy.None) {
                    val (keyPair, certificate) = hamilcar.security.ClientCertificates.load()
                    builder.setCertificateIdentity(keyPair, certificate)
                }
                val u = username()
                if (u != null && u.isNotEmpty()) {
                    builder.setIdentityProvider(UsernameProvider(u, password()))
                } else {
                    builder.setIdentityProvider(AnonymousProvider())
                }
                val timeoutMs = config["requestTimeoutMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 3000L
                builder.setRequestTimeout(
                    org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint(
                        timeoutMs.coerceIn(100L, 600_000L)
                    )
                )
            }
        )
        ua.connect()
        client = ua
        serverStatusPoller.scheduleAtFixedRate({ checkServerStatus() }, 500, 1000, TimeUnit.MILLISECONDS)
    }

    fun disconnect() {
        try { serverStatusPoller.shutdownNow() } catch (_: Exception) {}
        try { client?.disconnect() } catch (_: Exception) {}
        client = null
        subscriptions.clear()
        eventSubscriptions.clear()
        synchronized(eventLock) {
            eventBuffer.clear()
            eventSequence = 0L
            droppedEvents = 0L
        }
    }

    private fun checkServerStatus() {
        val c = client ?: return
        try {
            val state = c.sessionFsm.state
            val dv = try { c.readValue(0.0, TimestampsToReturn.Both, NodeId.parse("i=2256")) } catch (e: Exception) { null }
            val readOk = dv != null && !dv.statusCode.isBad
            when {
                state == org.eclipse.milo.opcua.sdk.client.session.State.Active && readOk -> {
                    updateStatus("running", null)
                }
                state == org.eclipse.milo.opcua.sdk.client.session.State.Inactive ||
                state == org.eclipse.milo.opcua.sdk.client.session.State.Closing -> {
                    updateStatus("stopped", "connection lost")
                }
                else -> {
                    // Transitional or reconnecting state
                    if (readOk) {
                        updateStatus("running", null)
                    } else {
                        updateStatus("reconnecting", "FSM: $state")
                    }
                }
            }
        } catch (e: Exception) {
            updateStatus("reconnecting", e.message)
        } catch (t: Throwable) {
            updateStatus("reconnecting", t.message)
        }
    }

    private fun updateStatus(status: String, error: String?) {
        try { onStatusChanged?.invoke(status, error) } catch (_: Exception) {}
    }

    var onStatusChanged: ((String, String?) -> Unit)? = null

    private fun c(): OpcUaClient = client ?: error("Not connected")

    fun read(nodeIdStr: String): String {
        val nid = NodeId.parse(nodeIdStr)
        val dv = c().readValue(0.0, TimestampsToReturn.Both, nid)
        if (dv.statusCode.isBad) {
            throw RuntimeException("Read failed: ${dv.statusCode}")
        }
        return formatValue(dv.value.value)
    }

    fun write(nodeIdStr: String, valueJson: String) {
        val nid = NodeId.parse(nodeIdStr)
        val (dataType, valueRank) = nodeDataType(nid)
        val value = valueForWrite(valueJson, dataType, valueRank)
        val statuses = c().writeValues(listOf(nid), listOf(DataValue(Variant(value))))
        statuses.firstOrNull { it.isBad }?.let { throw RuntimeException("Write failed: $it") }
    }

    private fun nodeDataType(nodeId: NodeId): Pair<NodeId?, Int?> {
        val readIds = listOf(
            ReadValueId(nodeId, AttributeId.DataType.uid(), null, QualifiedName.NULL_VALUE),
            ReadValueId(nodeId, AttributeId.ValueRank.uid(), null, QualifiedName.NULL_VALUE)
        )
        val results = c().read(0.0, TimestampsToReturn.Neither, readIds).results ?: return null to null
        val typeId = when (val raw = results.getOrNull(0)?.value?.value) {
            is NodeId -> raw
            is ExpandedNodeId -> raw.toNodeId(c().namespaceTable).orElse(null)
            else -> null
        }
        val rank = results.getOrNull(1)?.value?.value as? Int
        return typeId to rank
    }

    private fun valueForWrite(text: String, dataType: NodeId?, valueRank: Int?): Any? {
        val raw = text.trim()
        if (valueRank != null && valueRank >= 0) {
            val elements = try {
                if (raw.startsWith("[")) Json.parseToJsonElement(raw).jsonArray.toList()
                else JsonArray(raw.split(",").map { JsonPrimitive(it.trim()) })
            } catch (_: Exception) {
                return parseValue(text)
            }
            return buildTypedArray(dataType, elements) ?: parseValue(text)
        }
        return convertScalar(dataType, raw) ?: parseValue(text)
    }

    private fun buildTypedArray(dataType: NodeId?, elements: List<JsonElement>): Any? {
        if (dataType == null || dataType !in WRITABLE_SCALAR_TYPES) return null
        val componentClass = backingClass(dataType, elements.firstOrNull())
        val array = java.lang.reflect.Array.newInstance(componentClass, elements.size)
        elements.forEachIndexed { index, element ->
            val text = element.jsonPrimitive.content
            val value = convertScalar(dataType, text)
                ?: throw IllegalArgumentException("Invalid value '$text'")
            java.lang.reflect.Array.set(array, index, value)
        }
        return array
    }

    private fun convertScalar(dataType: NodeId?, raw: String): Any? {
        fun invalid(): Nothing =
            throw IllegalArgumentException("Invalid value '$raw' for ${dataTypeName(dataType) ?: "data type"}")
        return when (dataType) {
            NodeIds.Boolean -> raw.toBooleanStrictOrNull() ?: invalid()
            NodeIds.SByte -> raw.toByteOrNull() ?: invalid()
            NodeIds.Byte -> try { org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ubyte(raw) } catch (_: Exception) { invalid() }
            NodeIds.Int16 -> raw.toShortOrNull() ?: invalid()
            NodeIds.UInt16 -> try { org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ushort(raw) } catch (_: Exception) { invalid() }
            NodeIds.Int32 -> raw.toIntOrNull() ?: invalid()
            NodeIds.UInt32 -> try { org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint(raw) } catch (_: Exception) { invalid() }
            NodeIds.Int64 -> raw.toLongOrNull() ?: invalid()
            NodeIds.UInt64 -> try { org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ulong(raw) } catch (_: Exception) { invalid() }
            NodeIds.Float -> raw.toFloatOrNull() ?: invalid()
            NodeIds.Double -> raw.toDoubleOrNull() ?: invalid()
            NodeIds.String -> raw
            else -> null
        }
    }

    fun browse(nodeIdStr: String?): List<Map<String, String>> {
        val start = if (nodeIdStr.isNullOrBlank()) NodeIds.ObjectsFolder else NodeId.parse(nodeIdStr)
        val refs = c().addressSpace.browse(start)
        val nids = refs.map { it.nodeId.toNodeIdOrThrow(c().namespaceTable) }
        val hasChildren = probeHasChildren(nids)
        val rows: MutableList<LinkedHashMap<String, String>> = refs.mapIndexed { i, ref ->
            val row = linkedMapOf(
                "browseName" to ref.browseName.name,
                "nodeId" to nids[i].toParseableString(),
                "nodeClass" to ref.nodeClass.name
            )
            hasChildren?.getOrNull(i)?.let { row["hasChildren"] = it.toString() }
            row
        }.toMutableList()

        // Enrich Variable nodes with their DataType (e.g. "Double", "String[]") and raw ValueRank.
        // The Browse service never returns attributes, so batch one Read for all Variable children
        // (DataType + ValueRank): no per-node N+1.
        val varPositions = refs.indices.filter { refs[it].nodeClass == NodeClass.Variable }
        if (varPositions.isNotEmpty()) {
            try {
                val readValueIds = varPositions.flatMap { i ->
                    listOf(
                        ReadValueId(nids[i], AttributeId.DataType.uid(), null, QualifiedName.NULL_VALUE),
                        ReadValueId(nids[i], AttributeId.ValueRank.uid(), null, QualifiedName.NULL_VALUE)
                    )
                }
                val results = c().read(0.0, TimestampsToReturn.Neither, readValueIds).results
                if (results != null) {
                    rows.forEachIndexed { i, row ->
                        val pos = varPositions.indexOf(i)
                        if (pos < 0) return@forEachIndexed
                        val typeDv = results.getOrNull(pos * 2) ?: return@forEachIndexed
                        val rankDv = results.getOrNull(pos * 2 + 1)
                        val rank = rankDv?.value?.value as? Int
                        dataTypeName(typeDv)?.let { row["dataType"] = if (rank != null && rank >= 0) "$it[]" else it }
                        if (rank != null) row["valueRank"] = rank.toString()
                    }
                }
            } catch (e: Exception) {
                log.warn("browse type enrichment failed: {}", e.message)
            }
        }

        // Objects/Views advertise event support in their EventNotifier attribute.
        val notifierPositions = refs.indices.filter {
            refs[it].nodeClass == NodeClass.Object || refs[it].nodeClass == NodeClass.View
        }
        if (notifierPositions.isNotEmpty()) {
            try {
                val ids = notifierPositions.map { i ->
                    ReadValueId(nids[i], AttributeId.EventNotifier.uid(), null, QualifiedName.NULL_VALUE)
                }
                val results = c().read(0.0, TimestampsToReturn.Neither, ids).results
                if (results != null) {
                    rows.forEachIndexed { i, row ->
                        val pos = notifierPositions.indexOf(i)
                        if (pos < 0) return@forEachIndexed
                        val dv = results.getOrNull(pos) ?: return@forEachIndexed
                        if (dv.statusCode.isBad) return@forEachIndexed
                        val bits = when (val v = dv.value.value) {
                            is Number -> v.toInt()
                            else -> v?.toString()?.toIntOrNull()
                        }
                        if (bits != null) row["eventNotifier"] = bits.toString()
                    }
                }
            } catch (e: Exception) {
                log.warn("browse event-notifier enrichment failed: {}", e.message)
            }
        }
        // Servers may return one reference per reference type for the same child (e.g.
        // opcplc's alarm sources are both Organizes and HasEventSource children); a tree
        // shows each node once.
        return rows.distinctBy { it["nodeId"] }
    }

    /**
     * Probe each node for children with one batched Browse service call (chunked at 250,
     * Milo's default MaxNodesPerBrowse). Uses the same reference set as tree expansion
     * (Forward, HierarchicalReferences, include subtypes) so the flag exactly predicts
     * whether expanding the node will return anything. resultMask=BrowseName keeps the
     * payload minimal; maxReferences=0 (the client convenience default) avoids creating
     * server-side continuation points. Returns null on failure — the UI then falls back
     * to node-class heuristics.
     */
    private fun probeHasChildren(nids: List<NodeId>): List<Boolean>? {
        if (nids.isEmpty()) return emptyList()
        return try {
            val flags = ArrayList<Boolean>(nids.size)
            nids.chunked(HAS_CHILDREN_CHUNK).forEach { chunk ->
                val descriptions = chunk.map { nid ->
                    BrowseDescription(
                        nid,
                        BrowseDirection.Forward,
                        NodeIds.HierarchicalReferences,
                        true,
                        org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint(0),
                        org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint(BrowseResultMask.BrowseName.getValue())
                    )
                }
                c().browse(descriptions).forEach { r ->
                    flags.add(r.statusCode.isGood && (r.references?.isNotEmpty() == true))
                }
            }
            flags
        } catch (e: Exception) {
            log.warn("browse hasChildren probe failed: {}", e.message)
            null
        }
    }

    /** Resolve the DataType attribute of a DataValue to a display name, or null if unavailable. */
    private fun dataTypeName(dv: DataValue): String? {
        if (dv.statusCode.isBad) return null
        val typeId = when (val v = dv.value.value) {
            is NodeId -> v
            is ExpandedNodeId -> v.toNodeId(c().namespaceTable).orElse(NodeId.NULL_VALUE)
            else -> null
        }
        return dataTypeName(typeId)
    }

    private fun dataTypeName(typeId: NodeId?): String? {
        if (typeId == null || typeId == NodeId.NULL_VALUE) return null
        if (typeId.namespaceIndex.toInt() == 0) {
            builtinDataTypeNames[typeId.toParseableString()]?.let { return it }
        }
        // Custom type (enum, struct, ...): resolve its BrowseName from the address space.
        // Milo caches the node, so repeated lookups of the same type cost nothing.
        return try {
            c().addressSpace.getNode(typeId).browseName.name
        } catch (e: Exception) {
            log.warn("could not resolve DataType {}: {}", typeId.toParseableString(), e.message)
            typeId.toParseableString()
        }
    }

    companion object {
        /** Max nodes per batched has-children probe; Milo's default MaxNodesPerBrowse limit. */
        private const val HAS_CHILDREN_CHUNK = 250

        /** In-memory event feed bound per client; older events are counted as dropped. */
        private const val MAX_EVENT_BUFFER = 500

        /** Server-side queue per event monitored item; Milo defaults to 1 (drops bursts). */
        private const val EVENT_QUEUE_SIZE = 1000

        /** Data types for which [buildTypedArray] can build a typed backing array. */
        private val WRITABLE_SCALAR_TYPES = setOf(
            NodeIds.Boolean, NodeIds.SByte, NodeIds.Byte, NodeIds.Int16, NodeIds.UInt16,
            NodeIds.Int32, NodeIds.UInt32, NodeIds.Int64, NodeIds.UInt64,
            NodeIds.Float, NodeIds.Double, NodeIds.String
        )

        /** Namespace-0 DataType NodeIds ("i=<n>") -> display names, per OPC-UA Part 6 Table 1. */
        private val builtinDataTypeNames = mapOf(
            "i=1" to "Boolean", "i=2" to "SByte", "i=3" to "Byte", "i=4" to "Int16",
            "i=5" to "UInt16", "i=6" to "Int32", "i=7" to "UInt32", "i=8" to "Int64",
            "i=9" to "UInt64", "i=10" to "Float", "i=11" to "Double", "i=12" to "String",
            "i=13" to "DateTime", "i=14" to "Guid", "i=15" to "ByteString", "i=16" to "XmlElement",
            "i=17" to "NodeId", "i=18" to "ExpandedNodeId", "i=19" to "StatusCode",
            "i=20" to "QualifiedName", "i=21" to "LocalizedText", "i=22" to "Structure",
            "i=23" to "DataValue", "i=24" to "BaseDataType", "i=25" to "DiagnosticInfo",
            "i=26" to "Number", "i=27" to "Integer", "i=28" to "UInteger", "i=29" to "Enumeration"
        )
    }

    fun subscribeData(nodeIdStr: String, publishingIntervalMs: Long = 1000L): String {
        val nid = NodeId.parse(nodeIdStr)
        val interval = publishingIntervalMs.coerceIn(100L, 3_600_000L)
        // Re-subscribing to the same node must replace the previous subscription,
        // otherwise the old one leaks until disconnect.
        subscriptions.remove(nodeIdStr)?.let { old ->
            try { old.subscription.delete() } catch (_: Exception) {}
        }
        val sub = OpcUaSubscription(c(), interval.toDouble())
        c().addSubscription(sub)
        val item = OpcUaMonitoredItem.newDataItem(nid)
        item.setDataValueListener { _, value ->
            latestValues[nodeIdStr] = formatValue(value.value.value)
        }
        sub.addMonitoredItem(item)
        sub.create()
        try { sub.synchronizeMonitoredItems() } catch (_: Exception) {}
        subscriptions[nodeIdStr] = SubscriptionEntry(sub, interval)
        latestValues[nodeIdStr] = read(nodeIdStr)
        return nodeIdStr
    }

    fun subscriptions(): List<Map<String, String>> =
        subscriptions.entries.sortedBy { it.key }.map { (nodeId, entry) ->
            linkedMapOf(
                "nodeId" to nodeId,
                "publishingIntervalMs" to entry.publishingIntervalMs.toString(),
                "latestValue" to (latestValues[nodeId] ?: "")
            )
        }

    fun latestValue(nodeIdStr: String): String? = latestValues[nodeIdStr]

    fun unsubscribe(nodeIdStr: String) {
        subscriptions.remove(nodeIdStr)?.let { entry ->
            try { entry.subscription.delete() } catch (_: Exception) {}
        }
        latestValues.remove(nodeIdStr)
    }

    fun subscribeEvents(notifierNodeIdStr: String, publishingIntervalMs: Long = 1000L): String {
        val nid = NodeId.parse(notifierNodeIdStr)
        val key = nid.toParseableString()
        require(publishingIntervalMs in 100L..3_600_000L) {
            "publishing interval must be between 100 and 3600000 ms"
        }
        val interval = publishingIntervalMs

        // No client-side EventNotifier gate: the attribute is advisory and some servers
        // (opcplc deterministic alarms) deliver events from nodes that report 0. The
        // server's monitored-item status is the ground truth and is surfaced below.
        eventSubscriptions.remove(key)?.let { old ->
            try { old.subscription.delete() } catch (_: Exception) {}
        }

        val declared = declaredEventTypes(key)
        val received = AtomicLong(0)
        val sub = OpcUaSubscription(c(), interval.toDouble())
        c().addSubscription(sub)
        val item = OpcUaMonitoredItem.newEventItem(nid, standardEventFilter())
        // Default queue size is 1: bursts and the condition refresh below would overflow
        // and silently drop events.
        item.setQueueSize(Unsigned.uint(EVENT_QUEUE_SIZE))
        item.setEventValueListener { _, values -> recordEvent(key, values, received) }
        sub.addMonitoredItem(item)
        try {
            sub.create()
            try {
                sub.synchronizeMonitoredItems()
            } catch (_: Exception) {
                // The per-item status below explains the failure.
            }
            val status = item.getCreateResult().orElse(null)
            if (status == null || status.isBad) {
                throw IllegalStateException(
                    "Server rejected the event subscription for '$key': ${status ?: "no status returned"}"
                )
            }
        } catch (e: Exception) {
            try { sub.delete() } catch (_: Exception) {}
            throw e
        }
        eventSubscriptions[key] = EventSubscriptionEntry(sub, interval, received, declared)

        // Replay current conditions (ConditionRefresh), like other OPC-UA clients do, so
        // alarms that changed before this subscription are visible. Unsupported servers
        // (or a non-condition notifier) answer with a status we just log.
        conditionRefresh(sub)
        return key
    }

    /** Ask the server to resend current conditions for this subscription. Best effort. */
    private fun conditionRefresh(sub: OpcUaSubscription) {
        val subscriptionId = sub.subscriptionId.orElse(null) ?: return
        try {
            val request = CallMethodRequest(
                NodeIds.ConditionType,
                NodeIds.ConditionType_ConditionRefresh,
                arrayOf(Variant(subscriptionId))
            )
            val result = c().call(listOf(request)).results?.firstOrNull()
            if (result == null || result.statusCode.isBad) {
                log.info("condition refresh for subscription {}: {}", subscriptionId, result?.statusCode)
            }
        } catch (e: Exception) {
            log.info("condition refresh for subscription {} failed: {}", subscriptionId, hamilcar.Logging.reason(e))
        }
    }

    fun eventSubscriptions(): List<ClientEventSubscription> =
        eventSubscriptions.entries.sortedBy { it.key }.map { (nodeId, entry) ->
            ClientEventSubscription(
                notifierNodeId = nodeId,
                publishingIntervalMs = entry.publishingIntervalMs,
                eventCount = entry.received.get(),
                declaredEventTypes = entry.declaredEventTypes
            )
        }

    fun unsubscribeEvents(notifierNodeIdStr: String) {
        eventSubscriptions.remove(notifierNodeIdStr)?.let { entry ->
            try { entry.subscription.delete() } catch (_: Exception) {}
        }
    }

    fun eventsSince(since: Long, limit: Int = 200): ClientEventBatch = synchronized(eventLock) {
        val capped = limit.coerceIn(1, 1000)
        val events = eventBuffer.asSequence()
            .filter { it.sequence > since }
            .take(capped)
            .toList()
        ClientEventBatch(
            events = events,
            cursor = events.lastOrNull()?.sequence ?: since,
            dropped = droppedEvents
        )
    }

    fun clearEvents() {
        synchronized(eventLock) {
            eventBuffer.clear()
            droppedEvents = 0
        }
    }

    /**
     * EventTypes declared by the notifier's ObjectType (and its supertypes) via
     * GeneratesEvent/AlwaysGeneratesEvent. Empty when the server publishes no
     * declaration; callers must fall back to an unfiltered BaseEventType subscription.
     */
    fun declaredEventTypes(notifierNodeIdStr: String): List<EventTypeInfo> {
        return try {
            val nid = NodeId.parse(notifierNodeIdStr)
            val types = LinkedHashSet<NodeId>()
            val pending = ArrayDeque<NodeId>()
            browseRefs(nid, NodeIds.HasTypeDefinition, BrowseDirection.Forward, false)
                .mapNotNull { ref -> ref.nodeId.toNodeId(c().namespaceTable).orElse(null) }
                .forEach { pending.add(it) }
            while (pending.isNotEmpty() && types.size < 32) {
                val typeId = pending.removeFirst()
                if (!types.add(typeId)) continue
                browseRefs(typeId, NodeIds.HasSubtype, BrowseDirection.Inverse, false)
                    .mapNotNull { ref -> ref.nodeId.toNodeId(c().namespaceTable).orElse(null) }
                    .forEach { pending.add(it) }
            }

            val declared = LinkedHashMap<String, EventTypeInfo>()
            for (typeId in types) {
                for (ref in browseRefs(typeId, NodeIds.GeneratesEvent, BrowseDirection.Forward, true)) {
                    val target = ref.nodeId.toNodeId(c().namespaceTable).orElse(null) ?: continue
                    val key = target.toParseableString()
                    declared.putIfAbsent(
                        key,
                        EventTypeInfo(key, ref.browseName?.name?.takeIf { it.isNotBlank() } ?: key)
                    )
                }
            }
            declared.values.toList()
        } catch (e: Exception) {
            log.warn("event type discovery failed for {}: {}", notifierNodeIdStr, e.message)
            emptyList()
        }
    }

    private fun browseRefs(
        nodeId: NodeId,
        referenceType: NodeId,
        direction: BrowseDirection,
        includeSubtypes: Boolean
    ): List<ReferenceDescription> {
        val desc = BrowseDescription(
            nodeId,
            direction,
            referenceType,
            includeSubtypes,
            org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint(0),
            org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint(
                BrowseResultMask.BrowseName.getValue()
            )
        )
        return c().browse(desc).references?.toList() ?: emptyList()
    }

    private fun standardEventFilter(): EventFilter {
        val paths = listOf(
            arrayOf("EventId"),
            arrayOf("EventType"),
            arrayOf("SourceNode"),
            arrayOf("SourceName"),
            arrayOf("Time"),
            arrayOf("ReceiveTime"),
            arrayOf("Message"),
            arrayOf("Severity"),
            arrayOf("ConditionName"),
            arrayOf("ActiveState"),
            arrayOf("ActiveState", "Id"),
            arrayOf("AckedState"),
            arrayOf("AckedState", "Id"),
            arrayOf("Retain")
        )
        val fields = paths.map { path ->
            SimpleAttributeOperand(
                NodeIds.BaseEventType,
                path.map { QualifiedName(0, it) }.toTypedArray(),
                AttributeId.Value.uid(),
                null
            )
        }.toTypedArray()
        return EventFilter(fields, ContentFilter(emptyArray()))
    }

    private fun recordEvent(notifierNodeId: String, values: Array<Variant>, received: AtomicLong) {
        try {
            received.incrementAndGet()
            val event = mapEvent(notifierNodeId, values)
            synchronized(eventLock) {
                eventSequence += 1
                eventBuffer.addLast(event.copy(sequence = eventSequence))
                while (eventBuffer.size > MAX_EVENT_BUFFER) {
                    eventBuffer.removeFirst()
                    droppedEvents += 1
                }
            }
        } catch (e: Exception) {
            log.warn("could not decode event from {}: {}", notifierNodeId, e.message)
        }
    }

    private fun mapEvent(notifierNodeId: String, values: Array<Variant>): ClientEvent {
        fun at(index: Int): Any? = values.getOrNull(index)?.value
        return ClientEvent(
            sequence = 0,
            receivedAt = Instant.now().toString(),
            notifierNodeId = notifierNodeId,
            eventId = when (val id = at(0)) {
                is ByteString -> if (id.isNull) null else Base64.getEncoder().encodeToString(id.bytes())
                else -> eventText(id)
            },
            eventType = eventNodeId(at(1)),
            sourceNode = eventNodeId(at(2)),
            sourceName = eventText(at(3)),
            time = (at(4) as? DateTime)?.takeIf { it.isNotNull }?.toIso8601String(),
            severity = eventInt(at(7)),
            message = eventText(at(6)),
            conditionName = eventText(at(8)),
            active = eventBoolean(at(10)),
            activeText = eventText(at(9)),
            acked = eventBoolean(at(12)),
            ackedText = eventText(at(11)),
            retain = eventBoolean(at(13))
        )
    }

    private fun eventNodeId(value: Any?): String? = when (value) {
        null -> null
        is NodeId -> value.toParseableString()
        is ExpandedNodeId -> value.toNodeId(c().namespaceTable)
            .map { it.toParseableString() }.orElse(value.toParseableString())
        else -> value.toString()
    }

    private fun eventText(value: Any?): String? = when (value) {
        null -> null
        is LocalizedText -> value.text?.takeIf { it.isNotEmpty() }
        else -> value.toString().takeIf { it.isNotEmpty() }
    }

    private fun eventBoolean(value: Any?): Boolean? = when (value) {
        is Boolean -> value
        is Number -> value.toInt() != 0
        else -> value?.toString()?.toBooleanStrictOrNull()
    }

    private fun eventInt(value: Any?): Int = when (value) {
        is Number -> value.toInt()
        else -> value?.toString()?.toIntOrNull() ?: 0
    }

    /** Read the method's InputArguments property; empty when it has no signature. */
    private fun inputArguments(methodNodeIdStr: String): List<Argument> {
        val methodId = NodeId.parse(methodNodeIdStr)
        val desc = BrowseDescription(
            methodId,
            BrowseDirection.Forward,
            NodeIds.HierarchicalReferences,
            true,
            org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint(0),
            org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint(BrowseResultMask.BrowseName.getValue())
        )
        val ref = c().browse(listOf(desc)).firstOrNull()?.references
            ?.firstOrNull { it.browseName.name == "InputArguments" }
            ?: return emptyList()
        val inputId = ref.nodeId.toNodeIdOrThrow(c().namespaceTable)
        val dv = c().readValue(0.0, TimestampsToReturn.Neither, inputId)
        if (dv.statusCode.isBad) throw RuntimeException("Read InputArguments failed: ${dv.statusCode}")
        val raw = dv.value.value
        if (raw !is Array<*>) return emptyList()
        return raw.mapNotNull {
            when (it) {
                is Argument -> it
                is ExtensionObject -> it.decode(c().getStaticEncodingContext()) as? Argument
                else -> null
            }
        }
    }

    fun methodArguments(methodNodeIdStr: String): List<Map<String, String>> =
        inputArguments(methodNodeIdStr).map { arg ->
            val typeName = dataTypeName(arg.getDataType()) ?: arg.getDataType().toParseableString()
            val rank = arg.getValueRank() ?: -1
            linkedMapOf(
                "name" to arg.getName(),
                "dataType" to if (rank >= 0) "$typeName[]" else typeName,
                "valueRank" to rank.toString(),
                "description" to (arg.getDescription()?.text ?: "")
            )
        }

    fun callMethod(objectNodeIdStr: String, methodNodeIdStr: String, args: List<JsonElement>): List<String> {
        val obj = NodeId.parse(objectNodeIdStr)
        val method = NodeId.parse(methodNodeIdStr)
        val signature = inputArguments(methodNodeIdStr)
        if (signature.isNotEmpty() && args.size != signature.size) {
            throw RuntimeException("Method expects ${signature.size} argument(s), got ${args.size}")
        }
        val inputs = args.mapIndexed { i, el ->
            val arg = signature.getOrNull(i)
            Variant(jsonToValue(el, arg?.getDataType(), arg?.getValueRank() ?: -1))
        }.toTypedArray()
        val req = org.eclipse.milo.opcua.stack.core.types.structured.CallMethodRequest(obj, method, inputs)
        val resp = c().call(listOf(req))
        val arr = resp.getResults() ?: return emptyList()
        val r = arr.firstOrNull() ?: return emptyList()
        if (r.getStatusCode().isBad) throw RuntimeException("Call failed: ${r.getStatusCode()}")
        val outs = r.getOutputArguments() ?: emptyArray()
        return outs.map { formatValue(it?.value) }
    }

    private fun jsonToValue(el: JsonElement, dataType: NodeId?, valueRank: Int): Any? {
        if (el is JsonNull) return null
        if (valueRank >= 0) {
            val items = el.jsonArray
            val cls = backingClass(dataType, items.firstOrNull())
            val array = java.lang.reflect.Array.newInstance(cls, items.size)
            items.forEachIndexed { i, item ->
                java.lang.reflect.Array.set(array, i, scalarValue(item, dataType))
            }
            return array
        }
        return scalarValue(el, dataType)
    }

    private fun scalarValue(el: JsonElement, dataType: NodeId?): Any? {
        val p = el.jsonPrimitive
        return when (dataType) {
            NodeIds.Boolean -> p.boolean
            NodeIds.SByte, NodeIds.Byte -> p.content.toByte()
            NodeIds.Int16 -> p.content.toShort()
            NodeIds.UInt16 -> org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ushort(p.content.toInt())
            NodeIds.Int32 -> p.content.toInt()
            NodeIds.UInt32 -> org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint(p.content.toLong())
            NodeIds.Int64 -> p.content.toLong()
            NodeIds.UInt64 -> org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ulong(p.content.toLong())
            NodeIds.Float -> p.content.toFloat()
            NodeIds.Double -> p.content.toDouble()
            NodeIds.String -> p.content
            else -> when {
                p.isString -> p.content
                p.content.equals("true", true) -> true
                p.content.equals("false", true) -> false
                p.content.toIntOrNull() != null -> p.content.toInt()
                p.content.toLongOrNull() != null -> p.content.toLong()
                p.content.toDoubleOrNull() != null -> p.content.toDouble()
                else -> p.content
            }
        }
    }

    private fun backingClass(dataType: NodeId?, sample: JsonElement?): Class<*> = when (dataType) {
        NodeIds.Boolean -> java.lang.Boolean::class.java
        NodeIds.SByte, NodeIds.Byte -> java.lang.Byte::class.java
        NodeIds.Int16 -> java.lang.Short::class.java
        NodeIds.UInt16 -> org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.UShort::class.java
        NodeIds.Int32 -> java.lang.Integer::class.java
        NodeIds.UInt32 -> org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.UInteger::class.java
        NodeIds.Int64 -> java.lang.Long::class.java
        NodeIds.UInt64 -> org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.ULong::class.java
        NodeIds.Float -> java.lang.Float::class.java
        NodeIds.Double -> java.lang.Double::class.java
        NodeIds.String -> java.lang.String::class.java
        else -> when {
            sample is JsonPrimitive && sample.isString -> java.lang.String::class.java
            sample is JsonPrimitive && sample.content.toIntOrNull() != null -> java.lang.Integer::class.java
            sample is JsonPrimitive && sample.content.toDoubleOrNull() != null -> java.lang.Double::class.java
            sample is JsonPrimitive && sample.booleanOrNull != null -> java.lang.Boolean::class.java
            else -> Any::class.java
        }
    }

    private fun formatValue(value: Any?): String = when (value) {
        null -> "null"
        is Array<*> -> "[" + value.joinToString(", ") { formatValue(it) } + "]"
        is ExtensionObject -> when (val decoded = decodeExtensionObject(value)) {
            null -> "null"
            is Argument -> formatArgument(decoded)
            else -> decoded.toString()
        }
        else -> value.toString()
    }

    private fun decodeExtensionObject(value: ExtensionObject): Any? =
        try {
            value.decode(c().getStaticEncodingContext())
        } catch (_: Exception) {
            try { value.decode(c().getDynamicEncodingContext()) } catch (_: Exception) { null }
        }

    private fun formatArgument(arg: Argument): String {
        val type = dataTypeName(arg.getDataType()) ?: arg.getDataType().toParseableString()
        val rank = arg.getValueRank() ?: -1
        return "${arg.getName()}: " + if (rank >= 0) "$type[]" else type
    }

    fun diagnostics(): Map<String, String> = mapOf(
        "connected" to (client != null).toString(),
        "endpoint" to dbConfig.endpoint
    )

    private fun parseValue(s: String): Any? = try {
        when {
            s.equals("true", true) -> true
            s.equals("false", true) -> false
            s.toIntOrNull() != null -> s.toInt()
            s.toLongOrNull() != null -> s.toLong()
            s.toDoubleOrNull() != null -> s.toDouble()
            else -> s
        }
    } catch (_: Exception) { s }
}