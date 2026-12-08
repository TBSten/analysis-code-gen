// ⭐️ Kotlin プラグインをルートで先に読み込む（:core と :app で別々の ClassLoader に載ると js の nodejs() が重複登録で落ちる）
plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
}
