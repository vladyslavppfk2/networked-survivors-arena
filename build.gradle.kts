// Один модуль, у якому три програми: ігровий сервер (game), REST API (backend) і боти (bots).
// Код спільний, але запускаються вони окремими процесами.
plugins {
    java
}

group = "ua.diploma.survivors"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

dependencies {
    // Spring Boot BOM — єдине джерело версій, тому нижче їх не вказано.
    val springBoot = platform("org.springframework.boot:spring-boot-dependencies:4.2.0")
    implementation(springBoot)
    testImplementation(springBoot)

    // Ігровий сервер: лише логи і читання YAML.
    implementation("org.slf4j:slf4j-api")
    implementation("org.yaml:snakeyaml")
    runtimeOnly("ch.qos.logback:logback-classic")

    // Backend.
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    // Боти: розбір JSON-відповідей backend-а.
    implementation("tools.jackson.core:jackson-databind")

    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 25
    // -parameters: Spring читає імена параметрів методів (@PathVariable, @Query).
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing,-serial,-classfile", "-parameters"))
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// ---- Запуск. Усі програми стартують з кореня репозиторію: там dev-keys/, config/ і metrics/. ----

fun registerProgram(name: String, main: String, about: String, vararg arguments: String) =
    tasks.register<JavaExec>(name) {
        group = "survivors"
        description = about
        classpath = sourceSets["main"].runtimeClasspath
        mainClass = "ua.diploma.survivors.$main"
        args(*arguments)
    }

registerProgram("runGame", "game.Main", "Ігровий сервер (UDP 7777)", "--config", "config/server.yaml")
registerProgram("runBackend", "backend.BackendApplication", "REST API (HTTP 8080)")
registerProgram("bots", "bots.Main", "Боти; параметри: --args=\"--count 3 --seconds 30\"")
registerProgram("experiment", "bots.Experiment", "Експерименти зі сценаріїв experiments/scenarios; --args=\"--only b- --repeats 1\"")
registerProgram("genKeys", "bots.Main", "Створює dev-ключі в dev-keys/", "gen-keys")
registerProgram("generateMovementVectors", "game.sim.MovementVectors",
    "Оновлює еталонні траєкторії в shared-protocol/movement-vectors/")
registerProgram("generateGearVectors", "game.sim.GearVectors",
    "Оновлює числа зброї й амулетів для магазину: shared-protocol/test-vectors/gear-stats.json")
registerProgram("generateSnapshotVectors", "protocol.replication.SnapshotVectors",
    "Оновлює shared-protocol/test-vectors/snapshots.json")

// Усі jar-и в одній папці: звідси їх бере Dockerfile.
tasks.register<Sync>("collectJars") {
    from(tasks.jar, configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("app"))
}
