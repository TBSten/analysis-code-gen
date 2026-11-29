@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.analysis

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
import me.tbsten.analysis.code.gen.processor.HybridExposure
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import org.jetbrains.kotlin.analysis.api.lifetime.KaLifetimeToken
import org.jetbrains.kotlin.analysis.api.platform.lifetime.KaLifetimeTracker
import org.jetbrains.kotlin.analysis.api.platform.lifetime.KotlinLifetimeTokenFactory

/**
 * `KaSymbol` / `KaType` などの寿命を、`analyze { }` の中に限る Token（LIF-02、ADR-081）。
 *
 * KSP2 の standalone は常にアクセスできる Token を使うので、`analyze` の外に持ち出した値を使っても、
 * 無効になるまで（次のラウンドまで）何も起きない。Processor が値を持ち出す不具合は、ラウンドを増やしたときに
 * 突然現れる（LIF-01）より、持ち出した場所で分かる方が直しやすい。そのため `analyze` の外での利用を、
 * 原因が分かる例外（`KaInaccessibleLifetimeOwnerAccessException`）にする。
 *
 * - 有効性（[isValid]）は、ソースが変わったとき（ラウンドで生成物が増えたとき）に false になる。KSP2 と同じ
 * - アクセスできるか（[isAccessible]）は、いまのスレッドが `analyze { }` の中にいるかどうか。ただし [AnalysisLifetimePolicy.strict] の
 *   中だけ。KSP Bridge は KSP2 と同じく `KSFile` などが遅延して `KaSymbol` を使うので、Native Processor の実行中に限って検出する
 */
internal class AnalysisScopeLifetimeToken(
    private val project: Project,
    private val modificationTracker: ModificationTracker,
) : KaLifetimeToken() {
    private val createdAt = modificationTracker.modificationCount

    override fun isValid(): Boolean = createdAt == modificationTracker.modificationCount

    override fun getInvalidationReason(): String {
        check(!isValid()) { "有効な寿命 Token の無効化の理由は取れない" }
        return "解析環境が更新された（前のラウンドの値は次のラウンドで使えない）"
    }

    override fun isAccessible(): Boolean =
        !AnalysisLifetimePolicy.isStrict ||
            KaLifetimeTracker.getInstance(project).currentToken != null ||
            AnalysisLifetimePolicy.isInternalAccess()

    override fun getInaccessibilityReason(): String {
        check(!isAccessible()) { "アクセスできる寿命 Token の理由は取れない" }
        return "lifetime の外で使われた（analyze { } の外）。KaSymbol・KaType は analyze { } の中でだけ使える（持ち出す必要があれば createPointer() を使う）"
    }
}

internal class AnalysisScopeLifetimeTokenFactory : KotlinLifetimeTokenFactory {
    override val identifier = AnalysisScopeLifetimeToken::class

    override fun create(
        project: Project,
        modificationTracker: ModificationTracker,
    ): KaLifetimeToken = AnalysisScopeLifetimeToken(project, modificationTracker)
}

/**
 * `analyze { }` の外での利用を検出する範囲（LIF-02、ADR-081、ADR-090）。Processor の process / finish の間だけ strict にする。
 *
 * KSP Bridge の KS 実装（KSFile など）は KSP2 と同じく遅延して `KaSymbol` を使う。そこで Bridge は
 * [strict] に内部のパッケージ接頭辞を渡し、`analyze { }` の外での利用のうち、AA の呼び出しを除いた直近の呼び出し元が
 * そのパッケージのクラスなら許す。Processor のコードが直接使う場合（Hybrid API で持ち出した `KaSymbol` など。HYB-03）は検出する。
 */
@InternalAnalysisCodegenApi
public object AnalysisLifetimePolicy {
    private val internalPackages = ThreadLocal<List<String>?>()

    internal val isStrict: Boolean get() = internalPackages.get() != null

    public fun <T> strict(
        internalCallerPackages: List<String> = emptyList(),
        block: () -> T,
    ): T {
        val previous = internalPackages.get()
        internalPackages.set(internalCallerPackages)
        try {
            return block()
        } finally {
            internalPackages.set(previous)
        }
    }

    /**
     * AA（と IntelliJ、この Token）のフレームを除いた直近の呼び出し元が、許されたパッケージのクラスか。
     *
     * 呼び出し元が Kotlin の標準ライブラリ・JDK（`HashMap` の hashCode、`Sequence` の iterator など）なら許す。
     * KS 実装が返す遅延した値（`Sequence` やコレクション）を Processor が回したときに、`analyze { }` の外で AA が呼ばれるだけで、
     * Processor が `KaSymbol` のメンバーを直接呼んだのではないため（KSPT）。直接呼んだ場合（Hybrid API で持ち出した `KaSymbol` の
     * `psi` など。HYB-03）は、呼び出し元が Processor のクラスなので検出する。
     */
    internal fun isInternalAccess(): Boolean {
        val packages = internalPackages.get().orEmpty()
        if (packages.isEmpty()) return false
        // ⭐️ Hybrid API を通っていなければ、Processor が AA の値を持ち出すことは無いので、スタックを調べずに許す（ADR-101）
        if (!HybridExposure.isExposed) return true
        val caller =
            StackWalker.getInstance().walk { frames ->
                frames
                    .map { it.className }
                    .filter { name -> !name.startsWith(thisPackage) && analysisPrefixes.none { name.startsWith(it) } }
                    .findFirst()
                    .orElse(null)
            } ?: return true
        return libraryPrefixes.any { caller.startsWith(it) } || packages.any { caller.startsWith(it) }
    }

    private val thisPackage = AnalysisLifetimePolicy::class.java.packageName + "."
    private val analysisPrefixes = listOf("org.jetbrains.kotlin.", "com.intellij.")
    private val libraryPrefixes = listOf("kotlin.", "kotlinx.", "java.", "jdk.", "sun.")
}
