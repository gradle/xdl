package xdl.editor.presentation

import io.kotest.core.spec.style.FunSpec
import xdl.editor.model.Control
import xdl.editor.model.HeadKind
import xdl.editor.model.Location
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Range
import xdl.editor.model.RuleInfo
import xdl.editor.model.RuleTarget
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.editor.model.TypeInfo

/** The rules of [ModelRows]. */
class ModelRowsSpec : FunSpec({

    fun node(id: String, state: NodeState = NodeState.SET_HERE, source: Source? = null, children: List<Node> = emptyList(), displayName: String? = null) =
        Node(id = id, kind = NodeKind.PROPERTY, name = id.substringAfterLast('.'), displayName = displayName, state = state,
            type = TypeInfo("Int", Control.Number(true)), source = source, children = children)

    val root = Node(
        id = "", kind = NodeKind.ROOT, name = "app", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record),
        children = listOf(
            node("res", children = listOf(node("res.cpu"), node("res.memory"))),
            node("port", NodeState.INHERITED, Source(SourceKind.USER_DEFAULT, layer = "plugin")),
        ),
    )

    test("everything inside an unset record is read-only, the record's own row not") {
        // An unset record and a missing one (`ModelRows.isUnsetRecord`), and an unset leaf. `res.next` stands for a
        // nested record shown closed, with nothing under it.
        val unset = node("res", NodeState.NOT_SET, children = listOf(node("res.cpu", NodeState.NOT_SET), node("res.next", NodeState.NOT_SET)))
        val missing = node("req", NodeState.MISSING, children = listOf(node("req.cpu", NodeState.NOT_SET)))
        val leaf = node("port", NodeState.NOT_SET)
        val r = root.copy(children = listOf(unset, missing, leaf))
        assertEquals(setOf("res.cpu", "res.next", "req.cpu"), ModelRows.insideUnsetRecord(r))
        assertEquals(true, ModelRows.isUnsetRecord(unset))
        assertEquals(false, ModelRows.isUnsetRecord(leaf))
        assertEquals(ModelRows.UNSET_RECORD_NOTE, ModelRows.readOnlyNotes(r)["res.cpu"])
        assertEquals(null, ModelRows.readOnlyNotes(r)["res"])
    }

    test("collapsed nodes hide their children and rows carry their depth") {
        val rows = ModelRows.visible(root, expanded = setOf(""))
        assertEquals(listOf("" to 0, "res" to 1, "port" to 1), rows.map { it.node.id to it.depth })
        assertEquals(true, rows[1].expandable)
    }

    test("expanding a node shows its children in order") {
        val rows = ModelRows.visible(root, expanded = setOf("", "res"))
        assertEquals(listOf("", "res", "res.cpu", "res.memory", "port"), rows.map { it.node.id })
    }

    test("values written in the file have no source label, inherited ones say where from") {
        assertNull(ModelRows.sourceLabel(Source(SourceKind.CONFIG)))
        assertEquals("plugin default", ModelRows.sourceLabel(Source(SourceKind.USER_DEFAULT, layer = "plugin")))
        assertEquals("preset", ModelRows.sourceLabel(Source(SourceKind.PRESET, layer = "settings", preset = "fast")))
        assertEquals("settings preset 'fast'", ModelRows.sourceDetail(Source(SourceKind.PRESET, layer = "settings", preset = "fast")))
        assertEquals("schema default", ModelRows.sourceLabel(Source(SourceKind.SCHEMA_DEFAULT)))
    }

    test("the display name leads and falls back to the schema name") {
        assertEquals("Port", ModelRows.title(node("port", displayName = "Port")))
        assertEquals("port", ModelRows.title(node("port")))
        val element = node("tags[1]").copy(kind = NodeKind.ELEMENT, name = "[1]")
        assertEquals("•", ModelRows.title(element))
        assertEquals("•", ModelRows.title(element.copy(id = "tags[removed:0]", name = "[removed]", state = NodeState.REMOVED)))
        val entry = node("env[\"APP_MODE\"]").copy(kind = NodeKind.ENTRY, name = "[\"APP_MODE\"]")
        assertEquals("APP_MODE", ModelRows.title(entry))
        assertEquals("fast", ModelRows.title(entry.copy(name = "[:fast]")))
        assertEquals("APP_MODE", ModelRows.title(entry.copy(name = "\"APP_MODE\"", state = NodeState.REMOVED)))
    }

    test("source icons say where a value comes from, state icons what condition it is in") {
        assertEquals("schema", ModelRows.sourceIcon(node("p", NodeState.INHERITED, Source(SourceKind.SCHEMA_DEFAULT))))
        assertEquals("plugin", ModelRows.sourceIcon(node("p", NodeState.INHERITED, Source(SourceKind.USER_DEFAULT, layer = "plugin"))))
        assertEquals("settings", ModelRows.sourceIcon(node("p", NodeState.INHERITED, Source(SourceKind.USER_DEFAULT, layer = "settings"))))
        assertEquals("preset", ModelRows.sourceIcon(node("p", NodeState.INHERITED, Source(SourceKind.PRESET, layer = "project", preset = "lib"))))
        assertEquals("composed", ModelRows.sourceIcon(node("p", source = Source(SourceKind.COMPOSED))))
        // See `ModelRows.stateIcon` for the state icons, which are not source icons.
        assertEquals("plugin", ModelRows.sourceIcon(node("p", NodeState.CONFLICT, Source(SourceKind.USER_DEFAULT, layer = "plugin"))))
        assertNull(ModelRows.sourceIcon(node("p", NodeState.NOT_SET)))
        assertEquals("conflict", ModelRows.stateIcon(node("p", NodeState.CONFLICT)))
        assertEquals("missing", ModelRows.stateIcon(node("p", NodeState.MISSING)))
        assertEquals("absent", ModelRows.stateIcon(node("p", NodeState.NOT_SET)))
        assertEquals("removed", ModelRows.stateIcon(node("p", NodeState.REMOVED)))
        assertNull(ModelRows.stateIcon(node("p", NodeState.INHERITED)))
        assertNull(ModelRows.sourceIcon(node("p", source = Source(SourceKind.CONFIG))))
        val ext = node("fast", NodeState.ACTIVE).copy(kind = NodeKind.EXTENSION)
        assertEquals("activated", ModelRows.sourceIcon(ext))
        assertNull(ModelRows.sourceIcon(ext.copy(written = Range(0, 4))))
    }

    test("jump to source goes to what this file writes, else to where the value comes from") {
        val written = node("port").copy(written = Range(10, 19))
        assertEquals(ModelRows.Target(null, 10), ModelRows.target(written))
        val inherited = node("port", NodeState.INHERITED, Source(SourceKind.USER_DEFAULT, layer = "plugin",
            at = Location("file:///p/plugin.xdl", Range(42, 50))))
        assertEquals(ModelRows.Target("file:///p/plugin.xdl", 42), ModelRows.target(inherited))
        assertNull(ModelRows.target(node("port", NodeState.NOT_SET)))
        assertEquals("res.cpu", ModelRows.find(root, "res.cpu")?.id)
    }

    test("extensions, lists and maps get a kind icon, records and scalars none") {
        assertEquals("extension", ModelRows.kindIcon(node("fast").copy(kind = NodeKind.EXTENSION, type = TypeInfo("Fast", Control.Extension))))
        assertEquals("list", ModelRows.kindIcon(node("tags").copy(type = TypeInfo("[String]", Control.ListOf(Control.Text(false))))))
        assertEquals("map", ModelRows.kindIcon(node("env").copy(type = TypeInfo("[String: String]", Control.MapOf(Control.Text(false), Control.Text(false))))))
        assertNull(ModelRows.kindIcon(node("toolchain").copy(type = TypeInfo("Toolchain", Control.Record))))
        assertNull(ModelRows.kindIcon(node("port")))
    }

    test("a root switch's dropped names read as display names where the schema gives them") {
        val r = root.copy(children = listOf(node("mainClass", displayName = "Main class"), node("run")))
        assertEquals(listOf("Main class", "run", "gone"), ModelRows.displayNames(r, listOf("mainClass", "run", "gone")))
    }

    test("a property dropped because the new root types it differently keeps the display name it has here") {
        // The switch drops `port`, an `Int` in this root and a `String` in the new one.
        val r = root.copy(children = listOf(node("port", displayName = "HTTP port"), node("fast", displayName = "Fast mode").copy(kind = NodeKind.EXTENSION)))
        assertEquals(listOf("HTTP port", "Fast mode"), ModelRows.displayNames(r, listOf("port", "fast")))
    }

    test("tree keys move, expand, collapse and step in and out like the platform tree") {
        val all = setOf("", "res")
        fun nav(selected: String?, key: ModelRows.Key, expanded: Set<String> = all) =
            ModelRows.navigate(ModelRows.visible(root, expanded), expanded, selected, key)
        assertEquals("", nav(null, ModelRows.Key.DOWN).selected)
        assertEquals("res", nav("", ModelRows.Key.DOWN).selected)
        assertEquals("res.cpu", nav("res", ModelRows.Key.DOWN).selected)
        assertEquals("port", nav("port", ModelRows.Key.DOWN).selected)
        assertEquals("res", nav("res.cpu", ModelRows.Key.UP).selected)
        assertEquals(ModelRows.Nav("res", setOf("")), nav("res", ModelRows.Key.LEFT))
        assertEquals(ModelRows.Nav("res", all), nav("res", ModelRows.Key.RIGHT, setOf("")))
        assertEquals("res.cpu", nav("res", ModelRows.Key.RIGHT).selected)
        assertEquals("res", nav("res.memory", ModelRows.Key.LEFT).selected)
        assertEquals("port", nav("", ModelRows.Key.END).selected)
        assertEquals("", nav("port", ModelRows.Key.HOME).selected)
    }

    test("the caret selects the deepest row written around it") {
        val r = root.copy(children = listOf(
            node("res", children = listOf(node("res.cpu").copy(written = Range(12, 19)))).copy(written = Range(6, 30)),
            node("port").copy(written = Range(31, 40)),
            node("debug", NodeState.INHERITED),
        ))
        assertEquals("res.cpu", ModelRows.nodeAt(r, 15)?.id)
        assertEquals("res", ModelRows.nodeAt(r, 25)?.id)
        assertEquals("port", ModelRows.nodeAt(r, 40)?.id)
        assertEquals("", ModelRows.nodeAt(r, 2)?.id)
    }

    test("an edit flashes the rows whose value, state or source changed, and new rows") {
        val before = root.copy(children = listOf(node("port").copy(value = "1"), node("debug", NodeState.NOT_SET)))
        val after = root.copy(children = listOf(node("port").copy(value = "2"), node("debug", NodeState.NOT_SET), node("name").copy(value = "\"x\"")))
        assertEquals(setOf("port", "name"), ModelRows.changedIds(before, after))
        assertEquals(emptySet<String>(), ModelRows.changedIds(before, before))
        assertEquals(emptySet<String>(), ModelRows.changedIds(null, after))
    }

    test("filters and search keep the matching rows with their ancestors, paths open") {
        val r = root.copy(children = listOf(
            node("res", children = listOf(node("res.cpu", displayName = "CPUs"), node("res.memory", NodeState.INHERITED, Source(SourceKind.SCHEMA_DEFAULT)))),
            node("port", NodeState.MISSING),
        ))
        fun ids(filter: ModelRows.Filter, query: String = "") = ModelRows.filtered(r, emptySet(), filter, query).map { it.node.id }
        assertEquals(listOf(""), ModelRows.filtered(r, emptySet(), ModelRows.Filter.ALL, "").map { it.node.id })
        assertEquals(listOf("", "res", "res.memory"), ids(ModelRows.Filter.INHERITED))
        assertEquals(listOf("", "port"), ids(ModelRows.Filter.PROBLEMS))
        assertEquals(listOf("", "port"), ids(ModelRows.Filter.NOT_SET))
        assertEquals(listOf("", "res", "res.cpu"), ids(ModelRows.Filter.ALL, "cpu"))
        assertEquals(listOf("", "res", "res.cpu"), ids(ModelRows.Filter.SET_HERE, "CPUs"))
        assertEquals(listOf(""), ids(ModelRows.Filter.PROBLEMS, "cpu"))
    }

    test("elements shifted by an added or removed one do not flash, nor does what is in them") {
        fun element(i: Int, value: String, child: String? = null) = Node(
            id = "deps[$i]", kind = NodeKind.ELEMENT, name = "[$i]", state = NodeState.SET_HERE,
            type = TypeInfo("Dep", Control.Record), value = value,
            children = listOfNotNull(child?.let { node("deps[$i].v").copy(value = it) }),
        )
        fun list(vararg elements: Node) = root.copy(children = listOf(node("deps", children = elements.toList())))
        val before = list(element(0, "a", "1"), element(1, "b", "2"), element(2, "c", "3"))
        val added = list(element(0, "a", "1"), element(1, "x", "9"), element(2, "b", "2"), element(3, "c", "3"))
        assertEquals(setOf("deps[1]", "deps[1].v"), ModelRows.changedIds(before, added))
        val removed = list(element(0, "a", "1"), element(1, "c", "3"))
        assertEquals(emptySet<String>(), ModelRows.changedIds(before, removed))
        val edited = list(element(0, "a", "1"), element(1, "b", "7"), element(2, "c", "3"))
        assertEquals(setOf("deps[1].v"), ModelRows.changedIds(before, edited))
    }

    test("a row with one error shows it, with several their count") {
        assertNull(ModelRows.errorText(emptyList()))
        assertEquals("bad", ModelRows.errorText(listOf("bad")))
        assertEquals("3 errors", ModelRows.errorText(listOf("a", "b", "b")))
    }

    test("the error icon sits on the rows whose red text shows an error, its tooltip the messages") {
        val bad = "type mismatch: expected Int, got String"
        val other = "missing required property 'b'"
        val tree = root.copy(diagnostics = listOf(bad, other), children = listOf(
            node("res", children = listOf(
                node("res.cpu").copy(diagnostics = listOf(bad)),
                node("res.memory").copy(diagnostics = listOf(other)),
            )).copy(diagnostics = listOf(bad, other)),
        ))
        fun icons(expanded: Set<String>): Map<String, String> {
            val rows = ModelRows.visible(tree, expanded)
            val errors = ModelRows.errorRows(tree, rows.mapTo(HashSet()) { it.node.id })
            return rows.mapNotNull { row -> ModelRows.errorIconText(errors[row.node.id].orEmpty())?.let { row.node.id to it } }.toMap()
        }
        assertEquals(mapOf("res.cpu" to bad, "res.memory" to other), icons(setOf("", "res")))
        assertEquals(mapOf("res" to "2 errors\n$bad\n$other"), icons(setOf("")))
        assertEquals("cannot remove", ModelRows.errorIconText(listOf(bad), "cannot remove"))
        assertNull(ModelRows.errorIconText(emptyList()))
    }

    test("a warning's tooltip drops the code and adds the fix, and a warned row is a problem") {
        val warned = node("port").copy(warnings = listOf("redundant default for property 'port' on root 'App': root app = 1 repeats an identical contribution at the same specificity (W-DEFAULT-REDUNDANT)"))
        assertEquals(
            "redundant default for property 'port' on root 'App': root app = 1 repeats an identical contribution at the same specificity.\n" +
                "Remove this value: the same rule already sets it.",
            ModelRows.warningText(warned),
        )
        assertEquals("a b\n\nc", ModelRows.warningText(node("x").copy(warnings = listOf("a b", "c"))))
        assertNull(ModelRows.warningText(node("x")))
        val tree = root.copy(children = listOf(node("res"), warned))
        assertEquals(listOf("", "port"), ModelRows.filtered(tree, emptySet(), ModelRows.Filter.PROBLEMS).map { it.node.id })
    }

    test("a record element is named by its record, a container row by what it holds") {
        val element = node("deps[0]").copy(kind = NodeKind.ELEMENT, name = "[0]", type = TypeInfo("Dep", Control.Record))
        assertEquals("Dep", ModelRows.title(element))
        assertEquals(true, ModelRows.titleIsCode(element))
        assertEquals("Dependency", ModelRows.title(element.copy(displayName = "Dependency")))
        assertEquals("Dep", ModelRows.codeName(element.copy(displayName = "Dependency")))
        assertEquals("•", ModelRows.title(element.copy(type = TypeInfo("String", Control.Text(symbol = false)))))
        assertEquals(true, ModelRows.listMarker(element))
        val list = node("deps").copy(type = TypeInfo("[Dep]", Control.ListOf(Control.Record)))
        assertEquals("empty", ModelRows.containerSummary(list))
        assertEquals("1 item", ModelRows.containerSummary(list.copy(children = listOf(element))))
        assertEquals("2 items", ModelRows.containerSummary(list.copy(children = listOf(element, element.copy(id = "deps[1]")))))
        val map = node("env").copy(type = TypeInfo("[String: String]", Control.MapOf(Control.Text(symbol = false), Control.Text(symbol = false))))
        assertEquals("1 entry", ModelRows.containerSummary(map.copy(children = listOf(node("env[\"A\"]").copy(kind = NodeKind.ENTRY)))))
        assertNull(ModelRows.containerSummary(list.copy(state = NodeState.NOT_SET)))
        val cell = ModelRows.nameCell(ModelRows.Row(element, 2, expandable = false))
        assertEquals(ModelRows.NameCell("Dep", 2, kindIcon = false, bullet = true), cell)
    }

    test("a defaults rule is titled by what its head targets, a preset by its name, the head in the tooltip") {
        val rule = Node(id = "defaults[0]", kind = NodeKind.RULE, name = "[0]", state = NodeState.SET_HERE, type = TypeInfo("default", Control.Record),
            rule = RuleInfo("javaLib", Range(0, 7), headDisplayName = "Java library",
                target = RuleTarget(HeadKind.ROOT, "a.JavaLibrary")))
        assertEquals("Java library", ModelRows.title(rule))
        assertEquals("javaLib", ModelRows.codeName(rule))
        assertNull(ModelRows.ruleTarget(rule))
        assertEquals("Head: javaLib → a.JavaLibrary", ModelRows.ruleHeadDetail(rule))
        val preset = rule.copy(id = "presets[\"fast\"]", name = "[\"fast\"]", rule = rule.rule!!.copy(preset = "fast"))
        assertEquals("fast", ModelRows.title(preset))
        assertEquals("for Java library", ModelRows.ruleTarget(preset))
        assertEquals("preset", ModelRows.kindIcon(preset))
        val broken = rule.copy(rule = rule.rule!!.copy(target = null, problem = "unknown target 'javaLib'"))
        assertEquals("unknown target 'javaLib'", ModelRows.ruleProblem(broken))
    }

    test("a property an unwritten record or inactive extension will require reads as required, not as a problem") {
        // A record that is not written, with a required property, as `rootProject { name }`.
        val unset = node("rootProject", NodeState.NOT_SET, children = listOf(node("rootProject.name", NodeState.MISSING)))
        val ext = node("fast", NodeState.AVAILABLE).copy(kind = NodeKind.EXTENSION, children = listOf(node("fast.level", NodeState.MISSING)))
        // A required record not written in the document, and a written record with a missing property.
        val required = node("req", NodeState.MISSING, children = listOf(node("req.cpu", NodeState.MISSING)))
        val written = node("res", children = listOf(node("res.cpu", NodeState.MISSING)))
        val r = root.copy(children = listOf(unset, ext, required, written))
        val schemaOnly = ModelRows.schemaOnly(r)
        assertEquals(setOf("rootProject.name", "fast.level", "req.cpu"), schemaOnly)

        val name = node("rootProject.name", NodeState.MISSING)
        assertTrue(ModelRows.required(name, schemaOnly = true))
        assertFalse(ModelRows.required(name, schemaOnly = false))
        assertEquals("absent", ModelRows.stateIcon(name, schemaOnly = true))
        assertEquals("missing", ModelRows.stateIcon(name))
        assertEquals("required", ModelRows.valueText(name, schemaOnly = true))
        assertEquals(ModelRows.Tone.MUTED, ModelRows.valueTone(name, schemaOnly = true))
        assertEquals(ModelRows.Tone.ERROR, ModelRows.valueTone(name))

        assertEquals(listOf("", "req", "res", "res.cpu"), ModelRows.filtered(r, emptySet(), ModelRows.Filter.PROBLEMS).map { it.node.id })
        assertTrue("rootProject.name" in ModelRows.filtered(r, emptySet(), ModelRows.Filter.NOT_SET).map { it.node.id })
    }
})
