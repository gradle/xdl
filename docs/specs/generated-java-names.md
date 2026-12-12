# Java names in the generated code (spec)

Status: normative, implemented, with the gaps of §8.

This document specifies how gradle/gradle's `xdl-plugins` (`platforms/dsl/xdl-plugins`) names
what it writes in Java. It covers the Java name of a schema name and the names that the generator
mints for its own code. It covers the constants of a `Symbol` set enum, the wrapper records of a
union, and the spelling of a reference to a type. It also lists the refusals that a name causes. The
shapes of the generated types are `platforms/dsl/docs/xdl/gradle-scripting-language.md` §9.3b, and
the doc comments of the generated Java are `docs/specs/xdls-doc-references.md` §5. The escape
function, `JavaNames.javaName` in `:xdl-conventions`, and its law are
`docs/specs/conventions-charter.md` §3.1.

The document gives each rule with its reason, and the alternatives that lost where the repository
records them. Where a declaration holds the details of a rule, the document names it and does not
restate it. Every declaration it names is in `xdl-plugins`, unless the text gives another
module. `JavaFileBuilder` and the renderers are in `JavaGenerator.kt`. The scenario files it names
are under `src/test/resources/codegen-scenarios/` in the module.

## 1. Compile or refuse

The generated Java compiles, and each name in it binds to the declaration that the registry
resolved. When the generator cannot write such Java for a schema, it refuses the schema. The refusal
is a `CodegenException`, located in the schema at the text that causes it.

The rule excludes two failures. The first is a javac error inside the generated sources, which names
code that the author did not write and cannot edit. The second is a name that binds to another type.
The code then compiles, and reads a value as the wrong type with no report. A reference that binds
to a nested wrapper in place of a top-level type is such a case (§6.2).

A refusal is the last resort. Before a refusal, the generator escapes a name (§2.1) or mints a name
that no schema can spell (§3). It maps a symbol (§4), moves an expression (§3.4) or qualifies a
reference (§6). It refuses only where Java has no spelling left (§7).

A refusal raised while a file is written is a `RenderFailure`, which `JavaGenerator.at` places in
the document of its declaration. The other refusals raise a `CodegenException` directly.
`PackageCaptureSweepSpec` checks the rule over a sweep of package names. Each of its probes
compiles, or fails with a located `CodegenException`. The code does not meet the rule in the cases
of §8.

## 2. Schema names and Java names

### 2.1 The escape

The structural keywords of the schema language are contextual (`README.md`, "Names And Keywords"),
so a legal schema name is not always a legal Java name. `record record { for: String }` is a valid
schema. The generator writes each schema name that becomes a Java identifier through
`JavaNames.javaName`, which appends `_` to a reserved name and to a name that ends in `_`. These
identifiers are:

- a type and its file, an accessor, and a type reference;
- the base of a minted field or local (§3.1);
- an enum constant, after its mapping (§4);
- a doc link.

| Schema | Java |
|---|---|
| `for` (a property) | `for_()` |
| `for_` (a property) | `for__()` |
| `record` (a record) | `interface record_`, in `record_.java` |
| `hashCode` (a property) | `hashCode_()` |
| `IntValue` (a record) | `interface IntValue_` (§5.3) |
| `foo` | `foo` |

Java requires a public type to be in a file of its name, so the file of an escaped type has the
escaped name (`JavaGenerator.fileOf`).

The qualified Java name of a facade is the package of its schema, unchanged, with the escaped simple
name. It is a function of the declaration's qualified name. `ReflectiveFacadeBinder` in
`xdl-runtime` computes the same function from the `QName` of an evaluated node, and no manifest maps
one to the other (`docs/specs/conventions-charter.md` §3.1).

The reserved set is one set for every position of a name, and does not hold the Kotlin keywords. The
reasons for both are in the doc comment of `JavaNames`.

### 2.2 The schema name where data is addressed

The generated code keeps the schema name wherever it addresses data. Schema names are written in a
configuration, and an evaluated node is keyed by them. Only the identifier that a reaction author
types changes. The places are:

