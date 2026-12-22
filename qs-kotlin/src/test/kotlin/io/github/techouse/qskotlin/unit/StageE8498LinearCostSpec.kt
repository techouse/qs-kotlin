package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.EncodeOptions
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.lang.management.ManagementFactory
import java.util.LinkedList

private const val SIZE = 200_000

/**
 * CPU time allowed for one encode of [SIZE] elements. A linear traversal needs a small fraction of
 * this. Reading the list by index is quadratic and takes several times as long.
 */
private const val CPU_LIMIT_MILLIS = 5_000L

private fun cpuMillis(block: () -> Unit): Long {
    val threads = ManagementFactory.getThreadMXBean()
    val start = threads.currentThreadCpuTime
    block()
    return (threads.currentThreadCpuTime - start) / 1_000_000
}

private fun linkedList(): LinkedList<Any?> = LinkedList<Any?>().apply { repeat(SIZE) { add("x") } }

/**
 * KT-8498 cost guards. An exact [LinkedList] cannot be instrumented, so these bound CPU time
 * instead, which other load on the machine does not inflate the way elapsed time would.
 */
class StageE8498LinearCostSpec :
    DescribeSpec({
        describe("KT-8498: an exact LinkedList is traversed in linear time") {
            it("with INDICES") {
                val list = linkedList()
                var out = ""
                val millis = cpuMillis {
                    out = encode(mapOf("k" to list), EncodeOptions(encode = false))
                }

                out.endsWith("&k[${SIZE - 1}]=x") shouldBe true
                millis shouldBeLessThan CPU_LIMIT_MILLIS
            }

            it("with INDICES and a custom encoder") {
                val list = linkedList()
                var calls = 0
                val options =
                    EncodeOptions(
                        encodeValuesOnly = true,
                        encoder = { _, _, _ ->
                            calls++
                            "."
                        },
                    )
                val millis = cpuMillis { encode(mapOf("k" to list), options) }

                calls shouldBe SIZE
                millis shouldBeLessThan CPU_LIMIT_MILLIS
            }

            it("when nested in a COMMA list") {
                val list = linkedList()
                var received: Any? = null
                val options =
                    EncodeOptions(
                        listFormat = ListFormat.COMMA,
                        encodeValuesOnly = true,
                        encoder = { value, _, _ ->
                            received = value
                            "."
                        },
                    )
                var out = ""
                val millis = cpuMillis { out = encode(mapOf("k" to listOf(list)), options) }

                out shouldBe "k=."
                (received === list) shouldBe true
                millis shouldBeLessThan CPU_LIMIT_MILLIS
            }
        }
    })
