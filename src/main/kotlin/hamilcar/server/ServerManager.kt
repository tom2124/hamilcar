package hamilcar.server

import hamilcar.model.OkResponse
import hamilcar.security.SecurityPolicies
import hamilcar.state.Db
import hamilcar.state.LogRepository
import hamilcar.state.ServerRepository
import kotlinx.serialization.json.*
import java.time.Instant
import java.util.concurrent.TimeUnit

object ServerManager {
    @Volatile private var running = false
    @Volatile private var startedAt: String? = null
    @Volatile private var instance: HamilcarServer? = null

    fun isRunning(): Boolean = running

    fun start(): OkResponse {
        if (running) return OkResponse(false, "already running")
        // Keep the managed client row in step with the configuration being applied,
        // even if the start below fails (the UI then still shows the right name/URL).
        try {
            hamilcar.client.SelfClient.syncRow()
        } catch (e: Exception) {
            LogRepository.log("server", "warn", "Server client sync failed: ${hamilcar.Logging.reason(e)}")
        }
        val cfg = ServerRepository.get()
        var created: HamilcarServer? = null
        return try {
            val security = parseObject("security", cfg.security)
            val namespaces = parseObject("namespaces", cfg.namespaces)
            val alarms = parseObject("alarms", cfg.alarms)
            validateNamespaces(namespaces)
            validateAlarms(alarms)

            val policies = security["policies"]?.jsonArray?.map { it.jsonPrimitive.content }
                ?: listOf("None")
            // Validate names before touching the network: an unknown policy must never
            // silently downgrade an endpoint (SecurityPolicies used to fall back to None).
            policies.forEach { SecurityPolicies.parse(it) }

            val users = security["users"]?.jsonArray?.map { u ->
                val o = u.jsonObject
                UaUser(
                    name = o["name"]?.jsonPrimitive?.content ?: "",
                    password = o["password"]?.jsonPrimitive?.content ?: "",
                    roles = o["roles"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
                )
            } ?: emptyList()
            val certDir = security["certDir"]?.jsonPrimitive?.contentOrNull
                ?: "${hamilcar.Config.certsDir()}/server"
            // Hamilcar's client identity is trusted on secured endpoints, so the managed
            // server client works on Basic*/Aes* without user certificates.
            val clientCertificate = hamilcar.security.ClientCertificates.load().second

            created = HamilcarServer(
                port = cfg.port,
                serverName = cfg.name,
                securityPolicies = policies,
                users = users,
                certDir = certDir,
                modelJson = namespaces.toString(),
                alarmsJson = alarms.toString(),
                onValueWritten = { nodeId, value ->
                    Db.exec(
                        "INSERT INTO node_history (server_id, node_id, value, created_at) VALUES (1, ?, ?, ?)",
                        nodeId, value, Instant.now().toString()
                    )
                },
                trustedClientCertificates = listOf(clientCertificate)
            )
            created.startup().get(30, TimeUnit.SECONDS)
            instance = created
            running = true
            startedAt = Instant.now().toString()
            ServerRepository.updateStatus("running", null)
            LogRepository.log("server", "info", "Server started on port ${cfg.port}")
            hamilcar.client.SelfClient.onServerStarted()
            OkResponse(true)
        } catch (e: Exception) {
            val reason = hamilcar.Logging.reason(e)
            println("Server failed to start: $reason")
            try { created?.shutdown() } catch (_: Exception) {}
            instance = null
            running = false
            startedAt = null
            ServerRepository.updateStatus("error", reason)
            LogRepository.log("server", "error", "Server failed to start: $reason")
            OkResponse(false, reason)
        }
    }

    /** Stop and start again so DB configuration changes take effect. */
    fun restart(): OkResponse {
        if (!running) return OkResponse(false, "server is not running")
        stop()
        return start()
    }

    fun stop() {
        if (!running) return
        var failure: String? = null
        try {
            instance?.shutdown()?.get(15, TimeUnit.SECONDS)
        } catch (e: Exception) {
            failure = hamilcar.Logging.reason(e)
            println("Server failed to stop cleanly: $failure")
        }
        instance = null
        running = false
        startedAt = null
        ServerRepository.updateStatus(if (failure == null) "stopped" else "error", failure)
        LogRepository.log(
            "server",
            if (failure == null) "info" else "error",
            failure?.let { "Server stop failed: $it" } ?: "Server stopped"
        )
        hamilcar.client.SelfClient.onServerStopped()
    }

    fun diagnostics(): hamilcar.model.DiagnosticsResponse =
        hamilcar.model.DiagnosticsResponse(running, startedAt)

    fun endpoints(): List<String> = instance?.endpointsAsStrings() ?: emptyList()

    fun endpointsDetailed(): List<hamilcar.model.EndpointInfo> = instance?.endpoints() ?: emptyList()

    fun addNode(path: String, type: String, initial: String?): OkResponse {
        val inst = instance ?: return OkResponse(false, "server is not running")
        return try {
            val jsonInitial = initial?.let { Json.parseToJsonElement(it) }
            inst.getNamespace().addVariableNode(path, type, jsonInitial)
            OkResponse(true)
        } catch (e: Exception) {
            val reason = e.message ?: e.toString()
            LogRepository.log("server", "error", "addNode('$path') failed: $reason")
            OkResponse(false, reason)
        }
    }

    fun removeNode(path: String): OkResponse {
        val inst = instance ?: return OkResponse(false, "server is not running")
        return if (inst.getNamespace().removeNode(path)) {
            OkResponse(true)
        } else {
            OkResponse(false, "node not found: $path")
        }
    }

    /** Parse a config field that must be a JSON object; error names the field. */
    private fun parseObject(field: String, json: String): JsonObject =
        try {
            Json.parseToJsonElement(json).jsonObject
        } catch (e: Exception) {
            throw IllegalArgumentException("$field is not a valid JSON object: ${e.message}")
        }

    private fun validateNamespaces(model: JsonObject) {
        for (field in listOf("folders", "vars", "methods")) {
            val value = model[field] ?: continue
            require(value is JsonObject) { "namespaces.$field must be a JSON object" }
        }
    }

    private fun validateAlarms(model: JsonObject) {
        for ((path, spec) in model) {
            if (path.startsWith("_")) continue
            require(spec is JsonObject) { "alarms.$path must be a JSON object" }
        }
    }
}
