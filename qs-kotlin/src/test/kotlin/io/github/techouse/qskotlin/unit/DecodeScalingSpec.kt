package io.github.techouse.qskotlin.unit

import com.sun.management.ThreadMXBean
import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.models.DecodeOptions
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.lang.management.ManagementFactory

/**
 * Structural guard against quadratic merging. It compares the bytes a decode allocates at two sizes
 * four times apart, which does not depend on the machine's speed: linear work allocates about 4
 * times as much, copying the accumulated result on every key about 16 times.
 *
 * Timings are measured separately with `./gradlew :comparison:run --args "scaling"`.
 */
class DecodeScalingSpec :
    FunSpec({
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val options = DecodeOptions(parameterLimit = Int.MAX_VALUE, listLimit = 1_000_000)

        fun allocatedBy(block: () -> Unit): Long {
            @Suppress("DEPRECATION") val thread = Thread.currentThread().id
            val before = bean.getThreadAllocatedBytes(thread)
            block()
            return bean.getThreadAllocatedBytes(thread) - before
        }

        fun query(n: Int, part: (Int) -> String): String =
            (0 until n).joinToString("&", transform = part)

        val workloads: Map<String, (Int) -> Any> =
            mapOf(
                "duplicate keys" to { n -> query(n) { "a=$it" } },
                "[] appends" to { n -> query(n) { "a[]=$it" } },
                "sequential indices" to { n -> query(n) { "a[$it]=$it" } },
                "reversed indices" to { n -> query(n) { "a[${n - 1 - it}]=$it" } },
                "sparse indices" to { n -> query(n) { "a[${it * 3}]=$it" } },
                "nested indices" to { n -> query(n) { "a[${it / 2}][${it % 2}]=$it" } },
                "mixed scalar and object keys" to
                    { n ->
                        query(n) { if (it % 2 == 0) "a=$it" else "a[k$it]=$it" }
                    },
                "indices after a named key" to { n -> "a[k]=v&" + query(n) { "a[$it]=$it" } },
                "growing inner indices" to { n -> query(n) { "a[${it / 2}][$it]=$it" } },
                "growing inner indices in Map input" to
                    { n ->
                        (0 until n).associate { "a[${it / 2}][$it]" to "$it" }
                    },
                "indexed Map input" to
                    { n ->
                        (0 until n).associate { "a[$it]" to "$it" }
                    },
            )

        for ((name, input) in workloads) {
            test("decoding $name allocates linearly") {
                val small = input(2_000)
                val large = input(8_000)
                repeat(3) { decode(small, options) }

                val smallBytes = allocatedBy { decode(small, options) }
                val largeBytes = allocatedBy { decode(large, options) }

                (largeBytes.toDouble() / smallBytes) shouldBeLessThan 8.0
            }
        }

        test("indexed keys still decode to their positions") {
            decode("a[2]=c&a[0]=a&a[1]=b", options) shouldBe mapOf("a" to listOf("a", "b", "c"))
            decode("a[2]=c", options) shouldBe mapOf("a" to listOf("c"))
            decode("a[2]=c", options.copy(allowSparseLists = true)) shouldBe
                mapOf("a" to listOf(null, null, "c"))
            decode("a[1][2]=x&a[1][0]=y", options.copy(allowSparseLists = true)) shouldBe
                mapOf("a" to listOf(null, listOf("y", null, "x")))
        }
    })
