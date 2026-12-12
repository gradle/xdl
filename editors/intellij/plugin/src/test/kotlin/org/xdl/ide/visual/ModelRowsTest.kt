package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.HeadKind
import xdl.editor.model.RuleInfo
import xdl.editor.model.RuleTarget
import xdl.editor.model.Range
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.editor.model.TypeInfo

/** The rows that the tree shows for a model, and the titles, icons, labels and errors of a row ([ModelRows]). */
class ModelRowsTest {

    private fun node(id: String, state: NodeState = NodeState.SET_HERE, source: Source? = null, children: List<Node> = emptyList(), displayName: String? = null) =
        Node(id = id, kind = NodeKind.PROPERTY, name = id.substringAfterLast('.'), displayName = displayName, state = state,
            type = TypeInfo("Int", Control.Number(true)), source = source, children = children)

    private val root = Node(
        id = "", kind = NodeKind.ROOT, name = "app", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record),
        children = listOf(
            node("res", children = listOf(node("res.cpu"), node("res.memory"))),
            node("port", NodeState.INHERITED, Source(SourceKind.USER_DEFAULT, layer = "plugin")),
        ),
    )

    @Test
    fun `an error shows once, on its own row or its nearest visible parent`() {
        val bad = "type mismatch: expected Int, got String"
        val other = "missing required property 'b'"
        // The root holds the errors of `res`, although a model gives a root no diagnostics
        // (`docs/specs/visual-editor-model.md` §3). `res` holds the same errors, so the assertions hold for a root
        // with none.
        val tree = root.copy(diagnostics = listOf(bad, other), children = listOf(
            node("res", children = listOf(node("res.cpu").copy(diagnostics = listOf(bad)), node("res.memory"))).copy(diagnostics = listOf(bad, other)),
        ))
        val open = ModelRows.visible(tree, expanded = setOf("", "res")).mapTo(HashSet()) { it.node.id }
        assertEquals(mapOf("res.cpu" to listOf(bad), "res" to listOf(other)), ModelRows.errorRows(tree, open))
        // `res` collapsed.
        val closed = ModelRows.visible(tree, expanded = setOf("")).mapTo(HashSet()) { it.node.id }
        assertEquals(mapOf("res" to listOf(other, bad)), ModelRows.errorRows(tree, closed))
    }

    @Test
    fun `collapsed nodes hide their children and rows carry their depth`() {
        val rows = ModelRows.visible(root, expanded = setOf(""))
        assertEquals(listOf("" to 0, "res" to 1, "port" to 1), rows.map { it.node.id to it.depth })
        assertEquals(true, rows[1].expandable)
    }

    @Test
    fun `expanding a node shows its children in order`() {
        val rows = ModelRows.visible(root, expanded = setOf("", "res"))
        assertEquals(listOf("", "res", "res.cpu", "res.memory", "port"), rows.map { it.node.id })
    }

    @Test
    fun `values written in the file have no source label, inherited ones say where from`() {
        assertNull(ModelRows.sourceLabel(Source(SourceKind.CONFIG)))
        assertEquals("plugin default", ModelRows.sourceLabel(Source(SourceKind.USER_DEFAULT, layer = "plugin")))
        assertEquals("preset", ModelRows.sourceLabel(Source(SourceKind.PRESET, layer = "settings", preset = "fast")))
        assertEquals("settings preset 'fast'", ModelRows.sourceDetail(Source(SourceKind.PRESET, layer = "settings", preset = "fast")))
        assertEquals("schema default", ModelRows.sourceLabel(Source(SourceKind.SCHEMA_DEFAULT)))
    }

    @Test
    fun `the display name leads and falls back to the schema name`() {
        assertEquals("Port", ModelRows.title(node("port", displayName = "Port")))
        assertEquals("port", ModelRows.title(node("port")))
        val element = node("tags[1]").copy(kind = NodeKind.ELEMENT, name = "[1]")
        assertEquals("•", ModelRows.title(element))
        assertEquals("•", ModelRows.title(element.copy(id = "tags[removed:0]", name = "[removed]", state = NodeState.REMOVED)))
        val entry = node("env[\"APP_MODE\"]").copy(kind = NodeKind.ENTRY, name = "[\"APP_MODE\"]")
        assertEquals("APP_MODE", ModelRows.title(entry))
        // A symbol key without its `:`, as a string key without its quotes.
        assertEquals("fast", ModelRows.title(entry.copy(name = "[:fast]")))
        assertEquals("APP_MODE", ModelRows.title(entry.copy(name = "\"APP_MODE\"", state = NodeState.REMOVED)))
    }

    @Test
    fun `source icons say where a value comes from, state icons what condition it is in`() {
        assertEquals("schema", ModelRows.sourceIcon(node("p", NodeState.INHERITED, Source(SourceKind.SCHEMA_DEFAULT))))
        assertEquals("plugin", ModelRows.sourceIcon(node("p", NodeState.INHERITED, Source(SourceKind.USER_DEFAULT, layer = "plugin"))))
        assertEquals("settings", ModelRows.sourceIcon(node("p", NodeState.INHERITED, Source(SourceKind.USER_DEFAULT, layer = "settings"))))
        assertEquals("preset", ModelRows.sourceIcon(node("p", NodeState.INHERITED, Source(SourceKind.PRESET, layer = "project", preset = "lib"))))
        // An activation by the bundle of a preset, written over by this document in the second case, and one by a
        // default.
        val stacked = Node(id = "hot", kind = NodeKind.EXTENSION, name = "hot", state = NodeState.ACTIVE, type = TypeInfo("Hot", Control.Extension), activatedBy = Source(SourceKind.PRESET, layer = "settings", preset = "stack"))
        assertEquals("preset_locked", ModelRows.sourceIcon(stacked))
        assertEquals("preset_locked", ModelRows.sourceIcon(stacked.copy(written = Range(0, 1))))
        assertEquals("preset", ModelRows.sourceText(stacked))
        assertEquals("activated", ModelRows.sourceIcon(stacked.copy(activatedBy = Source(SourceKind.USER_DEFAULT, layer = "settings"))))
        assertEquals("composed", ModelRows.sourceIcon(node("p", source = Source(SourceKind.COMPOSED))))
        // A conflict, whose icon is a state icon (`ModelRows.stateIcon`).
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
        assertNull(ModelRows.sourceIcon(ext.copy(written = xdl.editor.model.Range(0, 4))))
    }

    @Test
    fun `jump to source goes to what this file writes, else to where the value comes from`() {
        val written = node("port").copy(written = xdl.editor.model.Range(10, 19))
        assertEquals(ModelRows.Target(null, 10), ModelRows.target(written))
        val inherited = node("port", NodeState.INHERITED, Source(SourceKind.USER_DEFAULT, layer = "plugin",
            at = xdl.editor.model.Location("file:///p/plugin.xdl", xdl.editor.model.Range(42, 50))))
        assertEquals(ModelRows.Target("file:///p/plugin.xdl", 42), ModelRows.target(inherited))
        assertNull(ModelRows.target(node("port", NodeState.NOT_SET)))
        assertEquals("res.cpu", ModelRows.find(root, "res.cpu")?.id)
    }

    @Test
    fun `extensions, lists and maps get a kind icon, records and scalars none`() {
        assertEquals("extension", ModelRows.kindIcon(node("fast").copy(kind = NodeKind.EXTENSION, type = TypeInfo("Fast", Control.Extension))))
        assertEquals("list", ModelRows.kindIcon(node("tags").copy(type = TypeInfo("[String]", Control.ListOf(Control.Text(false))))))
        assertEquals("map", ModelRows.kindIcon(node("env").copy(type = TypeInfo("[String: String]", Control.MapOf(Control.Text(false), Control.Text(false))))))
        assertNull(ModelRows.kindIcon(node("toolchain").copy(type = TypeInfo("Toolchain", Control.Record))))
        assertNull(ModelRows.kindIcon(node("port")))
    }

    @Test
    fun `a root switch's dropped names read as display names where the schema gives them`() {
        val r = root.copy(children = listOf(node("mainClass", displayName = "Main class"), node("run")))
        assertEquals(listOf("Main class", "run", "gone"), ModelRows.displayNames(r, listOf("mainClass", "run", "gone")))
    }

    @Test
    fun `a property dropped because the new root types it differently keeps the display name it has here`() {
        // `port` stands for a property that is an `Int` in this root and a `String` in the new root.
        val r = root.copy(children = listOf(node("port", displayName = "HTTP port"), node("fast", displayName = "Fast mode").copy(kind = NodeKind.EXTENSION)))
        assertEquals(listOf("HTTP port", "Fast mode"), ModelRows.displayNames(r, listOf("port", "fast")))
    }

    @Test
    fun `tree keys move, expand, collapse and step in and out like the platform tree`() {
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

    @Test
    fun `the caret selects the deepest row written around it`() {
        val r = root.copy(children = listOf(
            node("res", children = listOf(node("res.cpu").copy(written = xdl.editor.model.Range(12, 19)))).copy(written = xdl.editor.model.Range(6, 30)),
            node("port").copy(written = xdl.editor.model.Range(31, 40)),
            node("debug", NodeState.INHERITED),
        ))
        assertEquals("res.cpu", ModelRows.nodeAt(r, 15)?.id)
        assertEquals("res", ModelRows.nodeAt(r, 25)?.id)
        assertEquals("port", ModelRows.nodeAt(r, 40)?.id)
        assertEquals("", ModelRows.nodeAt(r, 2)?.id)
    }

    @Test
    fun `an edit flashes the rows whose value, state or source changed, and new rows`() {
        // TODO: Give `debug` another state in `after`, and expect `debug` among the changed ids. Today no test of this
        // file asserts the flash of a changed state.
        val before = root.copy(children = listOf(node("port").copy(value = "1"), node("debug", NodeState.NOT_SET)))
        val after = root.copy(children = listOf(node("port").copy(value = "2"), node("debug", NodeState.NOT_SET), node("name").copy(value = "\"x\"")))
        assertEquals(setOf("port", "name"), ModelRows.changedIds(before, after))
        assertEquals(emptySet<String>(), ModelRows.changedIds(before, before))
        assertEquals(emptySet<String>(), ModelRows.changedIds(null, after))
    }

    @Test
    fun `the tooltip declares an optional property's type with its question mark`() {
        val int = TypeInfo("Int", Control.Number(integral = true))
        assertEquals("port: Int?", ModelRows.declaration(node("port").copy(type = int.copy(optional = true))))
        assertEquals("port: Int", ModelRows.declaration(node("port").copy(type = int)))
        assertEquals("deps: [Dep]?", ModelRows.declaration(node("deps").copy(type = TypeInfo("[Dep]", Control.Record, optional = true))))
    }

    @Test
    fun `a default or preset moved in the file does not flash what it sets`() {
        fun set(kind: SourceKind, document: String, start: Int) = root.copy(children = listOf(
            node("port", NodeState.INHERITED, Source(kind, layer = "project", at = xdl.editor.model.Location(document, Range(start, start + 9)))).copy(value = "8080"),
        ))
        // An edit above the rule moves it. The value and the rule stay the same.
        assertEquals(emptySet<String>(), ModelRows.changedIds(set(SourceKind.USER_DEFAULT, "build.gradle.xdl", 40), set(SourceKind.USER_DEFAULT, "build.gradle.xdl", 52)))
        assertEquals(emptySet<String>(), ModelRows.changedIds(set(SourceKind.PRESET, "build.gradle.xdl", 40), set(SourceKind.PRESET, "build.gradle.xdl", 52)))
        // A value now set from another file, and one now set by another kind of source.
        assertEquals(setOf("port"), ModelRows.changedIds(set(SourceKind.USER_DEFAULT, "build.gradle.xdl", 40), set(SourceKind.USER_DEFAULT, "settings.gradle.xdl", 40)))
        assertEquals(setOf("port"), ModelRows.changedIds(set(SourceKind.USER_DEFAULT, "build.gradle.xdl", 40), set(SourceKind.PRESET, "build.gradle.xdl", 40)))
    }

    @Test
    fun `elements shifted by an added or removed one do not flash, nor does what is in them`() {
        // See `docs/specs/visual-editor-model.md` §3 for the ids of list elements.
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
        // A value edited inside an element.
        val edited = list(element(0, "a", "1"), element(1, "b", "7"), element(2, "c", "3"))
        assertEquals(setOf("deps[1].v"), ModelRows.changedIds(before, edited))
    }

    @Test
    fun `a row with one error shows it, with several their count`() {
        assertNull(ModelRows.errorText(emptyList()))
        assertEquals("bad", ModelRows.errorText(listOf("bad")))
        assertEquals("3 errors", ModelRows.errorText(listOf("a", "b", "b")))
    }

    @Test
    fun `the error icon sits on the rows whose red text shows an error, its tooltip the messages`() {
        val bad = "type mismatch: expected Int, got String"
        val other = "missing required property 'b'"
        // Each of the two errors is in one child, and the container has none of its own. The root holds both,
        // although a model gives a root no diagnostics (`docs/specs/visual-editor-model.md` §3).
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
        // `res` expanded.
        assertEquals(mapOf("res.cpu" to bad, "res.memory" to other), icons(setOf("", "res")))
        // `res` collapsed.
        assertEquals(mapOf("res" to "2 errors\n$bad\n$other"), icons(setOf("")))
        // A refusal at the row, with an error and with none.
        assertEquals("cannot remove: the element is not in this file", ModelRows.errorIconText(listOf(bad), "cannot remove: the element is not in this file"))
        assertEquals("cannot remove: the element is not in this file", ModelRows.errorIconText(emptyList(), "cannot remove: the element is not in this file"))
        assertNull(ModelRows.errorIconText(emptyList()))
    }

    @Test
    fun `filters keep the matching rows with their ancestors, paths open`() {
        val r = root.copy(children = listOf(
            node("res", children = listOf(node("res.cpu", displayName = "CPUs"), node("res.memory", NodeState.INHERITED, Source(SourceKind.SCHEMA_DEFAULT)))),
            node("port", NodeState.MISSING),
        ))
        fun ids(filter: ModelRows.Filter) = ModelRows.filtered(r, emptySet(), filter).map { it.node.id }
        assertEquals(listOf(""), ids(ModelRows.Filter.ALL))
        assertEquals(listOf("", "res", "res.memory"), ids(ModelRows.Filter.INHERITED))
        assertEquals(listOf("", "port"), ids(ModelRows.Filter.PROBLEMS))
        assertEquals(listOf("", "port"), ids(ModelRows.Filter.NOT_SET))
        assertEquals(listOf("", "res", "res.cpu"), ids(ModelRows.Filter.SET_HERE))
    }

    @Test
    fun `defaults and presets slots come after a block's other children`() {
        val defaults = node("defaults").copy(type = TypeInfo("[default]", Control.ListOf(Control.Record)))
        val presets = node("presets").copy(type = TypeInfo("[String: default]", Control.MapOf(Control.Text(false), Control.Record)))
        val r = root.copy(children = listOf(defaults, node("port"), presets, node("name")))
        assertEquals(listOf("", "port", "name", "defaults", "presets"), ModelRows.visible(r, setOf("")).map { it.node.id })
    }

    @Test
    fun `renaming a map entry keeps its row`() {
        fun tree(key: String) = root.copy(children = listOf(node("env").copy(
            type = TypeInfo("[String: String]", Control.MapOf(Control.Text(false), Control.Text(false))),
            children = listOf(node("env[\"$key\"]").copy(kind = NodeKind.ENTRY, name = "[\"$key\"]")),
        )))
        fun keys(key: String) = ModelRows.visible(tree(key), setOf("", "env")).map { it.key }
        assertEquals(keys(""), keys("APP_MODE"))
    }

    @Test
    fun `properties this file writes take the modified style, inherited and broken ones do not`() {
        val w = xdl.editor.model.Range(0, 5)
        assertEquals(true, ModelRows.writtenHere(node("port").copy(written = w)))
        assertEquals(false, ModelRows.writtenHere(node("port", NodeState.INHERITED, Source(SourceKind.USER_DEFAULT, layer = "plugin"))))
        assertEquals(false, ModelRows.writtenHere(node("port", NodeState.INVALID).copy(written = w)))
        assertEquals(true, ModelRows.writtenHere(node("fast", NodeState.ACTIVE).copy(kind = NodeKind.EXTENSION, written = w)))
        assertEquals(false, ModelRows.writtenHere(root.copy(written = w)))
    }

    @Test
    fun `everything inside an inactive extension is read-only`() {
        val ext = node("fast", NodeState.AVAILABLE).copy(kind = NodeKind.EXTENSION, children = listOf(node("fast.delay", NodeState.NOT_SET)))
        val active = node("slow", NodeState.ACTIVE).copy(kind = NodeKind.EXTENSION, children = listOf(node("slow.delay")))
        val r = root.copy(children = listOf(ext, active))
        assertEquals(setOf("fast.delay"), ModelRows.insideInactiveExtension(r))
    }

    @Test
    fun `a property an unwritten record or inactive extension will require reads as required, not as a problem`() {
        // `rootProject` stands for the record of `rootProject { name }` before this document writes it.
        val unset = node("rootProject", NodeState.NOT_SET, children = listOf(node("rootProject.name", NodeState.MISSING)))
        val ext = node("fast", NodeState.AVAILABLE).copy(kind = NodeKind.EXTENSION, children = listOf(node("fast.level", NodeState.MISSING)))
        // A required record that this document does not write, and a missing property of a written record.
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

        assertEquals(listOf("", "req", "res", "res.cpu"), ModelRows.filtered(r, emptySet(), ModelRows.Filter.PROBLEMS).map { it.node.id })
        assertTrue("rootProject.name" in ModelRows.filtered(r, emptySet(), ModelRows.Filter.NOT_SET).map { it.node.id })
    }

    @Test
    fun `everything inside an unset record is read-only, the record's own row not`() {
        // An unset record and a missing one, and an unset leaf. `res.next` stands for a nested record shown closed,
        // with nothing under it (`docs/specs/visual-editor-model.md` §13).
        val unset = node("res", NodeState.NOT_SET, children = listOf(node("res.cpu", NodeState.NOT_SET), node("res.next", NodeState.NOT_SET)))
        val missing = node("req", NodeState.MISSING, children = listOf(node("req.cpu", NodeState.NOT_SET)))
        val leaf = node("port", NodeState.NOT_SET)
        val r = root.copy(children = listOf(unset, missing, leaf))
        assertEquals(setOf("res.cpu", "res.next", "req.cpu"), ModelRows.insideUnsetRecord(r))
        assertTrue(ModelRows.isUnsetRecord(unset))
        assertFalse(ModelRows.isUnsetRecord(leaf))
    }

    @Test
    fun `a defaults rule is named by what its head targets, the code name only in the tooltip`() {
        val target = RuleTarget(HeadKind.ROOT, "jvm.JavaApplication")
        val rule = node("defaults[0]").copy(kind = NodeKind.RULE, name = "[0]",
            rule = RuleInfo("javaApp", Range(0, 7), headDisplayName = "Java application", target = target))
        assertEquals("Java application", ModelRows.title(rule))
        assertNull(ModelRows.ruleTarget(rule))
        assertEquals("Head: javaApp → jvm.JavaApplication", ModelRows.ruleHeadDetail(rule))

        val preset = rule.copy(rule = rule.rule!!.copy(preset = "fast"))
        assertEquals("fast", ModelRows.title(preset))
        assertEquals("for Java application", ModelRows.ruleTarget(preset))
        assertNull(ModelRows.presetTitle(preset))
        // A preset with a heading.
        val documented = preset.copy(displayName = "Fast build")
        assertEquals("fast", ModelRows.title(documented))
        assertTrue(ModelRows.titleIsCode(documented))
        assertEquals("Fast build", ModelRows.presetTitle(documented))
        assertEquals("javaApp", ModelRows.codeName(documented))
        // A defaults rule with a heading.
        assertEquals("My rule", ModelRows.title(rule.copy(displayName = "My rule")))
        assertNull(ModelRows.presetTitle(rule.copy(displayName = "My rule")))

        // A rule whose head has no display name.
        val bare = rule.copy(rule = rule.rule!!.copy(headDisplayName = null))
        assertEquals("javaApp", ModelRows.title(bare))
        assertEquals("for jvm.JavaApplication", ModelRows.ruleTarget(bare))
    }

    @Test
    fun `a row's code name follows its title only where the title is a display name`() {
        assertEquals("port", ModelRows.codeName(node("port", displayName = "Port")))
        assertNull(ModelRows.codeName(node("port")))
        // A display name equal to the code name.
        assertNull(ModelRows.codeName(node("port", displayName = "port")))
        // A root, by its block name.
        assertEquals("app", ModelRows.codeName(root.copy(displayName = "Application")))
        assertNull(ModelRows.codeName(root))
        // An element and an entry.
        val element = node("tags[0]", displayName = "Tag").copy(kind = NodeKind.ELEMENT, name = "[0]")
        assertNull(ModelRows.codeName(element))
        val entry = node("env[\"MODE\"]", displayName = "Mode").copy(kind = NodeKind.ENTRY, name = "[\"MODE\"]")
        assertNull(ModelRows.codeName(entry))
    }

    @Test
    fun `a rule's code name is its head as written, a preset's the head it targets`() {
        val target = RuleTarget(HeadKind.ROOT, "jvm.JavaApplication")
        val rule = node("defaults[0]").copy(kind = NodeKind.RULE, name = "[0]",
            rule = RuleInfo("javaApp", Range(0, 7), headDisplayName = "Java application", target = target))
        assertEquals("javaApp", ModelRows.codeName(rule))
        assertEquals("javaApp", ModelRows.codeName(rule.copy(displayName = "My rule")))
        assertEquals("javaApp", ModelRows.codeName(rule.copy(rule = rule.rule!!.copy(preset = "fast"))))
        // A rule titled by its head as written.
        assertNull(ModelRows.codeName(rule.copy(rule = rule.rule!!.copy(headDisplayName = null))))
    }

    @Test
    fun `a picker choice shows its code name only beside a display name that differs`() {
        assertEquals("javaApp", ModelRows.choiceCodeName("Java application", "javaApp"))
        assertNull(ModelRows.choiceCodeName(null, "javaApp"))
        assertNull(ModelRows.choiceCodeName("javaApp", "javaApp"))
    }

    @Test
    fun `a warning's tooltip drops the code and adds the fix`() {
        val warned = node("port").copy(warnings = listOf("redundant default for property 'port' on root 'App': root app = 1 repeats an identical contribution at the same specificity (W-DEFAULT-REDUNDANT)"))
        assertEquals(
            "redundant default for property 'port' on root 'App': root app = 1 repeats an identical contribution at the same specificity.\n" +
                "Remove this value: the same rule already sets it.",
            ModelRows.warningText(warned),
        )
        assertEquals("a b\n\nc", ModelRows.warningText(node("x").copy(warnings = listOf("a b", "c"))))
        assertNull(ModelRows.warningText(node("x")))
    }

    @Test
    fun `a row with a warning is a problem`() {
        val warned = root.copy(children = listOf(node("res"), node("port").copy(warnings = listOf("w"))))
        assertEquals(listOf("", "port"), ModelRows.filtered(warned, emptySet(), ModelRows.Filter.PROBLEMS).map { it.node.id })
    }

    @Test
    fun `a title with no display name is code`() {
        assertEquals(true, ModelRows.titleIsCode(node("port")))
        assertEquals(false, ModelRows.titleIsCode(node("port", displayName = "Port")))
        assertEquals(false, ModelRows.titleIsCode(node("tags[0]").copy(kind = NodeKind.ELEMENT)))
    }

    @Test
    fun `a record element is named by its record, a container row by what it holds`() {
        val element = node("deps[0]").copy(kind = NodeKind.ELEMENT, name = "[0]", type = TypeInfo("Dep", Control.Record))
        assertEquals("Dep", ModelRows.title(element))
        assertEquals(true, ModelRows.titleIsCode(element))
        assertEquals("Dependency", ModelRows.title(element.copy(displayName = "Dependency")))
        assertEquals("Dep", ModelRows.codeName(element.copy(displayName = "Dependency")))
        // A scalar element.
        assertEquals("•", ModelRows.title(element.copy(type = TypeInfo("String", Control.Text(symbol = false)))))

        val list = node("deps").copy(type = TypeInfo("[Dep]", Control.ListOf(Control.Record)))
        assertEquals("empty", ModelRows.containerSummary(list))
        assertEquals("1 item", ModelRows.containerSummary(list.copy(children = listOf(element))))
        assertEquals("2 items", ModelRows.containerSummary(list.copy(children = listOf(element, element.copy(id = "deps[1]")))))
        val map = node("env").copy(type = TypeInfo("[String: String]", Control.MapOf(Control.Text(symbol = false), Control.Text(symbol = false))))
        assertEquals("1 entry", ModelRows.containerSummary(map.copy(children = listOf(node("env[\"A\"]").copy(kind = NodeKind.ENTRY)))))
        assertNull(ModelRows.containerSummary(list.copy(state = NodeState.NOT_SET)))
    }
}