- the key of a property's node: `node$.field("for")` and `node$.findField("for")`
  (`TypeRendering.property`);
- the `case` label of a union's `from`, which is the label of the branch
  (`docs/specs/union-branches.md` §2), as in `case "record" -> record_.from(node$, providers$);`;
- the symbol of an enum constant, which `toString()` returns and `from` switches on (§4);
- the name in the message of the `default` arm of a `from`, as in `unexpected Either branch`
  (`switchReturn`).

`mapping/java-names.yaml` holds an example of each.

### 2.3 The note on an escaped or mapped name

A generated type, accessor or enum constant can have a Java name that differs from its schema name.
It then has a doc line that names the schema name, such as ``/// xdl property `for`.`` or
``/// xdl symbol `reject-all`.`` (`escapeNote`). The line is a paragraph of the doc comment that the
schema's `///` text gives, and not a doc comment of its own (`docLines`).

```java
public interface Reserved extends Facade {
    /// The `for` property.
    ///
    /// xdl property `for`.
    Provider<String> for_();
    ...
}
```

### 2.4 Packages are checked, not escaped

The package of a schema is the package of its Java types, unchanged. Each of its segments must pass
`JavaNames.isLegalPackageSegment` (`docs/specs/conventions-charter.md` §3.1). The generator refuses
a segment that does not pass:

- in the package of a schema of the source set, at the segment
  (`JavaGenerator.validateSourcePackages`);
- in the package of a type that a facade references, at the reference
  (`JavaFileBuilder.validatePackage`).

A restricted type identifier, such as `var`, `record` or `sealed`, is a legal segment, so
`package var.record.sealed` generates.

The alternative, an escape of the segment in the way that a type name is escaped, lost. A package is
a name that the author chose and that other tools match on. A renamed package would be worse than a
refused generation (`JavaNames`). `errors/java-packages.yaml` holds the refusals, and a package of
restricted type identifiers.

## 3. Minted names

### 3.1 The `$` suffix

The generator mints names for its own code, which no schema declares. `MintedNames` spells each of
them, and each carries a `$`:

- `node$` and `providers$`, the parameters of a `from` and of an implementation's constructor;
- `<name>$`, the field of an implementation for a property whose Java name is `<name>`;
- `<name>$Value`, the local into which the constructor reads the value of that property;
- `n$`, `n1$`, `n2$` and so on, the parameters of nested element lambdas;
- `<Wrapper>$extract`, the method of §3.4;
- `Impl$`, the implementation class of §3.3.

In an expression, a simple name that can name a variable or a type names the variable, which
obscures the type (JLS 6.4.2 and 6.5.2). A minted variable with the name of a schema type would
obscure the type where it qualifies a call, as in `X.from(…)` or `X::from`. A schema type name may
be lowercase. With a plain field, `record dep` and a property `dep: dep` would give
`this.dep = dep.from(…)`, which reads the field. A qualified name does not escape it, since Java
reads its first segment in the same way. A property named `org` would obscure `org.app.Dep.from(…)`.

No identifier of the schema language contains a `$` (`README.md`, "Names And Keywords"), and JLS 3.8
keeps the `$` for mechanically generated source code. With the `$`, no minted name is the name of a
schema type, and no code checks for a collision.

The alternative suffix `_` lost. A name that ends in `_` is in the image of `JavaNames.javaName`.
With `_`, the field of a property `for` would be `for__`, the Java name of a schema type `for_`.

### 3.2 Who sees a minted name

No minted name but `Impl$` is visible outside the generated type. A parameter's name is not part of
a Java signature, and the fields, the method of §3.4 and the constructor of `Impl$` are private.
`Impl$` is public, since Java makes each member of an interface public, and it is not API (§3.3). No
accessor, type name, wrapper record, enum constant or branch label carries a `$`.

