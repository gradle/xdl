package xdl.editor.presentation

import io.kotest.core.spec.style.FunSpec
import xdl.editor.model.BranchShape
import xdl.editor.model.ContainerShape
import xdl.editor.model.Control
import xdl.editor.model.Location
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.PresetChoice
import xdl.editor.model.PresetHeadKind
import xdl.editor.model.Range
import xdl.editor.model.RuleInfo
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.editor.model.TypeInfo

/**
 * What the keys on a focused row do, [NodeEdits.deleteAction] and [NodeEdits.enterAction]
 * (`docs/specs/visual-editor-ux.md` §3a). Its other cases check further rules of [NodeEdits] and [ModelRows], such as
 * those of a read-only row and of a raw string.
 */
class KeyActionsSpec : FunSpec({

    val string = Control.Text(symbol = false)
    val list = Control.ListOf(string)
    val map = Control.MapOf(string, string)
    val w = Range(0, 3)

    fun node(
        id: String, kind: NodeKind, state: NodeState, control: Control, written: Range? = null, children: List<Node> = emptyList(),
        removable: Boolean = false, name: String = id.substringAfterLast('.'), rule: RuleInfo? = null, restriction: Source? = null,
        shape: ContainerShape? = null,
    ) = Node(
        id = id, kind = kind, name = name, state = state, type = TypeInfo("T", control), written = written, writtenValue = written,
        children = children, removable = removable, rule = rule, restriction = restriction, container = shape,
    )

    val element = node("tags[0]", NodeKind.ELEMENT, NodeState.SET_HERE, string, w, removable = true)
    val tags = node("tags", NodeKind.PROPERTY, NodeState.SET_HERE, list, w, children = listOf(element))
    val entry = node("env[\"A\"]", NodeKind.ENTRY, NodeState.SET_HERE, string, w, removable = true, name = "[\"A\"]")
    val env = node("env", NodeKind.PROPERTY, NodeState.SET_HERE, map, w, children = listOf(entry))
    val op = node("defaults[0].tags{0}", NodeKind.OP, NodeState.SET_HERE, list, name = "append", removable = true)
    val opContainer = node("defaults[0].tags", NodeKind.PROPERTY, NodeState.SET_HERE, list, children = listOf(op), shape = ContainerShape.OPS)
    val rule = node("defaults[0]", NodeKind.RULE, NodeState.SET_HERE, Control.Record, rule = RuleInfo("javaLib", w), children = listOf(opContainer))
    val slot = node("defaults", NodeKind.PROPERTY, NodeState.SET_HERE, Control.ListOf(Control.Record), w, children = listOf(rule))
    val preset = node("presets[\"fast\"]", NodeKind.RULE, NodeState.SET_HERE, Control.Record, rule = RuleInfo("javaLib", w, preset = "fast"), name = "[\"fast\"]")
    val presets = node("presets", NodeKind.PROPERTY, NodeState.SET_HERE, Control.MapOf(string, Control.Record), w, children = listOf(preset))

    test("delete on an item sends the remove its buttons offer") {
        assertEquals("removeElement", NodeEdits.deleteAction(element, tags)?.op)
        assertEquals("removeElement", NodeEdits.deleteAction(entry, env)?.op)
        assertEquals("removeOp", NodeEdits.deleteAction(op, opContainer)?.op)
        assertEquals("removeRule", NodeEdits.deleteAction(rule, slot)?.op)
        assertEquals("removePreset", NodeEdits.deleteAction(preset, presets)?.op)
        // An inherited element that the model does not mark removable.
        assertNull(NodeEdits.deleteAction(node("tags[1]", NodeKind.ELEMENT, NodeState.INHERITED, string), tags))
    }

    test("delete on a node this document writes resets it, on an unwritten one does nothing") {
        assertEquals("reset", NodeEdits.deleteAction(node("port", NodeKind.PROPERTY, NodeState.SET_HERE, string, w))?.op)
        assertEquals("reset", NodeEdits.deleteAction(tags)?.op)
        assertNull(NodeEdits.deleteAction(node("port", NodeKind.PROPERTY, NodeState.NOT_SET, string)))
        assertNull(NodeEdits.deleteAction(node("port", NodeKind.PROPERTY, NodeState.INHERITED, string)))
        assertNull(NodeEdits.deleteAction(node("port", NodeKind.PROPERTY, NodeState.MISSING, Control.Record)))
    }

    test("delete on an active extension deactivates it only when this document activates it") {
        assertEquals("deactivate", NodeEdits.deleteAction(node("hot", NodeKind.EXTENSION, NodeState.ACTIVE, Control.Extension, w))?.op)
        assertNull(NodeEdits.deleteAction(node("hot", NodeKind.EXTENSION, NodeState.ACTIVE, Control.Extension)))
        assertNull(NodeEdits.deleteAction(node("hot", NodeKind.EXTENSION, NodeState.AVAILABLE, Control.Extension)))
    }

    test("delete does nothing in a restricted container or on a read-only row") {
        val restricted = tags.copy(restriction = Source(SourceKind.USER_DEFAULT, layer = "plugin"))
        assertNull(NodeEdits.deleteAction(element, restricted))
        assertNull(NodeEdits.deleteAction(restricted))
        val ext = node("hot", NodeKind.EXTENSION, NodeState.AVAILABLE, Control.Extension, children = listOf(tags))
        val root = node("", NodeKind.ROOT, NodeState.ACTIVE, Control.Record, children = listOf(ext))
        val inactive = ModelRows.insideInactiveExtension(root)
        assertTrue(element.id in inactive && tags.id in inactive)
        assertNull(NodeEdits.deleteAction(element, tags, readOnly = element.id in inactive))
        assertNull(NodeEdits.deleteAction(tags, ext, readOnly = tags.id in inactive))
        // `ModelRows.readOnlyNotes` carries the same rows.
        val notes = ModelRows.readOnlyNotes(root)
        assertEquals(ModelRows.INACTIVE_NOTE, notes[element.id])
        assertNull(notes[ext.id])
    }

    test("enter toggles a row with something under it, open or closed, read-only or not") {
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(tags, expandable = true))
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(rule, slot, expandable = true))
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(op, opContainer, expandable = true))
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(node("hot", NodeKind.EXTENSION, NodeState.ACTIVE, Control.Extension, w), expandable = true))
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(tags, expandable = true, readOnly = true))
    }

    test("enter goes into an editable row's control") {
        assertEquals(NodeEdits.EnterAction.FocusValue, NodeEdits.enterAction(node("port", NodeKind.PROPERTY, NodeState.SET_HERE, string, w), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusValue, NodeEdits.enterAction(node("port", NodeKind.PROPERTY, NodeState.NOT_SET, string), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusValue, NodeEdits.enterAction(element, tags, expandable = false))
        val union = Control.Union(listOf(Control.Union.Branch("Coords", shape = BranchShape.RECORD), Control.Union.Branch("String", shape = BranchShape.SCALAR)))
        assertEquals(NodeEdits.EnterAction.FocusValue, NodeEdits.enterAction(node("at", NodeKind.PROPERTY, NodeState.SET_HERE, union, w).copy(branch = "String"), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusKey, NodeEdits.enterAction(entry, env, expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusKey, NodeEdits.enterAction(preset, presets, expandable = false))
    }

    test("enter on a missing or unset row goes to what adds it") {
        assertEquals(NodeEdits.EnterAction.FocusAction("add"), NodeEdits.enterAction(node("res", NodeKind.PROPERTY, NodeState.MISSING, Control.Record), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusAction("add"), NodeEdits.enterAction(node("res", NodeKind.PROPERTY, NodeState.NOT_SET, Control.Record), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusAction("activate"), NodeEdits.enterAction(node("hot", NodeKind.EXTENSION, NodeState.AVAILABLE, Control.Extension), expandable = false))
        // The unset record and the available extension above, with their schema under them (`ModelRows.schemaOnly`).
        assertEquals(NodeEdits.EnterAction.FocusAction("add"), NodeEdits.enterAction(node("res", NodeKind.PROPERTY, NodeState.NOT_SET, Control.Record), expandable = true))
        assertEquals(NodeEdits.EnterAction.FocusAction("activate"), NodeEdits.enterAction(node("hot", NodeKind.EXTENSION, NodeState.AVAILABLE, Control.Extension), expandable = true))
        // Missing or unset containers and quotation slots (`ModelRows.isRuleSlot`).
        assertEquals(NodeEdits.EnterAction.FocusAction("addElement"), NodeEdits.enterAction(node("tags", NodeKind.PROPERTY, NodeState.NOT_SET, list), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusAction("addEntry"), NodeEdits.enterAction(node("env", NodeKind.PROPERTY, NodeState.MISSING, map), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusAction("addRule"), NodeEdits.enterAction(slot.copy(state = NodeState.NOT_SET, written = null, writtenValue = null, children = emptyList(), ruleSlot = true), expandable = false))
        // An unset record's row that is read-only.
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(node("res", NodeKind.PROPERTY, NodeState.NOT_SET, Control.Record), expandable = true, readOnly = true))
        assertEquals(NodeEdits.EnterAction.FocusValue, NodeEdits.enterAction(node("port", NodeKind.PROPERTY, NodeState.INHERITED, string), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusAction("override"), NodeEdits.enterAction(node("res", NodeKind.PROPERTY, NodeState.INHERITED, Control.Record), expandable = false))
        assertNull(NodeEdits.enterAction(node("port", NodeKind.PROPERTY, NodeState.SET_HERE, string, w), expandable = false, readOnly = true))
        assertNull(NodeEdits.enterAction(node("tags[1]", NodeKind.ELEMENT, NodeState.INHERITED, Control.Record), tags, expandable = false))
    }

    test("a restricted container and its elements offer no actions, no add slot, and say why") {
        val restriction = Source(SourceKind.USER_DEFAULT, layer = "settings", at = Location("/b/settings.gradle.xdl", Range(10, 20)))
        val sealed = tags.copy(restriction = restriction)
        val root = node("", NodeKind.ROOT, NodeState.ACTIVE, Control.Record, children = listOf(sealed))
        assertEquals(emptyList<NodeEdits.Action>(), NodeEdits.actions(sealed))
        assertEquals(emptyList<NodeEdits.Action>(), NodeEdits.actions(element, sealed))
        assertTrue(ModelRows.visible(root, setOf("", "tags")).none { it.addSlot })
        val notes = ModelRows.restrictionNotes(root)
        assertEquals(setOf("tags", "tags[0]"), notes.keys)
        assertEquals("restricted by settings default (settings.gradle.xdl)", notes["tags[0]"])
        assertEquals("1 item, restricted", ModelRows.containerSummary(sealed))
        assertEquals("1 item, restricted", ModelRows.valueText(sealed))
        assertEquals("Restricted by settings default (settings.gradle.xdl)", ModelRows.tooltip(sealed).last())
    }

    test("what is nested under an unwritten element or entry is read-only, the member itself not") {
        val inherited = node("deps[0]", NodeKind.ELEMENT, NodeState.INHERITED, Control.Record, children = listOf(node("deps[0].v", NodeKind.PROPERTY, NodeState.INHERITED, string)))
        val deps = node("deps", NodeKind.PROPERTY, NodeState.INHERITED, Control.ListOf(Control.Record), children = listOf(inherited))
        val root = node("", NodeKind.ROOT, NodeState.ACTIVE, Control.Record, children = listOf(deps))
        val notes = ModelRows.insideUnwrittenMember(root)
        assertEquals(mapOf("deps[0].v" to "Inside a list element this document does not write"), notes)
        assertEquals(notes, ModelRows.readOnlyNotes(root))
    }

    test("the root's applied preset is named from the model's root presets") {
        val root = Node(id = "", kind = NodeKind.ROOT, name = "app", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record), presetApplied = "fast")
        val choices = listOf(PresetChoice("fast", displayName = "Fast app", head = "app", headKind = PresetHeadKind.ROOT))
        assertEquals("Fast app", NodeEdits.appliedPresetName(root, choices))
        assertEquals("fast", NodeEdits.appliedPresetName(root))
        val all = choices + PresetChoice("lib8", head = "lib", headKind = PresetHeadKind.ROOT)
        assertEquals(listOf("fast"), NodeEdits.presetsOfRoot(root, all).map { it.name })
        assertEquals(emptyList<String>(), NodeEdits.presetsOfRoot(root.copy(name = "svc"), all).map { it.name })
    }

    test("an activation made elsewhere says who made it, and its detach copies values") {
        val byPreset = Node(id = "hot", kind = NodeKind.EXTENSION, name = "hot", state = NodeState.ACTIVE, type = TypeInfo("Hot", Control.Extension),
            activatedBy = Source(SourceKind.PRESET, layer = "settings", preset = "stack"),
            activatedByPreset = PresetChoice("stack", displayName = "Stacked app", head = "app", headKind = PresetHeadKind.ROOT))
        assertEquals("Activated by preset 'stack'. To deactivate it here, change preset 'stack'.", NodeEdits.activationNote(byPreset))
        val nested = byPreset.copy(activatedBy = Source(SourceKind.PRESET, layer = "settings", preset = "deps", at = Location("settings.xdl", Range(0, 1))))
        assertEquals("Activated by preset 'deps' through root preset 'stack', which this file applies. To deactivate it here, detach 'stack' at the top first, or change preset 'deps' in settings.xdl.", NodeEdits.activationNote(nested, rootPreset = "stack"))
        assertEquals("Copy the preset's values here; the activation stays (activated by preset 'deps' through root preset 'stack', which this file applies)", NodeEdits.detachNote(nested, rootPreset = "stack"))
        val byDefault = byPreset.copy(activatedBy = Source(SourceKind.USER_DEFAULT, layer = "settings"))
        assertEquals("Activated by a settings default; this file does not write it", NodeEdits.activationNote(byDefault))
        assertEquals("Detach preset: keep its values, written here", NodeEdits.detachNote(byPreset.copy(activatedBy = null, written = Range(0, 1))))
        assertEquals("preset", ModelRows.sourceLabel(byPreset))
        assertEquals("preset_locked", ModelRows.sourceIcon(byPreset))
        assertTrue(NodeEdits.presetPickable(byPreset))
        assertEquals("Stacked app" to true, NodeEdits.shownPreset(byPreset))
        assertEquals("stack" to true, NodeEdits.shownPreset(byPreset.copy(activatedByPreset = byPreset.activatedByPreset!!.copy(displayName = null))))
        assertEquals("mine" to false, NodeEdits.shownPreset(byPreset.copy(presetApplied = "mine")))
        assertNull(NodeEdits.shownPreset(byPreset.copy(activatedBy = null, activatedByPreset = null)))
        assertFalse(NodeEdits.presetPickable(byPreset.copy(activatedByPreset = null)))
    }

    test("a multi-line string round-trips, and a raw string stays raw while it can") {
        val text = "line 1\nline 2\t\"q\""
        assertEquals(text, NodeEdits.fieldText(string, NodeEdits.literal(string, text)))
        assertEquals("r\"a\\b\"", NodeEdits.literal(string, "a\\b", previous = "r\"x\""))
        assertEquals("\"a\\\"b\"", NodeEdits.literal(string, "a\"b", previous = "r\"x\""))
        assertEquals("a\\b", NodeEdits.unquote("r\"a\\b\""))
        assertTrue(NodeEdits.isRaw("r\"x\""))
        assertFalse(NodeEdits.isRaw("\"x\""))
    }
})
