package xdl.editor.model

import xdl.annotations.StableContract
import xdl.json.Json

/**
 * The wire form of an [EditorModel], the answer of `xdl.editorModel` (`docs/specs/visual-editor-model.md`).
 *
 * Each field has the name of its property, except `nested` for [ClassRef.nestedAllowed], and a control has a `kind`.
 * [encode] leaves out a property that is null or at its default value, and writes every other property. It writes an
 * enum constant by its name and a [Range] as `[start, end]`, and writes no `format` marker. The version of this form is
 * that of the feature of the planner, [EditorFeatures.EDIT_PLANNER_VERSION].
 *
 * [encode] writes [Node.activatedByPreset] as an array with the choice as its only item, as it writes the `presets` of
 * a node. [decode] reads back the first item of that array. `docs/specs/visual-editor-model.md` §6 records the open
 * question of that form. [Node.invokedPreset] has the same form (§9).
 */
@StableContract
object EditorModelJson {

    /**
     * The wire form of [model].
     *
     * TODO: Stop failing the editor model of a document whose schema bounds a refinement by an overflowing float
     * literal, such as one of 400 digits. Today the schema lexer reads that literal as `Infinity`, the bound of the
     * [Control.Number] is then not finite, and this function throws.
     *
     * @throws IllegalArgumentException when a bound of a [Control.Number] is not finite ([Json.Real]).
     */
    fun encode(model: EditorModel): Json.Obj = obj(
        "state" to Json.Str(model.state.name),
        "root" to model.root?.let(::node),
        "textSha" to model.textSha?.let(Json::Str),
        "roots" to model.roots.takeIf { it.isNotEmpty() }?.let { r -> Json.Arr(r.map(::rootChoice)) },
        "rootPresets" to presets(model.rootPresets),
    )

    /**
     * The model of [json], in the form that [encode] writes. It ignores any other field.
     *
     * TODO: Stop cutting an integer outside `Int`'s range to its low 32 bits. Today a bound of a range, a
     * `minLength` or a `maxLength` of `4294967297` reads as 1.
     *
     * @throws IllegalStateException when [json] departs from the form of [encode] in one of these ways:
     *   - it lacks an object, a string or a range that the form requires;
     *   - a value that the form writes as an object, other than a branch's `control`, is of another JSON type;
     *   - a control has a `kind` that the form does not write.
     * @throws IllegalArgumentException when a value that the form writes as the name of an enum constant names no
     * constant of the enum.
     * @throws NullPointerException when an item of `diagnostics`, `warnings`, `ops` or `values` is not a string, or
     * a bound of a range is not a [Json.Num].
     * @throws IndexOutOfBoundsException when a range is not an array of at least two items.
     */
    fun decode(json: Json): EditorModel {
        val o = json.req()
        return EditorModel(
            ModelState.valueOf(o.str("state")),
            o["root"]?.let(::node),
            o.strOrNull("textSha"),
            o["roots"]?.arrayItems()?.map(::rootChoice).orEmpty(),
            presets(o["rootPresets"]),
        )
    }

    // region Preset and root choices
    private fun presets(choices: List<PresetChoice>): Json.Arr? = choices.takeIf { it.isNotEmpty() }?.let { c ->
        Json.Arr(
            c.map { p ->
                obj(
                    "name" to Json.Str(p.name),
                    "displayName" to p.displayName?.let(Json::Str),
                    "summary" to p.summary?.let(Json::Str),
                    "head" to Json.Str(p.head),
                    "headKind" to Json.Str(p.headKind.name),
                )
            },
        )
    }

    private fun presets(json: Json?): List<PresetChoice> = json?.arrayItems()?.map { p ->
        val o = p.req()
        PresetChoice(o.str("name"), o.strOrNull("displayName"), o.strOrNull("summary"), o.str("head"), PresetHeadKind.valueOf(o.str("headKind")))
    }.orEmpty()

    private fun rootChoice(r: RootChoice): Json.Obj = obj(
        "rootName" to Json.Str(r.rootName),
        "spelling" to Json.Str(r.spelling),
        "displayName" to r.displayName?.let(Json::Str),
        "summary" to r.summary?.let(Json::Str),
    )

