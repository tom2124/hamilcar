package hamilcar.api

import hamilcar.model.ServerConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Merge a `PUT /api/server` body into the current server config.
 *
 * Missing fields keep their current DB values, so partial updates can never
 * silently reset configuration (previously a body without "name" reverted the
 * server name to "default"). Invalid values throw [IllegalArgumentException]
 * with a user-facing message.
 */
object ServerUpdate {
    data class Merged(
        val name: String,
        val port: Int,
        val security: String,
        val namespaces: String,
        val alarms: String
    )

    fun merge(current: ServerConfig, body: Map<String, JsonElement>): Merged {
        val name = when (val el = body["name"]) {
            null -> current.name
            is JsonPrimitive -> {
                val n = el.content.trim()
                require(n.isNotEmpty()) { "name must not be empty" }
                require('/' !in n) { "name must not contain '/' (it is used as the endpoint path)" }
                n
            }
            else -> throw IllegalArgumentException("field 'name' must be a string")
        }

        val port = when (val el = body["port"]) {
            null -> current.port
            is JsonPrimitive -> el.content.toIntOrNull()
                ?.also { require(it in 1..65535) { "port must be between 1 and 65535" } }
                ?: throw IllegalArgumentException("field 'port' must be an integer")
            else -> throw IllegalArgumentException("field 'port' must be an integer")
        }

        val namespaces = jsonObjectField("namespaces", body, current.namespaces)
        validateSimulations(namespaces)

        return Merged(
            name = name,
            port = port,
            security = jsonObjectField("security", body, current.security),
            namespaces = namespaces,
            alarms = jsonObjectField("alarms", body, current.alarms)
        )
    }

    /** Reject simulated variables whose function expression or type is invalid. */
    private fun validateSimulations(namespaces: String) {
        val root = Json.parseToJsonElement(namespaces).jsonObject
        val vars = root["vars"] as? JsonObject ?: return
        for ((path, element) in vars) {
            val spec = element as? JsonObject ?: continue
            val expression = (spec["function"] as? JsonPrimitive)?.contentOrNull ?: continue
            if (expression.isBlank()) continue
            val type = (spec["type"] as? JsonPrimitive)?.contentOrNull ?: "double"
            try {
                require(!type.endsWith("[]")) { "simulated variables must be scalar" }
                hamilcar.server.Simulation.parseForType(type.removeSuffix("[]"), expression)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("variable '$path': ${e.message}")
            }
        }
    }

    /**
     * Accept a JSON-object field as either a string containing JSON (how the UI
     * sends textarea contents) or an embedded JSON object; anything else is an
     * error. A missing field keeps `current`.
     */
    private fun jsonObjectField(field: String, body: Map<String, JsonElement>, current: String): String {
        return when (val el = body[field]) {
            null -> current
            is JsonObject -> el.toString()
            is JsonPrimitive -> {
                val parsed = try {
                    Json.parseToJsonElement(el.content)
                } catch (e: Exception) {
                    throw IllegalArgumentException("field '$field' is not valid JSON: ${e.message}")
                }
                require(parsed is JsonObject) { "field '$field' must be a JSON object" }
                parsed.toString()
            }
            else -> throw IllegalArgumentException("field '$field' must be a JSON object")
        }
    }
}
