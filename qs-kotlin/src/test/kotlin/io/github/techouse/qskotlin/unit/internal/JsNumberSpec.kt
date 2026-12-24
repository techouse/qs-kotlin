package io.github.techouse.qskotlin.unit.internal

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.internal.JsNumber
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.EncodeOptions
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import java.math.BigDecimal

/**
 * Floating-point values are written like JavaScript `String(x)`. The `Double` values and key texts
 * are what Node gives (`String(x)` and qs 6.17.2 `stringify`). JavaScript has no single-precision
 * number, so the `Float` values are the shortest digits that give back the same `Float`, laid out
 * as `String(x)` lays out digits. `BigDecimal` has no JavaScript counterpart.
 */
class JsNumberSpec :
    DescribeSpec({
        describe("JsNumber.format(Double)") {
            listOf(
                    1e7 to "10000000",
                    1e16 to "10000000000000000",
                    1e20 to "100000000000000000000",
                    1e21 to "1e+21",
                    -1e21 to "-1e+21",
                    1e100 to "1e+100",
                    1.5e300 to "1.5e+300",
                    1.7976931348623157e308 to "1.7976931348623157e+308",
                    12345678901234567890.0 to "12345678901234567000",
                    18446744073709551616.0 to "18446744073709552000",
                    1e-6 to "0.000001",
                    0.000001234 to "0.000001234",
                    1e-7 to "1e-7",
                    1.2345e-7 to "1.2345e-7",
                    -1.5e-7 to "-1.5e-7",
                    4.9e-324 to "5e-324",
                    // 2^-44: at a power of two the nearest 16-digit decimal does not round-trip,
                    // but
                    // its upper neighbour does.
                    5.684341886080802e-14 to "5.684341886080802e-14",
                    2.0 to "2",
                    100.0 to "100",
                    0.1 to "0.1",
                    0.1 + 0.2 to "0.30000000000000004",
                    1.0 / 3 to "0.3333333333333333",
                    4.35 to "4.35",
                    123.456 to "123.456",
                    // JDK 17's Double.toString writes these as 1.9999999999999998E23 and
                    // 9.999999999999999E22; the shortest digits are 2 and 1.
                    2e23 to "2e+23",
                    1e23 to "1e+23",
                    0.0 to "0",
                    -0.0 to "0",
                    Double.NaN to "NaN",
                    Double.POSITIVE_INFINITY to "Infinity",
                    Double.NEGATIVE_INFINITY to "-Infinity",
                )
                .forEach { (value, expected) ->
                    it("formats $value as $expected") { JsNumber.format(value) shouldBe expected }
                }
        }

        describe("JsNumber.format(Float)") {
            listOf(
                    0.1f to "0.1",
                    2f to "2",
                    1e20f to "100000000000000000000",
                    3.4028235e38f to "3.4028235e+38",
                    1e-7f to "1e-7",
                    1.5e-6f to "0.0000015",
                    -2.5f to "-2.5",
                    // 2^87, a power of two whose shortest form is not the nearest 8-digit decimal.
                    1.5474251e26f to "1.5474251e+26",
                    1e-45f to "1e-45",
                    -0f to "0",
                    Float.NaN to "NaN",
                    Float.POSITIVE_INFINITY to "Infinity",
                    Float.NEGATIVE_INFINITY to "-Infinity",
                )
                .forEach { (value, expected) ->
                    it("formats ${value}f as $expected") {
                        JsNumber.format(value) shouldBe expected
                    }
                }
        }

        describe("encode") {
            listOf(
                    Triple(1e20, "a=100000000000000000000", "a=100000000000000000000"),
                    Triple(1e21, "a=1e%2B21", "a=1e+21"),
                    Triple(1.5e300, "a=1.5e%2B300", "a=1.5e+300"),
                    Triple(1e-6, "a=0.000001", "a=0.000001"),
                    Triple(1e-7, "a=1e-7", "a=1e-7"),
                    Triple(-1.5e-7, "a=-1.5e-7", "a=-1.5e-7"),
                    Triple(2.0, "a=2", "a=2"),
                    Triple(-0.0, "a=0", "a=0"),
                    Triple(Double.NaN, "a=NaN", "a=NaN"),
                    Triple(Double.NEGATIVE_INFINITY, "a=-Infinity", "a=-Infinity"),
                )
                .forEach { (value, encoded, unencoded) ->
                    it("encodes $value like qs") {
                        encode(mapOf("a" to value)) shouldBe encoded
                        encode(mapOf("a" to value), EncodeOptions(encode = false)) shouldBe
                            unencoded
                    }
                }

            it("encodes nested and list values like qs") {
                val data = mapOf("a" to mapOf("b" to 1e20), "c" to listOf(1e-7, 2.5))
                val expected = "a[b]=100000000000000000000&c[0]=1e-7&c[1]=2.5"
                encode(data, EncodeOptions(encode = false)) shouldBe expected
                encode(data, EncodeOptions(encodeValuesOnly = true)) shouldBe expected
            }

            it("encodes comma lists like qs") {
                val data = mapOf("a" to listOf(1e20, 1e-7, 2.5))
                encode(data, EncodeOptions(listFormat = ListFormat.COMMA, encode = false)) shouldBe
                    "a=100000000000000000000,1e-7,2.5"
                encode(data, EncodeOptions(listFormat = ListFormat.COMMA)) shouldBe
                    "a=100000000000000000000,1e-7,2.5"
            }

            it("formats floating-point map keys like JavaScript property keys") {
                // JavaScript turns a numeric property key into String(key): { a: { [1e20]: 'x' } }.
                encode(
                    mapOf("a" to mapOf(1e20 to "x", 2.5 to "y")),
                    EncodeOptions(encode = false),
                ) shouldBe "a[100000000000000000000]=x&a[2.5]=y"
            }

            it("formats floating-point root keys like nested keys") {
                // { [2.0]: 'x', [1e21]: 'y' } in JavaScript has the keys '2' and '1e+21'.
                encode(
                    mapOf(2.0 to "x", 1e21 to "y", 0.5f to "z"),
                    EncodeOptions(encode = false),
                ) shouldBe "2=x&1e+21=y&0.5=z"
            }

            it("formats floats in the default encoder") {
                Utils.encode(1e21) shouldBe "1e%2B21"
                Utils.encode(2.0f) shouldBe "2"
            }

            it("keeps BigDecimal digits") {
                // BigDecimal has no JavaScript counterpart; it keeps its own toString().
                encode(mapOf("a" to BigDecimal("1.50")), EncodeOptions(encode = false)) shouldBe
                    "a=1.50"
            }
        }
    })