    private fun rootChoice(json: Json): RootChoice {
        val o = json.req()
        return RootChoice(o.str("rootName"), o.str("spelling"), o.strOrNull("displayName"), o.strOrNull("summary"))
    }
    // endregion

    // region Nodes
    private fun node(n: Node): Json.Obj = obj(
        "id" to Json.Str(n.id),
        "kind" to Json.Str(n.kind.name),
        "name" to Json.Str(n.name),
        "displayName" to n.displayName?.let(Json::Str),
        "docs" to n.docs?.let(Json::Str),
        "summary" to n.summary?.let(Json::Str),
        "state" to Json.Str(n.state.name),
        "type" to obj("label" to Json.Str(n.type.label), "control" to control(n.type.control), "optional" to Json.Bool(true).takeIf { n.type.optional }),
        "value" to n.value?.let(Json::Str),
        "branch" to n.branch?.let(Json::Str),
        "source" to n.source?.let(::source),
        "written" to n.written?.let(::range),
        "writtenValue" to n.writtenValue?.let(::range),
        "declaredAt" to n.declaredAt?.let(::location),
        "diagnostics" to n.diagnostics.takeIf { it.isNotEmpty() }?.let { d -> Json.Arr(d.map(Json::Str)) },
        "warnings" to n.warnings.takeIf { it.isNotEmpty() }?.let { w -> Json.Arr(w.map(Json::Str)) },
        "children" to n.children.takeIf { it.isNotEmpty() }?.let { c -> Json.Arr(c.map(::node)) },
        "plane" to n.plane?.let { Json.Str(it.name) },
        "removable" to Json.Bool(true).takeIf { n.removable },
        "restorable" to Json.Bool(true).takeIf { n.restorable },
        "restriction" to n.restriction?.let(::source),
        "activatedBy" to n.activatedBy?.let(::source),
        "activatedByPreset" to n.activatedByPreset?.let { presets(listOf(it)) },
        "invokedPreset" to n.invokedPreset?.let { presets(listOf(it)) },
        "ruleSlot" to Json.Bool(true).takeIf { n.ruleSlot },
        "heads" to n.heads.takeIf { it.isNotEmpty() }?.let { h -> Json.Arr(h.map(::headChoice)) },
        "ops" to n.ops.takeIf { it.isNotEmpty() }?.let { o -> Json.Arr(o.map(Json::Str)) },
        "container" to n.container?.let { Json.Str(it.name) },
        "rule" to n.rule?.let(::ruleInfo),
        "presets" to presets(n.presets),
        "presetApplied" to n.presetApplied?.let(Json::Str),
    )

    private fun headChoice(h: HeadChoice): Json.Obj = obj(
        "kind" to Json.Str(h.kind.name),
        "spelling" to Json.Str(h.spelling),
        "qname" to Json.Str(h.qname),
        "displayName" to h.displayName?.let(Json::Str),
        "summary" to h.summary?.let(Json::Str),
    )

    private fun headChoice(json: Json): HeadChoice {
        val o = json.req()
        return HeadChoice(HeadKind.valueOf(o.str("kind")), o.str("spelling"), o.str("qname"), o.strOrNull("displayName"), o.strOrNull("summary"))
    }

    private fun ruleInfo(r: RuleInfo): Json.Obj = obj(
        "head" to Json.Str(r.head),
        "headRange" to range(r.headRange),
        "preset" to r.preset?.let(Json::Str),
        "headDisplayName" to r.headDisplayName?.let(Json::Str),
        "target" to r.target?.let { t ->
            obj("kind" to Json.Str(t.kind.name), "qname" to Json.Str(t.qname), "via" to t.via?.let(Json::Str))
        },
        "problem" to r.problem?.let(Json::Str),
    )

