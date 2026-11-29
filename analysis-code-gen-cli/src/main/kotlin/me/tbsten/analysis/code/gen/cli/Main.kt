package me.tbsten.analysis.code.gen.cli

import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream

/**
 * `analysis-codegen generate --model <project-model.json> [--unit <名前>]... [--force-full] [--format text|json]`（ADR-040、ADR-085）
 *
 * 終了コード: 0 = 成功、1 = 生成の失敗、2 = 入力の誤り（引数・モデル・実行単位・Processor の classpath）、3 = CLI 自身の想定外の例外。
 */
public fun main(args: Array<String>) {
    // ⭐️ 環境の文字コードに関係なく UTF-8 で出す（C ロケールだと日本語が ? になる）
    val out = PrintStream(FileOutputStream(FileDescriptor.out), true, Charsets.UTF_8)
    val err = PrintStream(FileOutputStream(FileDescriptor.err), true, Charsets.UTF_8)
    // ⭐️ AA の IntelliJ 基盤は、破棄したあとに AWT のイベントスレッドで例外を出すことがある。CLI の標準エラーは診断だけにする
    val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, e ->
        if (!thread.name.startsWith("AWT-EventQueue")) {
            if (defaultHandler != null) defaultHandler.uncaughtException(thread, e) else e.printStackTrace(err)
        }
    }
    System.exit(CliApp(out, err).run(args.toList()))
}
