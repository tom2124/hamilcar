package hamilcar.client

import hamilcar.model.ClientConfig
import hamilcar.security.SecurityPolicies
import hamilcar.state.ClientRepository
import hamilcar.state.LogRepository
import hamilcar.state.ServerRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The client that mirrors the embedded server.
 *
 * Hamilcar keeps one client named after the server, pointed at that server's own
 * endpoint, so the server's address space can be inspected with the same tooling as
 * any external server. Its name, endpoint and security policy follow the saved server
 * configuration: the row is synced on every save while the server is stopped and
 * before each start, and the runtime is (re)connected right after the server starts.
 */
object SelfClient {
    fun endpoint(serverName: String, port: Int): String = "opc.tcp://127.0.0.1:$port/$serverName"

    /**
     * Unsecured when the server offers it, otherwise the strongest offered policy.
     * The client certificate is trusted by the embedded server, so secured endpoints
     * work without user credentials.
     */
    fun selectPolicy(policies: List<String>): String {
        if (policies.isEmpty() || "None" in policies) return "None"
        val supported = policies.filter { it in SecurityPolicies.supported }
        require(supported.isNotEmpty()) {
            "no supported security policy for the server client; supported: ${SecurityPolicies.supported.joinToString(", ")}"
        }
        return supported.last()
    }

    /** Policies the server configuration will expose; unreadable JSON means the default. */
    fun policies(security: String): List<String> =
        try {
            Json.parseToJsonElement(security).jsonObject["policies"]?.jsonArray
                ?.map { it.jsonPrimitive.content } ?: listOf("None")
        } catch (_: Exception) {
            listOf("None")
        }

    private fun configFor(policies: List<String>, previous: JsonObject?): String {
        val root = linkedMapOf<String, JsonElement>()
        // Survive renames and restarts; connection settings are always recomputed.
        previous?.get("hideRefreshEvents")?.let { root["hideRefreshEvents"] = it }
        root["securityPolicy"] = JsonPrimitive(selectPolicy(policies))
        return JsonObject(root).toString()
    }

    private fun previousConfig(): JsonObject? {
        val row = ClientRepository.getManaged() ?: ClientRepository.get(ServerRepository.get().name) ?: return null
        return try { Json.parseToJsonElement(row.config).jsonObject } catch (_: Exception) { null }
    }

    /**
     * Create or move the managed client row to match the saved server config.
     * Does not connect; used while the server is stopped.
     */
    fun syncRow(): ClientConfig {
        val cfg = ServerRepository.get()
        return ClientRepository.upsertManaged(
            cfg.name,
            endpoint(cfg.name, cfg.port),
            configFor(policies(cfg.security), previousConfig())
        )
    }

    /** Called after the embedded server started: point the client at it and connect. */
    fun onServerStarted() {
        try {
            ClientRepository.getManaged()?.let { previous ->
                if (ClientManager.isConnected(previous.name)) ClientManager.disconnect(previous.name)
            }
            val row = syncRow()
            val result = ClientManager.connect(row.name)
            if (!result.ok) {
                LogRepository.log("server", "warn", "Server client '${row.name}' failed to connect: ${result.reason}")
            }
        } catch (e: Exception) {
            LogRepository.log("server", "error", "Server client sync failed: ${hamilcar.Logging.reason(e)}")
        }
    }

    /** Called after the embedded server stopped: the endpoint is gone. */
    fun onServerStopped() {
        try {
            val managed = ClientRepository.getManaged() ?: return
            if (ClientManager.isConnected(managed.name)) {
                ClientManager.disconnect(managed.name)
            } else if (managed.status != "stopped") {
                ClientRepository.updateStatus(managed.name, "stopped", null)
            }
        } catch (e: Exception) {
            LogRepository.log("server", "warn", "Server client disconnect failed: ${hamilcar.Logging.reason(e)}")
        }
    }
}
