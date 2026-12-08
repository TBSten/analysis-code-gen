// K: 公式 KSP2 + 元の Moshi codegen（上流 kotlin/tests/codegen-only/src/test/kotlin をそのまま流す。ADR-100）
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ksp)
}

val upstream: File =
    providers.gradleProperty("acg.upstream.dir").map(::File).orNull
        ?: error("-Pacg.upstream.dir=<Moshi の checkout> が要る")

kotlin {
    compilerOptions {
        optIn.add("kotlin.ExperimentalStdlibApi")
    }
    sourceSets {
        test { kotlin.srcDir(upstream.resolve("kotlin/tests/codegen-only/src/test/kotlin")) }
    }
}

dependencies {
    "kspTest"(rw.moshi.codegen)
    testImplementation(project(":extra"))
    testImplementation(rw.moshi.runtime)
    testImplementation(rw.moshi.kotlin)
    testImplementation(kotlin("reflect"))
    testImplementation(rw.junit)
    testImplementation(rw.assertj)
    testImplementation(rw.truth)
}

tasks.test {
    // 上流の ExtendsPlatformClassWithProtectedField が ByteArrayOutputStream.buf を触る
    jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED")
}
