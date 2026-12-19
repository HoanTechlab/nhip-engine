plugins {
    id("bzn.java-conventions")
    alias(libs.plugins.protobuf)
}

dependencies {
    implementation(project(":server:engine:bzn-archetypes"))
    implementation(libs.protobuf.java)
}

protobuf {
    protoc { artifact = libs.protobuf.protoc.get().toString() }
}

// Đóng hàm dùng chung vào cùng gói luật để mã băm bao phủ cả mã thực thi.
sourceSets.main {
    java.srcDir(rootProject.file("server/engine/bzn-social/src/main/java"))
}
