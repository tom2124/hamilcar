package hamilcar

/** Format an exception chain as one compact line, without stack frames. */
object Logging {
    fun reason(error: Throwable): String {
        val messages = generateSequence(error as Throwable?) { it.cause }
            .take(10)
            .mapNotNull { it.message?.replace(Regex("\\s+"), " ")?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()
            .toList()
        return when (messages.size) {
            0 -> error.javaClass.simpleName
            1 -> messages[0]
            else -> "${messages.first()} (cause: ${messages.last()})"
        }
    }
}
