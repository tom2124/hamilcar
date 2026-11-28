package hamilcar.state

import hamilcar.model.ServerPreset
import hamilcar.model.ServerPresetSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant

object PresetRepository {
    private const val WATER_TREATMENT_PROFILE = "/profiles/water-treatment.json"

    /** Install shipped profiles once; existing built-ins are left untouched. */
    fun ensureBuiltIns() {
        val text = PresetRepository::class.java.getResourceAsStream(WATER_TREATMENT_PROFILE)
            ?.bufferedReader()?.use { it.readText() }
            ?: error("built-in profile $WATER_TREATMENT_PROFILE not found")
        val profile = Json.parseToJsonElement(text).jsonObject
        val name = profile["name"]!!.jsonPrimitive.content
        if (get(name)?.builtIn == true) return
        val now = Instant.now().toString()
        Db.exec(
            """
            INSERT OR IGNORE INTO server_presets
              (name, port, security, namespaces, alarms, built_in, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, 1, ?, ?)
            """.trimIndent(),
            name,
            profile["port"]!!.jsonPrimitive.content.toInt(),
            profile["security"]!!.toString(),
            profile["namespaces"]!!.toString(),
            profile["alarms"]!!.toString(),
            now, now
        )
    }

    fun list(): List<ServerPresetSummary> =
        Db.query("SELECT name, built_in, updated_at FROM server_presets ORDER BY built_in DESC, name")
            .map { row ->
                ServerPresetSummary(
                    name = row["name"] as? String ?: "",
                    builtIn = (row["built_in"] as? Number)?.toInt() == 1,
                    updatedAt = row["updated_at"] as? String
                )
            }

    fun get(name: String): ServerPreset? =
        Db.query("SELECT * FROM server_presets WHERE name = ?", name).firstOrNull()?.let { row ->
            ServerPreset(
                name = row["name"] as? String ?: "",
                port = (row["port"] as? Number)?.toInt() ?: 4840,
                security = row["security"] as? String ?: "{}",
                namespaces = row["namespaces"] as? String ?: "{}",
                alarms = row["alarms"] as? String ?: "{}",
                builtIn = (row["built_in"] as? Number)?.toInt() == 1,
                createdAt = row["created_at"] as? String,
                updatedAt = row["updated_at"] as? String
            )
        }

    fun save(name: String, port: Int, security: String, namespaces: String, alarms: String) {
        val existing = get(name)
        require(existing?.builtIn != true) { "built-in preset '$name' cannot be overwritten" }
        val now = Instant.now().toString()
        Db.exec(
            """
            INSERT INTO server_presets (name, port, security, namespaces, alarms, built_in, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, 0, ?, ?)
            ON CONFLICT(name) DO UPDATE SET
              port = excluded.port,
              security = excluded.security,
              namespaces = excluded.namespaces,
              alarms = excluded.alarms,
              updated_at = excluded.updated_at
            """.trimIndent(),
            name, port, security, namespaces, alarms, now, now
        )
    }

    fun delete(name: String) {
        val existing = get(name) ?: return
        require(!existing.builtIn) { "built-in preset '$name' cannot be deleted" }
        Db.exec("DELETE FROM server_presets WHERE name = ?", name)
    }
}
