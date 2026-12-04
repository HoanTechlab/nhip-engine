plugins {
    id("bzn.java-conventions")
    alias(libs.plugins.protobuf)
}

dependencies {
    api(libs.protobuf.java)
    testImplementation(project(":server:engine:bzn-core"))
}

sourceSets {
    main {
        proto { srcDir(rootProject.layout.projectDirectory.dir("protocol/proto")) }
    }
}

protobuf {
    protoc { artifact = libs.protobuf.protoc.get().toString() }
}

// Mã sinh tự động có cảnh báo ngoài tầm kiểm soát; module này không áp -Werror.
tasks.named<JavaCompile>("compileJava") { options.compilerArgs.remove("-Werror") }

tasks.withType<Test>().configureEach {
    systemProperty("bzn.protocol.testdata", rootProject.layout.projectDirectory.dir("protocol/testdata").asFile.path)
}
