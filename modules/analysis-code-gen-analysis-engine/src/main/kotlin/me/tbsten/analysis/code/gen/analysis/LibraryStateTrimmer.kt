package me.tbsten.analysis.code.gen.analysis

import com.intellij.openapi.project.Project
import java.lang.ref.Reference
import java.util.concurrent.ConcurrentHashMap

/**
 * 持ち越すライブラリの FIR セッションから、大きくて作り直しの安い「パッケージの宣言の写し」だけを手放す（MEM-03、ADR-153）。
 *
 * ライブラリのセッション（`LLFirLibrarySession`）の `JvmClassFileBasedSymbolProvider.packagePartsCache` は、
 * パッケージごとに、そのパッケージのクラスファイルの宣言（ProtoBuf の Function・Property・Type）を丸ごと展開して持つ。
 * stdlib の `kotlin.collections` だけで約 12.5MB、全部で約 18MB あり、持ち越しの約 4 割を占める。
 * ソースの名前解決は既定の import（kotlin.*・kotlin.collections.* など）を毎回探すので必ず作られるが、
 * 作り直しは jar の索引（持ち越す）からクラスファイルを読んで展開するだけで、ビルドの時間に出るほどではない（PERF 系の比は変わらない）。
 * セッション本体・クラスのシンボル・jar の索引は残すので、環境の作成と最初の問い合わせの固定の手間（ADR-140）は省いたままにする。
 *
 * AA の内部のフィールドを名前で辿るので、版が変わって見つからないときは何もしない（メモリが減らないだけ）。
 */
internal object LibraryStateTrimmer {
    /** 手放したパッケージの数。見つからないときは 0。 */
    fun trim(project: Project): Int {
        var removed = 0
        runCatching {
            val loader = project.javaClass.classLoader
            val cacheClass = Class.forName("org.jetbrains.kotlin.analysis.low.level.api.fir.sessions.cache.LLFirSessionCache", true, loader)
            val cache = project.getService(cacheClass) ?: return 0
            val binaryCache = fieldOf(fieldOf(cache, "storage"), "binaryCache")
            val sessions = fieldOf(binaryCache, "backingMap") as ConcurrentHashMap<*, *>
            val symbolProviderOf =
                Class
                    .forName("org.jetbrains.kotlin.fir.resolve.providers.FirSymbolProviderKt", true, loader)
                    .getMethod("getSymbolProvider", Class.forName("org.jetbrains.kotlin.fir.FirSession", true, loader))
            for (entry in sessions.values) {
                val session = (entry as? Reference<*>)?.get() ?: continue
                for (provider in jvmClassFileProviders(symbolProviderOf.invoke(null, session))) {
                    val packages = fieldOf(fieldOf(provider, "packagePartsCache", "AbstractFirDeserializedSymbolProvider"), "map")
                    if (packages is ConcurrentHashMap<*, *>) {
                        removed += packages.size
                        packages.clear()
                    }
                }
            }
        }
        return removed
    }

    private fun jvmClassFileProviders(root: Any): List<Any> {
        val result = mutableListOf<Any>()

        fun visit(provider: Any) {
            if (provider.javaClass.name.endsWith("JvmClassFileBasedSymbolProvider")) {
                result += provider
                return
            }
            val children = runCatching { fieldOf(provider, "providers") as? List<*> }.getOrNull() ?: return
            children.filterNotNull().forEach(::visit)
        }
        visit(root)
        return result
    }

    /** [target] の [name] フィールド（継承元を含む。[declaringSimpleName] があればそのクラスのもの）の値。無い・null は例外。 */
    private fun fieldOf(
        target: Any,
        name: String,
        declaringSimpleName: String? = null,
    ): Any {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            if (declaringSimpleName == null || type.simpleName == declaringSimpleName) {
                val field = runCatching { type.getDeclaredField(name) }.getOrNull()
                if (field != null) {
                    field.isAccessible = true
                    return field.get(target) ?: error("null: ${target.javaClass.name}.$name")
                }
            }
            type = type.superclass
        }
        error("フィールドが無い: ${target.javaClass.name}.$name")
    }
}
