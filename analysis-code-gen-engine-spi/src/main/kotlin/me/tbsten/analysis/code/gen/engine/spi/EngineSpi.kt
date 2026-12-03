@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.engine.spi

import com.intellij.openapi.project.Project
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.Dependencies
import me.tbsten.analysis.code.gen.processor.ExecutionUnit
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import me.tbsten.analysis.code.gen.processor.OptionImpact
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.projectStructure.KaLibraryModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.psi.KtElement
import java.io.File

/**
 * 処理エンジンに Processor の種類を足す口（ADR-017）。ServiceLoader で探す。
 * Native 用はエンジンに内蔵、KSP 用は analysis-code-gen-ksp-bridge が提供する。
 */
@InternalAnalysisCodegenApi
public interface ProcessorFrontend {
    /** 例: `native`、`ksp`。 */
    public val id: String

    /** [component] にこの Frontend が扱える Provider があるか。 */
    public fun canHandle(component: ProcessorComponent): Boolean

    /** [component] の Provider から、この実行単位の Processor を作る。 */
    public fun create(
        component: ProcessorComponent,
        environment: EngineProcessorEnvironment,
    ): List<EngineProcessor>
}

/** Processor の依存 1 件（Gradle の component 1 つ）。 */
@InternalAnalysisCodegenApi
public interface ProcessorComponent {
    public val coordinates: String
    public val classLoader: ClassLoader

    /** `META-INF/services/<serviceName>` を持つか（テストで Provider のインスタンスを直接渡したときは、その型を持つか）。 */
    public fun hasService(serviceName: String): Boolean

    /**
     * この component が提供する [service] の実装を、登録順に作って返す。Frontend は ServiceLoader を直接使わず、これを使う。
     * component の外（エンジンやテストの classpath）にある `META-INF/services` は見ない。
     */
    public fun <T : Any> loadServices(service: Class<T>): List<T>
}

@InternalAnalysisCodegenApi
public interface EngineProcessorEnvironment {
    public val executionUnit: ExecutionUnit
    public val options: Map<String, String>
    public val kotlinVersion: String
    public val frameworkVersion: String
    public val logger: EngineLogger
    public val analysis: AnalysisAccess
}

/** エンジンが実際に回す Processor。Native もエンジン内部ではこれとして扱う。 */
@InternalAnalysisCodegenApi
public interface EngineProcessor {
    /** 診断に出す名前。 */
    public val name: String

    public fun process(context: EngineRoundContext)

    public fun finish(context: EngineFinishContext)

    public fun onError()

    /** 増分処理に参加するなら返す。 */
    public val incremental: IncrementalParticipant? get() = null

    /**
     * 宣言された依存（[Dependencies]）で Level 2 の増分処理を任せてよいか（ADR-015・075）。false の Processor が 1 つでもある実行単位は、
     * 毎回全件処理する。Native と Bridge は true（Bridge は [incremental] で名前の参照を追う。ADR-088）。
     */
    public val supportsLevel2: Boolean get() = false

    /**
     * `aggregating` な出力を「どれかの入力が変わったら」作り直すか（ADR-091）。
     * false（既定）は ADR-015 の規則（列挙したファイルが変わった・Scope のファイルが増減した）。KSP2 は「どの入力が変わっても」と広いので、KSP Bridge は true にする。
     */
    public val aggregatingOnAnyChange: Boolean get() = false

    /**
     * `KaSymbol` / `KaType` を `analyze { }` の外で使うことの検出（LIF-02、ADR-081）で、Processor の実装側（エンジンの内部）が
     * 遅延して使うことを許すクラスのパッケージ接頭辞。Processor のコードが直接使うことだけを検出したい Bridge が返す（ADR-090）。
     * 空なら、`analyze { }` の外での利用はすべて検出する。
     */
    public val lifetimeInternalPackages: List<String> get() = emptyList()

    /** [key] のオプションが変わったときの影響（ADR-051）。宣言が無ければ `Full`。 */
    public fun optionImpact(key: String): OptionImpact = OptionImpact.Full
}

@InternalAnalysisCodegenApi
public interface EngineRoundContext {
    /** Native と同じ見え方の RoundContext。 */
    public val native: AnalysisCodegenRoundContext
    public val output: OutputSink
    public val analysis: AnalysisAccess
}

@InternalAnalysisCodegenApi
public interface EngineFinishContext {
    /** finish 中の生成を許す Processor（KSP 互換）だけが使う。生成物は次のラウンドの入力にならない。 */
    public val output: OutputSink
}

@InternalAnalysisCodegenApi
public enum class OutputKind { Kotlin, Java, Resource }

/** 同じ Processor が同じパスに 2 回書いたときの扱い（ADR-014・017）。 */
@InternalAnalysisCodegenApi
public enum class DuplicatePolicy {
    /** Native の既定。同じラウンドならエラー、後のラウンドで同じ内容なら無視。 */
    Native,

