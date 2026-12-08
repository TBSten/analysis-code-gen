// 移行前: 公式 KSP2 で cream を動かす
plugins {
    kotlin("jvm") version "2.4.21"
    id("com.google.devtools.ksp") version "2.3.15"
}

dependencies {
    implementation("me.tbsten.cream:cream-runtime:0.10.0")
    ksp("me.tbsten.cream:cream-ksp:0.10.0")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
