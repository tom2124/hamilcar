package hamilcar.api

import hamilcar.model.*
import hamilcar.server.ServerManager
import hamilcar.client.ClientManager
import hamilcar.state.ServerRepository
import hamilcar.state.PresetRepository
import hamilcar.state.ClientRepository
import hamilcar.state.LogRepository
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.http.content.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

fun Application.configureRouting() {
    install(ContentNegotiation) {
        json(Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true; allowStructuredMapKeys = true })
    }
    install(CORS) {
        anyHost()
        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Delete)
        allowHeader(HttpHeaders.ContentType)
    }
    val log = org.slf4j.LoggerFactory.getLogger("hamilcar.api")
    install(StatusPages) {
        // Malformed bodies and invalid JSON arguments are client errors, not server faults.
        exception<io.ktor.server.plugins.BadRequestException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, mapOf("error" to "invalid request body: ${hamilcar.Logging.reason(cause)}"))
        }
        exception<IllegalArgumentException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, mapOf("error" to (cause.message ?: "invalid request")))
        }
        exception<Throwable> { call, cause ->
            log.warn("Unhandled error on ${call.request.httpMethod.value} ${call.request.uri}: ${hamilcar.Logging.reason(cause)}")
            call.respond(HttpStatusCode.InternalServerError, mapOf("error" to (cause.message ?: cause.toString())))
        }
    }

    routing {
        staticResources("/", "static")

        route("/api") {
            get("/server") { call.respond(ServerRepository.get()) }
            get("/server/policies") { call.respond(hamilcar.security.SecurityPolicies.supported) }
            put("/server") {
                val body = call.receive<Map<String, JsonElement>>()
                try {
                    val current = ServerRepository.get()
                    val m = ServerUpdate.merge(current, body)
                    // The managed client must be able to take the server's name.
                    val collision = if (m.name != current.name) ClientRepository.get(m.name) else null
                    if (collision != null && !collision.managed) {
                        throw IllegalArgumentException(
                            "a client named '${m.name}' already exists; rename or delete it before renaming the server"
                        )
                    }
                    ServerRepository.updateConfig(m.name, m.port, m.security, m.namespaces, m.alarms)
                    // Changes apply on the next start; while stopped, track them immediately.
                    if (!ServerManager.isRunning()) {
                        runCatching { hamilcar.client.SelfClient.syncRow() }
                            .onFailure { log.warn("Server client sync failed: ${hamilcar.Logging.reason(it)}") }
                    }
                    call.respond(OkResponse())
                } catch (e: IllegalArgumentException) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "invalid server config")))
                }
            }
            post("/server/start") { call.respond(ServerManager.start()) }
            post("/server/stop") { ServerManager.stop(); call.respond(OkResponse()) }
            get("/server/state") {
                call.respond(ServerStateResponse(
                    running = ServerManager.isRunning(),
                    diagnostics = ServerManager.diagnostics(),
                    db = ServerRepository.get()
                ))
            }
            get("/server/diagnostics") { call.respond(ServerManager.diagnostics()) }

            get("/server/presets") { call.respond(PresetRepository.list()) }
            get("/server/presets/{preset}") {
                val preset = PresetRepository.get(call.parameters["preset"] ?: "")
                if (preset == null) call.respond(HttpStatusCode.NotFound, mapOf("error" to "preset not found"))
                else call.respond(preset)
            }
            post("/server/presets") {
                val body = call.receive<Map<String, JsonElement>>()
                val name = body["name"]?.jsonPrimitive?.content?.trim() ?: ""
                val current = ServerRepository.get()
                try {
                    require(name.isNotEmpty()) { "preset name is required" }
                    require('/' !in name) { "preset name must not contain '/'" }
                    val port = body["port"]?.jsonPrimitive?.content?.toIntOrNull() ?: current.port
                    require(port in 1..65535) { "port must be between 1 and 65535" }
                    PresetRepository.save(
                        name,
                        port,
                        jsonObjectField("security", body["security"] ?: JsonPrimitive(current.security)),
                        jsonObjectField("namespaces", body["namespaces"] ?: JsonPrimitive(current.namespaces)),
                        jsonObjectField("alarms", body["alarms"] ?: JsonPrimitive(current.alarms))
                    )
                    call.respond(OkResponse())
                } catch (e: IllegalArgumentException) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "invalid preset")))
                }
            }
            post("/server/presets/{preset}/apply") {
                val preset = PresetRepository.get(call.parameters["preset"] ?: "")
                if (preset == null) {
                    call.respond(HttpStatusCode.NotFound, mapOf("error" to "preset not found"))
                } else {
                    val current = ServerRepository.get()
                    try {
                        val merged = ServerUpdate.merge(current, mapOf(
                            "port" to JsonPrimitive(preset.port),
                            "security" to JsonPrimitive(preset.security),
                            "namespaces" to JsonPrimitive(preset.namespaces),
                            "alarms" to JsonPrimitive(preset.alarms)
                        ))
                        ServerRepository.updateConfig(
                            current.name, merged.port, merged.security, merged.namespaces, merged.alarms
                        )
                        if (hamilcar.server.ServerManager.isRunning()) {
                            val restarted = hamilcar.server.ServerManager.restart()
                            call.respond(PresetApplyResponse(restarted.ok, true, restarted.reason))
                        } else {
                            runCatching { hamilcar.client.SelfClient.syncRow() }
                                .onFailure { log.warn("Server client sync failed: ${hamilcar.Logging.reason(it)}") }
                            call.respond(PresetApplyResponse(ok = true, restarted = false))
                        }
                    } catch (e: IllegalArgumentException) {
                        call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "invalid preset")))
                    }
                }
            }
            delete("/server/presets/{preset}") {
                try {
                    PresetRepository.delete(call.parameters["preset"] ?: "")
                    call.respond(OkResponse())
                } catch (e: IllegalArgumentException) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "invalid preset")))
                }
            }

            get("/server/endpoints") { call.respond(ServerManager.endpoints()) }
            get("/server/endpoints/detailed") { call.respond(ServerManager.endpointsDetailed()) }
            get("/server/endpoints/summary") {
                val eps = ServerManager.endpointsDetailed()
                val addresses = eps.mapNotNull { runCatching { java.net.URI.create(it.endpointUrl).host }.getOrNull() }
                    .distinct()
                // Keep the full path: endpoints are "/<server>" and the server-wide
                // "/discovery", not just their last segment ("default" / "discovery").
                val configs = eps.map { endpoint ->
                    val path = runCatching { java.net.URI.create(endpoint.endpointUrl).path }.getOrNull()
                        ?.takeIf { it.isNotBlank() } ?: "/"
                    EndpointConfigDto(endpoint.securityPolicyUri, endpoint.securityMode, path)
                }.distinct()
                val port = eps.firstNotNullOfOrNull { endpoint ->
                    runCatching { java.net.URI.create(endpoint.endpointUrl).port }.getOrNull()?.takeIf { it > 0 }
                }
                call.respond(EndpointSummary(addresses, configs, port))
            }

            post("/server/nodes") {
                val body = call.receive<Map<String, JsonElement>>()
                val path = body["path"]?.jsonPrimitive?.content?.trim() ?: ""
                if (path.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "path is required"))
                } else {
                    val type = body["type"]?.jsonPrimitive?.contentOrNull ?: "double"
                    val initial = body["initial"]?.jsonPrimitive?.contentOrNull
                    call.respond(ServerManager.addNode(path, type, initial))
                }
            }
            delete("/server/nodes") {
                val path = call.request.queryParameters["path"] ?: ""
                call.respond(ServerManager.removeNode(path))
            }

            get("/clients") { call.respond(ClientManager.list()) }
            post("/clients") {
                val body = call.receive<Map<String, JsonElement>>()
                val name = body["name"]?.jsonPrimitive?.content?.trim() ?: ""
                val endpoint = body["endpoint"]?.jsonPrimitive?.content?.trim() ?: ""
                val config = body["config"]?.let { configText(it) } ?: "{}"
                if (name.isEmpty() || endpoint.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "name and endpoint are required"))
                } else if ('/' in name) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "client name must not contain '/'"))
                } else {
                    try {
                        call.respond(ClientManager.create(name, endpoint, config))
                    } catch (e: Exception) {
                        call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "client create failed")))
                    }
                }
            }

            put("/clients/{name}") {
                val name = call.parameters["name"] ?: ""
                val body = call.receive<Map<String, JsonElement>>()
                val endpoint = body["endpoint"]?.jsonPrimitive?.content ?: ""
                try {
                    call.respond(ClientManager.update(name, endpoint, configText(body["config"])))
                } catch (e: IllegalArgumentException) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "client update failed")))
                }
            }
            post("/clients/{name}/connect") {
                val name = call.parameters["name"] ?: ""
                call.respond(ClientManager.connect(name))
            }
            post("/clients/{name}/disconnect") {
                val name = call.parameters["name"] ?: ""
                ClientManager.disconnect(name)
                call.respond(hamilcar.model.OkResponse())
            }
            get("/clients/{name}/read") {
                val name = call.parameters["name"] ?: ""
                val nodeId = call.request.queryParameters["nodeId"] ?: ""
                try { call.respond(mapOf("value" to ClientManager.read(name, nodeId))) }
                catch (e: Exception) { call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "read failed"))) }
            }
            post("/clients/{name}/write") {
                val name = call.parameters["name"] ?: ""
                val body = call.receive<Map<String, JsonElement>>()
                try {
                    ClientManager.write(
                        name,
                        body["nodeId"]?.jsonPrimitive?.content ?: "",
                        jsonValueText(body["value"])
                    )
                    call.respond(hamilcar.model.OkResponse())
                } catch (e: Exception) { call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "write failed"))) }
            }
            get("/clients/{name}/browse") {
                val name = call.parameters["name"] ?: ""
                val nodeId = call.request.queryParameters["nodeId"]
                try { call.respond(ClientManager.browse(name, nodeId)) }
                catch (e: Exception) { call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "browse failed"))) }
            }
            post("/clients/{name}/subscribe") {
                val name = call.parameters["name"] ?: ""
                val body = call.receive<Map<String, JsonElement>>()
                val nodeId = body["nodeId"]?.jsonPrimitive?.content ?: ""
                val interval = body["publishingIntervalMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 1000L
                try { call.respond(mapOf("nodeId" to ClientManager.subscribe(name, nodeId, interval))) }
                catch (e: Exception) { call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "subscribe failed"))) }
            }

            get("/clients/{name}/subscriptions") {
                val name = call.parameters["name"] ?: ""
                call.respond(ClientManager.subscriptions(name))
            }

            delete("/clients/{name}/subscribe") {
                val name = call.parameters["name"] ?: ""
                val nodeId = call.request.queryParameters["nodeId"] ?: ""
                ClientManager.unsubscribe(name, nodeId)
                call.respond(OkResponse())
            }
            put("/clients/{name}/event-preferences") {
                val name = call.parameters["name"] ?: ""
                val body = call.receive<Map<String, JsonElement>>()
                val hide = body["hideRefreshEvents"]?.jsonPrimitive?.content?.toBooleanStrictOrNull()
                    ?: return@put call.respond(HttpStatusCode.BadRequest, mapOf("error" to "hideRefreshEvents is required"))
                try {
                    call.respond(ClientManager.updateEventPreferences(name, hide))
                } catch (e: IllegalArgumentException) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "update failed")))
                }
            }

            post("/clients/{name}/event-subscribe") {
                val name = call.parameters["name"] ?: ""
                val body = call.receive<Map<String, JsonElement>>()
                val notifier = body["notifierNodeId"]?.jsonPrimitive?.content?.trim() ?: ""
                val interval = body["publishingIntervalMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 1000L
                if (notifier.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "notifierNodeId is required"))
                } else {
                    try {
                        call.respond(mapOf("notifierNodeId" to ClientManager.subscribeEvents(name, notifier, interval)))
                    } catch (e: Exception) {
                        call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "event subscribe failed")))
                    }
                }
            }

            get("/clients/{name}/event-subscriptions") {
                call.respond(ClientManager.eventSubscriptions(call.parameters["name"] ?: ""))
            }

            delete("/clients/{name}/event-subscribe") {
                val name = call.parameters["name"] ?: ""
                val notifier = call.request.queryParameters["notifierNodeId"] ?: ""
                ClientManager.unsubscribeEvents(name, notifier)
                call.respond(OkResponse())
            }

            get("/clients/{name}/events") {
                val name = call.parameters["name"] ?: ""
                val since = call.request.queryParameters["since"]?.toLongOrNull() ?: 0L
                val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 200
                try { call.respond(ClientManager.eventsSince(name, since, limit)) }
                catch (e: Exception) { call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "event read failed"))) }
            }

            delete("/clients/{name}/events") {
                ClientManager.clearEvents(call.parameters["name"] ?: "")
                call.respond(OkResponse())
            }

            get("/clients/{name}/event-types") {
                val name = call.parameters["name"] ?: ""
                val notifier = call.request.queryParameters["nodeId"] ?: ""
                try { call.respond(ClientManager.declaredEventTypes(name, notifier)) }
                catch (e: Exception) { call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "event type discovery failed"))) }
            }

            get("/clients/{name}/value") {
                val name = call.parameters["name"] ?: ""
                val nodeId = call.request.queryParameters["nodeId"] ?: ""
                call.respond(mapOf("value" to (ClientManager.latestValue(name, nodeId) ?: "")))
            }
            get("/clients/{name}/method") {
                val name = call.parameters["name"] ?: ""
                val method = call.request.queryParameters["methodNodeId"] ?: ""
                try { call.respond(ClientManager.methodArguments(name, method)) }
                catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "method signature failed")))
                }
            }
            post("/clients/{name}/call") {
                val name = call.parameters["name"] ?: ""
                val obj = call.request.queryParameters["objectNodeId"] ?: ""
                val method = call.request.queryParameters["methodNodeId"] ?: ""
                val body = call.receive<Map<String, JsonElement>>()
                val args = body["args"]?.jsonArray?.toList() ?: emptyList()
                try { call.respond(mapOf("outputs" to ClientManager.call(name, obj, method, args))) }
                catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "call failed")))
                }
            }
            get("/clients/{name}/diagnostics") {
                val name = call.parameters["name"] ?: ""
                call.respond(ClientManager.diagnostics(name))
            }
            delete("/clients/{name}") {
                val name = call.parameters["name"] ?: ""
                val result = ClientManager.delete(name)
                if (result.ok) call.respond(result)
                else call.respond(HttpStatusCode.BadRequest, mapOf("error" to (result.reason ?: "delete failed")))
            }
            get("/logs") {
                val target = call.request.queryParameters["target"] ?: "server"
                val offset = call.request.queryParameters["offset"]?.toLongOrNull() ?: 0L
                call.respond(LogRepository.tail(target, offset, 200))
            }
        }
    }
}

/** Accept an embedded JSON object or a string containing JSON; return normalized JSON text. */
private fun jsonObjectField(field: String, element: JsonElement): String {
    val parsed = when (element) {
        is JsonObject -> element
        is JsonPrimitive -> try {
            Json.parseToJsonElement(element.content)
        } catch (e: Exception) {
            throw IllegalArgumentException("field '$field' is not valid JSON: ${e.message}")
        }
        else -> throw IllegalArgumentException("field '$field' must be a JSON object")
    }
    require(parsed is JsonObject) { "field '$field' must be a JSON object" }
    return parsed.toString()
}

/** Scalars become their text; arrays/objects become JSON text the client parses. */
private fun jsonValueText(element: JsonElement?): String = when (element) {
    null -> ""
    is JsonPrimitive -> element.contentOrNull ?: ""
    else -> element.toString()
}

/** Client config arrives as an embedded object or a JSON string; anything else is invalid. */
private fun configText(element: JsonElement?): String = when (element) {
    null -> throw IllegalArgumentException("config is required")
    is JsonObject -> element.toString()
    is JsonPrimitive -> element.content
    else -> throw IllegalArgumentException("field 'config' must be a JSON object")
}
