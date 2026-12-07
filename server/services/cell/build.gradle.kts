plugins { id("bzn.java-conventions") }

dependencies {
    api(project(":server:engine:bzn-runtime"))
    api(project(":server:services:wallet"))
    api(libs.jnats)
    implementation(project(":server:services:gateway"))
    testImplementation(project(":server:engine:bzn-testkit"))
    testImplementation(libs.postgresql)
}
