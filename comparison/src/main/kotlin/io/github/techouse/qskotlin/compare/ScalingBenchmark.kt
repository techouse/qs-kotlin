package io.github.techouse.qskotlin.compare

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder
import io.github.techouse.qskotlin.models.EncodeOptions
import java.util.Locale

/**
 * Scaling benchmark for the list-building merge paths: it decodes the same shape of query at
 * growing sizes and prints the time per size and the ratio to the size four times smaller. A
 * linear workload shows a ratio near 4, a quadratic one near 16.
 *
 * Run with `./gradlew :comparison:run --args "scaling"`; optional arguments are
 * `scaling <maxSize> <repetitions> <workload filter>` (defaults 16000, 7 and all workloads). Every
 * workload is warmed up first and the median of the repetitions is reported. A workload stops at
 * the first size that takes longer than [CAP_MS], because its scaling is already clear.
 */
private class Workload(val name: String, val run: (Int) -> Unit)

private const val CAP_MS = 5_000.0

private val sizes = listOf(250, 500, 1_000, 2_000, 4_000, 8_000, 16_000, 32_000)

private val big =
    DecodeOptions(parameterLimit = Int.MAX_VALUE, listLimit = Int.MAX_VALUE / 2, depth = 8)

private fun query(n: Int, part: (Int) -> String): String =
    buildString {
        for (i in 0 until n) {
            if (i > 0) append('&')
            append(part(i))
        }
    }

private val workloads: List<Workload> =
    listOf(
        Workload("duplicates a=1&a=2…") { n ->
            decode(query(n) { "a=$it" }, big)
        },
        Workload("push a[]=…") { n -> decode(query(n) { "a[]=$it" }, big) },
        Workload("indexed a[0]…a[n]") { n -> decode(query(n) { "a[$it]=$it" }, big) },
        Workload("reversed a[n]…a[0]") { n -> decode(query(n) { "a[${n - 1 - it}]=$it" }, big) },
        Workload("sparse a[3i]") { n -> decode(query(n) { "a[${it * 3}]=$it" }, big) },
        Workload("nested a[i][j]") { n ->
            decode(query(n) { "a[${it / 2}][${it % 2}]=$it" }, big)
        },
        Workload("mixed scalar/container") { n ->
            decode(query(n) { if (it % 2 == 0) "a=$it" else "a[k$it]=$it" }, big)
        },
        Workload("soft overflow (limit 20)") { n ->
            decode(
                query(n) { "a[]=$it" },
                DecodeOptions(parameterLimit = Int.MAX_VALUE, listLimit = 20),
            )
        },
        Workload("duplicates past soft overflow") { n ->
            decode(
                query(n) { "a=$it" },
                DecodeOptions(parameterLimit = Int.MAX_VALUE, listLimit = 20),
            )
        },
        Workload("strict limit (not hit)") { n ->
            decode(
                query(n) { "a[]=$it" },
                DecodeOptions(
                    parameterLimit = Int.MAX_VALUE,
                    listLimit = Int.MAX_VALUE / 2,
                    throwOnLimitExceeded = true,
                ),
            )
        },
        Workload("indices past listLimit 20") { n ->
            decode(query(n) { "a[$it]=$it" }, DecodeOptions(parameterLimit = Int.MAX_VALUE))
        },
        Workload("list of maps a[i][k]") { n ->
            decode(query(n) { "a[${it / 2}][k${it % 2}]=$it" }, big)
        },
        Workload("indexed after object a[k]") { n ->
            decode("a[k]=v&" + query(n) { "a[$it]=$it" }, big)
        },
        Workload("values appended to overflow") { n ->
            decode(
                "a[30]=x&" + query(n) { "a[k$it]=$it" },
                DecodeOptions(parameterLimit = Int.MAX_VALUE),
            )
        },
        Workload("sparse Map input a[20i]") { n ->
            val input = LinkedHashMap<String, Any?>()
            for (i in 0 until n) input["a[${i * 20}]"] = "$i"
            decode(input, big)
        },
        Workload("nested sparse, two writes each") { n ->
            decode(query(n) { "a[${it / 2}][${10 + it % 2 * 10}]=$it" }, big)
        },
        Workload("growing inner indices") { n ->
            decode(query(n) { "a[${it / 2}][$it]=$it" }, big)
        },
        Workload("growing inner indices Map input") { n ->
            decode((0 until n).associate { "a[${it / 2}][$it]" to "$it" }, big)
        },
        Workload("typed decoder duplicates") { n ->
            val decoder = Decoder { value, _, _ -> value?.toIntOrNull() ?: value }
            decode(query(n) { "a=$it" }, big.copy(decoder = decoder))
        },
        Workload("list decoder duplicates") { n ->
            val decoder = Decoder { value, _, kind ->
                if (kind == DecodeKind.KEY) value else listOf(value)
            }
            decode(query(n) { "a=$it" }, big.copy(decoder = decoder))
        },
        Workload("comma a=1,2,…") { n ->
            decode(
                "a=" + (0 until n).joinToString(","),
                DecodeOptions(comma = true, listLimit = Int.MAX_VALUE / 2),
            )
        },
        Workload("object input a[i]") { n ->
            val input = LinkedHashMap<String, Any?>()
            for (i in 0 until n) input["a[$i]"] = "$i"
            decode(input, big)
        },
        Workload("object input duplicates a[]") { n ->
            val input = LinkedHashMap<String, Any?>()
            input["a"] = (0 until n).map { "$it" }
            input["[a]"] = "x"
            decode(input, big)
        },
        Workload("encode a[i]") { n ->
            encode(mapOf("a" to (0 until n).map { "$it" }))
        },
        Workload("encode comma") { n ->
            encode(
                mapOf("a" to (0 until n).map { "$it" }),
                EncodeOptions(listFormat = io.github.techouse.qskotlin.enums.ListFormat.COMMA),
            )
        },
    )

