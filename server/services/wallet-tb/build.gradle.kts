plugins { id("bzn.java-conventions") }

// Lõi sổ cái TigerBeetle cho Wallet Service (S3b, T-S3-7). Client gốc (JNI) chỉ nằm ở module này, không lẫn vào module
// PostgreSQL. API dùng chung (bzn.wallet.api) lấy từ module wallet.
dependencies {
    implementation(project(":server:engine:bzn-core"))
    api(project(":server:services:wallet"))
    api(libs.tigerbeetle.java)
    testImplementation(project(":server:engine:bzn-testkit"))
}

// Client TigerBeetle nạp thư viện native qua JNI: cho phép tường minh để JDK 25 không cảnh báo.
tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    useJUnitPlatform { excludeTags("load") }
}

// T-S3-7: cùng tải của T-S3-6 trên TigerBeetle 0.17.9. Tham số: -Pload.players=100000 -Pload.seconds=60
// -Pload.clients=512 -Pload.rate=0 (vòng mở: số thao tác/giây) -Pload.tbClients=1 -Pload.readClients=0 -Pload.balances=true
// -Pload.crash=none|client|server -Pload.tbCpus=4 -Pload.cacheGrid=512MiB -Pload.tbDisk=disk|tmpfs (tmpfs chỉ để đối chứng)
tasks.register<Test>("loadTest") {
    description = "T-S3-7: đo tải Wallet Service trên TigerBeetle 0.17.9 (một replica), lỗi client hoặc server giữa tải."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("load") }
    outputs.upToDateWhen { false }
    maxHeapSize = "3g"
    testLogging { showStandardStreams = true }
    listOf("players", "seconds", "clients", "rate", "tbClients", "readClients", "balances", "crash", "tbCpus", "cacheGrid", "tbDisk")
        .forEach { k -> providers.gradleProperty("load.$k").orNull?.let { systemProperty("load.$k", it) } }
    systemProperty("load.report", layout.buildDirectory.file("reports/wallet-tb-load/result.txt").get().asFile.path)
    if (providers.gradleProperty("load.gclog").isPresent) {
        jvmArgs("-Xlog:gc:file=" + layout.buildDirectory.file("reports/wallet-tb-load/gc.log").get().asFile.path)
    }
}
