package me.tbsten.analysis.code.gen.e2e.support

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe

// NetworkRetrySupport の補助テスト（ケース ID なし）
class NetworkRetrySupportTest : FreeSpec({
    val rateLimited =
        IllegalStateException(
            "Could not GET 'https://repo.maven.apache.org/x.jar'. Received status code 429 from server: Too Many Requests",
        )

    "429 で落ちたら待ってやり直し、通れば結果を返す" {
        var calls = 0
        val waits = mutableListOf<Long>()
        val result =
            retryOnTransientNetworkFailure(attempts = 4, backoffMillis = 10, sleep = { waits += it }) {
                calls++
                if (calls < 3) throw rateLimited
                "ok"
            }
        result shouldBe "ok"
        calls shouldBe 3
        waits shouldBe listOf(10L, 20L)
    }

    "原因に 429 が入れ子になっていても見つける" {
        RuntimeException("Could not resolve", RuntimeException("wrapper", rateLimited)).isTransientNetworkFailure() shouldBe true
    }

    "GitHub の release asset の署名つき URL の期限切れ（618 jwt:expired）もやり直す" {
        val expired =
            IllegalStateException(
                "Could not HEAD 'https://release-assets.githubusercontent.com/x'. Received status code 618 from server: jwt:expired",
            )
        expired.isTransientNetworkFailure() shouldBe true
    }

    "Robolectric の依存取得の失敗（テスト JVM の中。HTTP の状態が出力に出ない）もやり直す" {
        val robolectric =
            IllegalStateException(
                """
                ComboRuntimeTest > classMethod FAILED
                    java.lang.AssertionError at MavenArtifactFetcher.java:129
                        Caused by: java.util.concurrent.ExecutionException at AbstractFuture.java:292
                            Caused by: java.io.IOException at HttpURLConnection.java:2034
                """.trimIndent(),
            )
        robolectric.isTransientNetworkFailure() shouldBe true
    }

    "流し直しを諦めたビルドが 2 回続いたら、以降は待たずに 1 回で失敗にする（通れば数え直す）" {
        RetryCircuit.reset()
        try {
            repeat(RetryCircuit.OPEN_AFTER) {
                shouldThrow<IllegalStateException> {
                    retryOnTransientNetworkFailure(attempts = 3, backoffMillis = 1, sleep = { }) { throw rateLimited }
                }
            }
            RetryCircuit.open shouldBe true
            var calls = 0
            shouldThrow<IllegalStateException> {
                retryOnTransientNetworkFailure(attempts = 3, sleep = { error("待たない") }) {
                    calls++
                    throw rateLimited
                }
            }
            calls shouldBe 1
            // 通ったら戻る
            RetryCircuit.reset()
            retryOnTransientNetworkFailure(sleep = { }) { "ok" } shouldBe "ok"
            RetryCircuit.open shouldBe false
        } finally {
            RetryCircuit.reset()
        }
    }

    "通信以外の失敗（コンパイル・テストの失敗・404）はやり直さない" {
        listOf(
            IllegalStateException("e: Unresolved reference: Foo"),
            AssertionError("expected:<1> but was:<2>"),
            IllegalStateException("Could not find org.example:missing:1.0. Received status code 404"),
        ).forEach { failure ->
            var calls = 0
            shouldThrow<Throwable> {
                retryOnTransientNetworkFailure(sleep = { }) {
                    calls++
                    throw failure
                }
            }
            calls shouldBe 1
        }
    }

    "上限まで失敗したら最後の失敗をそのまま投げる" {
        var calls = 0
        val thrown =
            shouldThrow<IllegalStateException> {
                retryOnTransientNetworkFailure(attempts = 3, sleep = { }) {
                    calls++
                    throw rateLimited
                }
            }
        thrown shouldBe rateLimited
        calls shouldBe 3
        // 諦めた回数は JVM で共有されるので、ほかのテストに残さない
        RetryCircuit.reset()
    }
})
