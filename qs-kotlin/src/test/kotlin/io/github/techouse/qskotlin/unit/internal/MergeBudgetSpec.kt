package io.github.techouse.qskotlin.unit.internal

import io.github.techouse.qskotlin.internal.MergeBudget
import io.github.techouse.qskotlin.internal.Utils
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs

private class Items(private val items: List<Any?>) : Iterable<Any?> {
    override fun iterator(): Iterator<Any?> = items.iterator()
}

class MergeBudgetSpec :
    DescribeSpec({
        describe("MergeBudget") {
            it("does not take what a copy shares with its original for a repeat") {
                val budget = MergeBudget()
                val set = linkedSetOf<Any?>("x")
                // A list of the caller's own type: copying it records its members.
                val original =
                    object : AbstractList<Any?>() {
                        override val size: Int
                            get() = 1

                        override fun get(index: Int): Any = set
                    }
                val copy = arrayListOf<Any?>(set)
                val source = Items(listOf(original))

                budget.note(set)
                budget.detached(copy, original)
                budget.noteMembers(source, listOf(copy))

                shouldNotThrowAny { budget.spend(Any(), 1_000_000) }
            }

            it("starts counting once a map holds a container, as a value or as a key") {
                val inner = arrayListOf<Any?>("x")
                fun mayShare(value: Any?) =
                    MergeBudget().run {
                        noteReturned(value)
                        mayShare
                    }

                mayShare(hashMapOf<Any?, Any?>("k" to "v")) shouldBe false
                mayShare(hashMapOf<Any?, Any?>("k" to inner)) shouldBe true
                mayShare(hashMapOf<Any?, Any?>(inner to "v")) shouldBe true
            }

            it("is not needed to copy input whose maps have containers as keys") {
                val key = arrayListOf<Any?>("k")
                val inner = linkedMapOf<Any?, Any?>(key to arrayListOf<Any?>("v"))
                val input = linkedMapOf<Any?, Any?>(key to inner, "a" to "x")

                for (budget in listOf(null, MergeBudget(mapInput = true))) {
                    val state = Utils.CopyState(budget = budget)
                    val entries = Utils.copyTopLevelInputEntries(input, state)

                    entries shouldBe listOf("[k]" to inner, "a" to "x")
                    val copy = entries.first().second as Map<*, *>
                    copy shouldNotBeSameInstanceAs inner
                    copy.keys.single() shouldBeSameInstanceAs key
                    copy.values.single() shouldNotBeSameInstanceAs inner[key]
                    if (budget != null) budget.mayShare shouldBe true
                }
            }

            it("records the members of a source once") {
                val budget = MergeBudget()
                val member = arrayListOf<Any?>("x")
                val source = Items(listOf(member))

                budget.noteMembers(source, listOf(member))
                budget.noteMembers(source, listOf(member))
                budget.noteFrom(source, member)

                shouldNotThrowAny { budget.spend(Any(), 1_000_000) }
            }

            it("leaves the members of a plain container to where the input is measured") {
                val budget = MergeBudget()
                val member = arrayListOf<Any?>("x")
                val plain = arrayListOf<Any?>(member)

                for (source in listOf(plain, null)) {
                    budget.noteFrom(source, member)
                    budget.noteMembers(source, listOf(member))
                    budget.countInput(source, 1)
                    budget.markRead(source)
                }
                budget.noteFirst(plain, plain)
                budget.noteFrom(plain, member)

                // Recorded by any of these, the member would look repeated.
                shouldNotThrowAny { budget.spend(Any(), 1_000_000) }
            }

            it("does not record what a search read before all of it was read twice") {
                val budget = MergeBudget()
                val first = arrayListOf<Any?>("x")
                val second = arrayListOf<Any?>("x")
                val source = Items(listOf(first, second))

                budget.noteFirst(source, listOf(first))
                // A second search stops at the same place.
                budget.noteFirst(source, listOf(first))
                budget.noteMembers(source, listOf(first, second))
                // All of it is known now.
                budget.noteFirst(source, listOf(first))
                shouldNotThrowAny { budget.spend(Any(), 1_000_000) }

                budget.note(second)
                shouldThrow<IndexOutOfBoundsException> { budget.spend(Any(), 1) }
            }

            it("takes one value of a map from its entries and from its iterator as one") {
                val value = arrayListOf<Any?>("x")
                val other = arrayListOf<Any?>("x")
                val source = Items(listOf(value, other))
                fun met(vararg yielded: Any): MergeBudget {
                    val budget = MergeBudget()
                    budget.note(value)
                    budget.noteMapValue(source, value)
                    yielded.forEach { budget.noteFrom(source, it) }
                    return budget
                }

                shouldNotThrowAny { met(value, other).spend(Any(), 1_000_000) }
                shouldThrow<IndexOutOfBoundsException> { met(value, value).spend(Any(), 1_000_000) }
                shouldThrow<IndexOutOfBoundsException> { met(other, other).spend(Any(), 1_000_000) }
            }

            it("keeps what a container holds when decode takes it over as its own copy") {
                val budget = MergeBudget()
                val items = arrayListOf<Any?>("a", "b", "c")
                budget.built(items, 1)

                budget.copyOf(items, items, items)
                budget.held(items, 3) shouldBe 1

                val copy = ArrayList(items)
                budget.copyOf(items, items, copy)
                budget.held(copy, 3) shouldBe 1
            }

            it("counts what joins a list taken over in place") {
                val budget = MergeBudget()
                val target = arrayListOf<Any?>()
                val source = List(10) { it }
                budget.built(target, 0)

                budget.mergedLists(target, target, source, source, source.size)
                target.addAll(source)

                budget.held(target, target.size) shouldBe 10
            }

            it("counts nothing for hashing a member whose size throws") {
                val own =
                    object : AbstractSet<Any?>() {
                        override val size: Int
                            get() = throw UnsupportedOperationException("size")

                        override fun iterator(): Iterator<Any?> = emptyList<Any?>().iterator()

                        override fun hashCode(): Int = 1
                    }

                shouldNotThrowAny { MergeBudget().spendHashing(listOf(own)) }
            }

            it("takes as input the most that was read of a container of the caller's") {
                val budget = MergeBudget()
                val member = arrayListOf<Any?>("x")
                budget.note(member)
                budget.note(member)
                val own =
                    object : AbstractList<Any?>() {
                        override val size: Int
                            get() = 20_000

                        override fun get(index: Int): Any = "v"
                    }

                budget.spend(own, 100)
                budget.spend(own, 20_000)
                budget.spend(own, 20_000)

                // Ten times 20,000 and the one entry of the member, less the 40,100 counted above.
                shouldNotThrowAny { budget.spend(Any(), 159_910) }
                shouldThrow<IndexOutOfBoundsException> { budget.spend(Any(), 1) }
            }

            it("throws once a container that was met twice is over the limit") {
                val budget = MergeBudget()
                val member = arrayListOf<Any?>("x")
                budget.note(member)
                budget.note(member)

                shouldNotThrowAny { budget.spend(Any(), 100_000) }
                shouldThrow<IndexOutOfBoundsException> { budget.spend(Any(), 1) }
            }
        }
    })
