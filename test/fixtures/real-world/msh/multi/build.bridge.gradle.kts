// ⭐️ Kotlin プラグインをルートで先に読み込む（:core と :app で別々の ClassLoader に載ると重複登録で落ちるのを避ける）
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}
