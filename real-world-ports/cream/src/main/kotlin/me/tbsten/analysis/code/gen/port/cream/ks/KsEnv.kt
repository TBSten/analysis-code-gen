package me.tbsten.analysis.code.gen.port.cream.ks

import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.psi.KtFile

/**
 * 1 ラウンドぶんの AA セッションと、シンボルのキャッシュ（ADR-105）。
 * AA のシンボルは `analyze { }` の中でだけ有効なので、Processor は 1 ラウンドぜんたいを 1 つの `analyze` で包み、この環境を渡す。
 */
internal class KsEnv(
    val session: KaSession,
) {
    inline fun <R> ka(block: KaSession.() -> R): R = with(session) { block() }

    private val files = HashMap<KtFile, KsFile>()
    private val classes = HashMap<KaClassSymbol, KsClass>()
    private val functions = HashMap<KaFunctionSymbol, KsFunction>()
    private val properties = HashMap<KaPropertySymbol, KsProperty>()
    private val parameters = HashMap<KaValueParameterSymbol, KsValueParameter>()
    private val typeAliases = HashMap<KaTypeAliasSymbol, KsTypeAlias>()
    private val typeParameters = HashMap<KaTypeParameterSymbol, KsTypeParameter>()

    fun file(ktFile: KtFile): KSFile = files.getOrPut(ktFile) { KsFile(ktFile) }

    fun cls(symbol: KaClassSymbol): KSClassDeclaration = classes.getOrPut(symbol) { KsClass(this, symbol) }

    fun function(symbol: KaFunctionSymbol): KSFunctionDeclaration = functions.getOrPut(symbol) { KsFunction(this, symbol) }

    fun property(symbol: KaPropertySymbol): KSPropertyDeclaration = properties.getOrPut(symbol) { KsProperty(this, symbol) }

    fun parameter(
        symbol: KaValueParameterSymbol,
        parent: KSNode?,
    ): KSValueParameter = parameters.getOrPut(symbol) { KsValueParameter(this, symbol, parent) }

    fun typeAlias(symbol: KaTypeAliasSymbol): KSTypeAlias = typeAliases.getOrPut(symbol) { KsTypeAlias(this, symbol) }

    fun typeParameter(symbol: KaTypeParameterSymbol): KSTypeParameter = typeParameters.getOrPut(symbol) { KsTypeParameter(this, symbol) }

    /** 宣言のシンボルを対応する KS の宣言にする。対応が無いもの（local など）は null。 */
    fun declaration(symbol: KaDeclarationSymbol): KSDeclaration? =
        when (symbol) {
            is KaNamedClassSymbol -> cls(symbol)
            is KaFunctionSymbol -> function(symbol)
            is KaPropertySymbol -> property(symbol)
            is KaTypeAliasSymbol -> typeAlias(symbol)
            is KaTypeParameterSymbol -> typeParameter(symbol)
            else -> null
        }
}

internal class KsName(
    private val value: String,
) : KSName {
    override fun asString(): String = value

    override fun getShortName(): String = value.substringAfterLast('.')

    override fun getQualifier(): String = value.substringBeforeLast('.', "")

    override fun equals(other: Any?): Boolean = other is KSName && other.asString() == value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = value
}

internal class KsFile(
    private val ktFile: KtFile,
) : KSFile {
    override val parent: KSNode? get() = null
    override val psi: PsiElement get() = ktFile
    override val containingFile: KSFile get() = this
    override val fileName: String get() = ktFile.name
    override val packageName: KSName get() = KsName(ktFile.packageFqName.asString())
    override val psiFile get() = ktFile

    override fun equals(other: Any?): Boolean = other is KsFile && other.ktFile == ktFile

    override fun hashCode(): Int = ktFile.hashCode()

    override fun toString(): String = fileName
}
