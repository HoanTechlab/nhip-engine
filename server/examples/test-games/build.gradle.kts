plugins { id("bzn.java-conventions") }

dependencies {
    implementation(project(":server:engine:bzn-archetypes"))
}

tasks.test { inputs.property("gameReturnSimulation", providers.environmentVariable("BZN_P1_RTP").orElse("0")) }
