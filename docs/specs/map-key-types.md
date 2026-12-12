# Map key types (spec)

Status: normative, implemented. The limit of §1 is a limitation of the implementation, which the
`TODO` of `RegistryBuilder.checkMapKeyType` marks (§6).

This document specifies which types the key of a map type may have, and why the registry build
refuses the others. It names the parts of the implementation that depend on that limit. It also says
what the grammar of the configuration language leaves to the key type, and what lifting the limit
requires. The syntax of a map type and of a map literal is in the root `README.md`, "Map Types". How
defaults compose a map is in `docs/specs/composable-defaults-spec.md` §6.

The document gives each rule with its reason, and the alternative it was chosen over where the
repository records one. Where a declaration holds the details of a rule, the document names it.

## 1. The rule

The key type of a map type `[K: V]` must resolve to a primitive type, or to a refinement of one. The
primitive types are `Bool`, `Int`, `Float`, `String` and `Symbol`. A `Symbol` set refinement is such
a refinement. A transparent alias resolves to the type it names. So with `type Id = String`,
`[Id: Int]` is a map type, and with `type AR = Rec`, `[AR: Int]` is refused as `[Rec: Int]` is.

A record, a list, a map or a union as a key type is an R-class error of the registry build
(`docs/specs/defaults-as-typed-data.md` §0). A union is refused even when each of its branches is a
primitive. The error is located at the key type as written, and its message names the type as it
resolved:

```
map key type 'Rec' is not supported: a map key must be a primitive type (Bool, Int, Float, String, Symbol) or a refinement of one
```

`RegistryBuilder.checkMapKeyType` holds the rule. The build resolves a map type only in
`RegistryBuilder.resolveType`, so the check covers a map type at every position. These positions are
a property type, the type of an alias, a union branch, a list element, and a key or value of another
map. An alias is checked whether a property uses it or not. The check runs once for each map type,
at the build, and adds no work to an evaluation. The scenarios of
`libs/eval/src/jvmTest/resources/eval-scenarios/map-key-types.yaml` assert the rule.

A key written as a name that resolves to nothing draws its suggestions from the type aliases only
(`docs/specs/schema-registry.md` §5.2).

## 2. Why the build refuses a compound key

### 2.1 A limit of the implementation, not of the language

Every value of XDL has value semantics. A record, a list or a map could identify a map entry as a
primitive does. Nothing in the language rules out such a key. The limit comes from the
implementation, which reads a key as a primitive at the places of §3. So the message says that such
a key type "is not supported", and not that a map cannot have one.

### 2.2 At the build, not at an evaluation

The places of §3 read a key through an unconditional cast to `EffectivePrimitive`. A compound key
would fail there with a `ClassCastException`, during an evaluation and with no location in a
document. The registry build reports the limit instead, as an error located at the key type in the
schema. The alternative was a key type that builds and fails at the first evaluation of a map value.

The limit was chosen while the public exposure of the project was early. Keys stay on the types that
carry the value semantics of a primitive today, rather than on a key type that would fail at
evaluation.

### 2.3 No check at an evaluation

The evaluator does not check a key type again. The build refuses every compound key type, so every
key that an evaluation accepts is a primitive (§5). The casts of §3 then do not fail for a registry
that built. The rule leaves the work of an evaluation unchanged.

## 3. Where the implementation reads a key as a primitive

These places of `:xdl-eval` read a map key through an unconditional cast to `EffectivePrimitive`:

- the check of duplicate keys in a map literal, by `EvaluatorImpl.evaluateMap`, and in the map
  literal that an op record carries, by `EvaluatorImpl.evaluateMapLiteralEntries`. Both compare the
  `PrimitiveValue` of each key. So an identifier key collides with its quoted form, and two
  spellings of one number are one key (`README.md`, "Map Types");
- the check that the seed-setting op and the `put` of one op record do not name one key, by
  `EvaluatorImpl.parseMapOpRecord` (`docs/specs/composable-defaults-spec.md` §12.9);
