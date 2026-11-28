package hamilcar

import hamilcar.api.configureRouting
import hamilcar.state.Db
import hamilcar.state.ServerRepository
import hamilcar.state.ClientRepository
import io.ktor.server.engine.*
import io.ktor.server.netty.*

fun main() {
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        try {
            if (!thread.name.contains("ShutdownHook", ignoreCase = true)) {
                println("Uncaught exception in ${thread.name}: ${Logging.reason(error)}")
            }
        } catch (_: Throwable) {
            // Never let diagnostics fail during shutdown.
        }
    }
    println("Hamilcar starting...")
    println("  data dir : ${Config.dataDir}")
    println("  web port : ${Config.webPort}")
    println("  ua port  : ${Config.serverPort}")
    Db.connect()
    Db.initSchema()
    Db.clearLogs()
    Db.seedServer()
    hamilcar.state.PresetRepository.ensureBuiltIns()
    // Nothing is running in this process yet: reset persisted runtime state.
    ServerRepository.updateStatus("stopped", null)
    ClientRepository.resetAllToDisconnected()
    val server = embeddedServer(Netty, port = Config.webPort, host = "0.0.0.0") {
        configureRouting()
    }
    server.start(wait = false)
    println("Hamilcar running on http://0.0.0.0:${Config.webPort}")

    // Bring the embedded UA server up with its saved (or seeded default) configuration.
    val started = hamilcar.server.ServerManager.start()
    if (started.ok) {
        println("OPC-UA server autostarted on port ${ServerRepository.get().port}")
    } else {
        println("OPC-UA server autostart failed: ${started.reason}")
    }

    Runtime.getRuntime().addShutdownHook(Thread({
        try { hamilcar.server.ServerManager.stop() } catch (_: Throwable) {}
    }, "hamilcar-shutdown"))

    // Keep the process alive; the web engine and UA server run their own threads.
    Thread.currentThread().join()
}