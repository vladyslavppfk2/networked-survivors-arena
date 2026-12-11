plugins {
    id("survivors.java-conventions")
    application
}

description = "Авторитетний ігровий сервер (UDP, фіксований тік)"

dependencies {
    implementation(project(":protocol-java"))
    implementation(libs.slf4j.api)
    implementation(libs.snakeyaml)
    runtimeOnly(libs.logback.classic)
    testRuntimeOnly(libs.logback.classic)
}

application {
    mainClass = "ua.diploma.survivors.server.Main"
    applicationName = "game-server"
    applicationDefaultJvmArgs = listOf("-XX:+UseG1GC", "-Xms512m", "-Xmx1g", "-Dfile.encoding=UTF-8")
}

// `gradlew :game-server:run` запускається з кореня репозиторію — звідти ж відносні шляхи
// до dev-ключів (dev-keys/) і до папки metrics/.
tasks.named<JavaExec>("run") {
    workingDir = rootDir
    args("--config", "game-server/config/server.yaml")
}

// Еталонні траєкторії руху для паритет-тестів C#-клієнта (див. MovementVectors).
tasks.register<JavaExec>("generateMovementVectors") {
    group = "survivors"
    description = "Regenerates shared-protocol/movement-vectors/player-movement.json"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass = "ua.diploma.survivors.server.tools.MovementVectors"
    workingDir = rootDir
}
