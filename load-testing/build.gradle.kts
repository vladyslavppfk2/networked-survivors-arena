plugins {
    id("survivors.java-conventions")
    application
}

description = "Headless-боти та запуск сценаріїв експериментів (Phase 3+)"

dependencies {
    implementation(project(":protocol-java"))
    implementation(libs.slf4j.api)
    implementation(libs.jackson.databind)
    runtimeOnly(libs.logback.classic)

    // Інтеграційні тести піднімають справжній game server у тому ж процесі.
    testImplementation(project(":game-server"))
    testRuntimeOnly(libs.logback.classic)
}

application {
    mainClass = "ua.diploma.survivors.loadtest.Main"
    applicationName = "load-testing"
}

// Запуск з кореня репозиторію: там лежать dev-keys/.
tasks.named<JavaExec>("run") {
    workingDir = rootDir
}
