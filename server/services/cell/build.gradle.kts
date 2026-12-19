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
    testImplementation(project(":server:examples:test-games"))
    testImplementation(project(":server:games:spy"))
    testImplementation(project(":server:engine:bzn-testkit"))
    testImplementation(libs.postgresql)
}

// Khởi động đúng bản cài để phát hiện phụ thuộc bị che bởi classpath của test.
tasks.test {
    dependsOn(tasks.installDist)
    val lib = layout.buildDirectory.dir("install/cell/lib")
    inputs.dir(lib).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("bzn.cell.lib", lib.get().asFile.absolutePath)
    val sample = rootProject.layout.projectDirectory.dir("tools/sdk/example")
    inputs.dir(sample).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("bzn.sdk.example", sample.asFile.absolutePath)
}
