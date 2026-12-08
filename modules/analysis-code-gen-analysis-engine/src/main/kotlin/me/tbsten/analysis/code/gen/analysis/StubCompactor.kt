@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER", "UNCHECKED_CAST")

package me.tbsten.analysis.code.gen.analysis

import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.stubs.ObjectStubSerializer
import com.intellij.psi.stubs.PsiFileStub
import com.intellij.psi.stubs.Stub
import com.intellij.psi.stubs.StubElement
import com.intellij.psi.stubs.StubInputStream
import com.intellij.psi.stubs.StubOutputStream
import com.intellij.psi.tree.IElementType
import com.intellij.util.io.AbstractStringEnumerator
import org.jetbrains.kotlin.psi.KtFile
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.lang.ref.Reference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.IdentityHashMap
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * ビルドをまたいで持ち越すソースのスタブ木を、バイト列に直列化して手放し、次に使うとき戻す（MEM-03、ADR-156）。
 *
 * スタブ木は持ち越しの約 12MB（PSI の元になるオブジェクトの森）だが、AST との結び付けがあるので枝刈りはできない（ADR-155）。
 * IntelliJ が索引をディスクに置くのと同じ直列化（`ObjectStubSerializer`）を自前で回すと、同じ木が約 350KB / 1000 ファイルに収まる。
 *
 * - [compact]: スタブ木を直列化して（初めてのファイルだけ。木は変わらないので 2 回目以降は前のバイト列を使う）、`PsiFileImpl` の木への参照を外す
 * - [restore]: バイト列から木を作り直し、`PsiFileImpl.setStubTree`（AA の `KotlinStandaloneIndexBuilder` も同じ手で使う）で付け直す
 *
 * AST を読み込んだファイルは、スタブの PSI が AST に結び付いているので触らない。IntelliJ の内部のフィールドに触るので、
 * 見つからない版・直列化できないファイルは対象にせず、そのファイルの木はそのまま持つ（メモリが減らないだけで、解析結果は変わらない）。
 * [restore] は、戻せなかったとき例外を投げる（環境は壊れているので、呼び出し側が閉じて作り直す）。1 つのセッションに 1 つ作る。
 */
internal class StubCompactor {
    private val saved = IdentityHashMap<KtFile, ByteArray>()

    /** 木を手放した（[restore] で戻す必要がある）ファイル。 */
    private val released = IdentityHashMap<KtFile, Boolean>()

    /** 直列化して持っているバイト数（診断用）。 */
    val savedBytes: Long get() = saved.values.sumOf { it.size.toLong() }

    /** 木を手放したファイルの数。 */
    val releasedCount: Int get() = released.size

    /** [files] のうち手放せるものの木を手放す。手放したファイルの数を返す。 */
    fun compact(files: Collection<KtFile>): Int {
        if (!supported) return 0
        var count = 0
        for (file in files) {
            val impl = file as? PsiFileImpl ?: continue
            // ⭐️ AST を読み込んだファイルは、スタブの PSI が AST に結び付いているので手放さない
            if (impl.treeElement != null) continue
            // ⭐️ greenStubTree は、木が無いと AST かソースから作り直してしまう。いまある木だけを見る derefStub を使う
            val tree = impl.derefStub()
            if (tree == null) {
                if (released.containsKey(file)) count++
                continue
            }
            val bytes =
                saved[file] ?: runCatching { serialize(tree.root) }.getOrNull()?.also { saved[file] = it }
                    ?: continue
            if (bytes.isEmpty() || !runCatching { releaseTree(impl) }.getOrDefault(false)) continue
            released[file] = true
            count++
        }
        return count
    }

    /** 木を手放したファイルを、保存したバイト列から戻す。戻せないときは例外を投げる。 */
    fun restore(files: Collection<KtFile>) {
        if (released.isEmpty()) return
        for (file in files) {
            if (released.remove(file) == null) continue
            val impl = file as PsiFileImpl
            // 手放したあとに AST から作り直された木があれば、それを使う
            if (impl.derefStub() != null) continue
            val bytes = checkNotNull(saved[file]) { "保存したスタブ木が無い: ${file.virtualFilePath}" }
            val root = deserialize(bytes)
            setStubTree.invoke(impl, root)
        }
    }

    /** 閉じるファイル・もう使わないファイルのバイト列を捨てる。 */
    fun forget(file: KtFile) {
        saved.remove(file)
        released.remove(file)
    }

