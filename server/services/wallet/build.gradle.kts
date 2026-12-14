plugins { id("bzn.java-conventions") }

dependencies {
    implementation(project(":server:engine:bzn-core"))
    api(libs.flyway.core)
    runtimeOnly(libs.flyway.postgresql)
    implementation(libs.postgresql) // đọc tên ràng buộc trong báo lỗi để phân loại lỗi 23514 (W0b)
    testImplementation(project(":server:engine:bzn-testkit"))
    testImplementation(libs.postgresql)
    testImplementation(libs.flyway.postgresql)
}

tasks.test {
    useJUnitPlatform { excludeTags("load", "bound") }
}

// T-S3-6: đo tải trên PostgreSQL ghi bền. Tham số: -Pload.players=100000 -Pload.seconds=60 -Pload.clients=512
// -Pload.rate=0 (vòng mở: số thao tác/giây) -Pload.lanes=16 -Pload.maxBatch=64 -Pload.lingerMicros=0
// -Pload.crash=true -Pload.pgCpus=4
tasks.register<Test>("loadTest") {
    description = "T-S3-6: đo tải Wallet Service (PostgreSQL 18.7, fsync bật), node chết giữa tải."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("load") }
    outputs.upToDateWhen { false }
    maxHeapSize = "3g"
    testLogging { showStandardStreams = true }
    listOf("players", "seconds", "clients", "rate", "lanes", "maxBatch", "lingerMicros", "crash", "pgCpus", "fsync", "pglog", "measureEvery", "roomRetry").forEach { k ->
        providers.gradleProperty("load.$k").orNull?.let { systemProperty("load.$k", it) }
    }
    systemProperty("load.report", layout.buildDirectory.file("reports/wallet-load/result.txt").get().asFile.path)
    if (providers.gradleProperty("load.gclog").isPresent) {
        jvmArgs("-Xlog:gc:file=" + layout.buildDirectory.file("reports/wallet-load/gc.log").get().asFile.path)
    }
}

// S5: đóng CellDrill (lớp test + thư viện) thành thư mục lib để dựng image chạy trong ô thử (deploy/cell-local).
val drillJar = tasks.register<Jar>("drillJar") {
    archiveClassifier = "drill"
    from(sourceSets.test.get().output)
}
tasks.register<Sync>("drillDist") {
    description = "Thư viện cho image diễn tập S5 (CellDrill)"
    from(tasks.jar, drillJar)
    from(sourceSets.test.get().runtimeClasspath.filter { it.isFile && it.name.endsWith(".jar") })
    into(layout.buildDirectory.dir("drill/lib"))
}

tasks.register<Test>("boundTest") {
    description = "T-BOUND: tải gấp đôi mức đo trên ví cục bộ trong 60 giây"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("bound") }
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
}
