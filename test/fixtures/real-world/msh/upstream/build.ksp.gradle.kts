// ルートは何もしない。取り込む側のプロジェクトだけが設定を持つ
// ⭐️ Kotlin 2.5 以降は、サブプロジェクトごとに Kotlin plugin を適用するとエラーになる。親のルートに apply false で 1 度だけ載せる（ADR-139）
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}