    /** KSP と同じ `FileAlreadyExistsException` を投げる。 */
    ThrowKspException,
}

@InternalAnalysisCodegenApi
public interface OutputSink {
    public fun write(
        kind: OutputKind,
        relativePath: String,
        content: ByteArray,
        dependencies: Dependencies,
        duplicatePolicy: DuplicatePolicy,
    )

    /** 既存の出力に依存を足す（KSP の `associate*`）。 */
    public fun associate(
        kind: OutputKind,
        relativePath: String,
        dependencies: Dependencies,
    )

    /**
     * このラウンドで [write] した出力の中身を差し替える（依存はそのまま）。同じラウンドで同じパスを 2 回作ったとき、
     * KSP2 では例外の file へ直接書き直した内容が最終の中身になる。Bridge は staging 上のその内容を、Round Commit の前に
     * ここで取り込む（ADR-108）。このラウンドで書いていないパスなら何もしない。
     */
    public fun replace(
        kind: OutputKind,
        relativePath: String,
        content: ByteArray,
    )

    /**
     * [relativePath] の出力が Round Commit で置かれる staging 上のファイル（絶対パス）。KSP の
     * `FileAlreadyExistsException.file` に使う。前のラウンドで書いた出力なら中身があり、そこへ直接書いた内容は
     * Build Commit で出力ディレクトリへ移る（KSP2 で例外の file に書き直す Processor との互換。ADR-069）。
     */
    public fun stagingFile(
        kind: OutputKind,
        relativePath: String,
    ): File

    /**
     * このラウンドで、どの Processor からでも [write] された出力の staging 上のファイル（絶対パス）。Round Commit で空になる。
     * KSP2 の CodeGenerator は全 Processor で 1 つなので、`generatedFile` には先に走った Processor が作ったファイルも入る。
     * Koin は「このラウンドで何か作られたか」でメタ情報の出力を決めるので、Processor ごとの記録だと KSP2 と結果が変わる（ADR-125）。
     */
    public fun stagedFiles(): List<File>
}

@InternalAnalysisCodegenApi
public interface EngineLogger {
    public fun log(
        severity: Severity,
        message: String,
        element: KtElement? = null,
    )

    public enum class Severity { Logging, Info, Warn, Error }
}

/** Bridge など移植コードが AA に触れる口。足すときは ADR-017 に追記する。 */
@InternalAnalysisCodegenApi
public interface AnalysisAccess {
    public val project: Project
    public val sourceModule: KaSourceModule
    public val libraryModules: List<KaLibraryModule>

    /**
     * この実行単位の SourceSet に、Common 以外の SourceSet が（直接・間接に）`dependsOn` しているか。
     * Common の SourceSet が下流の具体的なプラットフォームの上に置かれているなら true。この SourceSet だけで Compilation を
     * 組んでいる（下流が無い）ときは false で、Bridge は Compilation のプラットフォームで見せてよい（ADR-107・109）。
     */
    public val hasPlatformDependents: Boolean

    public fun <R> analyze(
        element: KtElement,
        block: KaSession.() -> R,
    ): R
}

/** 増分処理に参加する Processor が、今回の入力のソースを読むための口。パスはすべて rootDir からの相対パス。 */
@InternalAnalysisCodegenApi
public interface IncrementalInputs {
    /** 今回の Processing Scope のソース。 */
    public val sources: Set<String>

    /** [path] の中身。Scope に無い・読めないときは null。 */
    public fun read(path: String): String?

    /**
     * [path] の中身のハッシュ。エンジンが入力の記録（今回の [sources]）にもう計算したものなので、同じ中身かどうかを見るだけなら
     * [read] で読み直さずにこれを使う（ACG-86）。Scope に無いときは null。
     */
    public fun hashOf(path: String): String? = null
}

/**
 * 増分処理への参加口（KSP の Lookup 追跡の移植先。ADR-017・088）。
 *
 * エンジンは実行の頭で [load]、増分のときだけ [expandDirtyFiles]、ビルドが成功したあと（出力の入れ替えのあと、journal を消す前）に [save] を呼ぶ。
 * 例外を投げたら追跡できないものとして全件処理にする。
 */
@InternalAnalysisCodegenApi
public interface IncrementalParticipant {
    /** 前回の状態を [stateDir] から読む（無ければ空）。[inputs] は今回の入力。 */
    public fun load(
        stateDir: File,
        inputs: IncrementalInputs,
    )

    /** 変わった・増えた・消えたファイルから、追加で dirty にすべきソースを返す。全件処理が必要なら null。 */
    public fun expandDirtyFiles(
        changed: Set<String>,
        removed: Set<String>,
    ): Set<String>?

    /** 今回の入力から作った状態を [stateDir] へ書く。 */
    public fun save(stateDir: File)
}
