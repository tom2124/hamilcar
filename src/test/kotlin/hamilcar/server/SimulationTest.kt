package hamilcar.server

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class SimulationTest {
    private val eps = 1e-9

    @Test
    fun `waveforms follow their documented cycle`() {
        assertEquals(5.0, Simulation.waveformValue(Simulation.parse("sin(0, 10, 4)"), 0.0), eps)
        assertEquals(10.0, Simulation.waveformValue(Simulation.parse("sin(0, 10, 4)"), 1.0), eps)
        assertEquals(0.0, Simulation.waveformValue(Simulation.parse("sin(0, 10, 4)"), 3.0), eps)

        assertEquals(10.0, Simulation.waveformValue(Simulation.parse("cosine(0, 10, 4)"), 0.0), eps)
        assertEquals(5.0, Simulation.waveformValue(Simulation.parse("cosine(0, 10, 4)"), 1.0), eps)

        assertEquals(10.0, Simulation.waveformValue(Simulation.parse("square(0, 10, 4)"), 0.0), eps)
        assertEquals(0.0, Simulation.waveformValue(Simulation.parse("square(0, 10, 4)"), 2.0), eps)

        assertEquals(0.0, Simulation.waveformValue(Simulation.parse("triangle(0, 10, 4)"), 0.0), eps)
        assertEquals(5.0, Simulation.waveformValue(Simulation.parse("triangle(0, 10, 4)"), 1.0), eps)
        assertEquals(10.0, Simulation.waveformValue(Simulation.parse("triangle(0, 10, 4)"), 2.0), eps)

        assertEquals(0.0, Simulation.waveformValue(Simulation.parse("ramp(0, 10, 4)"), 0.0), eps)
        assertEquals(2.5, Simulation.waveformValue(Simulation.parse("ramp(0, 10, 4)"), 1.0), eps)
        assertEquals(0.0, Simulation.waveformValue(Simulation.parse("ramp(0, 10, 4)"), 4.0), eps)
    }

    @Test
    fun `random stays inside the range`() {
        val spec = Simulation.parse("random(-5, 5, 1)")
        repeat(100) {
            val value = Simulation.randomValue(spec, Random(it))
            assertTrue(value in -5.0..5.0)
        }
    }

    @Test
    fun `randOf parses a typed list and picks from it`() {
        val spec = Simulation.parseForType("string", """randOf(["idle", "running"], 2.5)""")
        assertEquals(2.5, spec.period, eps)
        assertEquals(listOf("idle", "running"), spec.values.map { it.toString().trim('"') })
        repeat(20) {
            assertTrue(Simulation.choiceValue(spec, Random.Default).toString().trim('"') in setOf("idle", "running"))
        }
    }

    @Test
    fun `arguments respect commas inside strings and arrays`() {
        assertEquals(listOf("""["a,b", "c"]""", "2"), Simulation.splitArguments("""["a,b", "c"], 2"""))
    }

    @Test
    fun `invalid expressions are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { Simulation.parse("sin(0, 10, 0)") }
        assertThrows(IllegalArgumentException::class.java) { Simulation.parse("sin(10, 0, 1)") }
        assertThrows(IllegalArgumentException::class.java) { Simulation.parse("cos(0, 10, 1)") }
        assertThrows(IllegalArgumentException::class.java) { Simulation.parse("randOf([], 1)") }
        assertThrows(IllegalArgumentException::class.java) { Simulation.parse("randOf(not-json, 1)") }
        assertThrows(IllegalArgumentException::class.java) { Simulation.parseForType("bool", "sin(0, 1, 1)") }
        assertThrows(IllegalArgumentException::class.java) { Simulation.parseForType("string", "randOf([1, 2], 1)") }
    }
}
