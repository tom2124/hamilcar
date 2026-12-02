package hamilcar.client

import hamilcar.model.ClientConfig
import hamilcar.model.OkResponse
import hamilcar.state.ClientRepository
import hamilcar.state.LogRepository
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

object ClientManager {
    private val runtimes = ConcurrentHashMap<String, MiloClient>()
    /** Last status persisted per client, so the 1 s health poll does not spam the log. */
    private val loggedStatus = ConcurrentHashMap<String, Pair<String, String?>>()

    fun list(): List<ClientConfig> = ClientRepository.list()

    fun isConnected(name: String): Boolean = runtimes.containsKey(name)

    fun create(name: String, endpoint: String, config: String): ClientConfig {
        val managed = ClientRepository.getManaged()
        // The managed client owns the server's name (now or after the next server start).
        require(managed?.name != name && hamilcar.state.ServerRepository.get().name != name) {
            "client name '$name' is reserved for the embedded server connection"
        }
        require(ClientRepository.get(name) == null) { "client '$name' already exists" }
        return ClientRepository.create(name, endpoint, config)
    }

    fun connect(name: String): OkResponse {
        if (runtimes.containsKey(name)) return OkResponse(false, "already connected")
        val cfg = ClientRepository.get(name) ?: return OkResponse(false, "client '$name' not found")
        val mc = MiloClient(cfg)
        mc.onStatusChanged = { status, error ->
            // The poller reports every second; persist/log only real transitions.
            if (loggedStatus.put(name, status to error) != (status to error)) {
                ClientRepository.updateStatus(name, status, error)
                LogRepository.log(
                    "client/$name",
                    if (status == "running") "info" else "warn",
                    "Status: $status${error?.let { " ($it)" } ?: ""}"
                )
            }
        }
        return try {
            mc.connect()
            // The session must actually be usable: read ServerStatus before registering.
            mc.read("i=2256")
            runtimes[name] = mc
            loggedStatus[name] = "running" to null
            ClientRepository.updateStatus(name, "running", null)
            LogRepository.log("client/$name", "info", "Connected to ${cfg.endpoint}")
            OkResponse(true)
        } catch (e: Exception) {
            // Verification failed after connect(): close the session and stop the status
            // poller, otherwise an orphaned UA session survives with no runtime handle.
            try { mc.disconnect() } catch (_: Exception) {}
            val reason = hamilcar.Logging.reason(e)
            println("Client '$name' failed to connect: $reason")
            ClientRepository.updateStatus(name, "error", reason)
            LogRepository.log("client/$name", "error", "Connect failed: $reason")
            OkResponse(false, reason)
        }
    }

    fun disconnect(name: String) {
        loggedStatus.remove(name)
        runtimes.remove(name)?.disconnect()
        ClientRepository.updateStatus(name, "stopped", null)
        LogRepository.log("client/$name", "info", "Disconnected")
    }

    /** Persist event display preferences without touching connection settings. */
    fun updateEventPreferences(name: String, hideRefreshEvents: Boolean): ClientConfig {
        val cfg = ClientRepository.get(name) ?: throw IllegalArgumentException("client '$name' not found")
        val root = try {
            Json.parseToJsonElement(cfg.config).jsonObject
        } catch (_: Exception) {
            JsonObject(emptyMap())
        }
        val updated = JsonObject(root + ("hideRefreshEvents" to JsonPrimitive(hideRefreshEvents)))
        ClientRepository.updateConfig(name, updated.toString())
        return ClientRepository.get(name)!!
    }

    /** Replace a disconnected client's endpoint and connection config. */
    fun update(name: String, endpoint: String, config: String): ClientConfig {
        val existing = ClientRepository.get(name) ?: throw IllegalArgumentException("client '$name' not found")
        require(!existing.managed) {
            "client '$name' is managed by the embedded server and cannot be edited"
        }
        if (runtimes.containsKey(name)) {
            throw IllegalArgumentException("client '$name' is connected; disconnect before editing it")
        }
        val trimmedEndpoint = endpoint.trim()
        require(trimmedEndpoint.isNotEmpty()) { "endpoint is required" }
        val root = try {
            Json.parseToJsonElement(config).jsonObject
        } catch (e: Exception) {
            throw IllegalArgumentException("config is not a valid JSON object: ${e.message}")
        }
        root["securityPolicy"]?.let { policy ->
            val name = policy.jsonPrimitive.content
            hamilcar.security.SecurityPolicies.parse(name)
        }
        ClientRepository.updateConnection(name, trimmedEndpoint, root.toString())
        LogRepository.log("client/$name", "info", "Configuration updated (endpoint=$trimmedEndpoint)")
        return ClientRepository.get(name)!!
    }

