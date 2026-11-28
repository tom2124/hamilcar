package hamilcar.state

import hamilcar.model.LogEntry

object LogRepository {
    fun log(target: String, level: String, message: String) {
        Db.exec(
            "INSERT INTO logs (target, level, message, created_at) VALUES (?, ?, ?, ?)",
            target, level, message, java.time.Instant.now().toString()
        )
    }

    fun tail(target: String, offset: Long, limit: Int): List<LogEntry> =
        Db.query("SELECT * FROM logs WHERE target = ? AND id > ? ORDER BY id LIMIT ?", target, offset, limit)
            .map { row ->
                LogEntry(
                    id = (row["id"] as? Number)?.toLong() ?: 0L,
                    target = row["target"] as? String ?: "",
                    level = row["level"] as? String ?: "",
                    message = row["message"] as? String ?: "",
                    createdAt = row["created_at"] as? String
                )
            }
}
