// Quy ước chung cho mọi module Java: Java 25, cảnh báo là lỗi, JUnit Platform, test Docker chỉ bind loopback.
plugins { `java-library` }

val libs = the<VersionCatalogsExtension>().named("libs")
fun lib(alias: String) = libs.findLibrary(alias).get()

java {
    toolchain { languageVersion = JavaLanguageVersion.of(libs.findVersion("java").get().requiredVersion) }
}


dependencies {
    testImplementation(platform(lib("junit-bom")))
    testImplementation(lib("junit-jupiter"))
    testImplementation(lib("assertj"))
    testRuntimeOnly(lib("junit-launcher"))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = libs.findVersion("java").get().requiredVersion.toInt()
    // Không bật --enable-preview (ADR-0001). Mã sinh tự động được loại khỏi -Werror ở module protocol.
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-serial", "-Xlint:-processing", "-Werror"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Ryuk mở port ra mọi giao diện mạng; tắt nó, mỗi test tự dừng container (BznContainers).
    environment("TESTCONTAINERS_RYUK_DISABLED", "true")
    systemProperty("bzn.dst.seeds", providers.gradleProperty("dstSeeds").getOrElse("500"))
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
