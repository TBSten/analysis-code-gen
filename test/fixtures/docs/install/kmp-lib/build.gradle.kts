plugins {
    kotlin("multiplatform")
    id("me.tbsten.analysis.code.gen")
}

kotlin {
    jvm()
    iosArm64()
}

analysisCodeGen {
    sourceSets {
        commonMain { processor(project(":hello-processor")) }
    }
}
