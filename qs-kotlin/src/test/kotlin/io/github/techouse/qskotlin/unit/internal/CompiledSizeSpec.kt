package io.github.techouse.qskotlin.unit.internal

import io.github.techouse.qskotlin.internal.Utils
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.maps.shouldContainKey
import java.io.DataInputStream
import java.io.File
import java.util.jar.JarFile

/** `-XX:HugeMethodLimit`, which a release JVM does not let you change. */
private const val HUGE_METHOD_LIMIT = 8_000

/**
 * HotSpot never compiles a method with more bytecode than this: it runs interpreted for good,
 * several times slower, and nothing else fails. The whole library is checked, because what a decode
 * or an encode runs is not fixed.
 */
class CompiledSizeSpec :
    DescribeSpec({
        describe("compiled method size") {
            it("lets HotSpot compile every method of the library") {
                val sizes = libraryMethodSizes()

                // Guards against reading nothing, which would pass.
                sizes shouldContainKey "io/github/techouse/qskotlin/internal/Merge.merge"
                sizes shouldContainKey "io/github/techouse/qskotlin/internal/Merge.startFrame"

                withClue(
                    "A method over $HUGE_METHOD_LIMIT bytes of bytecode is never compiled. " +
                        "Move part of it into a function of its own.",
                ) {
                    sizes.filterValues { it > HUGE_METHOD_LIMIT }.entries.shouldBeEmpty()
                }
            }
        }
    })

/** Bytecode length of each method of the library's classes; the longest of a name's overloads. */
private fun libraryMethodSizes(): Map<String, Int> {
    val location = File(Utils::class.java.protectionDomain.codeSource.location.toURI())
    val classes: Sequence<ByteArray> =
        if (location.isDirectory) {
            location.walk().filter { it.extension == "class" }.map { it.readBytes() }
        } else {
            val jar = JarFile(location)
            jar.entries()
                .asSequence()
                .filter { it.name.endsWith(".class") }
                .map {
                    jar.getInputStream(it).readBytes()
                }
        }

    val sizes = HashMap<String, Int>()
    for (bytes in classes) {
        forEachMethod(bytes) { name, length -> sizes.merge(name, length, ::maxOf) }
    }
    return sizes
}

/** Reads a class file as far as the `Code` attribute of each method. */
private fun forEachMethod(classFile: ByteArray, action: (name: String, length: Int) -> Unit) {
    val input = DataInputStream(classFile.inputStream())
    input.skipNBytes(8) // magic and version

    val poolSize = input.readUnsignedShort()
    val texts = arrayOfNulls<String>(poolSize)
    val classNames = IntArray(poolSize)
    var index = 1
    while (index < poolSize) {
        when (val tag = input.readUnsignedByte()) {
            1 -> texts[index] = input.readUTF()
            7 -> classNames[index] = input.readUnsignedShort()
            8,
            16,
            19,
            20 -> input.skipNBytes(2)
            15 -> input.skipNBytes(3)
            3,
            4,
            9,
            10,
            11,
            12,
            17,
            18 -> input.skipNBytes(4)
            5,
            6 -> {
                input.skipNBytes(8)
                index++ // a long or double takes two entries
            }
            else -> error("Unknown constant pool tag $tag")
        }
        index++
    }

    input.skipNBytes(2) // access flags
    val className = texts[classNames[input.readUnsignedShort()]]
    input.skipNBytes(2) // super class
    input.skipNBytes(2L * input.readUnsignedShort()) // interfaces

    fun attributes(onAttribute: (name: String?, length: Long) -> Unit) {
        repeat(input.readUnsignedShort()) {
            val name = texts[input.readUnsignedShort()]
            onAttribute(name, input.readInt().toLong())
        }
    }

    repeat(input.readUnsignedShort()) { // fields
        input.skipNBytes(6)
        attributes { _, length -> input.skipNBytes(length) }
    }
    repeat(input.readUnsignedShort()) { // methods
        input.skipNBytes(2)
        val method = texts[input.readUnsignedShort()]
        input.skipNBytes(2)
        attributes { attribute, length ->
            if (attribute == "Code") {
                input.skipNBytes(4) // max stack and max locals
                action("$className.$method", input.readInt())
                input.skipNBytes(length - 8)
            } else {
                input.skipNBytes(length)
            }
        }
    }
}
