package me.tbsten.analysis.code.gen.e2e.support

import org.gradle.testkit.runner.UnexpectedBuildFailure
import java.util.concurrent.atomic.AtomicInteger

// 依存の取得（Maven Central など）が一時的に失敗したときだけ、ビルドをやり直す補助（ADR-113）。
// 期待値・比較は変えない。ビルドが「通らなかった」理由が通信の一時的な失敗のときに限り、同じビルドをもう一度流す。

/** Gradle の依存取得が一時的に落ちたときに出る文言。404（無い）や Processor・コンパイルの失敗は含めない。 */
private val transientNetworkFailure =
    Regex(
        listOf(
            """Received status code (429|502|503|504)""",
            // GitHub の release asset（Kotlin/JS の yarn・Node など）の署名つき URL の期限切れ。取り直せば通る（2026-12-01、KMP-01）
            """Received status code 618 from server: jwt:expired""",
            // Robolectric がテスト JVM の中で android-all などを取りに行って落ちた。Gradle の出力には HTTP の状態が出ない
            // （`AssertionError at MavenArtifactFetcher.java` と `IOException at HttpURLConnection.java` だけ）ので、取得クラス名で見る（2026-12-03、RW-CMB-03）
            """MavenArtifactFetcher\.java""",
            """Read timed out""",
            """Connect timed out""",
            """Connection reset""",
            """Premature end of Content-Length""",
            """Unexpected end of file from server""",
            """Remote host terminated the handshake""",
        ).joinToString("|"),
    )

/** [this] が、依存の取得の一時的な失敗（レート制限・タイムアウトなど）が原因か。 */
internal fun Throwable.isTransientNetworkFailure(): Boolean {
    val text =
        buildString {
            generateSequence(this@isTransientNetworkFailure) { it.cause }.take(8).forEach { append(it.message.orEmpty()).append('\n') }
            (this@isTransientNetworkFailure as? UnexpectedBuildFailure)?.buildResult?.output?.let { append(it) }
        }
    return transientNetworkFailure.containsMatchIn(text)
}

/**
 * [block] を流し、依存の取得の一時的な失敗で落ちたときだけ、間を空けて最大 [attempts] 回まで流し直す。
 *
 * Maven Central は同じ IP からの要求が多いと 429 を返す（CI のランナーは共有 IP）。数十秒空ければ通るので、
 * 待ち時間は 1 回目の失敗の後に [backoffMillis]、その後は 2 倍・3 倍と延ばす。
 * ダウンロード済みのファイルは TestKit のキャッシュに残るので、やり直しは続きから進む。
 */
internal fun <T> retryOnTransientNetworkFailure(
    attempts: Int = 4,
    backoffMillis: Long = 30_000,
    sleep: (Long) -> Unit = Thread::sleep,
    block: () -> T,
): T {
    require(attempts >= 1) { "attempts は 1 以上（$attempts）" }
    var attempt = 1
    while (true) {
        // 続けて 2 つのビルドが、やり直しても通信の失敗のままだったら、その実行（JVM）の間は通信が戻らないとみて、待たずに 1 回で諦める
        val limit = if (RetryCircuit.open) 1 else attempts
        try {
            return block().also { RetryCircuit.recordSuccess() }
        } catch (e: Throwable) {
            if (!e.isTransientNetworkFailure()) throw e
            if (attempt >= limit) {
                if (attempt > 1) RetryCircuit.recordExhausted()
                throw e
            }
            val wait = backoffMillis * attempt
            System.err.println("[e2e] 依存の取得が一時的に失敗した（$attempt/$attempts 回目）。${wait / 1000} 秒待ってやり直す")
            sleep(wait)
            attempt++
        }
    }
}

/**
 * 通信の失敗が続くランナー（Maven Central が共有 IP に 429 を返し続ける）では、全部のビルドが 3 分以上のやり直しを待つので、
 * 1 つの分割が job の上限（40 分）を超えて取り消され、どのケースが落ちたかも残らなかった（ADR-118）。
 * 流し直しを諦めたビルドが [OPEN_AFTER] 回続いたら以降は待たずに失敗にする（途中で 1 回でも通れば数え直す）。
 * 失敗は隠さない（流し直しを減らすだけで、期待値・比較は変えない）。
 */
internal object RetryCircuit {
    internal const val OPEN_AFTER = 2
    private val exhausted = AtomicInteger()

    val open: Boolean get() = exhausted.get() >= OPEN_AFTER

    fun recordExhausted() {
        exhausted.incrementAndGet()
    }

    fun recordSuccess() {
        exhausted.set(0)
    }

    /** テスト用。 */
    internal fun reset() = exhausted.set(0)
}
