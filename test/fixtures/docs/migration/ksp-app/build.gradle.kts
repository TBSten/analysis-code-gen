plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp")
    application
}

dependencies {
    ksp(project(":hello-ksp-processor"))
}

ksp {
    arg("hello.verbose", "true")
}

// app と同じソースを使う（移行の前後で生成物を比べる）
kotlin.sourceSets.main { kotlin.srcDir("../app/src/main/kotlin") }

application { mainClass = "com.example.MainKt" }
