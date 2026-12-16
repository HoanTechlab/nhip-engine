pluginManagement {
    includeBuild("build-logic")
    repositories { gradlePluginPortal() }
}
plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories { mavenCentral() }
}

rootProject.name = "bitzero-next"

include(
    ":server:engine:bzn-core",
    ":server:engine:bzn-archetypes",
    ":server:engine:bzn-protocol",
    ":server:engine:bzn-testkit",
    ":server:engine:bzn-journal",
    ":server:engine:bzn-cluster",
    ":server:engine:bzn-runtime",
    ":server:services:wallet",
    ":server:services:gateway",
    ":server:services:identity",
    ":server:services:cell",
    ":server:services:wallet-tb",
    ":server:examples:test-games",
    ":server:games:spy",
    ":server:architecture-tests",
)
