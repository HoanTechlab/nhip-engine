plugins {
    id("bzn.java-conventions")
    application
}

application {
    mainClass = "bzn.gateway.GatewayMain"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

dependencies {
    api(project(":server:engine:bzn-protocol"))
    api(project(":server:engine:bzn-core"))
    implementation(platform(libs.netty.bom))
    implementation(libs.netty.transport)
    implementation(libs.netty.handler)
    implementation(libs.netty.codec.http)
    implementation(libs.netty.epoll)
    implementation(libs.netty.io.uring)
    // Mã gốc (JNI) của epoll và io_uring; không có thì gateway tự lùi về NIO.
    runtimeOnly(variantOf(libs.netty.epoll) { classifier("linux-x86_64") })
    runtimeOnly(variantOf(libs.netty.io.uring) { classifier("linux-x86_64") })
    implementation(libs.jnats)
    api(libs.nimbus.jose.jwt)
    implementation(libs.slf4j.api)
    runtimeOnly(libs.logback.classic)

    testImplementation(project(":server:engine:bzn-testkit"))
    testImplementation(project(":server:services:cell"))
    testImplementation(libs.hikari)
    testImplementation(project(":server:examples:test-games"))
    testImplementation(project(":server:games:spy"))
    testImplementation(project(":server:services:identity"))
    // T-S1-7: chỉ nối phòng và ví thật trong bài kiểm thử giao tiếp xuyên suốt.
    testImplementation(project(":server:engine:bzn-runtime"))
    testImplementation(project(":server:services:wallet"))
    testImplementation(libs.postgresql)
}

// Netty nạp thư viện gốc (epoll/io_uring) bằng System.loadLibrary; cho phép rõ ràng để không có cảnh báo.
tasks.withType<Test>().configureEach { jvmArgs("--enable-native-access=ALL-UNNAMED") }

// Test đo tải (T-S2-1) có thẻ "load": không chạy trong `./gradlew build`; chạy bằng :server:services:gateway:loadTest.
tasks.test { useJUnitPlatform { excludeTags("load") } }

val loadTest = tasks.register<Test>("loadTest") {
    group = "verification"
    description = "Đo tải gateway (T-S2-1): -Pload.connections=N -Pload.rate=R -Pload.seconds=S"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("load") }
    outputs.upToDateWhen { false }
    maxHeapSize = providers.gradleProperty("load.clientHeap").getOrElse("4g")
    testLogging { showStandardStreams = true }
    for (key in listOf("connections", "rate", "seconds", "rooms", "gwJvmArgs", "gwTransport", "report")) {
        providers.gradleProperty("load.$key").orNull?.let { systemProperty("bzn.load.$key", it) }
    }
}

// Môi trường dev cho test client TypeScript (S4): NATS + hai gateway + ví/phòng giả + máy chủ điều khiển loopback.
// Dừng bằng cách đóng stdin (hoặc Ctrl+C); luôn dừng container. In một dòng `DEV_HARNESS_READY {json}`.
tasks.register<JavaExec>("devHarness") {
    group = "verification"
    description = "Chạy môi trường dev cho test client TypeScript (S4); đóng stdin để dừng"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "bzn.gateway.dev.DevHarness"
    // Phòng dev có thể mở suốt nhiều lần build. JAR bị ghi lại khi JVM chưa nạp hết lớp
    // sẽ khiến các trận mở sau đó lỗi NoClassDefFoundError.
    val workspace = rootProject.layout.projectDirectory.asFile
    val runtimeCopy = objects.fileCollection()
    doFirst {
        val launch = this as JavaExec
        val dir = kotlin.io.path.createTempDirectory(temporaryDir.toPath(), "harness-").toFile()
        dir.deleteOnExit()
        val entries = launch.classpath.files.mapIndexed { index, source ->
            if (source.isFile && source.extension == "jar" && source.startsWith(workspace)) {
                source.copyTo(dir.resolve("$index-${source.name}")).also { it.deleteOnExit() }
            } else source
        }
        launch.classpath = runtimeCopy.from(entries)
    }
    systemProperty("bzn.test.soak", providers.environmentVariable("BZN_SOAK_SECONDS")
        .map { (it.toLongOrNull() ?: 0L) > 0 }.getOrElse(false))
    for (key in listOf("BZN_CURRENCY_DISPLAY", "BZN_TEST_VOICE_RELAY", "BZN_VOICE_TURN_URLS", "BZN_VOICE_TURN_SECRET_FILE",
            "BZN_VOICE_TURN_TTL_SECONDS")) {
        providers.environmentVariable(key).orNull?.let { environment(key, it) }
    }
    val players = providers.gradleProperty("roundPlayers").getOrElse("3")
    systemProperty("bzn.test.clockRooms", providers.gradleProperty("clockRooms").getOrElse("0"))
    systemProperty("bzn.test.spyRooms", providers.gradleProperty("spyRooms").getOrElse("0"))
    // Chỉ phiên devHarness nạp gói thử bên ngoài. Bản cài cổng giữ nguyên.
    providers.gradleProperty("sampleJar").orNull?.let {
        classpath(rootProject.files(it))
        systemProperty("bzn.test.sampleModule", providers.gradleProperty("sampleModule").get())
        systemProperty("bzn.test.sampleCapacity", providers.gradleProperty("sampleCapacity").get())
    }
    val rooms = providers.gradleProperty("loadRooms").getOrElse("0")
    val nodes = providers.gradleProperty("loadNodes").getOrElse("1")
    val lanes = providers.gradleProperty("loadLanes").getOrElse("1")
    if (providers.gradleProperty("journalHarness").isPresent) args("journal", players, rooms, lanes, nodes)
    else if (providers.gradleProperty("roundHarness").isPresent) args("round", players)
    standardInput = System.`in`
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    environment("TESTCONTAINERS_RYUK_DISABLED", "true")
}
