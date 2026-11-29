// B: analysisCodeGen の Bridge + 元の Moshi codegen（上流 kotlin/tests/extra-moshi-test-module/src/main/kotlin をそのまま流す。ADR-092）
plugins {
    alias(libs.plugins.kotlin.jvm)
}

val upstream: File =
    providers.gradleProperty("acg.upstream.dir").map(::File).orNull
        ?: error("-Pacg.upstream.dir=<Moshi の checkout> が要る")

kotlin {
    compilerOptions {
        optIn.add("kotlin.ExperimentalStdlibApi")
    }
    sourceSets {
        main { kotlin.srcDir(upstream.resolve("kotlin/tests/extra-moshi-test-module/src/main/kotlin")) }
    }
}

dependencies {
    implementation(rw.moshi.runtime)
}

tasks.test {
    // 上流の ExtendsPlatformClassWithProtectedField が ByteArrayOutputStream.buf を触る
    jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED")
}
