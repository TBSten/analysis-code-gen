// K: 公式 KSP2 + 元の Moshi codegen（比較の基準）。Processor のオプションで proguard ルールの生成を止める（RW-MSH-N2）
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ksp)
}

ksp {
    arg("moshi.generateProguardRules", "false")
}

dependencies {
    implementation(rw.moshi.runtime)
    ksp(rw.moshi.codegen)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
