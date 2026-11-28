package hamilcar.state

import hamilcar.model.ServerConfig

object ServerRepository {
    fun get(): ServerConfig {
        val row = Db.query("SELECT * FROM server WHERE id = 1").firstOrNull()
            ?: return ServerConfig()
        return ServerConfig(
            id = (row["id"] as? Number)?.toInt() ?: 1,
            name = row["name"] as? String ?: "default",
            port = (row["port"] as? Number)?.toInt() ?: 4840,
            security = row["security"] as? String ?: "{}",
            namespaces = row["namespaces"] as? String ?: "{}",
            status = row["status"] as? String ?: "created",
            errorText = row["error_text"] as? String,
            alarms = row["alarms"] as? String ?: "{}",
            createdAt = row["created_at"] as? String,
            updatedAt = row["updated_at"] as? String
        )
    }

    fun updateConfig(name: String, port: Int, security: String, namespaces: String, alarms: String) {
        Db.exec(
            "UPDATE server SET name=?, port=?, security=?, namespaces=?, alarms=?, updated_at=? WHERE id=1",
            name, port, security, namespaces, alarms, java.time.Instant.now().toString()
        )
    }

    fun updateStatus(status: String, errorText: String?) {
        Db.exec(
            "UPDATE server SET status=?, error_text=?, updated_at=? WHERE id=1",
            status, errorText, java.time.Instant.now().toString()
        )
    }
}
