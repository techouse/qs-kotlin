package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.EncodeOptions
import io.github.techouse.qskotlin.models.FunctionFilter
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.nio.file.Path

// Node has no counterpart to JVM Paths. A Path is expected to read like a String of the same text.
class EncodeArrayAndPathSpec :
    DescribeSpec({
        // Without a depth limit, expanding a Path runs out of memory: each name holds itself.
        describe("a Path is one value") {
            val file = Path.of("var", "data", "f.txt")
            val text = file.toString()

            fun bounded(format: ListFormat = ListFormat.INDICES) =
                EncodeOptions(encode = false, listFormat = format, depth = 6)

            it("is written as its text in every list format") {
                fun data(value: Any) =
                    mapOf(
                        "a" to value,
                        "b" to listOf(value, "x"),
                        "c" to mapOf("d" to listOf(listOf(value))),
                    )

                for (format in ListFormat.entries) {
                    for (encoded in listOf(true, false)) {
                        val options =
                            EncodeOptions(listFormat = format, encode = encoded, depth = 6)
                        withClue("$format encode=$encoded") {
                            encode(data(file), options) shouldBe encode(data(text), options)
                        }
                    }
                }
                encode(mapOf("a" to file), bounded()) shouldBe "a=$text"
                encode(mapOf("a" to file), bounded(ListFormat.COMMA)) shouldBe "a=$text"
            }

            it("is not a container at the root, like other single values") {
                encode(file, bounded()) shouldBe ""
            }

            it("reaches a custom encoder as itself") {
                val values = mutableListOf<Any?>()
                encode(
                    mapOf("a" to file),
                    EncodeOptions(
                        encodeValuesOnly = true,
                        depth = 6,
                        encoder = { value, _, _ ->
                            values.add(value)
                            "v"
                        },
                    ),
                )

                values shouldBe listOf(file)
                values.single() shouldBeSameInstanceAs file
            }

            it("is one value when a FunctionFilter returns it") {
                val filter = FunctionFilter { prefix, value -> if (prefix == "a") file else value }

                encode(mapOf("a" to "replaced"), bounded().copy(filter = filter)) shouldBe "a=$text"
            }

            it("is kept by skipNulls, also when its text is empty") {
                encode(mapOf("a" to Path.of("")), bounded().copy(skipNulls = true)) shouldBe "a="
            }
        }
    })
