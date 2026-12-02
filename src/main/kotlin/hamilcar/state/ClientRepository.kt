package hamilcar.state

import hamilcar.model.ClientConfig

object ClientRepository {
    fun list(): List<ClientConfig> =
        Db.query("SELECT * FROM clients ORDER BY name").map { rowToConfig(it) }

    fun get(name: String): ClientConfig? =
        Db.query("SELECT * FROM clients WHERE name = ?", name).firstOrNull()?.let { rowToConfig(it) }

    /** The client Hamilcar creates for its own embedded server, if it exists yet. */
    fun getManaged(): ClientConfig? =
        Db.query("SELECT * FROM clients WHERE managed = 1").firstOrNull()?.let { rowToConfig(it) }

    /**
     * Create or move the managed client to `name` with a fresh endpoint/config.
     * An existing client row under `name` is adopted (marked managed), so databases
     * from before this feature keep working. Renaming onto a different client's name
     * fails with the primary-key constraint.
     */
    fun upsertManaged(name: String, endpoint: String, config: String): ClientConfig {
        val now = java.time.Instant.now().toString()
        val managed = getManaged()
        if (managed != null) {
            Db.exec(
                "UPDATE clients SET name=?, endpoint=?, config=?, updated_at=? WHERE managed=1",
                name, endpoint, config, now
            )
        } else if (get(name) != null) {
            Db.exec(
                "UPDATE clients SET endpoint=?, config=?, managed=1, updated_at=? WHERE name=?",
                endpoint, config, now, name
            )
        } else {
            Db.exec(
                "INSERT INTO clients (name, endpoint, config, status, managed, created_at, updated_at) VALUES (?, ?, ?, 'created', 1, ?, ?)",
                name, endpoint, config, now, now
            )
        }
        return get(name)!!
    }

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
        managed = (row["managed"] as? Number)?.toInt() == 1,
        createdAt = row["created_at"] as? String,
        updatedAt = row["updated_at"] as? String
    )
}
