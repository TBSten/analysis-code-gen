# mavenLocal に publish して別プロジェクトで使う

Maven Central などへの公開はまだしない（スコープ外）。手元の別プロジェクトで試すときは mavenLocal を使う。2026-12-08 に空プロジェクトで確認済み（Native Processor と Moshi の Bridge）。

## publish する

```bash
./gradlew publishToMavenLocal   # ~/.m2/repository/me/tbsten/analysis/code/gen/ に出る
```

- 版は `gradle.properties` の `acg.version`（いまは `0.1.0-SNAPSHOT`）。docs サイトの `0.1.0` は仮の値なので、試すときは SNAPSHOT に読み替える
- plugin の marker（`…gen.gradle.plugin`）も一緒に出る。plugin ID は `me.tbsten.analysis.code.gen` の 1 つだけ
- テスト用 Processor（`test-processors-*`）と `real-world-ports-*` も出るが、使わなくてよい
- `build/fixture-repo` へ出す `publishFixtureDeps` は、リポジトリ内のフィクスチャ用。別プロジェクトからは mavenLocal を見る

## 使う側の settings.gradle.kts

```kotlin
pluginManagement {
    repositories { mavenLocal(); gradlePluginPortal(); mavenCentral() }
}
dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        maven("https://packages.jetbrains.team/maven/p/ij/intellij-dependencies")
        maven("https://www.jetbrains.com/intellij-repository/releases")
    }
}
```

- JetBrains の 2 つは必須。AA（`*-for-ide`）と IntelliJ Platform は Maven Central に無く、plugin が実行時にここから取る
- AA の版は当面、エンジンのビルド版（`gradle/libs.versions.toml` の `analysis-api`、いまは 2.4.21）に固定。使う側の Kotlin も 2.4.21 を使う（他の版は未確認。ADR-011 の「利用者と同じ版」は M2 以降）
- JDK 17 以上（ビルドは 21）

## build.gradle.kts

```kotlin
plugins {
    kotlin("jvm") version "2.4.21"
    id("me.tbsten.analysis.code.gen") version "0.1.0-SNAPSHOT"
}
dependencies {
    analysisCodeGen(project(":hello-processor"))   // KSP の Processor（Moshi など）の座標でもよい
}
```

Processor を書く側は `compileOnly("me.tbsten.analysis.code.gen:analysis-code-gen-processor-api:0.1.0-SNAPSHOT")`。書き方の例は `test/fixtures/docs/quick-start`。

## クラウド（Claude Code on the web）で流すとき

Maven Central が 429 を返すと AA の解決が落ちる（Google のミラーに無く、JetBrains のリポジトリより先に Central を見るため）。repo.maven.apache.org を settings のリポジトリから外す init script を `-I` で足すと通る。手元の PC では要らない。