The names are in `xdl-plugins`, and not in `:xdl-conventions`, since the generator is the only
layer that spells them (`docs/specs/conventions-charter.md` §4). The details of a name, such as
where the `$` of a local stands, are at the members of `MintedNames`. `mapping/obscuring.yaml` holds
a schema type with the name of each minted variable. `MintedNamesSpec` checks that each minted name
carries a `$`, and that `JavaNames.javaName` does not change it.

### 3.3 The nested implementation `Impl$`

A constructible facade, the facade of a root, an extension or a record
(`platforms/dsl/docs/xdl/gradle-scripting-language.md` §9.3b), nests its implementation as
`final class Impl$`. The class is the last member of the interface, and its constructor is private.
A private member is accessible in the whole top-level type (JLS 6.6.1). The facade's static `from`
therefore builds the instance, and no code outside the facade can.

```java
public interface Dep extends Facade {
    Provider<String> group();

    static Dep from(ConfigurationNode node$, ProviderFactory providers$) {
        return new Dep.Impl$(node$, providers$);
    }

    final class Impl$ implements Dep {
        private final Provider<String> group$;

        private Impl$(ConfigurationNode node$, ProviderFactory providers$) { ... }

        @Override public Provider<String> group() { return group$; }
    }
}
```

The alternative, a top-level `DepImpl` in the facade's package, lost. A schema record named
`DepImpl` would collide with it, and no schema can spell `Dep.Impl$`.

The name of the class is a minted name, and not a plain name such as `Impl`. A plain name of a
nested type would join the reserved set of `JavaNames.javaName`, as the names of the wrapper records
do (§5.3). A schema type `Impl` would then become `Impl_`. A plain name would also hold the first
segment of a package `Impl` in each constructible facade. The generator would then refuse a
qualified spelling of a type of that package (§6.3). The class is not API, so it takes a name that
no schema can spell. A schema type `Impl` and a package `Impl` are then ordinary
(`mapping/java-names.yaml`). The wrapper records are API, the shapes a reaction matches on, so they
keep plain names (`JavaNames.GENERATED_NESTED_NAMES` in `:xdl-conventions`).

### 3.4 The value component and the moved extraction

A value record has one component, `value` (`MintedNames.VALUE_COMPONENT`), as in
`record Port(int value)` or `record ListValue(List<Dep> value)`. It is the only minted name with no
`$`, since its accessor `value()` is API, the accessor through which a reaction reads the value.

The field of the component is in scope in the record's body, the static `from` included (JLS 6.3).
There it obscures a schema type whose Java name is `value`, and the first segment of a qualified
name such as `value.pkg.Dep` (JLS 6.4.2). In the body, only the extraction of the `from` can name a
schema type (`valueRecordLines`). The extraction of a refinement reads a primitive. The extraction
of a union's wrapper can name the element of a list branch, the value of a map branch or the payload
of a foreign branch.

Where the component would obscure the extraction, the generator moves the extraction into a
`private static` method of the union, `<Wrapper>$extract` (`MintedNames.extractor`), which the
wrapper's `from` calls. The component is not in scope in the union's body, so the same expression
compiles there. No name changes, and the generator refuses nothing. A type named `value` in the
default package, and a package whose first segment is `value`, both generate.

```java
public sealed interface Choice permits Choice.ListValue, Choice.MapValue, Choice.IntValue {
    record ListValue(List<value> value) implements Choice {
        public static ListValue from(ConfigurationNode node$, ProviderFactory providers$) {
            return new ListValue(ListValue$extract(node$, providers$));
        }
    }

    private static List<value> ListValue$extract(ConfigurationNode node$, ProviderFactory providers$) {
        return node$.asList(n$ -> value.from(n$, providers$));
    }
    ...
}
```

Only a wrapper whose extraction the component would obscure gets a method. `JavaFileBuilder` writes
each spelling of a schema type, so it detects the case. `JavaFileBuilder.valueRecordPayload` reports
whether a spelling of the rendering has `value` as its first identifier (`MintedNames.obscuredBy`).

