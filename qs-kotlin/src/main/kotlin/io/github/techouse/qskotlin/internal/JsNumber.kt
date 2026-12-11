package io.github.techouse.qskotlin.internal

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs

/**
 * Formats binary floating-point numbers like JavaScript `Number.prototype.toString()` (ECMAScript
 * `Number::toString`): the shortest digits that round-trip, plain notation for `1e-6 <= |x| <
 * 1e21`, otherwise an exponent with a lower-case `e` and an explicit sign (`1e+21`, `1e-7`), no
 * trailing `.0`, `0` for negative zero, and `NaN`, `Infinity`, `-Infinity`.
 *
 * The digits do not depend on the runtime's `Double.toString`, which is not always the shortest
 * before JDK 19 or on Android.
 */
internal object JsNumber {
    /** Formats a [Double] like JavaScript `String(x)`. */
    fun format(value: Double): String =
        when {
            value.isNaN() -> "NaN"
            value.isInfinite() -> if (value > 0) "Infinity" else "-Infinity"
            value == 0.0 -> "0"
            else -> {
                val magnitude = abs(value)
                // A normal double needs at least 15 digits to be told apart from its neighbours; a
                // subnormal one has fewer significant bits, so its search starts at one digit.
                val start = if (magnitude < java.lang.Double.MIN_NORMAL) 1 else 15
                val text =
                    layout(
                        shortest(
                            BigDecimal(magnitude),
                            start,
                            17,
                            { it.toDouble() == magnitude },
                            { it.toDouble() > magnitude },
                        ),
                    )
                if (value < 0) "-$text" else text
            }
        }

    /**
     * Formats a [Float] with the shortest digits that round-trip as a [Float] (so `0.1f` is `0.1`),
     * laid out like JavaScript `String(x)`.
     */
    fun format(value: Float): String =
        when {
            value.isNaN() -> "NaN"
            value.isInfinite() -> if (value > 0) "Infinity" else "-Infinity"
            value == 0.0f -> "0"
            else -> {
                val magnitude = abs(value)
                val start = if (magnitude < java.lang.Float.MIN_NORMAL) 1 else 6
                val text =
                    layout(
                        shortest(
                            BigDecimal(magnitude.toDouble()),
                            start,
                            9,
                            { it.toFloat() == magnitude },
                            { it.toFloat() > magnitude },
                        ),
                    )
                if (value < 0) "-$text" else text
            }
        }

    /**
     * The fewest significant digits (from [from] to [to]) that still read back as the same number,
     * rounded to the candidate closest to the [exact] value, as ECMAScript requires. [isAbove]
     * tells whether a candidate reads back above the value.
     */
    private inline fun shortest(
        exact: BigDecimal,
        from: Int,
        to: Int,
        roundTrips: (BigDecimal) -> Boolean,
        isAbove: (BigDecimal) -> Boolean,
    ): BigDecimal {
        for (precision in from until to) {
            val nearest = exact.round(MathContext(precision, RoundingMode.HALF_EVEN))
            if (roundTrips(nearest)) return nearest
            // At a power of two the values that round to this number reach further on one side than
            // the other, so the nearest decimal can miss while its neighbour on the far side still
            // reads back.
            val neighbour =
                if (isAbove(nearest)) nearest.subtract(nearest.ulp())
                else nearest.add(nearest.ulp())
            if (roundTrips(neighbour)) return neighbour
        }
        return exact.round(MathContext(to, RoundingMode.HALF_EVEN))
    }

    /** Lays out a positive number by the ECMAScript `Number::toString` rules. */
    private fun layout(number: BigDecimal): String {
        // number = 0.<digits> * 10^n, with no leading or trailing zeros (ECMAScript's s, k and n).
        val stripped = number.stripTrailingZeros()
        val digits = stripped.unscaledValue().toString()
        val k = digits.length
        return when (val n = k - stripped.scale()) {
            in k..21 -> digits + "0".repeat(n - k)
            in 1..21 -> digits.substring(0, n) + "." + digits.substring(n)
            in -5..0 -> "0." + "0".repeat(-n) + digits
            else -> {
                val power = n - 1
                val significand = if (k == 1) digits else "${digits[0]}.${digits.substring(1)}"
                significand + "e" + (if (power < 0) "-" else "+") + abs(power)
            }
        }
    }

    /**
     * Stringifies a scalar or key, formatting floating-point numbers like JavaScript and anything
     * else with `toString()`.
     */
    fun toJsString(value: Any?): String =
        when (value) {
            is Double -> format(value)
            is Float -> format(value)
            else -> value.toString()
        }
}
