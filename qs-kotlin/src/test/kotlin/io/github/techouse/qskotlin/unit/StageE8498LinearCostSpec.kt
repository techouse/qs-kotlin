package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.EncodeOptions
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.lang.management.ManagementFactory
import java.util.LinkedList
import org.junit.jupiter.api.Assumptions.assumeTrue

private const val SIZE = 200_000

/**
 * CPU time allowed for one encode of [SIZE] elements. A linear traversal needs a small fraction of
 * this. Reading the list by index is quadratic and takes several times as long.
 */
private const val CPU_LIMIT_MILLIS = 5_000L

private fun cpuMillisOrNull(block: () -> Unit): Long? {
    val threads = ManagementFactory.getThreadMXBean()
    if (!threads.isThreadCpuTimeSupported) {
        block()
        return null
    }
    if (!threads.isThreadCpuTimeEnabled) {
        try {
            threads.isThreadCpuTimeEnabled = true
        } catch (_: UnsupportedOperationException) {
            block()
            return null
        }
    }
    if (!threads.isThreadCpuTimeEnabled) {
        block()
        return null
    }
    val start = threads.currentThreadCpuTime
    if (start < 0L) {
        block()
        return null
    }
    block()
    val end = threads.currentThreadCpuTime
    if (end < 0L) return null
    return (end - start) / 1_000_000
}

private fun assertWithinCpuLimit(millis: Long?) {
    assumeTrue(millis != null, "Thread CPU time measurement is unavailable on this JVM")
    millis!! shouldBeLessThan CPU_LIMIT_MILLIS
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
                val millis = cpuMillisOrNull {
                    out = encode(mapOf("k" to list), EncodeOptions(encode = false))
                }

                out.endsWith("&k[${SIZE - 1}]=x") shouldBe true
                assertWithinCpuLimit(millis)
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
                val millis = cpuMillisOrNull { encode(mapOf("k" to list), options) }

                calls shouldBe SIZE
                assertWithinCpuLimit(millis)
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
                val millis = cpuMillisOrNull { out = encode(mapOf("k" to listOf(list)), options) }

                out shouldBe "k=."
                (received === list) shouldBe true
                assertWithinCpuLimit(millis)
            }
        }
    })
