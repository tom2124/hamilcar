package hamilcar.server

import kotlinx.serialization.json.*
import org.eclipse.milo.opcua.sdk.core.AccessLevel
import org.eclipse.milo.opcua.sdk.core.ValueRank
import org.eclipse.milo.opcua.sdk.server.ManagedNamespaceWithLifecycle
import org.eclipse.milo.opcua.sdk.server.OpcUaServer
import org.eclipse.milo.opcua.sdk.server.nodes.UaFolderNode
import org.eclipse.milo.opcua.sdk.server.nodes.UaMethodNode
import org.eclipse.milo.opcua.sdk.server.nodes.UaVariableNode
import org.eclipse.milo.opcua.sdk.server.nodes.filters.AttributeFilter
import org.eclipse.milo.opcua.sdk.server.nodes.filters.AttributeFilterContext
import org.eclipse.milo.opcua.stack.core.AttributeId
import org.eclipse.milo.opcua.stack.core.NodeIds
import org.eclipse.milo.opcua.stack.core.types.builtin.*
import org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned
import org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.UInteger
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.random.Random

class HamilcarNamespace(
    server: OpcUaServer,
    namespaceUri: String,
    private val modelJson: String,
    private val alarmsJson: String,
    private val onValueWritten: (String, String) -> Unit
) : ManagedNamespaceWithLifecycle(server, namespaceUri) {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)
    private val folderNodes = mutableMapOf<String, UaFolderNode>()
    private val variableNodes = mutableMapOf<String, UaVariableNode>()
    private val alarms = mutableListOf<org.eclipse.milo.opcua.sdk.server.conditions.ExclusiveLevelAlarm>()
    private val alarmSources = mutableListOf<org.eclipse.milo.opcua.sdk.server.nodes.UaVariableNode>()
    private var simulationFuture: java.util.concurrent.ScheduledFuture<*>? = null

    private data class SimVariable(
        val node: UaVariableNode,
        val baseType: String,
        val spec: SimFunctionSpec,
        var lastBucket: Long = -1
    )

    private val simulated = mutableListOf<SimVariable>()
    private val simRandom = Random.Default
    private val suppressHistory = ThreadLocal.withInitial { false }
    private val simStartNanos = System.nanoTime()
    private var nextAlarmSecond = 1.0

    init {
        lifecycleManager.addStartupTask { createNodes() }
        lifecycleManager.addLifecycle(object : org.eclipse.milo.opcua.sdk.server.Lifecycle {
            override fun startup() {
                try { registerEventNotifier(folderNodes[""]!!) } catch (e: Exception) { log.warn("registerEventNotifier failed: {}", e.message) }
                simulationFuture = server.scheduledExecutorService.scheduleAtFixedRate(
                    { simulate() }, 100, 100, java.util.concurrent.TimeUnit.MILLISECONDS
                )
            }
            override fun shutdown() {
                simulationFuture?.cancel(false)
                for (a in alarms) {
                    try { server.conditionManager.unregister(a) } catch (_: Exception) {}
                }
            }
        })
    }

    private fun createNodes() {
        val rootFolder = UaFolderNode(
            nodeContext,
            newNodeId("Hamilcar"),
            newQualifiedName("Hamilcar"),
            LocalizedText.english("Hamilcar")
        )
        getNodeManager().addNode(rootFolder)
        rootFolder.addReference(
            org.eclipse.milo.opcua.sdk.core.Reference(
                rootFolder.nodeId, NodeIds.Organizes, NodeIds.ObjectsFolder.expanded(), false
            )
        )
        folderNodes.clear()
        folderNodes[""] = rootFolder
        simulated.clear()

        val model = try {
            Json.parseToJsonElement(modelJson).jsonObject
        } catch (e: Exception) {
            log.warn("Failed to parse namespace model: {}", e.message)
            JsonObject(emptyMap())
        }

        // Folders
        val folders = model["folders"]?.jsonObject
        if (folders != null) {
            for ((path, desc) in folders) {
                val parentPath = path.substringBeforeLast('/', "").trimEnd('/')
                val name = path.substringAfterLast('/')
                val parent = folderNodes.getOrElse(parentPath) { rootFolder }
                val folder = UaFolderNode(
                    nodeContext,
                    newNodeId(path),
                    newQualifiedName(name),
                    LocalizedText.english(desc.jsonPrimitive.contentOrNull ?: name)
                )
                getNodeManager().addNode(folder)
                parent.addOrganizes(folder)
                folderNodes[path] = folder
            }
        }

        // Variables
        val vars = model["vars"]?.jsonObject
        if (vars != null) {
            for ((path, spec) in vars) {
                val specObj = spec.jsonObject
                val typeStr = specObj["type"]?.jsonPrimitive?.content ?: "double"
                val functionText = specObj["function"]?.jsonPrimitive?.contentOrNull
                // The function replaces the static value; ignore a stale initial.
                val initial = if (functionText.isNullOrBlank()) specObj["initial"] else null
                val desc = specObj["description"]?.jsonPrimitive?.contentOrNull ?: path.substringAfterLast('/')
                val isArray = typeStr.endsWith("[]")
                val baseType = typeStr.removeSuffix("[]")
                val typeId = typeNodeId(baseType)
                val parentPath = path.substringBeforeLast('/', "").trimEnd('/')
                val name = path.substringAfterLast('/')
                val parent = folderNodes.getOrElse(parentPath) { rootFolder }

                val node = UaVariableNode.UaVariableNodeBuilder(nodeContext)
                    .setNodeId(newNodeId(path))
                    .setAccessLevel(AccessLevel.READ_WRITE)
                    .setUserAccessLevel(AccessLevel.READ_WRITE)
                    .setBrowseName(newQualifiedName(name))
                    .setDisplayName(LocalizedText.english(desc))
                    .setDataType(typeId)
                    .setTypeDefinition(NodeIds.BaseDataVariableType)
                    .apply {
                        if (isArray) setValueRank(ValueRank.OneDimension.getValue())
                    }
                    .build()

                node.setValue(DataValue(Variant(toVariantValue(baseType, initial, isArray))))
                node.filterChain.addLast(HistoryFilter(path, onValueWritten))
                getNodeManager().addNode(node)
                parent.addOrganizes(node)
                variableNodes[path] = node

                if (!isArray && !functionText.isNullOrBlank()) {
                    registerSimulation(path, node, baseType, functionText)
                }
            }
        }

        // Alarms
        createAlarms()

        // Methods
        val methods = model["methods"]?.jsonObject
        if (methods != null) {
            for ((path, spec) in methods) {
                val specObj = spec.jsonObject
                val desc = specObj["description"]?.jsonPrimitive?.contentOrNull ?: path.substringAfterLast('/')
                val name = path.substringAfterLast('/')
                val parentPath = path.substringBeforeLast('/', "").trimEnd('/')
                val parent = folderNodes.getOrElse(parentPath) { rootFolder }

                val methodNode = UaMethodNode.builder(nodeContext)
                    .setNodeId(newNodeId(path))
                    .setBrowseName(newQualifiedName(name))
                    .setDisplayName(LocalizedText.english(desc))
                    .build()

                val params = specObj["params"]?.jsonArray?.mapNotNull { p ->
                    val o = p.jsonObject
                    val paramName = o["name"]?.jsonPrimitive?.contentOrNull?.trim() ?: ""
                    if (paramName.isEmpty()) return@mapNotNull null
                    val paramType = o["type"]?.jsonPrimitive?.contentOrNull ?: "string"
                    val paramDesc = o["description"]?.jsonPrimitive?.contentOrNull ?: paramName
                    org.eclipse.milo.opcua.stack.core.types.structured.Argument(
                        paramName,
                        typeNodeId(paramType.removeSuffix("[]")),
                        if (paramType.endsWith("[]")) ValueRank.OneDimension.getValue() else ValueRank.Scalar.getValue(),
                        emptyArray<UInteger>(),
                        LocalizedText.english(paramDesc)
                    )
                } ?: emptyList()
                if (params.isNotEmpty()) methodNode.setInputArguments(params.toTypedArray())

                // Testing-server semantics: echo the typed inputs back as outputs.
                methodNode.setInvocationHandler { _, request ->
                    org.eclipse.milo.opcua.stack.core.types.structured.CallMethodResult(
                        org.eclipse.milo.opcua.stack.core.types.builtin.StatusCode(org.eclipse.milo.opcua.stack.core.StatusCodes.Good),
                        emptyArray<org.eclipse.milo.opcua.stack.core.types.builtin.StatusCode>(),
                        emptyArray<org.eclipse.milo.opcua.stack.core.types.builtin.DiagnosticInfo>(),
                        request.getInputArguments()
                    )
                }

                getNodeManager().addNode(methodNode)
                methodNode.addReference(
                    org.eclipse.milo.opcua.sdk.core.Reference(
                        methodNode.nodeId, NodeIds.HasComponent,
                        parent.nodeId.expanded(), false
                    )
                )
            }
        }
    }

    fun addVariableNode(path: String, type: String, initialJson: kotlinx.serialization.json.JsonElement?): String {
        val isArray = type.endsWith("[]")
        val baseType = type.removeSuffix("[]")
        val typeId = typeNodeId(baseType)
        val name = path.substringAfterLast('/')
        val parentPath = path.substringBeforeLast('/', "").trimEnd('/')
        val parent = folderNodes.getOrElse(parentPath) { folderNodes[""]!! }
        val node = UaVariableNode.UaVariableNodeBuilder(nodeContext)
            .setNodeId(newNodeId(path))
            .setAccessLevel(AccessLevel.READ_WRITE)
            .setUserAccessLevel(AccessLevel.READ_WRITE)
            .setBrowseName(newQualifiedName(name))
            .setDisplayName(LocalizedText.english(name))
            .setDataType(typeId)
            .setTypeDefinition(NodeIds.BaseDataVariableType)
            .apply { if (isArray) setValueRank(ValueRank.OneDimension.getValue()) }
            .build()
        node.setValue(DataValue(Variant(toVariantValue(baseType, initialJson, isArray))))
        node.filterChain.addLast(HistoryFilter(path, onValueWritten))
        getNodeManager().addNode(node)
        parent.addOrganizes(node)
        return path
    }

    fun removeNode(path: String): Boolean {
        val nid = newNodeId(path)
        return getNodeManager().removeNode(nid).isPresent
    }

    private fun typeNodeId(type: String): NodeId = when (type) {
        "double" -> NodeIds.Double
        "float" -> NodeIds.Float
        "int16" -> NodeIds.Int16
        "uint16" -> NodeIds.UInt16
        "int", "int32" -> NodeIds.Int32
        "uint", "uint32" -> NodeIds.UInt32
        "long", "int64" -> NodeIds.Int64
        "uint64" -> NodeIds.UInt64
        "byte" -> NodeIds.Byte
        "sbyte" -> NodeIds.SByte
        "bool", "boolean" -> NodeIds.Boolean
        "string" -> NodeIds.String
        else -> NodeIds.BaseDataType
    }

    private fun toVariantValue(baseType: String, initial: JsonElement?, isArray: Boolean): Any? {
        if (initial == null) return null
        if (isArray) {
            val arr = initial.jsonArray
            val cls = when (baseType) {
                "double" -> Double::class.java
                "float" -> Float::class.java
                "int16" -> Short::class.java
                "uint16" -> org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.UShort::class.java
                "int", "int32" -> Int::class.java
                "uint", "uint32" -> org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.UInteger::class.java
                "long", "int64" -> Long::class.java
                "uint64" -> org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.ULong::class.java
                "byte" -> org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.UByte::class.java
                "sbyte" -> Byte::class.java
                "bool", "boolean" -> Boolean::class.java
                "string" -> String::class.java
                else -> Any::class.java
            }
            val a = java.lang.reflect.Array.newInstance(cls, arr.size)
            arr.forEachIndexed { i, e ->
                java.lang.reflect.Array.set(a, i, scalarValue(baseType, e))
            }
            return a
        }
        return scalarValue(baseType, initial)
    }

    private fun scalarValue(baseType: String, e: JsonElement): Any? = when (baseType) {
        "double" -> e.jsonPrimitive.content.toDouble()
        "float" -> e.jsonPrimitive.content.toFloat()
        "int16" -> e.jsonPrimitive.content.toShort()
        "uint16" -> Unsigned.ushort(e.jsonPrimitive.content)
        "int", "int32" -> e.jsonPrimitive.content.toInt()
        "uint", "uint32" -> Unsigned.uint(e.jsonPrimitive.content)
        "long", "int64" -> e.jsonPrimitive.content.toLong()
        "uint64" -> Unsigned.ulong(e.jsonPrimitive.content)
        "byte" -> Unsigned.ubyte(e.jsonPrimitive.content)
        "sbyte" -> e.jsonPrimitive.content.toByte()
        "bool", "boolean" -> e.jsonPrimitive.boolean
        "string" -> e.jsonPrimitive.content
        else -> e.jsonPrimitive.content
    }

    private fun registerSimulation(path: String, node: UaVariableNode, baseType: String, expression: String) {
        try {
            val spec = Simulation.parseForType(baseType, expression)
            val sim = SimVariable(node, baseType, spec)
            simulated.add(sim)
            applySimulation(sim, 0.0)
            log.info("Simulating {} with {}", path, expression)
        } catch (e: Exception) {
            log.warn("Simulation for '{}' ignored: {}", path, e.message)
        }
    }

    private fun applySimulation(sim: SimVariable, elapsedSeconds: Double) {
        val spec = sim.spec
        if (spec.name == "random" || spec.name == "randOf") {
            val bucket = (elapsedSeconds / spec.period).toLong()
            if (bucket == sim.lastBucket) return
            sim.lastBucket = bucket
        }
        when (spec.name) {
            "random" -> writeSimulation(sim, simulatedNumber(sim.baseType, Simulation.randomValue(spec, simRandom)))
            "randOf" -> writeSimulation(sim, scalarValue(sim.baseType, Simulation.choiceValue(spec, simRandom)))
            else -> writeSimulation(sim, simulatedNumber(sim.baseType, Simulation.waveformValue(spec, elapsedSeconds)))
        }
    }

    private fun writeSimulation(sim: SimVariable, value: Any?) {
        suppressHistory.set(true)
        try {
            sim.node.setValue(DataValue(Variant(value)))
        } finally {
            suppressHistory.remove()
        }
    }

    private fun simulatedNumber(baseType: String, value: Double): Any = when (baseType) {
        "double" -> value
        "float" -> value.toFloat()
        "int16" -> value.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        "uint16" -> Unsigned.ushort(value.roundToInt().coerceIn(0, 65535))
        "int", "int32" -> value.roundToInt()
        "uint", "uint32" -> Unsigned.uint(value.roundToLong().coerceIn(0, 0xFFFFFFFFL))
        "long", "int64" -> value.roundToLong()
        "uint64" -> Unsigned.ulong(value.roundToLong())
        "byte" -> Unsigned.ubyte(value.roundToInt().coerceIn(0, 255))
        "sbyte" -> value.roundToInt().coerceIn(Byte.MIN_VALUE.toInt(), Byte.MAX_VALUE.toInt()).toByte()
        else -> throw IllegalArgumentException("type '$baseType' cannot be simulated numerically")
    }

    private fun createAlarms() {
        val alarmsObj = try {
            Json.parseToJsonElement(alarmsJson).jsonObject
        } catch (_: Exception) { return }
        for ((sourcePath, spec) in alarmsObj) {
            if (sourcePath.startsWith("_")) continue
            val srcNode = variableNodes[sourcePath]
            if (srcNode == null) {
                log.warn("Alarm source '{}' is not a configured variable; alarm skipped", sourcePath)
                continue
            }
            val specObj = spec.jsonObject
            val type = specObj["type"]?.jsonPrimitive?.content ?: "exclusive-level"
            if (type != "exclusive-level") {
                log.warn("Unsupported alarm type '{}' for '{}'; alarm skipped", type, sourcePath)
                continue
            }
            try {
                val alarm = org.eclipse.milo.opcua.sdk.server.conditions.ExclusiveLevelAlarm.create(
                    nodeContext,
                    { b ->
                        b.nodeId(newNodeId("Alarms/${sourcePath.replace('/', '_')}Alarm"))
                            .browseName(newQualifiedName(sourcePath.substringAfterLast('/') + "Alarm"))
                            .conditionSource(folderNodes[""]!!)
                            .inputNode(srcNode.nodeId)
                        specObj["highHighLimit"]?.jsonPrimitive?.content?.toDoubleOrNull()?.let { lim ->
                            val sev = org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ushort(
                                specObj["highHighSeverity"]?.jsonPrimitive?.content?.toIntOrNull() ?: 800)
                            b.highHighLimit(lim, sev)
                        }
                        specObj["highLimit"]?.jsonPrimitive?.content?.toDoubleOrNull()?.let { lim ->
                            val sev = org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ushort(
                                specObj["highSeverity"]?.jsonPrimitive?.content?.toIntOrNull() ?: 600)
                            b.highLimit(lim, sev)
                        }
                        specObj["lowLimit"]?.jsonPrimitive?.content?.toDoubleOrNull()?.let { lim ->
                            val sev = org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ushort(
                                specObj["lowSeverity"]?.jsonPrimitive?.content?.toIntOrNull() ?: 600)
                            b.lowLimit(lim, sev)
                        }
                        specObj["lowLowLimit"]?.jsonPrimitive?.content?.toDoubleOrNull()?.let { lim ->
                            val sev = org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.ushort(
                                specObj["lowLowSeverity"]?.jsonPrimitive?.content?.toIntOrNull() ?: 800)
                            b.lowLowLimit(lim, sev)
                        }
                        val hasHigh = specObj["highLimit"] != null || specObj["highHighLimit"] != null
                        val hasLow = specObj["lowLimit"] != null || specObj["lowLowLimit"] != null
                        specObj["deadband"]?.jsonPrimitive?.content?.toDoubleOrNull()?.let {
                            if (hasHigh) b.highDeadband(it)
                            if (hasLow) b.lowDeadband(it)
                        }
                        specObj["highDeadband"]?.jsonPrimitive?.content?.toDoubleOrNull()?.let { b.highDeadband(it) }
                        specObj["lowDeadband"]?.jsonPrimitive?.content?.toDoubleOrNull()?.let { b.lowDeadband(it) }
                        b
                    }
                )
                getServer().conditionManager.register(alarm)
                alarms.add(alarm)
                alarmSources.add(srcNode)
                log.info("Created alarm for {}", sourcePath)
            } catch (e: Exception) {
                log.warn("Failed to create alarm for {}: {}", sourcePath, e.message)
            }
        }
    }

    private fun simulate() {
        val elapsed = (System.nanoTime() - simStartNanos) / 1_000_000_000.0
        for (sim in simulated.toList()) {
            try {
                applySimulation(sim, elapsed)
            } catch (e: Exception) {
                log.debug("simulation error: {}", e.message)
            }
        }
        if (elapsed >= nextAlarmSecond) {
            while (elapsed >= nextAlarmSecond) nextAlarmSecond += 1.0
            evaluateAlarms()
        }
    }

    private fun evaluateAlarms() {
        alarms.forEachIndexed { i, alarm ->
            val src = alarmSources.getOrNull(i) ?: return@forEachIndexed
            try {
                val dv = src.value
                val v = (dv?.value?.value as? Number)?.toDouble() ?: return@forEachIndexed
                alarm.evaluate(v)
            } catch (e: Exception) {
                log.debug("alarm evaluation error: {}", e.message)
            }
        }
    }

    /** Filter that records writes to the value attribute into history. */
    private inner class HistoryFilter(
        private val nodeId: String,
        private val onWrite: (String, String) -> Unit
    ) : AttributeFilter {
        override fun writeAttribute(ctx: AttributeFilterContext, attributeId: AttributeId, value: Any?) {
            record(attributeId, value)
            ctx.writeAttribute(attributeId, value)
        }

        override fun setAttribute(ctx: AttributeFilterContext, attributeId: AttributeId, value: Any?) {
            record(attributeId, value)
            ctx.setAttribute(attributeId, value)
        }

        private fun record(attributeId: AttributeId, value: Any?) {
            if (attributeId != AttributeId.Value || suppressHistory.get()) return
            try {
                val dv = value as? DataValue
                onWrite(nodeId, dv?.value?.value?.toString() ?: value?.toString() ?: "null")
            } catch (e: Exception) {
                log.warn("history write failed for {}: {}", nodeId, e.message)
            }
        }
    }
}