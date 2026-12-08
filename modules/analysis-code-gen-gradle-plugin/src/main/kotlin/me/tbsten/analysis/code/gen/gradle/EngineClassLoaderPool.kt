package me.tbsten.analysis.code.gen.gradle

import java.io.File
import java.net.URLClassLoader
import java.util.concurrent.atomic.AtomicInteger

/**
 * エンジンと AA の ClassLoader を、daemon の中で次のビルドにも使い回す（CCH-04、ADR-084）。
 *
 * Gradle の `classLoaderIsolation` は Worker の実行ごとに ClassLoader を作って閉じるので、毎回クラスを読み直し、
 * JIT も最初からになる（AA は巨大で、F-LARGE 1,000 ファイルの全件処理で KSP2 の 2.5 倍かかっていた）。
 * KSP2 の Gradle plugin と同じく、plugin の中に ClassLoader を持ち、同じクラスパスなら再利用する。
 *
 * - 鍵: ビルドのルート + クラスパスの各ファイルの（パス・更新時刻・大きさ）。クラスパスが変われば別の ClassLoader になる
 * - 1 つの ClassLoader を同時に使うのは 1 つの実行単位だけ。同時に動く実行単位が増えたぶんだけ ClassLoader を作り、終わったら返す
 *   （同じ単位を前に処理した ClassLoader を先に貸す。ADR-140）
 * - 使い終わって空いているものは [MAX_IDLE] 個まで、[IDLE_LIMIT_MILLIS] を過ぎたものは捨てる
 * - ClassLoader を新しく作ったときは、エンジンが読むクラスを裏のスレッドで先に読んでおく（cold start の短縮。ADR-144）
 */
internal object EngineClassLoaderPool {
    /** 空いている ClassLoader の数の上限（AA 一式 1 つぶんのメモリが残るので小さく保つ）。 */
    const val MAX_IDLE: Int = 4

    /** 使われないまま残す時間。 */
    const val IDLE_LIMIT_MILLIS: Long = 10 * 60 * 1000

    internal data class FileStamp(
        val path: String,
        val lastModified: Long,
        val length: Long,
    )

    internal data class Key(
        val buildRoot: String,
        val stamps: List<FileStamp>,
    )

    internal class Entry(
        val key: Key,
        val loader: URLClassLoader,
        var idleSince: Long = 0L,
        /** この ClassLoader が処理した実行単位。エンジンが保っている解析環境（ADR-140）はこの ClassLoader の中にあるので、同じ単位に同じものを貸す。 */
        val servedUnits: MutableSet<String> = linkedSetOf(),
        /** 閉じたら先読みを止める。 */
        @Volatile var closed: Boolean = false,
    )

    private val idle = mutableListOf<Entry>()

    /** [classpath] のエンジン ClassLoader を借りる。空いているものがあれば再利用し（[Lease.reused]）、無ければ作る。 */
    fun acquire(
        buildRoot: String,
        classpath: List<File>,
        now: Long = System.currentTimeMillis(),
        unitName: String? = null,
    ): Lease {
        val key =
            Key(
                buildRoot,
                classpath.map { FileStamp(it.absolutePath, it.lastModified(), it.length()) },
            )
        val reusable: Entry?
        val dropped = mutableListOf<Entry>()
        synchronized(idle) {
            // 同じビルドで、クラスパスが変わった（エンジンの版が変わった）ものと、長く使われていないものは捨てる
            val iterator = idle.iterator()
            while (iterator.hasNext()) {
                val e = iterator.next()
                if ((e.key.buildRoot == buildRoot && e.key != key) || now - e.idleSince > IDLE_LIMIT_MILLIS) {
                    iterator.remove()
                    dropped += e
                }
            }
            // ⭐️ 同じ実行単位を前に処理した ClassLoader を先に貸す（エンジンの ClassLoader の中に、その単位の解析環境が残っているため。ADR-140）
            reusable =
                (idle.lastOrNull { it.key == key && unitName != null && unitName in it.servedUnits } ?: idle.lastOrNull { it.key == key })
                    ?.also(idle::remove)
        }
        dropped.forEach(::close)
        val entry =
            reusable ?: Entry(
                key,
                // 親は platform だけ。Gradle の API や plugin の classpath をエンジンに見せない（GRD-21）
                URLClassLoader(
                    "analysisCodeGen-engine",
                    classpath.map { it.toURI().toURL() }.toTypedArray(),
                    ClassLoader.getPlatformClassLoader(),
                ),
            )
        if (reusable == null) startPreload(entry)
        if (unitName != null) entry.servedUnits += unitName
        return Lease(entry, reused = reusable != null)
    }

