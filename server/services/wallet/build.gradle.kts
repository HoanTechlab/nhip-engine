plugins { id("bzn.java-conventions") }

dependencies {
    implementation(project(":server:engine:bzn-core"))
    api(libs.flyway.core)
    runtimeOnly(libs.flyway.postgresql)
    runtimeOnly(libs.postgresql)
    testImplementation(project(":server:engine:bzn-testkit"))
    testImplementation(libs.postgresql)
    testImplementation(libs.flyway.postgresql)
}