Two alternatives lost. A component with another name, such as `value$`, would change the accessor,
which is API. A qualified spelling of the type does not escape the component either. A type of the
default package has no qualified name, and a qualified name whose first segment is `value` is
obscured in the same way. The generator would have to refuse both.

A property named `value` is in a facade, and not in a value record. It keeps its accessor `value()`,
with the field `value$`. A schema type named `value` still holds the first segment of a qualified
name in the files of its package, as any type of the package does (§6.3). `mapping/obscuring.yaml`
holds the moved extractions.

## 4. The enum constants of a `Symbol` set refinement

### 4.1 The mapping

A `Symbol` set refinement, such as `type Mode = Symbol where it in [:a, :b]`, is a Java enum
(`platforms/dsl/docs/xdl/gradle-scripting-language.md` §9.3b). Each member is a constant, which
`EnumConstantNames.constantName` names. It drops a `-` and uppercases the letter after it, writes a
`.` as `_`, and then escapes the result with `JavaNames.javaName`. The steps and their order are at
`EnumConstantNames`.

| Symbol | Constant |
|---|---|
| `:reject-all` | `rejectAll` |
| `:a-1` | `a1` |
| `:a--b` | `aB` |
| `:a.b` | `a_b` |
| `:for` | `for_` |
| `:a.` | `a__` |
| `:plain` | `plain` |

A constant whose name differs from its symbol has the note of §2.3. `EnumConstantNamesSpec` checks
two laws over generated symbols. Each symbol maps to a legal Java identifier that is not reserved,
and a symbol with no `.` and no `-` maps as `JavaNames.javaName` maps it.

### 4.2 Mapped, not refused

The payload of a `Symbol` is an identifier extended with `.` and `-` (`README.md`, "Symbol"), as in
`:a-very-long-symbol` and `:libs.groovy.api`. A Java identifier admits neither character. The
mapping gives each symbol a constant, and the generator refuses no member for its spelling.

The alternative, a refusal of a member with a `.` or a `-`, lost. It would refuse a set that the
language accepts, for a name that is not data. The symbol is written in the configuration,
`toString()` returns it and `from` switches on it (§2.2). The constant is only a Java spelling, and
the generator refuses a schema only where Java has no spelling (§1).

### 4.3 Not injective, and the one refusal

The mapping is not injective. `:a.b` and `:a_b` both map to `a_b`, `:reject-all` and `:rejectAll`
both map to `rejectAll`, and `:a-b` and `:a--b` both map to `aB`. A rule for `_` that kept them
apart would make the common case unreadable (`EnumConstantNames`). Nothing is lost, since the symbol
stays the data (§4.2).

Two different members of one set that map to one constant are the only refusal of the mapping. The
generator refuses the later member, after the escape, on the Java name that javac reads
(`JavaGenerator.enumConstants`). Without the check, javac would reject a repeated constant in the
generated code (§1). A member written twice, as in `[:a, :b, :a]`, is one constant, at its first
occurrence (`JavaGenerator.enumMembers`). `errors/enum-members.yaml` holds the refusals.

### 4.4 Where the mapping is

The mapping is in `xdl-plugins`, and not in `:xdl-conventions`, since the generator is the only
layer that spells a constant (`docs/specs/conventions-charter.md` §4).

## 5. The wrapper records of a union

### 5.1 Their names

A union nests a wrapper record for each branch that it does not permit
(`platforms/dsl/docs/xdl/gradle-scripting-language.md` §9.3b, `NamedBranchCarrier`). The name of a
wrapper is:

- `<Kind>Value` for a primitive branch: `BoolValue`, `IntValue`, `FloatValue`, `StringValue` or
  `SymbolValue` (`JavaGenerator.primitiveWrapperName`);
- `ListValue` for the list branch, and `MapValue` for the map branch (`JavaGenerator.Shape`);
- `<Label>Value`, escaped by `JavaNames.javaName`, for a foreign named branch
  (`JavaGenerator.foreignWrapperName`).