- the literal of a key, written by `CompositionRendering.mapKeyLiteral` and by
  `EffectiveDefinitionDumper`. The dumper writes the keys of a map, and the names of a map of
  presets. The effective view writes its keys through `mapKeyLiteral`.

The modules that depend on `:xdl-eval` write a key through `mapKeyLiteral`, or cast it the same way.

In a message, the path of a poisoned leaf writes a key by its literal only when the key is a
primitive (`renderPoisonPath`). It writes any other key by its debug form.

The Java types generated for a map assume the limit too. The arity of a generated `from` does not
count the key type of a map (`TypeRendering.needsProviders` in `xdl-plugins`). A primitive or
a refinement key reaches no record. With a record key, a `from` that takes only the node would call
the `from` of a record, which takes a `ProviderFactory`. The type generated for a record also
compares by identity, not by value, so two equal record keys would be two keys of the generated
`Map`.

The fold of a map and the composition of defaults do not assume the limit. They compare keys by
`valueKey`, which compares any two values by their structure, and so does the comparison of two map
descriptors (`DescriptorEquality.kt`).

## 4. `default` at the key position

`checkMapKeyType` accepts the key type `default`. Where the type of a property carries it, the check
of the shapes of a quotation slot reports it, in `RegistryBuilder.resolvePropertyList`:

```
'default' may only be used as the element type of a list ('[default]') or the value type of a String-keyed map ('[String: default]'); found '[default: Int]'
```

This message names the two shapes of a quotation slot (`docs/specs/defaults-as-typed-data.md` §3.3
and `docs/specs/presets-spec.md` §2). It predates the limit of §1, and `checkMapKeyType` leaves the
case to it, so that its text is kept.

An alias that carries `default` as a key builds with no error when no property uses it. So does an
alias that carries `default` in another shape, such as `type M = [[default]]`. A key type
`[default]` is a list, and the check of §1 refuses it. The scenarios of
`default-rule-declaration-site.yaml`, beside `map-key-types.yaml`, assert the case of `default`.

## 5. The part of the grammar

The grammar of the configuration language sets no limit on a key. A key is a bare identifier or any
value, at every entry of a map literal (`README.md`, "Map Types"). The parser reads a later key as
it reads the first item after a `[` (`parseMapKey` in `:xdl-data`). At that item, the parser does not
know a list from a map yet.

Which keys a map accepts is decided by its key type. The evaluator reads each key against the key
type. A record, a list or a map written as a key is a C-class error, an error of the evaluation,
located at the key, whose message the root `README.md` gives ("Map Types"). The entry is dropped,
and the rest of the map literal is evaluated.

A key is read the same way at every position, so the grammar needs no change when the type system
accepts a compound key. A map that the effective view writes as a literal also parses again
(`docs/specs/composable-defaults-spec.md` §6.2). The alternatives refused a compound key in the
grammar, at the later entries only or at every entry. Such a key was then a syntax error, and the
grammar would have to change again when a key type accepts it.

## 6. Lifting the limit

The `TODO` of `RegistryBuilder.checkMapKeyType` marks the work. Lifting the limit requires:

- the checks of duplicate keys and of the seed and the `put` of an op record (§3) to compare keys by
  value, as `valueKey` does;
- a literal for a compound key, in `CompositionRendering.mapKeyLiteral`, in
  `EffectiveDefinitionDumper`, in the path of a poisoned leaf and in the modules that cast a key;
- the generated Java to count the key type of a map in the arity of a `from`, which the `TODO` of
  `TypeRendering.needsProviders` in `xdl-plugins` marks, and to compare a generated record by
  value;
- then a check of §1 that admits a record, a list and a map. The key type `default` stays with the
  check of §4.

The grammar needs no change (§5), and neither do the fold of a map and the composition of defaults
(§3).