    /** 空いているものを全部捨てる（テスト用）。 */
    fun clear() {
        val all =
            synchronized(idle) {
                idle.toList().also { idle.clear() }
            }
        all.forEach(::close)
    }

    /** 空いている ClassLoader の数（テスト用）。 */
    fun idleCount(): Int = synchronized(idle) { idle.size }

    private fun close(entry: Entry) {
        entry.closed = true
        runCatching { entry.loader.close() }
    }

    /** 先読みを止める環境変数。`false` のとき先読みしない。 */
    internal const val PRELOAD_ENV: String = "ACG_PRELOAD"

    private const val PRELOAD_RESOURCE = "engine-preload-classes.txt"

    private val preloadNames: List<String> by lazy {
        EngineClassLoaderPool::class.java
            .getResourceAsStream(PRELOAD_RESOURCE)
            ?.bufferedReader(Charsets.UTF_8)
            ?.useLines { lines -> lines.map(String::trim).filter(String::isNotEmpty).toList() }
            .orEmpty()
    }

    /** 先読みしたクラスの数（テスト用）。 */
    @Volatile
    internal var lastPreloadedCount: Int = 0

    /**
     * 新しい ClassLoader に、エンジンが cold start で読むクラスを裏のスレッドで定義させる。
     *
     * クラスの定義（jar の展開・バイトコードの検証）が cold start の大半を占め、ClassLoader は並列に読める。
     * 本処理が先に読み始めたクラスは待つだけなので、先読みは遅くすることがない。初期化はしない（`initialize = false`）ので副作用も無い。
     * 速度を落とさないよう、スレッドは少数・低優先度・daemon にする。
     */
    private fun startPreload(entry: Entry) {
        if (System.getenv(PRELOAD_ENV)?.equals("false", ignoreCase = true) == true) return
        val names = preloadNames
        if (names.isEmpty()) return
        // ⭐️ CPU が 1 つしかないときは奪い合いになるので先読みしない
        val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(0, MAX_PRELOAD_THREADS)
        if (threads == 0) return
        val next = AtomicInteger(0)
        val done = AtomicInteger(0)
        repeat(threads) { index ->
            Thread {
                while (!entry.closed) {
                    val i = next.getAndIncrement()
                    if (i >= names.size) break
                    // 無い・読めないクラスは本処理が必要になったときに分かるので、ここでは捨てる
                    runCatching { Class.forName(names[i], false, entry.loader) }
                    done.incrementAndGet()
                }
                lastPreloadedCount = done.get()
            }.apply {
                name = "acg-engine-preload-$index"
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }.start()
        }
    }

    private const val MAX_PRELOAD_THREADS = 3

    private fun release(
        entry: Entry,
        now: Long,
    ) {
        entry.idleSince = now
        val overflow = mutableListOf<Entry>()
        synchronized(idle) {
            idle += entry
            while (idle.size > MAX_IDLE) overflow += idle.removeAt(0)
        }
        overflow.forEach(::close)
    }

    /** 借りた ClassLoader。[close] で返し、[discard] で捨てる。 */
    class Lease internal constructor(
        private val entry: Entry,
        /** 空いているものを再利用したか。 */
        val reused: Boolean,
    ) : AutoCloseable {
        private var finished = false

        val loader: ClassLoader get() = entry.loader

        /** 返す。次の実行単位が使う。 */
        override fun close() {
            if (finished) return
            finished = true
            release(entry, System.currentTimeMillis())
        }

        /** 状態が分からなくなったとき（エンジンが想定外の例外で止まった）は返さずに捨てる。 */
        fun discard() {
            if (finished) return
            finished = true
            close(entry)
        }
    }
}