A union has at most one branch of each primitive kind, one list branch and one map branch. The
labels of its named branches are distinct (`docs/specs/union-branches.md` §2). The escape is
injective, and the escape set holds the seven fixed names (§5.3). The wrappers of one union then
never share a name, and nothing checks them.

### 5.2 A foreign wrapper is named by its label

The name of a foreign wrapper comes from the label of the branch, and not from its Java type. The
label is what the union's `from` switches on, so a wrapper and its `case` arm read alike. With
`type AP = lib.Port`, the branch `AP` has the wrapper `U.APValue(lib.Port value)` and the arm
`case "AP"`.

### 5.3 The reserved wrapper names

The seven names that the language fixes are in the reserved set of `JavaNames.javaName`
(`JavaNames.GENERATED_NESTED_NAMES` in `:xdl-conventions`). A schema record named `IntValue` declares
`interface IntValue_`, and a union's body never reads it as its wrapper. A foreign wrapper name goes
through the escape too. A foreign record named `List` gets the wrapper `ListValue_`, and `ListValue`
stays the name of the list branch's wrapper. A union named `IntValue` is `IntValue_`, beside its
wrapper `IntValue`.

A foreign wrapper's name depends on the schema, so the reserved set cannot hold it. The files in
which the wrapper is in scope claim its name instead (§6.2).

### 5.4 A wrapper with the name of its union

Java forbids a member type to have the name of its enclosing type. A foreign wrapper can have the
name of its union, as `RecValue` does for the branch `Rec` of `type RecValue = Rec | Int`. The
generator refuses it at the branch (`JavaGenerator.claimWrappers`), and advises renaming the union
or the type that the branch names. `errors/union-branches.yaml` holds the refusal.

## 6. The spelling of a type reference

### 6.1 The claim table

Three functions of `JavaFileBuilder` spell a type name of the schema or the framework: `typeRef` for
a schema type, `wellKnown` for a framework or JDK type, and `selfRef` for the file's type. The first
two read one table of claims, which gives the package that each simple name stands for in the file.
The first claim of a name holds. A reference whose simple name another package holds is spelled
qualified. Any other reference is spelled by its simple name, with an import when its package is
another. The rule and its reason are at `JavaFileBuilder.claims` and `JavaFileBuilder.typeRef`.

Two kinds of claim come before the references:

- the framework and JDK types that the generated code spells by their simple names
  (`WELL_KNOWN_TYPES`): `Facade`, `RootFacade`, `ExtensionFacade` and `ConfigurationNode` of
  `org.gradle.api.xdl`, `Provider` and `ProviderFactory` of `org.gradle.api.provider`, and `List`
  and `Map` of `java.util`;
- the file's type, which replaces a framework claim of its name.

A schema record named `Provider` is then spelled `org.example.Provider` in each other file. In its
own file, the framework's `Provider` is spelled `org.gradle.api.provider.Provider`. A schema record
named `Facade` declares `public interface Facade extends org.gradle.api.xdl.Facade`. An import that
claimed nothing would let the schema type be imported over the framework type
(`mapping/java-names.yaml`). The supertypes of a declaration are spelled before its property types,
so a supertype claims its simple name first (`JavaGenerator.renderConstructible`).

The type of a property carries no list of imports beside it (`TypeRendering.PropertyRendering`).
Each name in it went through the table, which registered the import or spelled the name qualified.
A type of the default package (below) and the `java.lang` types of §8.1 are the exceptions.

The imports are sorted, so that a file is the same bytes at each run.

A type of the default package is spelled by its simple name, with no claim. Java has no import of
the default package, and no qualified name of a type in it. §8.3 states where this spelling binds to
another type.

### 6.2 A nested type shadows a top-level type

A nested type shadows each top-level type of its name in the body that declares it. It does so in
the body of each type that inherits it too (JLS 6.3 and 6.4.1). A wrapper record of a union shadows
in the union's body, and in the body of each branch that the union permits, which extends the union.
In a union with a foreign branch `Rec`, a bare `case "RecValue" -> RecValue.from(…)` would build the
wrapper of `Rec` in place of a top-level `RecValue`, and compile (§1).

