plugins { id("bzn.java-conventions") }

// Quy tắc kiến trúc kiểm trên mã main của mọi module engine/service (kế hoạch bản 2.1 mục 10).
dependencies {
    testImplementation(project(":server:engine:bzn-core"))
    testImplementation(project(":server:engine:bzn-protocol"))
    testImplementation(project(":server:engine:bzn-testkit"))
    testImplementation(project(":server:engine:bzn-journal"))
    testImplementation(project(":server:engine:bzn-cluster"))
    testImplementation(project(":server:engine:bzn-runtime"))
    testImplementation(project(":server:services:wallet"))
    testImplementation(project(":server:services:gateway"))
    testImplementation(project(":server:services:identity"))
    testImplementation(project(":server:services:cell"))
    testImplementation(project(":server:examples:test-games"))
    testImplementation(project(":server:games:spy"))
    testImplementation(project(":server:services:wallet-tb"))
    testImplementation(libs.archunit)
}
