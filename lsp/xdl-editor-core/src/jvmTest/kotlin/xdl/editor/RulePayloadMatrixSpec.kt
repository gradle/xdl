package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.editor.EditSession.Companion.op
import xdl.editor.model.ModelState
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState

/**
 * Each container shape that a rule body can hold, crossed with each operation that the visual editor offers on it
 * (`docs/specs/visual-editor-edits.md` §8.3a and §8.3b). The shapes are a list and a map, each over a primitive, a
 * refinement, a record and a union. Each shape is tested under each op that the type of its container offers, other
 * than `reset` and `restrict`.
 *
 * [EditSequenceSpec] walks the flows that a user runs, and this spec walks the grid. The grid holds shapes that no
 * flow uses, such as a map keyed by a refinement inside a rule.
 */
class RulePayloadMatrixSpec : FunSpec({

    val lib = """
        package lib

        record Rec {
          v: Int = 1
        }
    """.trimIndent()

    val schema = """
        import lib

        type Port = Int where it in 8..25
        type Sym = Symbol where it in [:a, :b]

        record Need {
          path: String
        }

        record Big {
          n: Int = 1
        }

        record Small {
          n: Int = 1
        }

        record Res {
          cpu: Int = 1
          memory: Int = 512
        }

        record Disk {
          size: Int = 10
        }

        type Storage = Res | Disk | Int
        type Wide = Port | Float | String | Sym | Bool | Res | [Int] | [String: Int]
        type Twin = Big | Small
        type NeedOrInt = Need | Int
        type Both = Storage | Bool
        type Ext = lib.Rec | Int

        root App {
          app {
            wides: [Wide]?
            wideMap: [String: Wide]?
            twins: [Twin]?
            needs: [NeedOrInt]?
            boths: [Both]?
            exts: [Ext]?
            ints: [Int]?
            ports: [Port]?
            ress: [Res]?
            stores: [Storage]?
            intMap: [String: Int]?
            portMap: [Port: Bool]?
            resMap: [String: Res]?
            storeMap: [String: Storage]?
            defaults: [default]?
            presets: [String: default]?
          }
        }
    """.trimIndent()

    /** The two kinds of rule that hold a payload: an ambient rule in `defaults`, and a named one in `presets`. */
    val hosts = listOf("defaults[0]" to op("addRule", "defaults", head = "app"), "presets[\"p\"]" to op("addPreset", "presets", key = "p", head = "app"))

    /** An item type as the grid writes it: valid literals, a literal its type rejects, and the branches of a union. */
    class Item(val valid: List<String>, val invalid: String, val branches: List<String> = emptyList(), val record: Boolean = false)

    val items = mapOf(
        "Int" to Item(listOf("1", "2", "3"), "\"x\""),
        "Port" to Item(listOf("9", "10", "11"), "99"),
        "Res" to Item(listOf("{ cpu 2 }", "{ cpu 3 }", "{ cpu 4 }"), "1", record = true),
        "Storage" to Item(listOf("7", "Disk { size 1 }", "Res { cpu 2 }"), "\"x\"", branches = listOf("Res", "Disk", "Int")),
        "Bool" to Item(listOf("true", "false", "true"), "1"),
    )

    val lists = mapOf("ints" to "Int", "ports" to "Port", "ress" to "Res", "stores" to "Storage")
    /** The value type of each map property. `portMap` is keyed by the refinement and holds `Bool` values. */
    val maps = mapOf("intMap" to "Int", "portMap" to "Bool", "resMap" to "Res", "storeMap" to "Storage")
    /** Three keys of the map [property], as written. */
    fun keys(property: String) = if (property == "portMap") listOf("9", "10", "11") else listOf("\"a\"", "\"b\"", "\"c\"")
    /** A key as written that the key type of [property] rejects. */
    fun rejectedKey(property: String) = if (property == "portMap") "99" else "7"

    fun session() = EditSession(listOf("lib.xdls" to lib, "app.xdls" to schema), "app {}\n")

    /** The plan of [o], applied. Fails the test when the next model is not `CURRENT` or has no selected node. */
    fun EditSession.step(o: xdl.editor.model.EditOp): xdl.editor.model.EditPlan.Planned {
        val plan = apply(o)
        val m = model()
        m.state shouldBe ModelState.CURRENT
        m.root.shouldNotBeNull()
        node(plan.select ?: o.node).shouldNotBeNull()
        return plan
    }

    /**
     * The id of the op node `<rule>.<property>{0}`, which prefixes the ids of its items. Adds the rule [rule], then an
     * [opName] op to [property].
     */
    fun EditSession.openOp(rule: String, property: String, opName: String): String {
        step(hosts.first { it.first == rule }.second)
        val container = "$rule.$property"
        node(container)!!.ops shouldContainExactly node(container)!!.ops.distinct()
        step(op("addOp", container, opName = opName)).select shouldBe "$container{0}"
        node("$container{0}")!!.kind shouldBe NodeKind.OP
        node("$container{0}")!!.name shouldBe opName
        return "$container{0}"
    }

    context("list payloads") {
        for ((rule, _) in hosts) for ((property, typeName) in lists) for (opName in listOf("seed", "prepend", "append", "remove")) {
            val item = items.getValue(typeName)
            test("$rule.$property, $opName: items added at both ends and after one, set, moved, removed down to none, the op removed") {
                val s = session()
                val o = s.openOp(rule, property, opName)
                // An add on the container, which has one op (`docs/specs/visual-editor-edits.md` §8.3a).
                s.step(op("addElement", "$rule.$property", literal = item.valid[0])).select shouldBe "$o[0]"
                s.step(op("addElement", o, literal = item.valid[1], at = "start")).select shouldBe "$o[0]"
                s.step(op("addElement", o, literal = item.valid[2], index = 0)).select shouldBe "$o[1]"
                s.node(o)!!.children.map { it.id } shouldContainExactly listOf("$o[0]", "$o[1]", "$o[2]")
                s.node("$rule.$property")!!.children.map { it.name } shouldContainExactly listOf(opName)
                if (item.record) {
                    // See `docs/specs/visual-editor-model.md` §8.3 for the state of a leaf of a record item.
                    s.node("$o[0].cpu").shouldNotBeNull()
                    s.step(op("set", "$o[0].cpu", literal = "5"))
                    s.node("$o[0].cpu")!!.value shouldBe "5"
                    s.step(op("set", "$o[0].memory", literal = "64"))
                    s.step(op("reset", "$o[0].cpu"))
                    s.node("$o[0].cpu")!!.state shouldBe NodeState.NOT_SET
                    s.node("$o[0].memory")!!.value shouldBe "64"
                    s.refused(op("set", "$o[0]", literal = item.invalid)) shouldContain "type mismatch"
                } else {
                    s.step(op("set", "$o[0]", literal = item.valid[2]))
                    if (item.branches.isNotEmpty()) s.node("$o[0]")!!.branch shouldBe "Res" else s.node("$o[0]")!!.value shouldBe item.valid[2]
                    s.refused(op("set", "$o[0]", literal = item.invalid))
                }
                s.refused(op("addElement", o, literal = item.invalid))
                if (item.branches.isEmpty()) s.refused(op("switchBranch", "$o[0]", branch = "Int")) shouldContain "not a union"
                s.step(op("moveElement", "$o[0]", index = 2)).select shouldBe "$o[2]"
                s.step(op("moveElement", "$o[2]", index = 0)).select shouldBe "$o[0]"
                s.refused(op("moveElement", "$o[0]", index = 0)) shouldContain "already"
                s.refused(op("moveElement", "$o[0]", index = 3))
                s.refused(op("renameKey", "$o[0]", key = "\"z\""))
                // The op node, and not one of its items.
                s.refused(op("set", o, literal = item.valid[0]))
                s.refused(op("switchBranch", o, branch = "Int"))
                s.refused(op("removeElement", o))
                s.refused(op("moveElement", o, index = 0))
                s.refused(op("addOp", o, opName = "append")) shouldContain "applies to the container"
                repeat(3) { s.step(op("removeElement", "$o[0]")) }
                s.node(o)!!.children shouldBe emptyList()
                s.text shouldContain "$property { $opName [] }"
                s.step(op("removeOp", o))
                s.node("$rule.$property")!!.state shouldBe NodeState.NOT_SET
            }
        }

        for ((rule, _) in hosts) for ((property, typeName) in lists.filterValues { items.getValue(it).branches.isNotEmpty() }) for (opName in listOf("seed", "prepend", "append")) {
            val item = items.getValue(typeName)
            test("$rule.$property, $opName: a union item's branch chosen on add, switched to each other branch, a literal checked against it") {
                val s = session()
                val o = s.openOp(rule, property, opName)
                s.refused(op("addElement", o)) shouldContain "needs a branch"
                for (branch in item.branches) {
                    s.step(op("addElement", o, branch = branch))
                    s.node(o)!!.children.last().branch shouldBe branch
                }
                s.refused(op("addElement", o, branch = "Nope")) shouldContain "has no branch 'Nope'"
                s.refused(op("addElement", o, branch = "Res", literal = "7")) shouldContain "is Int, not Res"
                // Adds that name no branch.
                for (literal in item.valid) s.step(op("addElement", o, literal = literal))
                s.node(o)!!.children.map { it.branch } shouldContainExactly item.branches + listOf("Int", "Disk", "Res")
                val first = "$o[0]"
                for (round in 0 until 2) for (branch in item.branches) {
                    if (s.node(first)!!.branch == branch) {
                        s.refused(op("switchBranch", first, branch = branch)) shouldContain "already $branch"
                    } else {
                        s.step(op("switchBranch", first, branch = branch)).select shouldBe first
                        s.node(first)!!.branch shouldBe branch
                    }
                }
                s.step(op("switchBranch", first, branch = "Disk"))
                s.node("$first.size").shouldNotBeNull()
                s.step(op("switchBranch", first, branch = "Int", literal = "5"))
                s.node(first)!!.value shouldBe "5"
                s.refused(op("switchBranch", first, branch = "Disk", literal = "5")) shouldContain "is Int, not Disk"
                s.refused(op("switchBranch", first, branch = "Nope")) shouldContain "has no branch 'Nope'"
            }
        }
    }

    context("map payloads") {
        for ((rule, _) in hosts) for ((property, typeName) in maps) for (opName in listOf("seed", "put")) {
            val item = items.getValue(typeName)
            test("$rule.$property, $opName: entries added, set, renamed, a duplicate key refused, removed down to none, the op removed") {
                val s = session()
                val o = s.openOp(rule, property, opName)
                val (ka, kb, kc) = keys(property)
                val branch = item.branches.firstOrNull()
                s.step(op("addEntry", "$rule.$property", key = ka, literal = item.valid[0])).select shouldBe "$o[$ka]"
                s.step(op("addEntry", o, key = kb, branch = branch)).select shouldBe "$o[$kb]"
                if (branch != null) s.node("$o[$kb]")!!.branch shouldBe branch
                s.refused(op("addEntry", o, key = ka, literal = item.valid[1])) shouldContain "already has the key"
                s.refused(op("addEntry", o, key = "", literal = item.valid[1])) shouldContain "needs a key"
                s.refused(op("addEntry", o, key = rejectedKey(property), literal = item.valid[1]))
                s.node(o)!!.children.map { it.name } shouldContainExactly listOf("[$ka]", "[$kb]")
                if (item.record) {
                    s.step(op("set", "$o[$ka].cpu", literal = "5"))
                    s.node("$o[$ka].cpu")!!.value shouldBe "5"
                } else {
                    s.step(op("set", "$o[$ka]", literal = item.valid[2]))
                    if (item.branches.isNotEmpty()) s.node("$o[$ka]")!!.branch shouldBe "Res" else s.node("$o[$ka]")!!.value shouldBe item.valid[2]
                    s.refused(op("set", "$o[$ka]", literal = item.invalid))
                }
                s.step(op("renameKey", "$o[$ka]", key = kc)).select shouldBe "$o[$kc]"
                s.refused(op("renameKey", "$o[$kc]", key = kb)) shouldContain "already has the key"
                s.refused(op("renameKey", "$o[$kc]", key = rejectedKey(property)))
                if (branch == null) s.refused(op("switchBranch", "$o[$kc]", branch = "Int")) shouldContain "not a union"
                s.refused(op("addElement", o, literal = item.valid[0])) shouldContain "add an entry instead"
                s.step(op("removeElement", "$o[$kc]"))
                s.step(op("removeElement", "$o[$kb]"))
                s.node(o)!!.children shouldBe emptyList()
                s.text shouldContain "$property { $opName [:] }"
                s.step(op("removeOp", o))
                s.node("$rule.$property")!!.state shouldBe NodeState.NOT_SET
            }
        }

        for ((rule, _) in hosts) for ((property, typeName) in maps.filterValues { items.getValue(it).branches.isNotEmpty() }) for (opName in listOf("seed", "put")) {
            val item = items.getValue(typeName)
            test("$rule.$property, $opName: a union entry's branch switched to each other branch") {
                val s = session()
                val o = s.openOp(rule, property, opName)
                val (ka, _, _) = keys(property)
                s.step(op("addEntry", o, key = ka, branch = "Res"))
                val entry = "$o[$ka]"
                for (branch in item.branches) {
                    if (s.node(entry)!!.branch == branch) s.refused(op("switchBranch", entry, branch = branch)) shouldContain "already"
                    else s.step(op("switchBranch", entry, branch = branch)).select shouldBe entry
                    s.node(entry)!!.branch shouldBe branch
                }
                s.step(op("switchBranch", entry, branch = "Res", literal = "Res { cpu 9 }"))
                s.node("$entry.cpu")!!.value shouldBe "9"
            }
        }

        for ((rule, _) in hosts) for ((property, typeName) in maps) {
            test("$rule.$property, remove: the keys it lists are items of the key's type") {
                val s = session()
                val o = s.openOp(rule, property, "remove")
                val (ka, kb, _) = keys(property)
                s.step(op("addElement", o, literal = ka)).select shouldBe "$o[0]"
                s.step(op("addElement", o, literal = kb, at = "start")).select shouldBe "$o[0]"
                s.node(o)!!.children.map { it.value } shouldContainExactly listOf(kb, ka)
                s.refused(op("addElement", o, literal = rejectedKey(property)))
                s.refused(op("addEntry", o, key = ka, literal = items.getValue(typeName).valid[0])) shouldContain "add an element instead"
                // A value of the map's value type, and not a key (`docs/specs/visual-editor-model.md` §8.3).
                if (property == "portMap") s.refused(op("addElement", o, literal = "true"))
                s.step(op("removeElement", "$o[1]"))
                s.step(op("removeElement", "$o[0]"))
                s.text shouldContain "$property { remove [] }"
            }
        }
    }

    /**
     * A kind of union branch, with a literal of it and the [starting] value of a new item of that branch added with no
     * literal. [starting] is null when the type accepts no starting value, such as `Port`, of the integers from 8 to
     * 25. [leaf] is a property of a record branch.
     */
    class Branch(val label: String, val literal: String, val starting: String?, val leaf: String? = null)

    val unions = mapOf(
        "wides" to listOf(
            Branch("Port", "9", null), Branch("Float", "1.5", "0.0"), Branch("String", "\"s\"", "\"\""), Branch("Sym", ":b", ":a"),
            Branch("Bool", "true", "false"), Branch("Res", "{ cpu 2 }", "{}", leaf = "cpu"), Branch("[]", "[1, 2]", "[]"), Branch("[:]", "[a: 1]", "[:]"),
        ),
        // Two records that accept the same keys.
        "twins" to listOf(Branch("Big", "Big { n 2 }", "Big {}", leaf = "n"), Branch("Small", "Small { n 3 }", "Small {}", leaf = "n")),
        // A record with a required property.
        "needs" to listOf(Branch("Need", "{ path \"p\" }", "{}", leaf = "path"), Branch("Int", "4", "0")),
        // A union composed of another union.
        "boths" to listOf(Branch("Res", "Res { cpu 2 }", "{}", leaf = "cpu"), Branch("Disk", "Disk { size 2 }", "{}", leaf = "size"), Branch("Int", "4", "0"), Branch("Bool", "true", "false")),
        // A record of another package, written qualified.
        "exts" to listOf(Branch("Rec", "lib.Rec { v 2 }", "{}", leaf = "v"), Branch("Int", "4", "0")),
    )

    context("every kind of union branch, as a payload item") {
        for ((rule, _) in hosts) for ((property, branches) in unions) {
            test("$rule.$property: each branch added by name and by literal, an item switched through every branch, each read back") {
                val s = session()
                val o = s.openOp(rule, property, "append")
                for (b in branches) {
                    if (b.starting == null) s.refused(op("addElement", o, branch = b.label)) shouldContain "needs a value"
                    else s.step(op("addElement", o, branch = b.label))
                    s.step(op("addElement", o, branch = b.label, literal = b.literal))
                    val added = s.node(o)!!.children.last()
                    added.branch shouldBe b.label
                    if (b.leaf != null) s.node("${added.id}.${b.leaf}").shouldNotBeNull()
                    // An add with a literal and no branch.
                    s.step(op("addElement", o, literal = b.literal))
                    s.node(o)!!.children.last().branch shouldBe b.label
                }
                val first = "$o[0]"
                for (b in branches + branches.first()) {
                    if (s.node(first)!!.branch == b.label) continue
                    if (b.starting == null) {
                        s.refused(op("switchBranch", first, branch = b.label)) shouldContain "needs a value"
                        s.step(op("switchBranch", first, branch = b.label, literal = b.literal))
                    } else {
                        s.step(op("switchBranch", first, branch = b.label))
                        s.text shouldContain b.starting
                    }
                    s.node(first)!!.branch shouldBe b.label
                    if (b.leaf != null) s.node("$first.${b.leaf}").shouldNotBeNull()
                    s.step(op("switchBranch", first, branch = b.label, literal = b.literal).takeIf { s.node(first)!!.branch != b.label } ?: op("set", first, literal = b.literal))
                    s.node(first)!!.branch shouldBe b.label
                }
                for (b in branches) for (other in branches) if (other.label != b.label) {
                    s.refused(op("addElement", o, branch = b.label, literal = other.literal)) shouldContain "is ${other.label}, not ${b.label}"
                }
            }
        }

        test("a record branch with a required property: the scaffold keeps its branch; without the composer's errors, its missing leaf is reported nowhere in the rule") {
            val s = session()
            val o = s.openOp("defaults[0]", "needs", "append")
            s.step(op("addElement", o, branch = "Need"))
            s.node("$o[0]")!!.branch shouldBe "Need"
            // See `docs/specs/visual-editor-model.md` §8.3 for the state of a leaf of a payload record. This session
            // passes the builder no error of the composer, which reports the missing `path` at the payload item.
            // Given those errors, the payload item shows the error, and so does the projected leaf `needs[0].path`, by
            // the match that the last `TODO` of `EditorModelBuilder.build` states.
            s.node("$o[0].path")!!.state shouldBe NodeState.NOT_SET
            s.node("$o[0]")!!.diagnostics shouldBe emptyList()
            s.node("needs[0].path")!!.state shouldBe NodeState.MISSING
            s.node("needs[0]")!!.diagnostics shouldBe emptyList()
            s.step(op("set", "$o[0].path", literal = "\"p\""))
            s.node("$o[0].path")!!.state shouldBe NodeState.SET_HERE
            s.node("needs[0].path")!!.state shouldBe NodeState.INHERITED
            // See `docs/specs/visual-editor-edits.md` §3 for the shape of the record that the add wrote empty.
            s.text shouldContain "append [{\n      path \"p\"\n    }]"
            s.step(op("reset", "$o[0].path"))
            s.node("$o[0].path")!!.state shouldBe NodeState.NOT_SET
            s.step(op("set", "$o[0]", literal = "{ path \"q\" }"))
            s.node("needs[0].path")!!.value shouldBe "\"q\""
        }

        test("a union entry of a map payload: every branch, by name and by literal") {
            val s = session()
            val o = s.openOp("presets[\"p\"]", "wideMap", "put")
            for ((i, b) in unions.getValue("wides").withIndex()) {
                val key = "\"k$i\""
                if (b.starting == null) s.refused(op("addEntry", o, key = key, branch = b.label)) shouldContain "needs a value"
                s.step(op("addEntry", o, key = key, branch = b.label, literal = b.literal)).select shouldBe "$o[$key]"
                s.node("$o[$key]")!!.branch shouldBe b.label
            }
        }
    }

    context("the ops of a container") {
        for ((rule, add) in hosts) for ((property, kind) in lists.keys.map { it to "list" } + maps.keys.map { it to "map" }) {
            test("$rule.$property: every op added, a second seed-setting op refused while one is present, ops moved and removed down to none") {
                val s = session()
                s.step(add)
                val container = "$rule.$property"
                val all = s.node(container)!!.ops
                all shouldContainExactly if (kind == "list") listOf("seed", "prepend", "append", "remove", "reset", "restrict") else listOf("seed", "put", "remove", "reset", "restrict")
                val seedSettingOps = listOf("seed", "reset", "restrict")
                for (name in all.filter { it !in seedSettingOps }) s.step(op("addOp", container, opName = name))
                s.node(container)!!.ops shouldContainExactly all
                s.step(op("addOp", container, opName = "reset"))
                s.node(container)!!.ops shouldContainExactly all.filter { it !in seedSettingOps }
                for (name in seedSettingOps) s.refused(op("addOp", container, opName = name)) shouldContain "cannot take '$name' now"
                // A second op of a kind that the container has (`docs/specs/visual-editor-edits.md` §8.3b).
                s.step(op("addOp", container, opName = all.first { it !in seedSettingOps }))
                val n = s.node(container)!!.children.size
                n shouldBe all.size - seedSettingOps.size + 2
                s.step(op("moveOp", "$container{${n - 1}}", index = 0)).select shouldBe "$container{0}"
                s.refused(op("moveOp", "$container{0}", index = 0)) shouldContain "already"
                s.refused(op("moveOp", "$container{0}", index = n))
                s.refused(op("addOp", container, opName = "nope"))
                // The container has several ops now (`docs/specs/visual-editor-edits.md` §8.3a).
                s.refused(op("addElement", container, literal = "1")) shouldContain "has several ops"
                s.refused(op("removeOp", container))
                s.refused(op("moveOp", container, index = 0))
                while (s.node(container)!!.children.isNotEmpty()) s.step(op("removeOp", "$container{0}"))
                s.node(container)!!.state shouldBe NodeState.NOT_SET
                s.node(container)!!.ops shouldContainExactly all
            }
        }
    }
})
