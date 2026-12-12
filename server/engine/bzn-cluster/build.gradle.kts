plugins { id("bzn.java-conventions") }

// Sở hữu phòng, rào, phục hồi, đặt phòng (S1). Logic thuần, đơn luồng; I/O qua cổng RoomIo/NodeIo
// để cùng một mã chạy được trong DST (bzn-testkit) và trên PostgreSQL thật (bzn-runtime).
dependencies {
    api(project(":server:engine:bzn-core"))
    api(project(":server:engine:bzn-archetypes"))
    api(project(":server:engine:bzn-journal"))
    testImplementation(project(":server:engine:bzn-testkit"))
}
