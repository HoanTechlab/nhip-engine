plugins {
    id("bzn.java-conventions")
    application
}

application { mainClass = "bzn.identity.IdentityMain" }

dependencies {
    api(project(":server:engine:bzn-core"))
    api(libs.nimbus.jose.jwt)
    implementation(project(":server:engine:bzn-protocol"))
    implementation(libs.jnats)
    implementation(libs.bouncycastle)
    implementation(libs.postgresql)
    implementation(libs.flyway.core)
    implementation(libs.flyway.postgresql)
    implementation(libs.hikari)
    runtimeOnly(libs.logback.classic)
    testImplementation(project(":server:engine:bzn-testkit"))
    testImplementation(project(":server:services:cell"))
}
