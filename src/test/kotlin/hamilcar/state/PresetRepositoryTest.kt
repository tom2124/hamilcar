package hamilcar.state

import hamilcar.server.Simulation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class PresetRepositoryTest {
    @TempDir lateinit var tmp: Path

    private fun setup() {
        System.setProperty("HAMILCAR_DATA_DIR", tmp.toString())
        Db.connect()
        Db.initSchema()
    }

    @Test
    fun savesLoadsOverwritesAndDeletesPresets() {
        setup()
        PresetRepository.save("lab", 4841, """{"policies":["None"]}""", """{"vars":{}}""", "{}")

        val loaded = PresetRepository.get("lab")!!
        assertEquals(4841, loaded.port)
        assertTrue(PresetRepository.list().any { it.name == "lab" })

        PresetRepository.save("lab", 4842, """{"policies":["None"]}""", """{"vars":{}}""", "{}")
        assertEquals(4842, PresetRepository.get("lab")!!.port)
        assertEquals(1, PresetRepository.list().size)

        PresetRepository.delete("lab")
        assertTrue(PresetRepository.list().isEmpty())
    }

    @Test
    fun builtInPresetsCannotBeOverwrittenOrDeleted() {
        setup()
        val now = java.time.Instant.now().toString()
        Db.exec(
            """INSERT INTO server_presets (name, port, security, namespaces, alarms, built_in, created_at, updated_at)
               VALUES (?, ?, ?, ?, ?, 1, ?, ?)""",
            "builtin", 4840, "{}", "{}", "{}", now, now
        )

        assertThrows(IllegalArgumentException::class.java) {
            PresetRepository.save("builtin", 4840, "{}", "{}", "{}")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PresetRepository.delete("builtin")
        }
        assertTrue(PresetRepository.get("builtin")!!.builtIn)
    }

    @Test
    fun builtInWaterPlantProfileIsSeededOnceAndProtected() {
        setup()
        PresetRepository.ensureBuiltIns()
        PresetRepository.ensureBuiltIns()

        val builtIns = PresetRepository.list().filter { it.builtIn }
        assertEquals(1, builtIns.size)
        val profile = PresetRepository.get(builtIns.single().name)!!
        assertTrue(profile.builtIn)

        val model = Json.parseToJsonElement(profile.namespaces).jsonObject
        val vars = model["vars"]!!.jsonObject
        val folders = model["folders"]!!.jsonObject
        val methods = model["methods"]!!.jsonObject
        val alarms = Json.parseToJsonElement(profile.alarms).jsonObject

        assertTrue(vars.size >= 50, "expected a rich profile, got ${vars.size} variables")
        assertTrue(folders.size >= 10, "expected a directory tree, got ${folders.size} folders")
        assertTrue(methods.size >= 10, "expected methods")
        assertTrue(alarms.size >= 20, "expected sensible alarms")
        assertTrue(folders.keys.containsAll(listOf(
            "plant", "plant/intake", "plant/intake/pumps", "plant/filtration",
            "plant/chemical", "plant/distribution", "plant/quality", "plant/energy", "plant/controls"
        )))
        assertTrue(alarms.keys.all { it in vars.keys }, "every alarm source must be a configured variable")

        for ((path, raw) in vars) {
            val spec = raw.jsonObject
            val type = spec["type"]?.jsonPrimitive?.contentOrNull ?: "double"
            val function = spec["function"]?.jsonPrimitive?.contentOrNull ?: continue
            Simulation.parseForType(type, function) // asserts every built-in simulation is valid
            assertTrue(path.isNotBlank())
        }

        assertThrows(IllegalArgumentException::class.java) {
            PresetRepository.save(profile.name, 4841, "{}", "{}", "{}")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PresetRepository.delete(profile.name)
        }
    }
}
