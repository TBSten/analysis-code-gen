// ビルドしない参考ソース: 共通の SourceSet の解析で見える API は、その SourceSet の metadata コンパイルと同じ。
// 次の例は commonMain では解決できない（compileKotlinJvm では通る）ので、わざとビルドの対象にしない
package com.example

// commonMain
val file = java.io.File("a.txt") // commonMain の解析ではエラー（compileKotlinJvm では通る）
