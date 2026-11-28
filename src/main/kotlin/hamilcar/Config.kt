package hamilcar

object Config {
    val dataDir: String get() = System.getProperty("HAMILCAR_DATA_DIR", System.getenv("HAMILCAR_DATA_DIR") ?: "/opt/hamilcar/data")
    val webPort: Int get() = (System.getProperty("HAMILCAR_WEB_PORT", System.getenv("HAMILCAR_WEB_PORT") ?: "8080")).toInt()
    val serverPort: Int get() = (System.getProperty("HAMILCAR_SERVER_PORT", System.getenv("HAMILCAR_SERVER_PORT") ?: "4840")).toInt()

    fun dbPath(): String = "$dataDir/hamilcar.db"
    fun certsDir(): String = "$dataDir/certs"

    val defaultNamespaces: String = """{"folders":{},"vars":{},"methods":{}}"""
}