package io.github.techouse.qskotlin.unit.internal

import io.github.techouse.qskotlin.fixtures.DummyEnum
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDate
import java.util.AbstractMap.SimpleEntry

class ValueContractsSpec :
    FunSpec({
        test("only a value that is neither a primitive nor a container is opaque") {
            // Mirrors Node's isOpaqueObject: an object that is not a plain object or an array.
            Utils.isOpaqueObject(LocalDate.of(2020, 1, 2)) shouldBe true
            Utils.isOpaqueObject(byteArrayOf(1)) shouldBe true
            Utils.isOpaqueObject(Any()) shouldBe true

            val notOpaque =
                listOf(
                    null,
                    "text",
                    StringBuilder("text"),
                    1,
                    2.5,
                    true,
                    'c',
                    DummyEnum.LOREM,
                    mapOf("a" to 1),
                    listOf(1),
                    setOf(1),
                    Undefined(),
                )
            for (value in notOpaque) Utils.isOpaqueObject(value) shouldBe false
        }

        test("a hybrid identity map's entry view matches both the key and the value") {
            val map =
                Utils.HybridIdentityMap().apply {
                    put("present", null)
                    put("k", "v")
                }

            map.entries.contains(SimpleEntry<Any?, Any?>("present", null)) shouldBe true
            map.entries.contains(SimpleEntry<Any?, Any?>("absent", null)) shouldBe false
            map.entries.contains(SimpleEntry<Any?, Any?>("k", "v")) shouldBe true
            map.entries.contains(SimpleEntry<Any?, Any?>("k", "other")) shouldBe false
        }
    })
