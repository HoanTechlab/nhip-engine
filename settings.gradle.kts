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
    ":server:engine:bzn-protocol",
    ":server:engine:bzn-testkit",
    ":server:engine:bzn-journal",
    ":server:services:wallet",
    ":server:services:wallet-tb",
    ":server:architecture-tests",
)
