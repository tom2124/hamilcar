package hamilcar.state

import hamilcar.model.ClientConfig

object ClientRepository {
    fun list(): List<ClientConfig> =
        Db.query("SELECT * FROM clients ORDER BY name").map { rowToConfig(it) }

    fun get(name: String): ClientConfig? =
        Db.query("SELECT * FROM clients WHERE name = ?", name).firstOrNull()?.let { rowToConfig(it) }

    fun create(name: String, endpoint: String, config: String): ClientConfig {
        Db.exec(
            "INSERT INTO clients (name, endpoint, config, status, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?)",
            name, endpoint, config, "created",
            java.time.Instant.now().toString(), java.time.Instant.now().toString()
        )
        return get(name)!!
    }

    fun updateConfig(name: String, config: String) {
        Db.exec(
            "UPDATE clients SET config=?, updated_at=? WHERE name=?",
            config, java.time.Instant.now().toString(), name
        )
    }

    fun updateStatus(name: String, status: String, error: String?) {
        Db.exec(
            "UPDATE clients SET status=?, last_error=?, updated_at=? WHERE name=?",
            status, error, java.time.Instant.now().toString(), name
        )
    }

    fun updateConnection(name: String, endpoint: String, config: String) {
        Db.exec(
            "UPDATE clients SET endpoint=?, config=?, updated_at=? WHERE name=?",
            endpoint, config, java.time.Instant.now().toString(), name
        )
    }

    fun delete(name: String) {
        Db.exec("DELETE FROM clients WHERE name = ?", name)
    }

    fun resetAllToDisconnected() {
        Db.exec(
            "UPDATE clients SET status = 'stopped', last_error = 'disconnected on startup', updated_at = ? WHERE status != 'stopped'",
            java.time.Instant.now().toString()
        )
    }

    private fun rowToConfig(row: Map<String, Any?>): ClientConfig = ClientConfig(
        name = row["name"] as? String ?: "",
        endpoint = row["endpoint"] as? String ?: "",
        config = row["config"] as? String ?: "{}",
        status = row["status"] as? String ?: "created",
        lastError = row["last_error"] as? String,
        createdAt = row["created_at"] as? String,
        updatedAt = row["updated_at"] as? String
    )
}
