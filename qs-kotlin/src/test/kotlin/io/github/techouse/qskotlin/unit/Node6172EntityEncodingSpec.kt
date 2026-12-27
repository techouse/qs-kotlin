package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.EncodeOptions
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import java.nio.charset.StandardCharsets

/**
 * Character boundaries: numeric entities that follow an unpaired surrogate half, surrogates at the
 * 1024-character encoding segment boundary, and the text of comma list elements. Expected values
 * are Node qs 6.17.2 results unless a comment says otherwise.
 */
class Node6172EntityEncodingSpec :
    DescribeSpec({
        describe(
            "a high surrogate entity followed by something other than a low surrogate entity",
        ) {
            val options =
                DecodeOptions(
                    charset = StandardCharsets.ISO_8859_1,
                    interpretNumericEntities = true,
                )

            fun decoded(text: String): Any? {
                val query = text.replace("&", "%26").replace("#", "%23").replace(";", "%3B")
                return decode("a=$query", options)["a"]
            }

            it("decodes the high half to U+FFFD and keeps the rest as text") {
                // qs.parse('a=' + encodeURIComponent(text), { charset: 'iso-8859-1',
                // interpretNumericEntities: true })
                val high = "&#55357;"
                decoded("$high&amp;") shouldBe "\uFFFD&amp;"
                decoded("$high&#") shouldBe "\uFFFD&#"
                decoded("$high&#;") shouldBe "\uFFFD&#;"
                decoded("$high&#5") shouldBe "\uFFFD&#5"
                decoded("$high&#56832") shouldBe "\uFFFD&#56832"
                decoded("$high&#56832x") shouldBe "\uFFFD&#56832x"
                decoded("${high}xyz") shouldBe "\uFFFDxyz"
            }

            it("pairs it only with an entity in the low surrogate range") {
                decoded("&#55357;&#57344;") shouldBe "\uFFFD\uE000"
                decoded("&#55357;&#56000;") shouldBe "\uFFFD\uFFFD"
                decoded("&#57000;") shouldBe "\uFFFD"
                decoded("&#65000;") shouldBe "\uFDE8"
            }
        }

        describe("UTF-8 percent-encoding across the 1024-character segment boundary") {
            val prefix = "x".repeat(1023)

            it("encodes an unpaired high surrogate as U+FFFD wherever it falls") {
                encode(mapOf("a" to "$prefix\uD83D\uE000")) shouldBe "a=$prefix%EF%BF%BD%EE%80%80"
                encode(mapOf("a" to "\uD83D\uE000")) shouldBe "a=%EF%BF%BD%EE%80%80"
            }

            it("splits after a character above the surrogate range") {
                encode(mapOf("a" to "$prefix\uFFFDy")) shouldBe "a=$prefix%EF%BF%BDy"
            }
        }

        describe("ISO-8859-1 percent-encoding") {
            it("leaves upper-case ASCII letters unescaped") {
                encode(
                    mapOf("a" to "ABZ"),
                    EncodeOptions(charset = StandardCharsets.ISO_8859_1),
                ) shouldBe "a=ABZ"
            }

            it("takes the charset and format of the options when getEncoder is not given them") {
                // Kotlin API with no Node counterpart. The format matters only for UTF-8, where
                // RFC 1738 leaves "(" unescaped.
                EncodeOptions(charset = StandardCharsets.ISO_8859_1).getEncoder("\u00e9(") shouldBe
                    "%E9%28"
                EncodeOptions(format = Format.RFC1738).getEncoder("\u00e9(") shouldBe "%C3%A9("
                EncodeOptions().getEncoder("\u00e9(") shouldBe "%C3%A9%28"
            }
        }

        describe("comma list elements") {
            val comma = EncodeOptions(listFormat = ListFormat.COMMA)

            it("writes a lone Undefined element as an empty value") {
                // qs.stringify({ a: [undefined] }, { arrayFormat: 'comma' }) is 'a='.
                encode(mapOf("a" to listOf(Undefined())), comma) shouldBe "a="
            }

            it("writes a map element as Kotlin text") {
                // README "Intentional JVM divergences": Node writes 'a=[object Object],c'.
                encode(
                    mapOf("a" to listOf(mapOf("b" to 1), "c")),
                    comma.copy(encode = false),
                ) shouldBe "a={b=1},c"
            }

            it("marks a map element that contains itself") {
                // Kotlin text with no Node counterpart, as AbstractMap.toString writes it.
                val self = mutableMapOf<String, Any?>()
                self["self"] = self
                encode(mapOf("a" to listOf(self, "z")), comma.copy(encode = false)) shouldBe
                    "a={self=(this Map)},z"
            }
        }
    })
