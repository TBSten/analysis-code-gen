package me.tbsten.analysis.code.gen.engine

import java.io.File

/**
 * rootDir からの相対パスを、`File.relativeTo`（パスを部品に分解する）を使わずに文字列で求める（ACG-86）。
 *
 * 1,000 ファイルの並べ替えやハッシュのたびに呼ばれるので、`relativeTo` の分解だけで全件処理の 5% 前後かかっていた。
 * 正規化済みの絶対パス（`.` や `..` を含まない）が rootDir の下にあるときだけ近道を使い、それ以外は従来の `File` の計算に任せる。
 */
internal class RootRelative(
    private val rootDir: File,
) {
    private val prefix: String = rootDir.absoluteFile.invariantSeparatorsPath.trimEnd('/') + "/"

    /** [absolutePath]（区切りは `/`）が rootDir の下にあれば相対パス。近道が使えなければ null。 */
    fun fast(absolutePath: String): String? =
        if (absolutePath.startsWith(prefix) &&
            !absolutePath.contains("/./") &&
            !absolutePath.contains("/../") &&
            !absolutePath.endsWith("/.")
        ) {
            absolutePath.substring(prefix.length)
        } else {
            null
        }
}