    /**
     * `[文字列の数][文字列（長さ + UTF-8）…][スタブ木]` を Deflate で圧縮したもの（約 1/3 になる。展開は 1000 ファイルで数 ms）。名前の文字列の表はファイルごとに持つ
     * （全ファイルで 1 つの表にすると、名前ごとに `String` と表の節が残って約 2MB になる。バイト列に直書きすれば約 0.1MB）。
     */
    private fun serialize(root: PsiFileStub<*>): ByteArray {
        val table = StubStringTable()
        val body = ByteArrayOutputStream()
        StubOutputStream(body, table).use { write(root, it) }
        val out = ByteArrayOutputStream(body.size() / 3 + 64)
        val deflater = Deflater(Deflater.BEST_SPEED)
        try {
            DataOutputStream(DeflaterOutputStream(out, deflater, 4096)).use { data ->
                data.writeInt(table.values.size)
                for (value in table.values) {
                    val encoded = value.toByteArray(Charsets.UTF_8)
                    data.writeInt(encoded.size)
                    data.write(encoded)
                }
                body.writeTo(data)
            }
        } finally {
            deflater.end()
        }
        return out.toByteArray()
    }

    private fun deserialize(bytes: ByteArray): PsiFileStub<*> {
        val inflater = Inflater()
        try {
            val input = BufferedInputStream(InflaterInputStream(ByteArrayInputStream(bytes), inflater, 4096), 4096)
            val data = DataInputStream(input)
            val values =
                List(data.readInt()) {
                    val encoded = ByteArray(data.readInt())
                    data.readFully(encoded)
                    String(encoded, Charsets.UTF_8)
                }
            return StubInputStream(input, StubStringTable(values)).use { read(it, null) } as PsiFileStub<*>
        } finally {
            inflater.end()
        }
    }

    private fun write(
        stub: StubElement<*>,
        out: StubOutputStream,
    ) {
        val type: Any? = if (stub is PsiFileStub<*>) stub.type else stub.stubType
        out.writeShort((type as IElementType).index.toInt())
        (type as ObjectStubSerializer<Stub, Stub>).serialize(stub, out)
        val children = stub.childrenStubs
        out.writeVarInt(children.size)
        for (child in children) write(child, out)
    }

    private fun read(
        input: StubInputStream,
        parent: StubElement<*>?,
    ): StubElement<*> {
        val type = IElementType.find(input.readShort()) as ObjectStubSerializer<Stub, Stub>
        val stub = type.deserialize(input, parent) as StubElement<*>
        repeat(input.readVarInt()) { read(input, stub) }
        return stub
    }

    /**
     * ファイルのスタブ木への参照を外す。`FileTrees.myStub`（SoftReference なので System.gc() では消えない）と、
     * 木を強く持つ PSI への参照（`myRefToPsi`）を空にする。要れば [restore] が付け直す。
     */
    private fun releaseTree(impl: PsiFileImpl): Boolean {
        val trees = treesField?.get(impl) ?: return false
        (stubRefField?.get(trees) as? Reference<*>)?.clear() ?: return false
        (psiRefsField?.get(trees) as? Array<Reference<*>?>)?.forEach { it?.clear() }
        return true
    }

    private companion object {
        private val fileTreesClass: Class<*>? =
            runCatching {
                Class.forName(PsiFileImpl::class.java.packageName + ".FileTrees", true, PsiFileImpl::class.java.classLoader)
            }.getOrNull()

        val treesField: Field? =
            runCatching { PsiFileImpl::class.java.getDeclaredField("myTrees").apply { isAccessible = true } }.getOrNull()

        val stubRefField: Field? =
            runCatching { fileTreesClass?.getDeclaredField("myStub")?.apply { isAccessible = true } }.getOrNull()

        val psiRefsField: Field? =
            runCatching { fileTreesClass?.getDeclaredField("myRefToPsi")?.apply { isAccessible = true } }.getOrNull()

        val setStubTree: Method by lazy {
            PsiFileImpl::class.java.declaredMethods
                .first { it.name == "setStubTree" && it.parameterCount == 1 }
                .apply { isAccessible = true }
        }

        val supported: Boolean =
            treesField != null &&
                stubRefField != null &&
                psiRefsField != null &&
                runCatching { setStubTree }.isSuccess
    }
}

/** スタブの名前の文字列を番号にする、メモリの中だけの表（`StubOutputStream` / `StubInputStream` が要る）。1 ファイルの直列化ごとに作る。 */
private class StubStringTable(
    initial: List<String> = emptyList(),
) : AbstractStringEnumerator {
    private val ids = HashMap<String, Int>()

    /** 番号 1 から順の文字列。 */
    val values = ArrayList<String>(initial)

    init {
        initial.forEachIndexed { i, v -> ids.putIfAbsent(v, i + 1) }
    }

    override fun enumerate(value: String?): Int =
        if (value == null) {
            0
        } else {
            ids.getOrPut(value) {
                values.add(value)
                values.size
            }
        }

    override fun valueOf(id: Int): String? = if (id == 0) null else values[id - 1]

    override fun markCorrupted() = Unit

    override fun isDirty(): Boolean = false

    override fun force() = Unit

    override fun close() = Unit
}
