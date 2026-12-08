// N: analysisCodeGen + Moshi codegen の Native 書き直し版。Processor のオプションで proguard ルールの生成を止める（RW-MSH-N2）
plugins {
    alias(libs.plugins.kotlin.jvm)
    id("me.tbsten.analysis.code.gen")
}

analysisCodeGen {
    arg("moshi.generateProguardRules", "false")
    sourceSets {
        main { processor(rw.moshi.native) }
    }
}

dependencies {
    implementation(rw.moshi.runtime)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