Each file claims the wrappers that its type nests or inherits, before it holds a reference
(`JavaFileBuilder.claimWrapper`). A union's file claims its own (`JavaGenerator.claimWrappers`), and
a branch's file those of each union that permits it (`JavaGenerator.unionRefs`). `typeRef` then
spells a shadowed type qualified. `selfRef` spells the file's own type qualified when an inherited
wrapper shadows it.

A type of the default package has no qualified name. When a wrapper shadows it, the generator
refuses the schema, at the reference or at the declaration of a branch whose own name is shadowed.
`errors/union-branches.yaml` holds both refusals.

### 6.3 A qualified name and its captors

A qualified name escapes a claim or a shadow only while its first segment reads as a package. Java
reads a qualified name from the left. A type in scope with the name of the first segment comes
before the package (JLS 6.5.2 in an expression, JLS 6.5.4.1 in a type), and the rest of the name
then reads as members of that type. A qualified name is the longest spelling, and Java has no
spelling that names a package past a type in scope. The generator therefore refuses a qualified name
whose first segment a type in scope holds, and names that type, the captor.

`JavaFileBuilder.qualified` writes each qualified name of a file, and checks its first segment
against four captors:

1. a wrapper record that the union of the file nests (§5);
2. a wrapper record that the file's type inherits from a union (§6.2);
3. a top-level type of the file's package, the file's type included. Each type of the package is in
   scope in its files, whatever build compiled it (JLS 6.3). A type of a library schema in a split
   package counts too (`TypeRendering.Context.typeNamesIn`);
4. a type that the file imports. An import is in scope in the whole file, however late the file
   registers it. `JavaFileBuilder.build` therefore checks each qualified name against the final
   imports.

The nested `Impl$` holds no name that a schema can spell (§3.3). The component `value` holds its
name only in a value record's body, out of which the generator moves each expression that would name
it (§3.4). The `java.lang` types hold names too, and `qualified` does not check them (§8.2).

`errors/package-capture.yaml` holds a refusal for each captor, and one for a schema type named
`value`.

### 6.4 The advice of a refusal

The refusal of a captured first segment advises a rename, of a name that the author owns
(`JavaFileBuilder.Captor`):

| Captor | Package of the reference | Advice |
|---|---|---|
| a schema type of the file's package, or an imported schema type | a package of a schema | rename the type or the package segment |
| a schema type of the file's package, or an imported schema type | a framework or JDK package, such as `org.gradle.api.provider` | rename the type |
| an imported framework or JDK type | a package of a schema | rename the package segment |
| a wrapper of a primitive, list or map branch | a package of a schema | rename the package segment |
| a wrapper of a foreign branch | a package of a schema | rename the package segment, or the type that the branch names |

A wrapper's name ends in `Value` or `Value_`. It never holds `org` or `java`, the first segment of a
framework or JDK package.

## 7. The refusals about names

Each refusal is a `CodegenException` with the `file:line:column` of the text that causes it. The
contract of `Codegen.generate` lists each refusal of codegen. The refusals about names are:

| Refusal | Raised by | Located at | Scenarios |
|---|---|---|---|
| a package segment that Java refuses, in a schema of the source set (§2.4) | `JavaGenerator.validateSourcePackages` | the segment | `errors/java-packages.yaml` |
| a package segment that Java refuses, in the package of a referenced type (§2.4) | `JavaFileBuilder.validatePackage` | the reference | `errors/java-packages.yaml` |
| a qualified name whose first segment a type in scope holds (§6.3) | `JavaFileBuilder.qualified` and `JavaFileBuilder.build` | the reference, or the declaration's name | `errors/package-capture.yaml` |
| a type of the default package that a nested type shadows (§6.2) | `JavaFileBuilder.typeRef` and `JavaFileBuilder.selfRef` | the reference, or the declaration's name | `errors/union-branches.yaml` |
| a wrapper with the name of its union (§5.4) | `JavaGenerator.claimWrappers` | the branch | `errors/union-branches.yaml` |
| two members of a `Symbol` set that map to one constant (§4.3) | `JavaGenerator.enumConstants` | the later member | `errors/enum-members.yaml` |

