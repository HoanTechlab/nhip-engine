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
