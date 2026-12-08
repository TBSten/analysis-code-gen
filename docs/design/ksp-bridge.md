# KSP Bridge の作り（ADR-017・062）

KSP の Processor を共通エンジンで回す analysis-code-gen-ksp-bridge の決まり。理由は ADR-062（共有フォルダ `pm/adr/`）。

## 守ること

- `ksp/bridge/common/`・`ksp/bridge/impl/` と `InternalKSPException.kt` は KSP2 から写したコード。上流との差分を小さく保つため、整形・可視性の書き足し・作り込みをしない。直したら各ファイルの `Modifications` に追記する（porting ルール）
- 移植したいファイルが増えたら skill `port-from-ksp2` で写し、`porting/ksp/port-map.csv` を更新する
- `ksp/bridge/` 直下（`Ksp*`・`Bridge*`）が自前の Adapter。エンジンとは engine-spi だけでやり取りする（ADR-012。katachi が import を検査する）
- 移植コードはスレッドごとの静的な状態（`ResolverAAImpl.instance`・`ktModule`・`kspConfig`、KS オブジェクトのキャッシュ）を読む。`KspEngineProcessor` が呼び出しの前に入れ、終わったら外す。新しい入口を足すときも同じようにする
- KS オブジェクトはラウンドをまたいで使えない。持ち越すのは defer の pointer（`Restorable`）だけ
- KSPConfig は KSP の `symbol-processing-common-deps` のものを使う。移植コードが読むのは `experimentalPsiResolution` だけ
- AA の実装側の jar は compileOnly。足すときは `modules/analysis-code-gen-ksp-bridge/build.gradle.kts` の一覧に足す

## KMP の見え方（ADR-087・107）

- KSP2 は JVM ターゲットの Compilation を、commonMain と jvmMain を合わせた 1 つの JVM モジュール（JDK 依存あり）で解析する。Bridge も同じ見え方にする
- common の SourceSet のモジュールにも JVM の Compilation では JDK を足す（`AaSession`）。Processor に渡す `platforms` と `isJvm` は `ResolverAAImpl.effectivePlatform`（Compilation のプラットフォーム）を使い、SourceSet のモジュールのものを直接読まない

## 同じパスを作り直す Processor（ADR-069・108）

- 同じパスの 2 回目の `createNewFile` は `FileAlreadyExistsException` を投げ、`file` は staging 上のファイル（絶対パス）にする。同じラウンドで作ったパスなら、1 回目の中身を実体として置いてから投げる
- Processor が `file` へ直接書き直した内容は、ラウンド（finish）の終わりに `OutputSink.replace` で出力の中身にする。KSP2 と同じく最後に書いた内容が残る

## ラウンドの走査を省く（ADR-145）

- Processor に見せるファイルの一覧（`getAllFiles` / `getNewFiles`）は `BridgeLazyKSFileList`。KSFile は取り出すまで作らない。新しい入口で `ResolverAAImpl.allKSFiles` や `newKSFiles` をなめるときは、全部を作らされないか確かめる
- `getSymbolsWithAnnotation` の走査は、ソースに `@` が 1 文字も無いファイルを飛ばす。飛ばしてよいのは `@` が無いときだけ（注釈は必ず `@` で書く）。名前や構文の見た目で絞らない（typealias・import alias で取りこぼす。ADR-122）
- ビルドやラウンドをまたいで走査の結果を覚えない。覚えると、他のファイルの変更で解決先が変わったとき静かに誤る

## 増分（ADR-088）

- Bridge の KSP Processor は `supportsLevel2 = true`。出力の依存は `Dependencies` をエンジンが記録する
- 型解決を通じた暗黙の依存は `BridgeNameReferenceParticipant` が「ソースが書いている名前」の閉包で追う。メンバー名は広げない。`operator` を使うファイルが変わったときは全件処理
- KSP の `IncrementalContextAA` の Lookup 記録は Java のファイル用。Kotlin のファイルの追跡はこちらが受け持つ。KSP2 と同じ dirty の集合にする（BINC-03）ときは名前（scope + name）の単位に細かくする

## テストでの動かし方（ADR-065）

- AA を動かすテストモジュールは、AA の一式（bundle `aa-runtime`）をテストの classpath の先頭に置く
- `TestEngine.Ksp2`（kct + KSP2）は testing が AA を除いた ClassLoader で動かす。共有するのはテストの型・processor-api・KSP の公開 API だけ
