rootProject.name = "networked-survivors"

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

include(
    "protocol-java",
    "game-server",
    "backend",
    "load-testing",
)
