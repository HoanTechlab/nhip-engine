plugins {
    id("bzn.java-conventions")
    application
}

application { mainClass = "bzn.cell.WalletMain" }

dependencies {
    api(project(":server:engine:bzn-runtime"))
    api(project(":server:services:wallet"))
    api(libs.jnats)
    implementation(libs.hikari)
    implementation(libs.postgresql)
    implementation(project(":server:services:gateway"))
    testImplementation(project(":server:engine:bzn-testkit"))
    testImplementation(libs.postgresql)
}
