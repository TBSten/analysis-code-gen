@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.analysis

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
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

    override fun isAccessible(): Boolean = !AnalysisLifetimePolicy.isStrict || KaLifetimeTracker.getInstance(project).currentToken != null

    override fun getInaccessibilityReason(): String {
        check(!isAccessible()) { "アクセスできる寿命 Token の理由は取れない" }
        return "analyze { } の外で使われた。KaSymbol・KaType は analyze { } の中でだけ使える（持ち出す必要があれば createPointer() を使う）"
    }
}

internal class AnalysisScopeLifetimeTokenFactory : KotlinLifetimeTokenFactory {
    override val identifier = AnalysisScopeLifetimeToken::class

    override fun create(
        project: Project,
        modificationTracker: ModificationTracker,
    ): KaLifetimeToken = AnalysisScopeLifetimeToken(project, modificationTracker)
}

/** `analyze { }` の外での利用を検出する範囲（LIF-02）。Native Processor の process / finish の間だけ strict にする。 */
@InternalAnalysisCodegenApi
public object AnalysisLifetimePolicy {
    private val depth = ThreadLocal.withInitial { 0 }

    internal val isStrict: Boolean get() = depth.get() > 0

    public fun <T> strict(block: () -> T): T {
        depth.set(depth.get() + 1)
        try {
            return block()
        } finally {
            depth.set(depth.get() - 1)
        }
    }
}