    private fun ruleInfo(json: Json): RuleInfo {
        val o = json.req()
        return RuleInfo(
            head = o.str("head"),
            headRange = range(o["headRange"] ?: error("missing headRange")),
            preset = o.strOrNull("preset"),
            headDisplayName = o.strOrNull("headDisplayName"),
            target = o["target"]?.req()?.let { RuleTarget(HeadKind.valueOf(it.str("kind")), it.str("qname"), it.strOrNull("via")) },
            problem = o.strOrNull("problem"),
        )
    }

    private fun node(json: Json): Node {
        val o = json.req()
        val type = o.obj("type")
        return Node(
            id = o.str("id"),
            kind = NodeKind.valueOf(o.str("kind")),
            name = o.str("name"),
            displayName = o.strOrNull("displayName"),
            docs = o.strOrNull("docs"),
            summary = o.strOrNull("summary"),
            state = NodeState.valueOf(o.str("state")),
            type = TypeInfo(type.str("label"), control(type.obj("control")), type["optional"]?.boolOrNull() ?: false),
            value = o.strOrNull("value"),
            branch = o.strOrNull("branch"),
            source = o["source"]?.let(::source),
            written = o["written"]?.let(::range),
            writtenValue = o["writtenValue"]?.let(::range),
            declaredAt = o["declaredAt"]?.let(::location),
            diagnostics = o["diagnostics"]?.arrayItems()?.map { it.stringOrNull()!! }.orEmpty(),
            warnings = o["warnings"]?.arrayItems()?.map { it.stringOrNull()!! }.orEmpty(),
            children = o["children"]?.arrayItems()?.map(::node).orEmpty(),
            plane = o.strOrNull("plane")?.let(Plane::valueOf),
            removable = o["removable"]?.boolOrNull() ?: false,
            restorable = o["restorable"]?.boolOrNull() ?: false,
            restriction = o["restriction"]?.let(::source),
            activatedBy = o["activatedBy"]?.let(::source),
            activatedByPreset = presets(o["activatedByPreset"]).firstOrNull(),
            invokedPreset = presets(o["invokedPreset"]).firstOrNull(),
            ruleSlot = o["ruleSlot"]?.boolOrNull() ?: false,
            heads = o["heads"]?.arrayItems()?.map(::headChoice).orEmpty(),
            ops = o["ops"]?.arrayItems()?.map { it.stringOrNull()!! }.orEmpty(),
            container = o.strOrNull("container")?.let(ContainerShape::valueOf),
            rule = o["rule"]?.let(::ruleInfo),
            presets = presets(o["presets"]),
            presetApplied = o.strOrNull("presetApplied"),
        )
    }
    // endregion

    // region Controls
    private fun control(c: Control): Json.Obj = when (c) {
        Control.Bool -> obj("kind" to Json.Str("bool"))
        Control.Record -> obj("kind" to Json.Str("record"))
        Control.Extension -> obj("kind" to Json.Str("extension"))
        is Control.Number -> obj(
            "kind" to Json.Str("number"),
            "integral" to Json.Bool(c.integral),
            "min" to c.min?.let(Json::Real),
            "max" to c.max?.let(Json::Real),
            "minInclusive" to Json.Bool(c.minInclusive).takeUnless { c.minInclusive },
            "maxInclusive" to Json.Bool(c.maxInclusive).takeUnless { c.maxInclusive },
            "slider" to Json.Bool(true).takeIf { c.slider },
        )
        is Control.Text -> obj(
            "kind" to Json.Str("text"),
            "symbol" to Json.Bool(c.symbol),
            "pattern" to c.pattern?.let(Json::Str),
            "minLength" to c.minLength?.let { Json.Num(it.toLong()) },
            "maxLength" to c.maxLength?.let { Json.Num(it.toLong()) },
            "classRef" to c.classRef?.let { r ->
                obj("supertype" to r.supertype?.let(Json::Str), "nested" to Json.Bool(false).takeUnless { r.nestedAllowed })
            },
        )
        is Control.Choice -> obj("kind" to Json.Str("choice"), "values" to Json.Arr(c.values.map(Json::Str)))
        is Control.Union -> obj(
            "kind" to Json.Str("union"),
            "branches" to Json.Arr(
                c.branches.map { b ->
                    obj(
                        "label" to Json.Str(b.label),
                        "displayName" to b.displayName?.let(Json::Str),
                        "summary" to b.summary?.let(Json::Str),
                        "shape" to Json.Str(b.shape.name),
                        "control" to b.control?.let(::control),
                    )
                },
            ),
        )
        is Control.ListOf -> obj("kind" to Json.Str("list"), "element" to control(c.element))
        is Control.MapOf -> obj("kind" to Json.Str("map"), "key" to control(c.key), "value" to control(c.value))
    }

