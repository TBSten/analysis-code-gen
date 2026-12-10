plugins {
    // 利用者の Kotlin。analysisCodeGen は同じ版の Analysis API を読み込む。複数モジュールでは版をルートで 1 回だけ指定する
    kotlin("jvm") version "2.5.0" apply false
    kotlin("multiplatform") version "2.5.0" apply false
    id("me.tbsten.analysis.code.gen") version "0.1.0" apply false
}
