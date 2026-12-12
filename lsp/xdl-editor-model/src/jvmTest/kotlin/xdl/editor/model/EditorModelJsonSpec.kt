package xdl.editor.model

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.json.Json

/** The wire form of a model, as [EditorModelJson] encodes and decodes it, with the fields that it leaves out. */
class EditorModelJsonSpec : FunSpec({
    val model = EditorModel(
        ModelState.CURRENT,
        Node(
            id = "", kind = NodeKind.ROOT, name = "app", displayName = "App", docs = "A thing.\n\nMore.",
            summary = "A thing.", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record),
            written = Range(0, 42),
            children = listOf(
                Node(
                    id = "version", kind = NodeKind.PROPERTY, name = "version", state = NodeState.SET_HERE,
                    type = TypeInfo("Version", Control.Number(integral = true, min = 8.0, max = 25.0, slider = true)),
                    value = "21", source = Source(SourceKind.CONFIG), written = Range(6, 16), writtenValue = Range(14, 16),
                ),
                Node(
                    id = "port", kind = NodeKind.PROPERTY, name = "port", state = NodeState.INHERITED,
                    type = TypeInfo("Port", Control.Number(integral = true, min = 1.0, maxInclusive = false, max = 65536.0)),
                    value = "9090",
                    source = Source(SourceKind.USER_DEFAULT, layer = "plugin", at = Location("file:///p.xdl", Range(3, 12))),
                    declaredAt = Location("file:///app.xdls", Range(40, 44)),
                    diagnostics = listOf("a \"quoted\" message"),
                ),
                Node(
                    id = "deps", kind = NodeKind.PROPERTY, name = "deps", state = NodeState.NOT_SET,
                    type = TypeInfo(
                        "[N]",
                        Control.ListOf(
                            Control.Union(
                                listOf(
                                    Control.Union.Branch("String", shape = BranchShape.SCALAR),
                                    Control.Union.Branch("Coords", "Coordinates", "A point.", BranchShape.RECORD),
                                    Control.Union.Branch("[]", shape = BranchShape.LIST),
                                    Control.Union.Branch("[:]", shape = BranchShape.MAP),
                                ),
                            ),
                        ),
                    ),
                ),
                Node(
                    id = "env", kind = NodeKind.PROPERTY, name = "env", state = NodeState.NOT_SET,
                    type = TypeInfo("[String: L]", Control.MapOf(Control.Text(symbol = false, pattern = "^a$"), Control.Choice(listOf(":a", ":b"))), optional = true),
                ),
                Node(
                    id = "fast", kind = NodeKind.EXTENSION, name = "fast", state = NodeState.AVAILABLE, type = TypeInfo("Fast", Control.Extension),
                    declaredAt = Location("file:///app.xdls", Range(60, 64)),
                ),
                Node(
                    id = "where", kind = NodeKind.PROPERTY, name = "where", state = NodeState.SET_HERE,
                    type = TypeInfo("Place", Control.Union(listOf(Control.Union.Branch("Int", shape = BranchShape.SCALAR)))),
                    value = "3", branch = "Int", source = Source(SourceKind.CONFIG),
                ),
                Node(
                    id = "tags", kind = NodeKind.PROPERTY, name = "tags", state = NodeState.SET_HERE,
                    type = TypeInfo("[String]", Control.ListOf(Control.Text(symbol = false))), source = Source(SourceKind.COMPOSED),
                    children = listOf(
                        Node(
                            id = "tags[0]", kind = NodeKind.ELEMENT, name = "[0]", state = NodeState.SET_HERE,
                            type = TypeInfo("String", Control.Text(symbol = false)), value = "\"a\"",
                            source = Source(SourceKind.CONFIG), plane = Plane.APPEND, removable = true,
                        ),
                        Node(
                            id = "tags[removed:0]", kind = NodeKind.ELEMENT, name = "[removed]", state = NodeState.REMOVED,
                            type = TypeInfo("String", Control.Text(symbol = false)), value = "\"p\"",
                            source = Source(SourceKind.USER_DEFAULT, layer = "plugin"), restorable = true,
                        ),
                    ),
                ),
                Node(id = "flag", kind = NodeKind.PROPERTY, name = "flag", state = NodeState.MISSING, type = TypeInfo("Bool", Control.Bool)),
                Node(
                    id = "p", kind = NodeKind.PROPERTY, name = "p", state = NodeState.INHERITED, type = TypeInfo("Int", Control.Number(true)),
                    source = Source(SourceKind.PRESET, layer = "settings", preset = "fast"),
                ),
                Node(
                    id = "defaults", kind = NodeKind.PROPERTY, name = "defaults", state = NodeState.SET_HERE,
                    type = TypeInfo("[default]", Control.ListOf(Control.Record)), source = Source(SourceKind.CONFIG), ruleSlot = true,
                    heads = listOf(
                        HeadChoice(HeadKind.ROOT, "app", "a.App", "App", "An app."),
                        HeadChoice(HeadKind.TRAIT, "Named", "a.Named"),
                    ),
                    children = listOf(
                        Node(
                            id = "defaults[0]", kind = NodeKind.RULE, name = "[0]", state = NodeState.SET_HERE,
                            type = TypeInfo("default", Control.Record), source = Source(SourceKind.CONFIG),
                            rule = RuleInfo("app", Range(20, 23), headDisplayName = "App", target = RuleTarget(HeadKind.ROOT, "a.App")),
                            children = listOf(
                                Node(
                                    id = "defaults[0].tags{0}", kind = NodeKind.OP, name = "append", state = NodeState.SET_HERE,
                                    type = TypeInfo("[String]", Control.ListOf(Control.Text(symbol = false))),
                                    warnings = listOf("'remove' matches nothing below it (W-COMPOSE-NOOP-REMOVE)"),
                                ),
                            ),
                        ),
                        Node(
                            id = "defaults[1]", kind = NodeKind.RULE, name = "[1]", state = NodeState.SET_HERE,
                            type = TypeInfo("default", Control.Record),
                            rule = RuleInfo("nope", Range(30, 34), problem = "unknown target 'nope'"),
                        ),
                        Node(
                            id = "presets[\"fast\"]", kind = NodeKind.RULE, name = "[\"fast\"]", state = NodeState.SET_HERE,
                            type = TypeInfo("default", Control.Record),
                            rule = RuleInfo("base", Range(40, 44), preset = "fast", target = RuleTarget(HeadKind.ROOT, "a.App", via = "base")),
                        ),
                    ),
                ),
            ),
        ),
        textSha = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
        roots = listOf(RootChoice("app", "a.app", "App", "An app."), RootChoice("lib", "lib")),
    )

    test("a model survives encode, render, parse and decode") {
        val text = EditorModelJson.encode(model).render()
        EditorModelJson.decode(Json.parse(text)) shouldBe model
    }

    test("absent branch, empty roots and absent branch docs are omitted on the wire") {
        val text = EditorModelJson.encode(model).render()
        val json = Json.parse(text) as Json.Obj
        json["roots"]?.arrayItems()?.get(1) shouldBe Json.parse("""{"rootName":"lib","spelling":"lib"}""")
        val deps = json["root"]!!.objOrNull()!!["children"]!!.arrayItems()[2].objOrNull()!!
        deps["branch"] shouldBe null
        val union = deps["type"]!!.objOrNull()!!["control"]!!.objOrNull()!!["element"]!!.objOrNull()!!
        union["branches"]!!.arrayItems()[0] shouldBe Json.parse("""{"label":"String","shape":"SCALAR"}""")
        EditorModelJson.encode(EditorModel(ModelState.NO_DEFINITION, null))["roots"] shouldBe null
    }

    test("a property's optionality travels only when it is optional") {
        val json = Json.parse(EditorModelJson.encode(model).render()) as Json.Obj
        val children = json["root"]!!.objOrNull()!!["children"]!!.arrayItems().map { it.objOrNull()!! }
        val type = { id: String -> children.single { it["id"]?.stringOrNull() == id }["type"]!!.objOrNull()!! }
        type("env")["optional"] shouldBe Json.Bool(true)
        type("port")["optional"] shouldBe null
    }

    test("a node's declaration travels as a location, and only when it has one") {
        val json = Json.parse(EditorModelJson.encode(model).render()) as Json.Obj
        val children = json["root"]!!.objOrNull()!!["children"]!!.arrayItems().map { it.objOrNull()!! }
        children.single { it["id"]?.stringOrNull() == "port" }["declaredAt"] shouldBe Json.parse("""{"document":"file:///app.xdls","range":[40,44]}""")
        children.single { it["id"]?.stringOrNull() == "version" }["declaredAt"] shouldBe null
    }

    test("an element's plane and flags travel only when set") {
        val json = Json.parse(EditorModelJson.encode(model).render()) as Json.Obj
        val tags = json["root"]!!.objOrNull()!!["children"]!!.arrayItems().map { it.objOrNull()!! }.single { it["id"]?.stringOrNull() == "tags" }
        val (live, removed) = tags["children"]!!.arrayItems().map { it.objOrNull()!! }
        live["plane"] shouldBe Json.Str("APPEND")
        live["removable"] shouldBe Json.Bool(true)
        live["restorable"] shouldBe null
        removed["plane"] shouldBe null
        removed["removable"] shouldBe null
        removed["restorable"] shouldBe Json.Bool(true)
    }

    test("rule facts travel only on slots and rules") {
        val json = Json.parse(EditorModelJson.encode(model).render()) as Json.Obj
        val children = json["root"]!!.objOrNull()!!["children"]!!.arrayItems().map { it.objOrNull()!! }
        children.single { it["id"]?.stringOrNull() == "port" }.let { it["ruleSlot"] shouldBe null; it["heads"] shouldBe null; it["rule"] shouldBe null }
        val slot = children.single { it["id"]?.stringOrNull() == "defaults" }
        slot["ruleSlot"] shouldBe Json.Bool(true)
        slot["heads"]!!.arrayItems()[1] shouldBe Json.parse("""{"kind":"TRAIT","spelling":"Named","qname":"a.Named"}""")
        slot["children"]!!.arrayItems()[1].objOrNull()!!["rule"] shouldBe
            Json.parse("""{"head":"nope","headRange":[30,34],"problem":"unknown target 'nope'"}""")
    }

    test("warnings travel apart from diagnostics, and only when there are any") {
        val json = Json.parse(EditorModelJson.encode(model).render()) as Json.Obj
        val children = json["root"]!!.objOrNull()!!["children"]!!.arrayItems().map { it.objOrNull()!! }
        children.single { it["id"]?.stringOrNull() == "port" }.let { it["warnings"] shouldBe null; it["diagnostics"] shouldBe Json.Arr(listOf(Json.Str("a \"quoted\" message"))) }
        val op = children.single { it["id"]?.stringOrNull() == "defaults" }["children"]!!.arrayItems()[0].objOrNull()!!["children"]!!.arrayItems()[0].objOrNull()!!
        op["warnings"] shouldBe Json.parse("""["'remove' matches nothing below it (W-COMPOSE-NOOP-REMOVE)"]""")
        op["diagnostics"] shouldBe null
    }

    test("a class reference travels on a symbol field only when set, and survives a round trip") {
        val implementation = Node(
            id = "implementationClass", kind = NodeKind.PROPERTY, name = "implementationClass", state = NodeState.NOT_SET,
            type = TypeInfo("ClassRef", Control.Text(symbol = true, classRef = ClassRef("org.gradle.api.Plugin", nestedAllowed = false))),
        )
        val reactions = Node(
            id = "reactions", kind = NodeKind.PROPERTY, name = "reactions", state = NodeState.NOT_SET,
            type = TypeInfo("[ClassRef]", Control.ListOf(Control.Text(symbol = true, classRef = ClassRef("org.gradle.api.xdl.Reaction")))),
        )
        val anyClass = Node(
            id = "other", kind = NodeKind.PROPERTY, name = "other", state = NodeState.NOT_SET,
            type = TypeInfo("ClassRef", Control.Text(symbol = true, classRef = ClassRef())),
        )
        val withRefs = model.copy(root = model.root!!.copy(children = listOf(implementation, reactions, anyClass)))
        val json = Json.parse(EditorModelJson.encode(withRefs).render()) as Json.Obj
        val controls = json["root"]!!.objOrNull()!!["children"]!!.arrayItems().map { it.objOrNull()!!["type"]!!.objOrNull()!!["control"]!!.objOrNull()!! }
        controls[0]["classRef"] shouldBe Json.parse("""{"supertype":"org.gradle.api.Plugin","nested":false}""")
        controls[1]["element"]!!.objOrNull()!!["classRef"] shouldBe Json.parse("""{"supertype":"org.gradle.api.xdl.Reaction"}""")
        controls[2]["classRef"] shouldBe Json.parse("""{}""")
        EditorModelJson.decode(json) shouldBe withRefs
        // TODO: Add the text control of a symbol with no class reference to the model encoded here. Today `model` has
        // no such control, so the assertion checks none without a class reference.
        val plain = EditorModelJson.encode(model).render()
        plain.contains("classRef") shouldBe false
    }

    test("a model without a definition has no root") {
        val empty = EditorModel(ModelState.NO_DEFINITION, null)
        EditorModelJson.decode(Json.parse(EditorModelJson.encode(empty).render())) shouldBe empty
    }
})