    private fun control(o: Json.Obj): Control = when (val kind = o.str("kind")) {
        "bool" -> Control.Bool
        "record" -> Control.Record
        "extension" -> Control.Extension
        "number" -> Control.Number(
            integral = o["integral"]?.boolOrNull() ?: false,
            min = o["min"]?.doubleOrNull(),
            max = o["max"]?.doubleOrNull(),
            minInclusive = o["minInclusive"]?.boolOrNull() ?: true,
            maxInclusive = o["maxInclusive"]?.boolOrNull() ?: true,
            slider = o["slider"]?.boolOrNull() ?: false,
        )
        "text" -> Control.Text(
            symbol = o["symbol"]?.boolOrNull() ?: false,
            pattern = o.strOrNull("pattern"),
            minLength = o["minLength"]?.intOrNull(),
            maxLength = o["maxLength"]?.intOrNull(),
            classRef = o["classRef"]?.req()?.let { ClassRef(it.strOrNull("supertype"), it["nested"]?.boolOrNull() ?: true) },
        )
        "choice" -> Control.Choice(o["values"]?.arrayItems()?.map { it.stringOrNull()!! }.orEmpty())
        "union" -> Control.Union(
            o["branches"]?.arrayItems()?.map { b ->
                val bo = b.req()
                Control.Union.Branch(bo.str("label"), bo.strOrNull("displayName"), bo.strOrNull("summary"), BranchShape.valueOf(bo.str("shape")), bo["control"]?.objOrNull()?.let(::control))
            }.orEmpty(),
        )
        "list" -> Control.ListOf(control(o.obj("element")))
        "map" -> Control.MapOf(control(o.obj("key")), control(o.obj("value")))
        else -> error("unknown control kind '$kind'")
    }
    // endregion

    // region Sources, locations and ranges
    private fun source(s: Source): Json.Obj = obj(
        "kind" to Json.Str(s.kind.name),
        "layer" to s.layer?.let(Json::Str),
        "preset" to s.preset?.let(Json::Str),
        "at" to s.at?.let(::location),
    )

    private fun location(l: Location): Json.Obj = obj("document" to Json.Str(l.document), "range" to range(l.range))

    private fun location(json: Json): Location {
        val o = json.req()
        return Location(o.str("document"), range(o["range"] ?: error("missing range")))
    }

    private fun source(json: Json): Source {
        val o = json.req()
        return Source(
            kind = SourceKind.valueOf(o.str("kind")),
            layer = o.strOrNull("layer"),
            preset = o.strOrNull("preset"),
            at = o["at"]?.let(::location),
        )
    }

    private fun range(r: Range): Json.Arr = Json.Arr(listOf(Json.Num(r.start.toLong()), Json.Num(r.end.toLong())))

    private fun range(json: Json): Range {
        val items = json.arrayItems()
        return Range(items[0].intOrNull()!!, items[1].intOrNull()!!)
    }
    // endregion

    // region Building and reading objects
    private fun obj(vararg entries: Pair<String, Json?>): Json.Obj =
        Json.Obj(entries.mapNotNull { (k, v) -> v?.let { k to it } })

    private fun Json.req(): Json.Obj = objOrNull() ?: error("expected an object")
    private fun Json.Obj.obj(key: String): Json.Obj = this[key]?.objOrNull() ?: error("missing object '$key'")
    private fun Json.Obj.str(key: String): String = strOrNull(key) ?: error("missing string '$key'")
    private fun Json.Obj.strOrNull(key: String): String? = this[key]?.stringOrNull()
    // endregion
}
