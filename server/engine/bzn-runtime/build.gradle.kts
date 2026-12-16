plugins { id("bzn.java-conventions") }

// Chạy RoomHost/NodeAgent thật: hộp thư tuần tự trên luồng ảo, journal trên PostgreSQL (JdbcJournalStore).
dependencies {
    api(project(":server:engine:bzn-cluster"))
    testImplementation(project(":server:engine:bzn-testkit"))
    testImplementation(libs.postgresql)
    testImplementation(libs.hikari)
    testImplementation(libs.flyway.postgresql)
    // Ví và NATS chỉ được dùng trong bài T-S1-3 tới dịch vụ ví thật.
    testImplementation(project(":server:services:wallet"))
    testImplementation(libs.jnats)
}
