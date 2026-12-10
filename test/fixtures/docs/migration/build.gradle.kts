plugins {
    // 複数モジュールでは、plugin の版をルートで 1 回だけ指定し、各モジュールでは版を書かずに適用する
    kotlin("jvm") version "2.5.0" apply false
    id("com.google.devtools.ksp") version "2.3.15" apply false
    id("me.tbsten.analysis.code.gen") version "0.1.0" apply false
}
