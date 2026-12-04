plugins { id("bzn.java-conventions") }

// Chạy RoomHost/NodeAgent thật: hộp thư tuần tự trên luồng ảo, journal trên PostgreSQL (JdbcJournalStore).
dependencies {
    api(project(":server:engine:bzn-cluster"))
    testImplementation(project(":server:engine:bzn-testkit"))
    testImplementation(libs.postgresql)
    testImplementation(libs.flyway.postgresql)
}
