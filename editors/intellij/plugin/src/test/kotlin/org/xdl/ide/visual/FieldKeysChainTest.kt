package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import xdl.editor.presentation.FieldKeys
import kotlin.random.Random

/**
 * [FieldKeys.translate] under chains of the operations that shift the ids of a list, checked against a model of the
 * list ([Chain]). A translation can be right for each operation and wrong in a sequence.
 */
class FieldKeysChainTest {

    /**
     * The model of the list, the tokens that the chain edits. Each [step] edits the tokens, and gives its operation
     * with the `select` of its plan.
     */
    private class Chain(private val rnd: Random) {
        val items = ArrayList<String>()
        private var next = 0
        val log = ArrayList<String>()

        fun fresh(): String = "t${next++}"

        fun step(): Pair<EditPlanClient.Op, String?> {
            val n = items.size
            return when (rnd.nextInt(if (n == 0) 1 else 4)) {
                0 -> {
                    val at = if (rnd.nextBoolean()) "start" else "end"
                    val index = if (at == "start") 0 else n
                    items.add(index, fresh())
                    log += "add $at → deps[$index]"
                    EditPlanClient.Op("addElement", "deps", at = at) to "deps[$index]"
                }
                1 -> {
                    val after = rnd.nextInt(n)
                    items.add(after + 1, fresh())
                    log += "add after $after → deps[${after + 1}]"
                    EditPlanClient.Op("addElement", "deps", index = after) to "deps[${after + 1}]"
                }
                2 -> {
                    val i = rnd.nextInt(n)
                    items.removeAt(i)
                    log += "remove $i"
                    EditPlanClient.Op("removeElement", "deps[$i]") to null
                }
                else -> {
                    val from = rnd.nextInt(n)
                    val to = rnd.nextInt(n)
                    items.add(to, items.removeAt(from))
                    log += "move $from → $to"
                    EditPlanClient.Op("moveElement", "deps[$from]", index = to) to "deps[$to]"
                }
            }
        }
    }

    @Test
    fun `a draft follows its element through random chains of adds, moves and removes`() {
        for (seed in 1..500) {
            val rnd = Random(seed)
            val chain = Chain(rnd)
            repeat(rnd.nextInt(1, 6)) { chain.items.add(chain.fresh()) }
            // One draft for each element at the start, keyed on its index, a draft nested in the first element, and a
            // draft of another list.
            val drafts = chain.items.mapIndexed { i, token -> token to "deps[$i]" }.toMutableList()
            val nested = chain.items.first() to "deps[0].version"
            var nestedId: String? = nested.second
            var foreign: String? = "other[1]"
            var keys: List<String?> = drafts.map { it.second }
            repeat(rnd.nextInt(1, 12)) {
                val (op, select) = chain.step()
                keys = keys.map { k -> k?.let { FieldKeys.translate(op, select, it) } }
                nestedId = nestedId?.let { FieldKeys.translate(op, select, it) }
                foreign = foreign?.let { FieldKeys.translate(op, select, it) }
            }
            val where = "seed $seed: ${chain.log}"
            for ((d, key) in drafts.zip(keys)) {
                val index = chain.items.indexOf(d.first)
                if (index < 0) assertNull("removed element's draft is gone: $where", key)
                else assertEquals("draft of ${d.first}: $where", "deps[$index]", key)
            }
            val nestedIndex = chain.items.indexOf(nested.first)
            if (nestedIndex < 0) assertNull(where, nestedId) else assertEquals(where, "deps[$nestedIndex].version", nestedId)
            assertEquals("another list's draft is untouched: $where", "other[1]", foreign)
        }
    }

    @Test
    fun `a move there and back, and an add then its remove, leave every draft where it was`() {
        val ids = listOf("deps[0]", "deps[1].v", "deps[2]", "deps[3]")
        for (from in 0..3) for (to in 0..3) {
            if (from == to) continue
            val there = EditPlanClient.Op("moveElement", "deps[$from]", index = to)
            val back = EditPlanClient.Op("moveElement", "deps[$to]", index = from)
            for (id in ids) {
                val moved = FieldKeys.translate(there, "deps[$to]", id)!!
                assertEquals("move $from→$to→$from of $id", id, FieldKeys.translate(back, "deps[$from]", moved))
            }
        }
        for (after in 0..3) {
            val add = EditPlanClient.Op("addElement", "deps", index = after)
            val remove = EditPlanClient.Op("removeElement", "deps[${after + 1}]")
            for (id in ids) {
                val shifted = FieldKeys.translate(add, "deps[${after + 1}]", id)!!
                assertEquals("add after $after then remove it, for $id", id, FieldKeys.translate(remove, null, shifted))
            }
        }
    }

    @Test
    fun `a new item's drafts become the written node's through a chain that shifts it afterwards`() {
        val add = EditPlanClient.Op("addElement", "deps", at = "start")
        var value: String? = FieldKeys.translate(add, "deps[0]", "deps#new#value")
        assertEquals("deps[0]", value)
        val another = EditPlanClient.Op("addElement", "deps", at = "start")
        value = FieldKeys.translate(another, "deps[0]", value!!)
        assertEquals("deps[1]", value)
        val remove = EditPlanClient.Op("removeElement", "deps[0]")
        value = FieldKeys.translate(remove, null, value!!)
        assertEquals("deps[0]", value)
        val key = FieldKeys.translate(EditPlanClient.Op("addPreset", "presets", key = "p"), "presets[\"p\"]", "presets#new#key")
        assertEquals("presets[\"p\"]#key", key)
        val renamed = FieldKeys.translate(EditPlanClient.Op("renameKey", "presets[\"p\"]", key = "\"q\""), "presets[\"q\"]", key!!)
        assertEquals("presets[\"q\"]#key", renamed)
    }
}
