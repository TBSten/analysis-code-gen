@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.incremental

import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import java.io.ByteArrayInputStream
import java.io.DataInputStream

/**
 * Kotlin のファイルファサード（トップレベルの関数・プロパティを持つ `XxxKt`）の「外から見える形」（ADR-171）。
 *
 * ファサードが変わったとき、どのメンバーが変わったかを名前で求めるために使う。`.class` を最小限だけ読む（定数プール・フィールド・メソッド・
 * クラスの注釈の `kotlin.Metadata`）。メソッドの本体（`Code`）は見ない: 利用側の生成は宣言の形で決まり、本体は見えないため。
 * 読めない・形が想定と違うときは null にして、呼び出し側が全件処理に倒す。
 */
internal class FacadeShape(
    /** `kotlin.Metadata` の種別（2 = ファイルファサード、4 = マルチファイルの親、5 = マルチファイルの部品）。 */
    val kind: Int,
    /** `"<名前>\t<記述子>"` → 形のハッシュ。フィールドは名前の前に `f:`、メソッドは `m:` を付ける。 */
    val members: Map<String, String>,
    /** `kotlin.Metadata` の `d1`（宣言の ProtoBuf）のハッシュ。 */
    val d1: String,
    /** `kotlin.Metadata` の `d2`（宣言の名前などの文字列）。 */
    val d2: Set<String>,
) {
    companion object {
        private val FACADE_KINDS = setOf(2, 4, 5)

        /** ファイルファサードなら形を返す。Kotlin のクラスでない・ファサードでない・読めないときは null。 */
        fun parseOrNull(bytes: ByteArray): FacadeShape? = runCatching { parse(bytes) }.getOrNull()

        private fun parse(bytes: ByteArray): FacadeShape? {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            if (input.readInt() != 0xCAFEBABE.toInt()) return null
            input.readUnsignedShort()
            input.readUnsignedShort()
            val pool = ConstantPool.read(input)
            input.readUnsignedShort() // access
            input.readUnsignedShort() // this
            input.readUnsignedShort() // super
            repeat(input.readUnsignedShort()) { input.readUnsignedShort() } // interfaces
            val members = sortedMapOf<String, String>()
            repeat(2) { index ->
                val prefix = if (index == 0) "f:" else "m:"
                repeat(input.readUnsignedShort()) {
                    val access = input.readUnsignedShort()
                    val name = pool.utf8(input.readUnsignedShort())
                    val desc = pool.utf8(input.readUnsignedShort())
                    val parts = mutableListOf("access=$access")
                    readAttributes(input, pool) { attrName, data ->
                        if (attrName != "Code") parts += "$attrName=${memberAttribute(attrName, data, pool)}"
                    }
                    members["$prefix$name\t$desc"] = Hashes.combine(parts)
                }
            }
            var metadata: Map<String, ElementValue>? = null
            readAttributes(input, pool) { attrName, data ->
                if (attrName == "RuntimeVisibleAnnotations") {
                    val annotations = AnnotationReader(DataInputStream(ByteArrayInputStream(data)), pool).readAll()
                    annotations["Lkotlin/Metadata;"]?.let { metadata = it }
                }
            }
            val values = metadata ?: return null
            val kind = (values["k"] as? ElementValue.Num)?.value?.toInt() ?: return null
            if (kind !in FACADE_KINDS) return null
            val d1 = strings(values["d1"]).joinToString("\u0000")
            return FacadeShape(kind, members, Hashes.of(d1), strings(values["d2"]).toSet())
        }

        private fun strings(value: ElementValue?): List<String> =
            (value as? ElementValue.Arr)?.items.orEmpty().mapNotNull {
                (it as? ElementValue.Str)?.value
            }

        /** 定数プールの番号を持つ属性は、番号のずれで差が出ないよう中身の文字に直す。直せないものは生のバイトのハッシュ（差が出たら変わった扱い＝安全側）。 */
        private fun memberAttribute(
            name: String,
            data: ByteArray,
            pool: ConstantPool,
        ): String =
            runCatching {
                when (name) {
                    "Signature" -> pool.utf8(DataInputStream(ByteArrayInputStream(data)).readUnsignedShort())
                    "ConstantValue" -> pool.describe(DataInputStream(ByteArrayInputStream(data)).readUnsignedShort())
                    else -> Hashes.of(data)
                }
            }.getOrElse { Hashes.of(data) }

        private fun readAttributes(
            input: DataInputStream,
            pool: ConstantPool,
            action: (name: String, data: ByteArray) -> Unit,
        ) {
            repeat(input.readUnsignedShort()) {
                val name = pool.utf8(input.readUnsignedShort())
                val data = ByteArray(input.readInt()).also { input.readFully(it) }
                action(name, data)
            }
        }
    }

    private sealed interface ElementValue {
        data class Str(val value: String) : ElementValue

        data class Num(val value: Long) : ElementValue

        data class Arr(val items: List<ElementValue>) : ElementValue

        data object Other : ElementValue
    }

    /** `RuntimeVisibleAnnotations` を読む。注釈の型（`Lkotlin/Metadata;`）→ 要素名 → 値。 */
    private class AnnotationReader(
        private val input: DataInputStream,
        private val pool: ConstantPool,
    ) {
        fun readAll(): Map<String, Map<String, ElementValue>> {
            val result = linkedMapOf<String, Map<String, ElementValue>>()
            repeat(input.readUnsignedShort()) {
                val (type, values) = readAnnotation()
                result[type] = values
            }
            return result
        }

        private fun readAnnotation(): Pair<String, Map<String, ElementValue>> {
            val type = pool.utf8(input.readUnsignedShort())
            val values = linkedMapOf<String, ElementValue>()
            repeat(input.readUnsignedShort()) {
                val name = pool.utf8(input.readUnsignedShort())
                values[name] = readValue()
            }
            return type to values
        }

        private fun readValue(): ElementValue =
            when (val tag = input.readUnsignedByte().toChar()) {
                's' -> ElementValue.Str(pool.utf8(input.readUnsignedShort()))
                'B', 'C', 'I', 'S', 'Z' -> ElementValue.Num(pool.integer(input.readUnsignedShort()).toLong())
                'D', 'F', 'J' -> {
                    input.readUnsignedShort()
                    ElementValue.Other
                }
                'e' -> {
                    input.readUnsignedShort()
                    input.readUnsignedShort()
                    ElementValue.Other
                }
                'c' -> {
                    input.readUnsignedShort()
                    ElementValue.Other
                }
                '@' -> {
                    readAnnotation()
                    ElementValue.Other
                }
                '[' -> ElementValue.Arr(List(input.readUnsignedShort()) { readValue() })
                else -> error("想定外の注釈の値: $tag")
            }
    }

    /** 定数プール。使うのは文字列（Utf8）と整数だけ。ほかの項目は読み飛ばす。 */
    private class ConstantPool(
        private val utf8s: Map<Int, String>,
        private val integers: Map<Int, Int>,
        private val others: Map<Int, String>,
    ) {
        fun utf8(index: Int): String = utf8s[index] ?: error("Utf8 でない定数: $index")

        fun integer(index: Int): Int = integers[index] ?: error("Integer でない定数: $index")

        /** `ConstantValue` の値を文字にする（Utf8 は `String` が参照するので、1 段たどる）。 */
        fun describe(index: Int): String = integers[index]?.toString() ?: others[index] ?: utf8s[index] ?: error("読めない定数: $index")

        companion object {
            fun read(input: DataInputStream): ConstantPool {
                val utf8s = HashMap<Int, String>()
                val integers = HashMap<Int, Int>()
                val others = HashMap<Int, String>()
                val stringRefs = HashMap<Int, Int>()
                val count = input.readUnsignedShort()
                var i = 1
                while (i < count) {
                    when (val tag = input.readUnsignedByte()) {
                        1 -> utf8s[i] = input.readUTF()
                        3 -> integers[i] = input.readInt()
                        4 -> others[i] = "F" + input.readInt()
                        5 -> {
                            others[i] = "J" + input.readLong()
                            i++
                        }
                        6 -> {
                            others[i] = "D" + input.readLong()
                            i++
                        }
                        7, 16, 19, 20 -> input.readUnsignedShort()
                        8 -> stringRefs[i] = input.readUnsignedShort()
                        9, 10, 11, 12, 17, 18 -> input.readInt()
                        15 -> {
                            input.readUnsignedByte()
                            input.readUnsignedShort()
                        }
                        else -> error("想定外の定数プールの種類: $tag")
                    }
                    i++
                }
                stringRefs.forEach { (index, ref) -> others[index] = "S" + utf8s[ref] }
                return ConstantPool(utf8s, integers, others)
            }
        }
    }
}
