package hamilcar.model

import kotlinx.serialization.Serializable

@Serializable
data class EndpointInfo(
    val endpointUrl: String,
    val securityPolicyUri: String,
    val securityMode: String
)

@Serializable
data class EndpointConfigDto(
    val securityPolicyUri: String,
    val securityMode: String,
    val path: String
)

@Serializable
data class EndpointSummary(
    val addresses: List<String>,
    val configs: List<EndpointConfigDto>,
    /** Port the server actually bound (from a live endpoint URL); null when stopped. */
    val port: Int? = null
)

@Serializable
data class ServerConfig(
    val id: Int = 1,
    val name: String = "default",
    val port: Int = 4840,
    val security: String = "{}",
    val namespaces: String = """{"folders":{},"vars":{},"methods":{}}""",
    val status: String = "created",
    val errorText: String? = null,
    val alarms: String = "{}",
    val createdAt: String? = null,
    val updatedAt: String? = null
)

@Serializable
data class ClientConfig(
    val name: String = "",
    val endpoint: String = "",
    val config: String = "{}",
    val status: String = "created",
    val lastError: String? = null,
    /** Created and owned by Hamilcar: mirrors the embedded server, cannot be edited or deleted. */
    val managed: Boolean = false,
    val createdAt: String? = null,
    val updatedAt: String? = null
)

@Serializable
data class LogEntry(
    val id: Long = 0,
    val target: String = "",
    val level: String = "",
    val message: String = "",
    val createdAt: String? = null
)

@Serializable
data class DiagnosticsResponse(
    val running: Boolean = false,
    val startedAt: String? = null
)

@Serializable
data class OkResponse(val ok: Boolean = true, val reason: String? = null)

@Serializable
data class ServerStateResponse(
    val running: Boolean,
    val diagnostics: DiagnosticsResponse,
    val db: ServerConfig
)

@Serializable
data class ServerPresetSummary(
    val name: String,
    val builtIn: Boolean = false,
    val updatedAt: String? = null
)

@Serializable
data class ServerPreset(
    val name: String,
    val port: Int,
    val security: String,
    val namespaces: String,
    val alarms: String,
    val builtIn: Boolean = false,
    val createdAt: String? = null,
    val updatedAt: String? = null
)

@Serializable
data class PresetApplyResponse(
    val ok: Boolean = true,
    val restarted: Boolean = false,
    val reason: String? = null
)

@Serializable
data class EventTypeInfo(
    val nodeId: String,
    val browseName: String
)

@Serializable
data class ClientEvent(
    val sequence: Long,
    val receivedAt: String,
    val notifierNodeId: String,
    val eventId: String? = null,
    val eventType: String? = null,
    val sourceNode: String? = null,
    val sourceName: String? = null,
    val time: String? = null,
    val severity: Int = 0,
    val message: String? = null,
    val conditionName: String? = null,
    val active: Boolean? = null,
    val activeText: String? = null,
    val acked: Boolean? = null,
    val ackedText: String? = null,
    val retain: Boolean? = null
)

@Serializable
data class ClientEventBatch(
    val events: List<ClientEvent>,
    val cursor: Long,
    val dropped: Long = 0
)

@Serializable
data class ClientEventSubscription(
    val notifierNodeId: String,
    val publishingIntervalMs: Long,
    val eventCount: Long,
    val declaredEventTypes: List<EventTypeInfo> = emptyList()
)
