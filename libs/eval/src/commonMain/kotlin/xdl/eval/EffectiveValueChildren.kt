package xdl.eval

/**
 * The values one step below [this], for a walker of an effective tree that is already built. It is in this module,
 * since its cases are those of the sealed [EffectiveValue]. The evaluator does not call it.
 *
 * An [EffectiveRecord] has no children here. A walker reads the properties and the active extensions
 * ([EffectiveRecord.activeExtensions]) of a record itself, since it uses each [EffectiveProperty] beside its value.
 * With the property, it skips a ghost ([EffectiveProperty.nameLoc], and `docs/specs/effective-view.md` §8.2) or finds
 * the scope that owns a target. It calls [children] for the value of one property. An [EffectiveDefaultsEntry] has no
 * children either, since a rule body is a contribution and not a composed value. A walker that descends into a rule
 * body does so in a separate case, with the rule's [EffectiveDefaultsEntry.ownerScope].
 *
 * Each flag is a choice in which the walkers differ:
 *
 * - [descendMapKeys]: whether the key of an [EffectiveMap] entry is a child, beside its value. A walker that looks only
 *   for a scope at a value position passes false.
 * - [descendComposedMapKeys]: the same choice for an [EffectiveComposedMap]. It is a separate flag, since some walkers
 *   descend into the keys of a plain map but not of a composed one.
 * - [descendComposedContainers]: whether an [EffectiveComposedList] or an [EffectiveComposedMap] has children at all. A
 *   walker that looks only at what comes before a fold, such as the extensions still available in a body, passes false.
 * - [projectContainerContribution]: whether an [EffectiveContainerContribution] has its view
 *   ([EffectiveContainerContribution.project]) as its one child. A walker of composed results only, such as a count of
 *   the poisons, passes false, since the contribution of a rule holds no composed result.
 * - [configOriginOnly]: whether it leaves out the elements and entries that a rule contributed.
 *
 * A walker that maps the nodes it reaches to ranges in its document passes true for [configOriginOnly] (§8.2). A walker
 * whose result is a count, a rendering or the read of a value passes false.
 *
 * TODO: Keep every offset of another document out of the nodes that [configOriginOnly] keeps (§8.2). Today a composed
 * map entry whose key a rule mentions first has that key, with the offsets of the rule's document. [children] keeps the
 * entry when the configuration gives the entry its origin, and always keeps an entry with no origin, a nested fold. A
 * walker then reaches the rule's offsets through the key. It reaches them through a nested list or map too, which spans
 * the key. It also reaches them through a merged record with no scalar leaf written in its configuration.
 */
fun EffectiveValue.children(
    descendMapKeys: Boolean = true,
    descendComposedMapKeys: Boolean = descendMapKeys,
    descendComposedContainers: Boolean = true,
    projectContainerContribution: Boolean = true,
    configOriginOnly: Boolean = false,
): Sequence<EffectiveValue> = when (this) {
    is EffectiveSequence ->
        if (this is EffectiveComposedList && !descendComposedContainers) {
            emptySequence()
        } else if (!configOriginOnly) {
            values.asSequence()
        } else {
            val vs = values
            val os = origins
            vs.indices.asSequence().filter { os[it] == CompositionOrigin.Config }.map { vs[it] }
        }
    is EffectiveAssociation ->
        if (this is EffectiveComposedMap && !descendComposedContainers) {
            emptySequence()
        } else {
            val withKeys = if (this is EffectiveComposedMap) descendComposedMapKeys else descendMapKeys
            val ks = keys
            val vs = values
            val os = if (configOriginOnly) origins else null
            vs.indices.asSequence().flatMap { i ->
                val v = vs[i]
                val origin = os?.get(i)
                when {
                    // A poisoned entry has no value, and its key is not a child either, since the entry has nothing
                    // below it.
                    v == null -> emptySequence()
                    origin != null && origin != CompositionOrigin.Config -> emptySequence()
                    withKeys -> sequenceOf(ks[i], v)
                    else -> sequenceOf(v)
                }
            }
        }
    is EffectiveContainerContribution ->
        if (projectContainerContribution) sequenceOf(project()) else emptySequence()
    is EffectiveRecord, is EffectivePrimitive, is EffectivePoison, is EffectiveDefaultsEntry -> emptySequence()
}
