package hamilcar.server

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Value generators for simulated variables.
 *
 * Expressions persisted on a variable as `"function": "sin(0, 100, 10)"`:
 *   sin|cosine|square|triangle|random|ramp(min, max, periodSeconds)
 *   randOf([values...], periodSeconds)
 *
 * Waveforms are pure functions of elapsed seconds. `random` and `randOf` are
 * sampled once per period by the caller.
 */
data class SimFunctionSpec(
    val name: String,
    val min: Double = 0.0,
    val max: Double = 0.0,
    val period: Double = 1.0,
    val values: List<JsonElement> = emptyList()
)

object Simulation {
    val WAVEFORMS = setOf("sin", "cosine", "square", "triangle", "random", "ramp")
    val NAMES = WAVEFORMS + "randOf"
    val NUMERIC_TYPES = setOf(
        "double", "float", "int16", "uint16", "int", "int32", "uint", "uint32",
        "long", "int64", "uint64", "byte", "sbyte"
    )

    private val pattern = Regex("""^\s*([A-Za-z][A-Za-z0-9]*)\s*\((.*)\)\s*$""", RegexOption.DOT_MATCHES_ALL)

    fun parse(expression: String): SimFunctionSpec {
        val match = pattern.matchEntire(expression.trim())
            ?: throw IllegalArgumentException("expected name(min, max, period) or randOf([values], period)")
        val name = match.groupValues[1]
        require(name in NAMES) { "unknown function '$name'" }
        val args = splitArguments(match.groupValues[2])
        return if (name == "randOf") {
            require(args.size == 2) { "randOf expects (list, period)" }
            val values = try {
                Json.parseToJsonElement(args[0].trim()).jsonArray
            } catch (_: Exception) {
                throw IllegalArgumentException("randOf list must be a JSON array")
            }
            require(values.isNotEmpty()) { "randOf list must not be empty" }
            val period = positive(args[1], "period")
            SimFunctionSpec(name, period = period, values = values)
        } else {
            require(args.size == 3) { "$name expects (min, max, period)" }
            val min = number(args[0], "min")
            val max = number(args[1], "max")
            val period = positive(args[2], "period")
            require(min <= max) { "min must not be greater than max" }
            SimFunctionSpec(name, min, max, period)
        }
    }

    /** Parse and verify that [expression] can drive a scalar of [baseType]. */
    fun parseForType(baseType: String, expression: String): SimFunctionSpec {
        val spec = parse(expression)
        if (spec.name == "randOf") {
            for (element in spec.values) {
                require(compatible(baseType, element)) {
                    "randOf value $element is not a $baseType"
                }
            }
        } else {
            require(baseType in NUMERIC_TYPES) {
                "${spec.name} requires a numeric variable type"
            }
        }
        return spec
    }

    /** Deterministic value of a waveform (not valid for randOf). */
    fun waveformValue(spec: SimFunctionSpec, elapsedSeconds: Double): Double {
        val mid = (spec.min + spec.max) / 2.0
        val amplitude = (spec.max - spec.min) / 2.0
        val phase = ((elapsedSeconds / spec.period) % 1.0 + 1.0) % 1.0
        return when (spec.name) {
            "sin" -> (mid + amplitude * sin(2 * PI * elapsedSeconds / spec.period)).coerceIn(spec.min, spec.max)
            "cosine" -> (mid + amplitude * cos(2 * PI * elapsedSeconds / spec.period)).coerceIn(spec.min, spec.max)
            "square" -> if (phase < 0.5) spec.max else spec.min
            "triangle" -> spec.min + (spec.max - spec.min) * (if (phase < 0.5) phase * 2 else (1 - phase) * 2)
            "ramp" -> spec.min + (spec.max - spec.min) * phase
            else -> throw IllegalArgumentException("${spec.name} is not a waveform")
        }
    }

    fun randomValue(spec: SimFunctionSpec, random: Random): Double =
        if (spec.min == spec.max) spec.min else random.nextDouble(spec.min, spec.max)

    fun choiceValue(spec: SimFunctionSpec, random: Random): JsonElement =
        spec.values[random.nextInt(spec.values.size)]

    /** Split function arguments on top-level commas, respecting arrays, objects and strings. */
    fun splitArguments(text: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        var quoted = false
        var escaped = false
        for (c in text) {
            if (quoted) {
                current.append(c)
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> quoted = false
                }
                continue
            }
            when (c) {
                '"' -> { quoted = true; current.append(c) }
                '[', '{', '(' -> { depth++; current.append(c) }
                ']', '}', ')' -> { depth--; current.append(c) }
                ',' -> if (depth == 0) {
                    out.add(current.toString().trim())
                    current.clear()
                } else current.append(c)
                else -> current.append(c)
            }
        }
        out.add(current.toString().trim())
        return out
    }

    private fun number(text: String, label: String): Double =
        text.trim().toDoubleOrNull() ?: throw IllegalArgumentException("$label must be a number")

    private fun positive(text: String, label: String): Double {
        val value = number(text, label)
        require(value > 0) { "$label must be greater than zero" }
        return value
    }

    private fun compatible(baseType: String, element: JsonElement): Boolean {
        val primitive = element as? JsonPrimitive ?: return false
        return when (baseType) {
            "string" -> primitive.isString
            "bool", "boolean" -> !primitive.isString && primitive.content in setOf("true", "false")
            else -> !primitive.isString && primitive.content.toDoubleOrNull() != null
        }
    }
}
