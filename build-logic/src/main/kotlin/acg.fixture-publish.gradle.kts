// フィクスチャ（test/fixtures/projects/*）が読むローカル Maven リポジトリ `build/fixture-repo` へ publish する（ADR-027）。
// Maven Central への公開ではない（公開は Out of Scope）。`./gradlew publishFixtureDeps` でまとめて実行する
plugins {
    `maven-publish`
}

// -Pacg.fixture.publishRepo=<dir> で公開先を替えられる。共有の build/fixture-repo を書き換えたくないテスト（VER-06 は一覧を書き換えた plugin を作る）が使う
val fixtureRepo =
    providers
        .gradleProperty("acg.fixture.publishRepo")
        .map { rootProject.layout.projectDirectory.dir(it) }
        .orElse(rootProject.layout.buildDirectory.dir("fixture-repo"))

publishing {
    repositories {
        maven {
            name = "fixtureRepo"
            url = uri(fixtureRepo.get())
        }
    }
}

// java-gradle-plugin は自分で publication を作る。それ以外は java コンポーネントから 1 つ作る
pluginManager.withPlugin("java-library") {
    if (!pluginManager.hasPlugin("java-gradle-plugin")) {
        publishing.publications.create<MavenPublication>("fixture") {
            from(components["java"])
            artifactId = project.path.removePrefix(":").replace(':', '-')
        }
    }
}