private fun timeMs(repetitions: Int, block: () -> Unit): Double {
    val samples = DoubleArray(repetitions)
    for (r in 0 until repetitions) {
        val start = System.nanoTime()
        block()
        samples[r] = (System.nanoTime() - start) / 1_000_000.0
    }
    samples.sort()
    return samples[repetitions / 2]
}

internal fun runScalingBenchmark(args: List<String>) {
    val maxSize = args.getOrNull(0)?.toIntOrNull() ?: 16_000
    val repetitions = args.getOrNull(1)?.toIntOrNull() ?: 7
    val filter = args.getOrNull(2)
    println(
        "JVM ${System.getProperty("java.version")} ${System.getProperty("java.vm.name")}, " +
            "median of $repetitions after warm-up; (1 run) marks a size timed once, over 500 ms",
    )
    println("| workload | size | ms | ratio to size/4 |")
    println("|---|---:|---:|---:|")
    for (workload in workloads) {
        if (filter != null && !workload.name.contains(filter)) continue
        // warm up the small sizes before measuring
        for (n in sizes.filter { it <= minOf(maxSize, 2_000) }) repeat(3) { workload.run(n) }
        val times = HashMap<Int, Double>()
        for (n in sizes.filter { it <= maxSize }) {
            val first = timeMs(1) { workload.run(n) }
            val once = first > 500.0
            val ms = if (once) first else timeMs(repetitions) { workload.run(n) }
            val note = if (once) " (1 run)" else ""
            times[n] = ms
            val ratio = times[n / 4]?.let { String.format(Locale.ROOT, "%.1f", ms / it) } ?: ""
            println(
                String.format(
                    Locale.ROOT,
                    "| %s | %d | %.2f%s | %s |",
                    workload.name,
                    n,
                    ms,
                    note,
                    ratio,
                ),
            )
            if (ms > CAP_MS) {
                println("| ↳ stopped: size $n took more than ${CAP_MS.toLong()} ms | | | |")
                break
            }
        }
    }
}
