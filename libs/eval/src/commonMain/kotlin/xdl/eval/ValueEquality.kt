package xdl.eval

// V-EQ, the value equality of the composition algebra, in its two readings (`docs/specs/composable-defaults-spec.md`
// §5.2), and the keys that each reading compares.

/**
 * Whether [a] and [b] are equal by full V-EQ (`docs/specs/composable-defaults-spec.md` §5.2): equal in structure and in
 * type, whatever their source ranges. The type is part of the value. For example, two record branches of a union with
 * the same properties differ. So do an `Int` and a refinement of it with the same value. The entries of a map compare
 * in any order.
 *
 * The elements of a list compare with [writtenValueEquals] instead.
 */
fun valueEquals(a: EffectiveValue, b: EffectiveValue): Boolean = valueKey(a) == valueKey(b)

/**
 * Whether [a] and [b] are equal by written V-EQ, the reading for the elements of a list
 * (`docs/specs/composable-defaults-spec.md` §5.2). It is [valueEquals], except that it leaves out the schema-defaulted
 * properties of every record, at every depth.
 *
 * `evaluateListLiteralElements` in `EvaluatorImpl` materializes the schema defaults of a record element, for the
 * projection and for the payload of a descriptor alike. This comparison keeps them out of the identity of the element.
 *
 * It leaves out only [Provenance.SchemaDefault]. A container leaf with [Provenance.Composed], and a leaf with
 * [Provenance.UserDefault] that a record-headed rule (`R { … }`) wrote, are both mentions, and both count.
 */
fun writtenValueEquals(a: EffectiveValue, b: EffectiveValue): Boolean =
    writtenValueKey(a) == writtenValueKey(b)

fun writtenValueKey(value: EffectiveValue): Any = structuralKey(value, writtenOnly = true)

/**
 * The key that [valueEquals] compares, with no source range in it. It is public so that a caller can group many
 * values by their keys, with no comparison of each pair.
 */
fun valueKey(value: EffectiveValue): Any = structuralKey(value, writtenOnly = false)

/**
 * The key of [valueKey], or of [writtenValueKey] when [writtenOnly]. [writtenOnly] leaves the
 * [Provenance.SchemaDefault] properties out of every record at every depth, the bodies of active extensions included,
 * and changes nothing else.
 */
private fun structuralKey(value: EffectiveValue, writtenOnly: Boolean): Any = when (value) {
    is EffectivePrimitive -> value.type to value.value
    is EffectiveList -> value.type to value.elements.map { structuralKey(it, writtenOnly) }
    // A plain map compares its entries in any order. Its keys are unique, since the evaluator drops the entry of a
    // duplicate key, with a C-class error, before it builds the map.
    is EffectiveMap -> value.type to value.entries.associate {
        structuralKey(it.key, writtenOnly) to structuralKey(it.value, writtenOnly)
    }
    is EffectiveRecord -> {
        val props =
            if (writtenOnly) value.properties.filter { it.provenance != Provenance.SchemaDefault }
            else value.properties
        value.type to (
            props.map { it.name to structuralKey(it.value, writtenOnly) } to
                value.activeExtensions.map { it.blockName to structuralKey(it.record, writtenOnly) }
            )
    }
    // A rule is not a value that the algebra compares, since a rule body may not assign a `[default]`-typed property.
    // The node is the key, so that an unexpected rule equals no value of another kind.
    is EffectiveDefaultsEntry -> value
    // A poison has no value. Removes and agreement compare the payloads of descriptors, which hold no poison. The node
    // is the key, as for a rule.
    is EffectivePoison -> value
    // A written contribution is an input of the fold, not a payload that it compares. The node is the key, as for a
    // rule.
    //
    // Deliberate: this function does not project the contribution. A projection would make `{ put [a: 1] }` equal to a
    // composed `[a: 1]`, and the composition could then record an agreement between a contribution and a result.
    is EffectiveContainerContribution -> value
    // A composition is a result of the fold, not a payload of a descriptor. It reaches here from a container nested
    // in a container, such as an op record written as an element of a `[[String]]`. An outer cell then compares it.
    // Its key is its folded values, whatever their provenance.
    is EffectiveComposedList -> value.type to value.elements.map { structuralKey(it.value, writtenOnly) }
    // In any order, as for a plain map.
    is EffectiveComposedMap -> value.type to value.entries.associate { entry ->
        structuralKey(entry.key, writtenOnly) to when (entry) {
            is CleanMapEntry -> structuralKey(entry.value, writtenOnly)
            is PoisonedMapEntry -> entry
        }
    }
}