These are refusals of codegen alone. The language accepts the schema, and Java cannot express it as
the generator writes it. A registry error is a rule of the language, which every tool that reads the
schema reports. Two other refusals of codegen are not about names. One is a root with the block name
of a bootstrap root (`Codegen.checkBootstrapBlockNamesAreFree`). The other is a facade with the path
of a plugin carrier (`Codegen.checkCarrierPathsAreFree`).

`PackageCaptureSweepSpec` crosses shapes of schema with package names, and checks §1 for each probe.
It asserts no verdict of a probe, since a refusal of a schema that would compile is a cost and not a
fault. Today two of its shapes reach no captor (the `TODO` of its `Shape`).

## 8. Where the code does not meet the rules today

### 8.1 `java.lang` names spelled by their simple names

The generated code spells some `java.lang` types by their simple names, outside the claim table:

- `Boolean`, `Integer` and `Double` as type arguments (`TypeRendering.boxed`);
- `Override` on each accessor of an implementation, on the `toString()` of an enum and on the
  `apply` of a plugin carrier;
- `IllegalStateException` in the `default` arm of a `from`.

Each file imports `java.lang` on demand (JLS 7.3), and a type of the file's package or a single-type
import shadows a type imported on demand (JLS 6.4.1). A schema type of such a name then takes the
place of the `java.lang` type, when it is in the file's package or the file imports and references
it. javac fails inside the generated sources, with no located refusal, against §1. For example,
`record Integer { x: Int }` gives `int cannot be converted to demo.Integer`. `String` is a reserved
name of the schema language (`README.md`, "Names And Keywords"), so no schema type takes its place.

The `TODO`s of this work are at `WELL_KNOWN_TYPES` and `TypeRendering.boxed`, in
`JavaGenerator.implLines`, `JavaGenerator.renderSymbolEnum` and `JavaGenerator.switchReturn`, and in
`CarrierGenerator.generate`.

### 8.2 A `java.lang` type as the first segment of a qualified name

A `java.lang` type is in scope in every file (JLS 7.3), so it holds the first segment of a qualified
name as the captors of §6.3 do. `JavaFileBuilder.qualified` does not check it. A type of
`package Math.util` spelled qualified gives Java that javac rejects, since `java.lang.Math` has no
member `util`. The `TODO` of `JavaFileBuilder.qualified` marks the work.

### 8.3 A reference in the default package beside an import

In a file of the default package, `JavaFileBuilder.typeRef` spells a type of that package by its
simple name and claims nothing (§6.1). A reference to a type of the same simple name in another
package, before or after it, imports that type. The import shadows the type of the default package
(JLS 6.4.1). The reference to the type of the default package then binds to the imported type, and
compiles, against §1. With `import lib`, a `record Dep` and the properties `p: lib.Dep` and
`d: Dep`, both accessors return `lib.Dep`. The `TODO` of `JavaFileBuilder.typeRef` marks the work.

### 8.4 A type of the carrier package as the first segment of a qualified name

A plugin carrier is in the package `xdl.generated.plugins` (`CarrierNaming.PACKAGE`). It spells
qualified the types of Gradle's API and of `org.gradle.api.xdl`, and each reaction class. A schema
of the source set can declare a type in that package, which is then in scope in the carrier
(JLS 6.3). A type named `org` holds the first segment of `org.gradle.api.Plugin`, as the captors of
§6.3 do, and `CarrierGenerator` does not check it. A `record org` in that package, beside a plugin
descriptor, gives Java that javac rejects with `cannot find symbol`. The `TODO` of
`CarrierGenerator.generate` marks the work.