    fun read(name: String, nodeId: String): String =
        try {
            val value = runtime(name).read(nodeId)
            LogRepository.log("client/$name", "info", "Read $nodeId = $value")
            value
        } catch (e: Exception) {
            fail(name, "Read $nodeId", e)
        }

    fun write(name: String, nodeId: String, value: String) {
        try {
            runtime(name).write(nodeId, value)
            LogRepository.log("client/$name", "info", "Write $nodeId = $value")
        } catch (e: Exception) {
            fail(name, "Write $nodeId", e)
        }
    }

    fun browse(name: String, nodeId: String?): List<Map<String, String>> =
        try {
            runtime(name).browse(nodeId)
        } catch (e: Exception) {
            fail(name, "Browse ${nodeId ?: "root"}", e)
        }

    fun subscribe(name: String, nodeId: String, publishingIntervalMs: Long): String =
        try {
            runtime(name).subscribeData(nodeId, publishingIntervalMs)
        } catch (e: Exception) {
            fail(name, "Subscribe $nodeId", e)
        }

    fun subscriptions(name: String): List<Map<String, String>> =
        runtimes[name]?.subscriptions() ?: emptyList()

    fun unsubscribe(name: String, nodeId: String) {
        runtimes[name]?.unsubscribe(nodeId)
    }

    fun latestValue(name: String, nodeId: String): String? = runtimes[name]?.latestValue(nodeId)

    fun methodArguments(name: String, methodNodeId: String): List<Map<String, String>> =
        try {
            runtime(name).methodArguments(methodNodeId)
        } catch (e: Exception) {
            fail(name, "Method signature $methodNodeId", e)
        }

    fun call(name: String, objectNodeId: String, methodNodeId: String, args: List<JsonElement>): List<String> =
        try {
            runtime(name).callMethod(objectNodeId, methodNodeId, args)
        } catch (e: Exception) {
            fail(name, "Call $methodNodeId", e)
        }

    fun subscribeEvents(name: String, notifierNodeId: String, publishingIntervalMs: Long): String =
        try {
            val key = runtime(name).subscribeEvents(notifierNodeId, publishingIntervalMs)
            LogRepository.log("client/$name", "info", "Event subscription $key")
            key
        } catch (e: Exception) {
            fail(name, "Subscribe events $notifierNodeId", e)
        }

    fun eventSubscriptions(name: String): List<hamilcar.model.ClientEventSubscription> =
        runtimes[name]?.eventSubscriptions() ?: emptyList()

    fun unsubscribeEvents(name: String, notifierNodeId: String) {
        runtimes[name]?.unsubscribeEvents(notifierNodeId)
        LogRepository.log("client/$name", "info", "Removed event subscription $notifierNodeId")
    }

    fun eventsSince(name: String, since: Long, limit: Int): hamilcar.model.ClientEventBatch =
        runtime(name).eventsSince(since, limit)

    fun clearEvents(name: String) {
        runtimes[name]?.clearEvents()
    }

    fun declaredEventTypes(name: String, notifierNodeId: String): List<hamilcar.model.EventTypeInfo> =
        try {
            runtime(name).declaredEventTypes(notifierNodeId)
        } catch (e: Exception) {
            fail(name, "Event types $notifierNodeId", e)
        }

    fun diagnostics(name: String): Map<String, String> =
        runtimes[name]?.diagnostics() ?: mapOf("connected" to "false")

    fun delete(name: String): OkResponse {
        if (ClientRepository.get(name)?.managed == true) {
            return OkResponse(false, "client '$name' is managed by the embedded server and cannot be deleted")
        }
        loggedStatus.remove(name)
        runtimes.remove(name)?.disconnect()
        ClientRepository.delete(name)
        LogRepository.log("client/$name", "info", "Client deleted")
        return OkResponse(true)
    }

    private fun runtime(name: String): MiloClient =
        runtimes[name] ?: throw IllegalStateException("client '$name' is not connected")

    /** Log an operation failure with its stack trace, persist it, and rethrow. */
    private fun fail(name: String, operation: String, e: Exception): Nothing {
        val reason = hamilcar.Logging.reason(e)
        println("Client '$name': $operation failed: $reason")
        LogRepository.log("client/$name", "error", "$operation failed: $reason")
        throw e
    }
}
