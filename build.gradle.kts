plugins {
    kotlin("jvm") version "2.0.21"
    kotlin("plugin.serialization") version "2.0.21"
    application
    id("com.gradleup.shadow") version "9.6.1"
}

group = "hamilcar"
version = "0.1.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-stdlib")
    implementation("io.ktor:ktor-server-core:3.0.0")
    implementation("io.ktor:ktor-server-netty:3.0.0")
    implementation("io.ktor:ktor-server-content-negotiation:3.0.0")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.0.0")
    implementation("io.ktor:ktor-server-cors:3.0.0")
    implementation("io.ktor:ktor-server-status-pages:3.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.xerial:sqlite-jdbc:3.54.1.0")
    implementation("org.eclipse.milo:milo-sdk-server:1.2.0-RC3")
    implementation("org.eclipse.milo:milo-sdk-client:1.2.0-RC3")
    implementation("ch.qos.logback:logback-classic:1.5.6")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    mainClass.set("hamilcar.MainKt")
}

tasks.test {
    useJUnitPlatform()
    // Each test class binds its own OPC-UA port (4841-4860) and has its own @TempDir and
    // JVM-wide Db singleton, so classes are safe to run concurrently in separate forks.
    // Two forks measured fastest here; at 6 the 10 s alarm-event wait misses under load.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, 2)
}

// Build frontend before processing resources. Directory values (not `file(...)`/script
// references) keep these Exec tasks serializable for the configuration cache.
val frontendDir = layout.projectDirectory.dir("frontend")

tasks.register<Exec>("frontendInstall") {
    workingDir = frontendDir.asFile
    commandLine("npm", "ci")
    inputs.file(frontendDir.file("package.json"))
    inputs.file(frontendDir.file("package-lock.json"))
    outputs.dir(frontendDir.dir("node_modules"))
}

tasks.register<Exec>("frontendBuild") {
    dependsOn("frontendInstall")
    workingDir = frontendDir.asFile
    commandLine("npm", "run", "build")
}

tasks.processResources {
    dependsOn("frontendBuild")
}

tasks.shadowJar {
    archiveFileName.set("hamilcar.jar")
    manifest {
        attributes["Main-Class"] = "hamilcar.MainKt"
    }
    mergeServiceFiles()
}