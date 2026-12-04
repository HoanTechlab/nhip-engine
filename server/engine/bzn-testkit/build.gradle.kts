plugins { id("bzn.java-conventions") }

dependencies {
    api(project(":server:engine:bzn-core"))
    api(platform(libs.testcontainers.bom))
    api(libs.testcontainers.postgresql)
}
