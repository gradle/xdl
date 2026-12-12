# Code comment style

In this file we collect the rules for code comments in the XDL repository. A person or an agent who writes a comment follows the rules. Two sources inspired them: George Orwell's 1946 essay "Politics and the English Language", and ASD-STE100, Simplified Technical English. ASD-STE100 is the controlled language of aerospace maintenance documentation.

## Terms

In this file:

- a *comment* is any code comment, doc comments included;
- a *doc comment* is a KDoc, a Javadoc, or a JEP 467 Markdown doc comment (`///` lines) of the generated Java;
- an *XDL doc comment* is a documentation comment of the XDL languages, written in `///` lines;
- the *summary* is the first sentence of a doc comment or an XDL doc comment;
- a *spec* is a design document: a file in `docs/specs/` or in `platforms/dsl/docs/xdl/` of gradle/gradle, or the root `README.md`, which is the language spec. In a test, a Kotest test class is a test class, as the Terms below define it, and not a spec;
- a *user-facing API* is an API that users program against, one of those that rule 23.1 lists;
- a *user-facing schema* is a schema that its users read as an API, one that rule 23.1 names;
- a *test class* is a class of tests, such as `PrimitiveKindNamesSpec`;
- a *consumer* of a declaration is what uses it (rule 10.3). It can be a declaration, a test, a test resource, a module, a feature that a module builds, a skill, a script or a workflow;
- the *reader* of a comment is a maintainer who knows the programming language of the file and its tools. They read the comment beside its code, and can open the specs and the declarations it names. They know the terms of the XDL languages that the root `README.md` defines. They do not know the history of the code, the plans, or what its author had in mind. The reader of a doc comment of a user-facing API, or of an XDL doc comment of a user-facing schema, is its user (rule 23).

## Scope

The rules are for the comments in every file of the repository. These files include the Kotlin and Java sources, the build logic, the tree-sitter grammars and queries, the editor packages and the scripts. These files also include the CI workflows, the YAML test scenarios, and the `.xdls` and `.xdl` files. The rules also cover the doc comments of the Java that `xdl-plugins` of gradle/gradle generates, through the text they come from, where that text is in scope (rule 24). In the `.xdls` and `.xdl` files, the `//` comments are in scope. So are the XDL doc comments of the files that we ship or use for teaching. These include the Gradle bootstrap schema, the skill examples and their copies.

Out of scope:

- every comment that is test input or expected test output, in any language, except in a copy of a skill example. These include the comments inside the input or the expected output of a scenario, and in the source strings of a test. They also include the comments of a test resource that a test reads as its input or its expected output, such as a `.xdl` file, and of the golden cases of the playground. A `#` comment of a YAML scenario file, outside its input and its expected output, is in scope;
- the files that a tool generates, except the doc comments of the Java that `xdl-plugins` generates. These include the `src/parser.c`, `src/grammar.json` and `src/node-types.json` of each tree-sitter grammar, and its corpus files in `test/corpus/from-*-goldens/`;
- the docstrings of the Emacs Lisp functions, which follow the conventions of Emacs that `checkdoc` checks;
- test names, such as `test("the bridge maps each AST kind...")`, which are names and not comments;
- the messages that the code prints, such as an error message, which are strings and not comments. The `message` of a Kotlin `@Deprecated` annotation is in scope (rule 20.3);
- prose documents, such as `README.md`, the specs under `docs/` and the instructions for agents, except for what rules 8.1 and 8.3 ask of them;
- the text that an agent reads and acts on: the skills under `agents/skills/`, and the tasks, the workspaces and the patch of the direct-edit variant of `:edit-planner-eval`. Their text is not a comment. When it is changed, what an agent does is changed too, so a change to it is a change to the behavior;
- text written into the files of our users, such as the `// TODO` in the code of the "Add Reaction" action of the language server. The doc comments of the generated Java are the exception (rule 24);
- text in a string of the main sources that a program shows as the content of a file, such as a sample. It is code, and a change to it is a change to the code. The fixed text of the doc comments that `xdl-plugins` generates is the exception (rule 24).

## How the rules apply

The rules are in four groups: what to write, how to write a sentence, doc comments, and the structure of a file. Each rule is one subject. Its checks are numbered inside it, such as rule 6.3. Each check has its reason and an example, in the check or in the opening of its rule. A rule with one check, and the opening of a rule, are cited by the rule's number, such as rule 24. The rules of the doc comment group are for Kotlin and Java. Rules 17, 18 and 19 are also for the XDL doc comments in scope, and rule 21.2 for the files it names. Rules 23.1 and 23.2 are also for a user-facing schema. Rule 24 gives the rules of an XDL doc comment that the generator writes into Java. The `context` blocks of rule 25 are for Kotest. The other rules are for every comment.

Two things hold for every rule:

- The reader is thinking about the code, not about the prose. Write a comment so that the reader understands it on the first reading. When a rule of how to write a sentence (rules 11 to 15) makes that harder, break it for that sentence. Rule 16 is not among them, since a second term for one concept changes what the reader understands, not only how the sentence reads. A break is a choice a reviewer can question. Examples are a sentence of 26 to 30 words whose split would separate a term from its definition, or a condition from what it conditions. No sentence has more than 30 words. The other rules are not broken.
- Do not get around a rule with a substitute. "The root body solely" is "only the root body" (rule 13.1). "Upon config's descriptor joining" is "when config's descriptor joins" (rule 13.1). "Its map twin" or "its `[K: V]` counterpart" is "the same for a map" (rules 13.1 and 13.4). The reader reads the substitute as the word it stands for, and a reviewer reads it as avoidance.

## The rules

What to write:

1. [Say in the code what the code can say](#1-say-in-the-code-what-the-code-can-say)
2. [Explain why, not what](#2-explain-why-not-what)
3. [Describe the code as it is, in the present tense](#3-describe-the-code-as-it-is-in-the-present-tense)
4. [Give the reason for a choice, and mark a rejected alternative with `Deliberate:`](#4-give-the-reason-for-a-choice-and-mark-a-rejected-alternative-with-deliberate)
5. [Give a suppression or an opt-in its reason, and narrow it](#5-give-a-suppression-or-an-opt-in-its-reason-and-narrow-it)
6. [Mark missing work with a TODO, and delete commented-out code](#6-mark-missing-work-with-a-todo-and-delete-commented-out-code)
7. [A comment is true, or it is deleted](#7-a-comment-is-true-or-it-is-deleted)
8. [Give each fact one home](#8-give-each-fact-one-home)
9. [In a test, say what an input stands for and what the test asserts](#9-in-a-test-say-what-an-input-stands-for-and-what-the-test-asserts)
10. [Use only references that the reader can follow](#10-use-only-references-that-the-reader-can-follow)

How to write a sentence:

11. [Give a sentence one topic and at most 25 words](#11-give-a-sentence-one-topic-and-at-most-25-words)
12. [Name the actor, and give a thing only the verbs of what it does](#12-name-the-actor-and-give-a-thing-only-the-verbs-of-what-it-does)
13. [Use plain words](#13-use-plain-words)
14. [Do not emphasize, by vocabulary or by typography](#14-do-not-emphasize-by-vocabulary-or-by-typography)
15. [Use no dash, and no colon between two clauses](#15-use-no-dash-and-no-colon-between-two-clauses)
16. [Use one term per concept, and point at its definition](#16-use-one-term-per-concept-and-point-at-its-definition)

Doc comments:

17. [A doc comment stays on its declaration](#17-a-doc-comment-stays-on-its-declaration)
18. [The summary names the element, or what it does](#18-the-summary-names-the-element-or-what-it-does)
19. [Use markup only for code and for structure](#19-use-markup-only-for-code-and-for-structure)
20. [Use no tag but `@throws`, `@deprecated`, `{@inheritDoc}` and `@since`](#20-use-no-tag-but-throws-deprecated-inheritdoc-and-since)
21. [Document the role of a type and of a file](#21-document-the-role-of-a-type-and-of-a-file)
22. [Document a member outside a user-facing API only for what its declaration does not say](#22-document-a-member-outside-a-user-facing-api-only-for-what-its-declaration-does-not-say)
23. [Document a user-facing API, schema or command line for its users](#23-document-a-user-facing-api-schema-or-command-line-for-its-users)
24. [Take a generated Java doc comment from its schema](#24-take-a-generated-java-doc-comment-from-its-schema)

Structure of a file:

25. [Put sections in the code](#25-put-sections-in-the-code)
26. [Lay out the lines of a comment](#26-lay-out-the-lines-of-a-comment)

## What to write

### 1. Say in the code what the code can say

A comment says only what the code cannot say. Rule 2.1 lists the exceptions, comments that a rule requires although the code says what they say. The compiler and the tests check the code, so what the code says stays true when the code changes. Nothing checks a comment. A comment does not make up for code that does not say what it can.

**1.1** Before you write a comment, ask what it would say. When it would say what something is or does, and the code can say it, put that into the code instead. When it would say why, write the comment (rule 2.1).

Each of these comments is a sign that the code can say it:

| A comment that | The code says it with |
|---|---|
| says what a literal means | a named constant |
| says what a variable, a property or a function holds or does | a name that says it |
| explains a condition or an expression | a function whose name says it |
| labels a part of a function | a function for each part (rule 1.2) |
| explains an argument at a call site | a named argument (in Java, or in Kotlin at a call to a Java method, a `/* name = */` label before a literal argument), or an enum in place of a `Boolean` parameter |
| states which values are allowed | a type that holds the constraint, where the language or the codebase has one |
| explains how an unusual construct works | the idiomatic construct, or a comment that says why it is not used (rule 4.1) |

A literal whose meaning is not clear where it is used, a magic number or a magic string, gets a named constant. With a name, the meaning is in the code. A value that is used in several places is then changed in one place only. A literal whose meaning is clear where it is used can stay a literal. Examples are 0 or 1 as a first index or a step, the text of a message, or an expected value in a test. A constant whose name says its meaning has a doc comment only for its contract or its reason, such as a unit or a source.

```kotlin
// Bad: the meaning of a number is in a comment.
if (depth > 512) fail("nesting depth exceeds 512") // 512 is the maximum nesting depth.

// Good: the meaning is in the name, and the intent is in the doc comment of the constant.
/**
 * The nesting depth [JsonParser.enterContainer] accepts. RFC 8259 §9 permits a limit on nesting depth.
 *
 * Deliberate: the parser rejects a deeper document with a [JsonParseException] and not with a
 * `StackOverflowError`. The failure contract is at [Json.parse]. A value that [Json.render] writes parses back
 * only when it is nested at most this deep.
 */
private const val MAX_DEPTH = 512

if (depth > MAX_DEPTH) fail("nesting depth exceeds $MAX_DEPTH")

// Bad: a magic string, which must be the same where the schemas are packed and where they are read.
File(resourcesDir, "META-INF/xdl/${schema.documentName}")

// Good: one named constant for both places.
File(resourcesDir, "$PACKED_ROOT/${schema.documentName}")
```

When you cannot write a clear comment for some code, the difficulty is often in the code. Look at the code before you work more on the comment.

```kotlin
// Bad: a complex condition is explained in a comment.
// The scope must have every target trait, and be one of the target scopes, if there are any.
if (ext.targetTraits.all { it in scope.traits } && (ext.targetScopes.isEmpty() || scope in ext.targetScopes)) {
    applicable += ext
}

// Good: the condition has a name, and its doc comment points at the rule.
if (isApplicable(ext, scope)) applicable += ext

/**
 * Whether [ext] applies to [scope], by the rule of `docs/specs/extension-targets.md` §2.3. It does not read
 * [ExtensibleScope.closed], and its callers pass only extensible scopes (§3.3).
 */
private fun isApplicable(ext: ResolvedExtension, scope: ExtensibleScope): Boolean
```

**1.2** Give the steps of an algorithm a function each, or a heading each. Split an algorithm with several steps into functions, one for each step, when each step can be named for what it does. The reader then need not read the body of each step. The steps are sometimes better kept together, for example because they share many local variables or because the function is on a hot path. Then give each step a heading comment instead:

- The heading is a name, short like a function name. A heading names a step of several statements, and does not repeat the name of the variable or call under it. When the reader needs the why of a step, the why goes on the lines after the heading.
- Number the steps only when their order matters.
- When a spec defines the algorithm, use the names and the numbers of the spec. Give the reference to the spec once, in the doc comment of the function. A heading with the spec's number and name stays, also over one statement or over a name it repeats.
- When the code runs a step out of the spec's order, its heading keeps the spec's number and name, and says where the step runs. The why, when there is one, goes on the lines after the heading.
- When the code runs one step in parts, at different places, each part has a heading with the spec's number and name. The heading also names the part, and says where it runs.

Numbered headings may also mark the steps of one long test.

When the steps are kept together on a hot path, say why in a comment that names the alternative, a function per step. That comment starts with `Deliberate:` (rules 4.1 and 4.2). Rule 21.3 excludes a list of the steps in the doc comment of a type.

```kotlin
/** The value of one list cell, by the steps of `docs/specs/composable-defaults-spec.md` §5.1. */
fun foldList(...): ... {
    // 1. Window
    ...
    // 2. Seed
    ...
    // 3. Prepends / appends
    // This step takes prepends from the highest level down and appends from the lowest up, so that the
    // highest-priority payload is outermost.
    ...
}
```

### 2. Explain why, not what

Content that the reader already has is noise in a comment. The reader has what the code says, the idioms it is written in, and what follows from the code and the comment.

**2.1** In a comment, explain the intent: why, not what. What is done is visible in the code, but why it is done this way is not. When the content of a comment is already in the code, the comment is noise. Time is lost when it is read. It can become wrong when the code is changed and the comment is not.

The code that counts is what the reader sees beside the comment:

- for a line comment, the statement under it and the function around it;
- for a doc comment, the declaration it documents and a body of a few lines;
- every name there, of a variable, a test, a scenario, a region or a file;
- the input and the expected output of a test.

A fact that only a caller shows, such as which token is current when a function starts, is not in that code. Before you delete a comment as noise, check that the code there shows its fact. When it does not, keep the fact. A precondition goes in the doc comment of the function (rule 22.1).

Read a comment sentence by sentence. A sentence that the reader could write from only that code is deleted, also beside a sentence that carries a fact. This holds also in a comment that a rule requires. The summary of a doc comment or an XDL doc comment is the exception that the paragraph after the examples gives. The form that a `toString` states is a second exception (rule 22.2). A heading with a spec's number is a third (rule 1.2). The effect sentence that rule 18 keeps for a caller is a fourth. A `@throws` tag of rule 20.2 is a fifth. A doc comment of a user-facing API, which rule 23.1 requires, is a sixth. A sentence that a pointer or a TODO of the same comment refers to stays. A cut that would leave a claim that does not always hold cuts the claim too, or keeps the sentence whole (rule 7.2).

Other content that can be given with the intent:

- a constraint or an invariant;
- a consequence that is not obvious (rule 2.2);
- an alternative that was rejected, and why, under `Deliberate:` (rule 4.2);
- a reference to the spec section for the code.

```kotlin
// Bad: the content of the comment is already in the code.
// Skip the commas.
skipCommas()

// Good: the intent is given.
// Commas are optional here, to match the configuration language.
skipCommas()

// Bad: the comment is deleted as noise, but nothing in the function says which token is current.
private fun parseListOrMap(): Value {
    val open = advance()

// Good: the precondition, which only the caller shows, is in the doc comment.
/** The list or map whose `[` is the current token. */
private fun parseListOrMap(): Value {
    val open = advance()

// Bad: the second half of the summary is the body in words.
/** The noun after a count of contributions to a composed value, singular only when [count] is 1. */
fun contributionWord(count: Int): String = if (count == 1) "contribution" else "contributions"

// Good: only what the body does not say.
/** The noun after a count of contributions to a composed value. */
fun contributionWord(count: Int): String = if (count == 1) "contribution" else "contributions"
```

A doc comment is different. In it, the role of a type and the contract of a member are given (rules 21.3, 22.1, 23.1 and 23.2). They are not visible in the code either, so they are not noise. A summary (rule 18) may say what the name says, when the rest of the doc comment says what the code does not. A doc comment or an XDL doc comment that is only a summary follows this check like any comment. It says what the name and the types do not say, or it is left out, unless rule 21.2, 23.1 or 24 requires it.

```kotlin
// Bad: a doc comment that is only a summary, and says only what the name and the types say.
/** Whether [ext] applies to [scope]. */
private fun isApplicable(ext: ResolvedExtension, scope: ExtensibleScope): Boolean

// Good: the summary says what the name says, and the doc comment says more.
/**
 * Whether [ext] applies to [scope], by the rule of `docs/specs/extension-targets.md` §2.3. It does not read
 * [ExtensibleScope.closed], and its callers pass only extensible scopes (§3.3).
 */
private fun isApplicable(ext: ResolvedExtension, scope: ExtensibleScope): Boolean
```

**2.2** Write a consequence only when the reader cannot derive it from the fact and the code. Do not end a sentence in "..., so X" when X is what the reader would conclude from the sentence anyway. When X is the fact the comment exists for, state it first, with its reason after it: "X, since ...". A sentence that starts with "So" is the same tail, split off. Where X is an example of the rule just stated, write "For example, X". "So is X", "So are X" and "So does X", meaning that X is or does the same, are not the tail. A consequence that the reader derives anyway adds a clause to read and nothing to know. A "..., so X" tail on sentence after sentence of a file is written out of habit, whatever each X is worth.

```kotlin
// Bad: the consequence follows from the fact.
// Commas are optional here, to match the configuration language, so an author can leave a comma out.
skipCommas()

// Good: the fact and its reason.
// Commas are optional here, to match the configuration language.
skipCommas()
```

**2.3** Do not comment idiomatic code (rule 4.1). The reader knows the idiom, so the comment is noise. An empty branch of a condition or a `catch` takes a comment that says why nothing is done, since the reader may otherwise take it for a missing statement. The comment does not restate the condition.

```kotlin
// Bad: idiomatic code is explained in a comment.
// Return null when the block has no single name.
val head = block.soleName ?: return null

// Good: no comment, since the reader knows the idiom.
val head = block.soleName ?: return null
```

**2.4** Do not explain what a feature of a language, a library or a tool does, when the documentation of the feature explains it. Examples are what isolated projects forbid and what a Gradle property sets. The reader knows the tools of the file, or looks them up. Say why this code uses the feature. A clause on what the feature does stays only when the reason depends on it. It then holds only the part of the behavior that the reason depends on.

```properties
# Bad: the comment explains what the property does.
# This property makes Gradle enforce isolated projects. A build that includes this build runs it with isolated
# projects. With the property here, a change that is not compatible with them fails this build first.
org.gradle.unsafe.isolated-projects=true

# Good: only why this build sets it.
# A build that includes this build runs it with isolated projects. With the property here, a change that is not
# compatible with them fails this build first.
org.gradle.unsafe.isolated-projects=true
```

### 3. Describe the code as it is, in the present tense

**3.1** Describe the code as it is, in the present tense. Say what it is and does now, not what it was, what was replaced, or what it will do. A TODO is the exception, since it says what work is still to do (rule 6.1). A measurement (rule 4.3) is also an exception, since it is an event, reported in the past tense. The reader reads the code as it is now. A sentence about an earlier state describes code that the reader cannot see. The history is in the commit messages. An alternative that was rejected can still be given, with why (rule 4.2).

```kotlin
// Bad: the comment tells the history of the code.
/**
 * The client used to write degraded results to standard output as `{"format": N, "error": ...}` objects.
 * Now the server refuses the request instead.
 */
fun main(args: Array<String>)

// Good: the comment says what the code does now.
/**
 * ... Every failure is [EXIT_TOOLING], with one reason on standard error
 * ([Validator.fail]) and nothing on standard output. ...
 */
fun main(args: Array<String>)
```

### 4. Give the reason for a choice, and mark a rejected alternative with `Deliberate:`

The reason for a choice against an alternative is not in the code. Without it, a maintainer can undo the choice by mistake.

**4.1** Say why code that is not idiomatic stays as it is. Code is idiomatic when it is written the way the language's standard library and its published conventions write it, such as the Kotlin coding conventions. Code is also idiomatic when it is written the way the repository already writes the same thing. The reason for such a pattern, where it departs from the language's conventions, is written once, at the declaration the pattern is built on (rule 8.1). When code is not idiomatic, say why, so that nobody makes it idiomatic by mistake. If there is no reason, make it idiomatic (rule 1.1). When code must stay complex, for example for performance, say why in a comment, so that nobody simplifies it by mistake. When such a comment names the construct or the form that the code does not take, rule 4.2 gives its form.

```kotlin
// Bad: the code is not idiomatic, and nothing says why.
/** The handler for each prose character in [walk], with the number of characters used as its result. */
fun interface OnProse {
    fun accept(index: Int, end: Int, lineStart: Boolean, precedingBackslashes: Int): Int
}

// Good: the role is given, then why the code is not idiomatic.
/**
 * The handler for each prose character in [walk], with the number of characters used as its result.
 *
 * Deliberate: it is a `fun interface` and not a function type. With a generic `Function4`, the Kotlin compiler
 * would box each primitive argument on the JVM. [walk] calls the handler for each prose character of each doc
 * comment.
 */
fun interface OnProse {
    fun accept(index: Int, end: Int, lineStart: Boolean, precedingBackslashes: Int): Int
}
```

**4.2** A comment starts with `Deliberate:` when it names an alternative that the code does not take, and says why. The alternative is the idiomatic construct or a simpler form (rule 4.1), or another behavior. An alternative named in passing, such as "computed in the constructor, not lazily" followed by its reason, is a `Deliberate:` too. It moves to a paragraph of its own. So is an alternative stated as a counterfactual, as in "Read as another character, the `:` would leave the cursor at the name position". A contrast that only says which of two things the code reads or gives, with no choice of design behind it, takes no label, also when a reason follows. A why that names no alternative is an ordinary why-comment (rule 2.1), with no label. A counterfactual that only states what would fail without the code names no other design. It is such a why-comment and takes no label, as in "Without the lock, two writers would interleave their lines". An alternative that the comment only implies, and does not name, takes no label either, as in "One test asserts both halves, since ...". A choice against a named alternative whose reason is not recorded still takes the label, and says that its reason is not recorded (rule 7.1), as in "Deliberate: a copy, not a dependency. Its reason is not recorded." The label shows that the alternative is known.

After the label, name the alternative and give the reason, or point at its home (rule 8.1). The home of the reason can be any place that rules 8.1 and 10.1 allow. With the alternative named at the code, nobody changes the choice back by mistake. The label starts the comment, or a paragraph of its own. A comment that names several rejected alternatives gives each a `Deliberate:` paragraph of its own. In a line comment, a paragraph of its own is set off by an empty comment line, a line with only `//` or `#`. A `Deliberate:` about a step of rule 1.2 is set off from the heading of the step in the same way. In KDoc, it follows an empty ` *` line. In a Javadoc, it begins `<p>Deliberate:`. The `<p>` is the paragraph break of rule 19 and not part of the label.

```kotlin
// Bad: the choice is not marked, and neither the alternative nor the reason is given.
// When two puts for one map key are in conflict, the composition poisons only the conflicting leaf.

// Good: the choice is marked, with the alternative it rejects and a pointer at the home of its reason.
// Deliberate: when two puts for one map key are in conflict, the composition poisons only the conflicting
// leaf, and not the whole map. See `docs/specs/composable-defaults-spec.md` §6.4.
```

**4.3** Give a measured reason with its measurement. When the reason of a choice is a measurement, give the figure with what was measured and how, so that it can be measured again. Record enough to repeat it: the input, the platform where the figure depends on it, and the method. The method may be the benchmark or the test that measured the figure, such as `PresetBenchmark` in `:benchmark` (rule 10.3). Write nothing that the measurement did not record, and cite no report outside the repository for the figure, since the reader cannot repeat it from there. A figure from a measurement that was not recorded is kept with "(measurement not recorded)" beside it. A claim about what an optimizer, such as the just-in-time compiler, does with the code is kept with "(measurement not recorded)" when it was not checked. What the documentation of the language states, such as the boxing of a generic argument, is a fact and takes no note. A new comment makes such a claim only with its figure and its measurement. An example is an optimization of the just-in-time compiler. With the note, the reader can weigh the figure and knows it can be measured again. When only a part of the measurement was not recorded, the note names that part, such as "(platform not recorded)". When one measurement gives several figures, they are in one sentence with the note at its end, or each sentence has the note. A new comment gives only a figure whose measurement it records. A bound on work that follows from the code, such as linear time, is a fact that the code shows when the comment gives the steps it follows from. The comment then gives no measurement.

A claim of frequency, size or cost with no figure, such as "the most frequent check" or "the biggest cost", is a measurement too. When a profile or a benchmark made the claim and its figures were not recorded, it is kept with "(measurement not recorded)", as such a figure is. Any other such claim gets its figure and its measurement, or is replaced with a fact that the code shows, such as a count of call sites. When any other such claim is the reason of a `Deliberate:`, replace it with a fact that the code shows, or give the reason without the comparison. Do not leave the cost of the chosen form without its reason.

```kotlin
// Bad: a measured reason, with nothing that says how it was measured.
// The lexer sizes the list to an estimate of the token count, so that the builder doubles and copies its arrays
// fewer times. The lexer's token lists were the main source of `Object[]` growth and copying.
val tokens = TokenListBuilder(source.length / ESTIMATED_CHARS_PER_TOKEN)

// Good: a result of a measurement that was not recorded, kept with the note.
// The lexer sizes the list to an estimate of the token count, so that the builder doubles and copies its arrays
// fewer times. In a profile, the lexer's token lists were the main source of `Object[]` growth and copying
// (measurement not recorded).
val tokens = TokenListBuilder(source.length / ESTIMATED_CHARS_PER_TOKEN)

// Bad: a claim of frequency with no figure.
/**
 * Whether the current token is of [kind].
 *
 * Deliberate: it compares the stored ordinal, with no lookup of the [TokenKind] as in [peekKind]. It is the most
 * frequent kind check.
 */
private fun at(kind: TokenKind): Boolean = tokens.kindOrdinal(pos) == kind.ordinal

// Good: a fact that the code shows, in place of the claim.
/**
 * Whether the current token is of [kind].
 *
 * Deliberate: it compares the stored ordinal, with no lookup of the [TokenKind] as in [peekKind]. Most kind tests
 * written in the parser are calls to it.
 */
private fun at(kind: TokenKind): Boolean = tokens.kindOrdinal(pos) == kind.ordinal
```

### 5. Give a suppression or an opt-in its reason, and narrow it

**5.1** A `@Suppress`, `@SuppressWarnings` or `@OptIn` annotation always has a comment with the reason. So does any annotation or setting that turns off a warning, a lint or a test. Examples are a lint that is turned off, and a test that is disabled with no condition in its code. The comment says why the warning, the lint or the test does not apply there, or why the opt-in is required. When no reason is known, the comment states what the annotation or the setting covers, and that its reason is not recorded (rule 7.1). A suppression that turns off no warning has no reason to give, and is deleted. Without its reason, a reader cannot tell whether it is off on purpose or by mistake. A test that a condition in its code enables gives the reason in the name of the condition (rule 1.1). An annotation such as `@Volatile`, `@JvmField` or `@JvmStatic` gets a comment only under rules 2.1, 2.4 and 4.1, as other code does.

```kotlin
// Bad: no reason is given.
@Suppress("DEPRECATION")
val emptyModulesInfo = org.jetbrains.kotlin.incremental.IncrementalModuleInfo(
    rootDir.resolve("build"),
    emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(),
)

// Good: the reason is on the line above the suppression.
// Every compiler class bundled into the Kotlin plugin is deprecated for use outside it. The
// parameter of the service has this bundled class as its type.
@Suppress("DEPRECATION")
val emptyModulesInfo = org.jetbrains.kotlin.incremental.IncrementalModuleInfo(
    rootDir.resolve("build"),
    emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(),
)
```

**5.2** Narrow a suppression, with its reason beside it. The reason of a suppression or an opt-in is an implementation detail, so it is not in the doc comment, which is the member's contract. Narrow the suppression to the statement or expression that makes it necessary, inside the body, with the reason on the line above it. A narrow suppression turns off the warning only where it does not apply. In Java, the narrowest place inside a body is a local variable declaration. When the suppression must be on the declaration itself, the reason is a trailing comment on the annotation's line. Then nothing stands between the doc comment and its declaration (rule 17). A reason longer than one clause goes in a line comment on the line above the doc comment, as a TODO of a user-facing API does (rule 6.3). With no doc comment, it goes above the annotation.

```kotlin
// Bad: the suppression covers the function, its reason is in the doc comment, and a comment detaches the doc comment.
/**
 * The several cursors of a chain slot. Only [cursorsFor] writes a list into a slot, always an `ArrayList<PathNode>`.
 */
// See `chain` for the shapes of a slot.
@Suppress("UNCHECKED_CAST")
private fun cursorList(slot: Any): ArrayList<PathNode> = slot as ArrayList<PathNode>

// Good: the suppression is narrowed to the cast, with its reason above it.
/** The several cursors of a chain slot; see [chain]. */
private fun cursorList(slot: Any): ArrayList<PathNode> {
    // Only `cursorsFor` writes a list into a slot, always an `ArrayList<PathNode>`.
    @Suppress("UNCHECKED_CAST")
    return slot as ArrayList<PathNode>
}

// Good: the suppression must be on the declaration, so the reason is a trailing comment on it.
/** The provider of the `.gradle.xdl` scripts, which routes each script to its evaluation in [XdlApply]. */
@Suppress("unused") // Only a string in Gradle's `ScriptingLanguages` names this class.
internal class XdlScriptPluginFactory @Inject constructor(...) : ScriptPluginFactory
```

### 6. Mark missing work with a TODO, and delete commented-out code

**6.1** When an implementation is incomplete, mark it with a TODO comment, in the format of rule 6.2. Missing work is described only in a TODO, never in another form of comment. All the missing work is then found with one search for `TODO`. A comment at another place that states the present behavior may say "Today", and points at the TODO where rule 10.3 lets it name the place. The TODO is removed in the change in which the work is completed. When a part of the work depends on a decision that is still open, the TODO states only the other part. It states the present behavior in full, and claims no outcome for the decision. The present behavior may depend on the order in which the code processes its input. The mechanism and what it can cause then count as in full, when the doc comment of the mechanism holds the conditions. How a fix is done is such a decision until it is made. The TODO then states the work, and not the way. A choice between changing a behavior and keeping it with a reason gets no TODO until it is made (rule 7.1). A way to change a behavior that nobody has asked for is not missing work either, and gets no TODO. When the behavior is a choice, the way is the alternative that its `Deliberate:` states (rule 4.2). A note that asks for a decision is not a TODO. When the code or a spec states the contract that the behavior breaks, the TODO states the work. Otherwise the comment states the present behavior, and the choice is an open question of the spec section of its topic (rule 8.1), which the comment cites.

```kotlin
// Bad: missing work in another form of comment.
// Not supported yet: a record as a map key.

// Good: a TODO.
// TODO: Support a record as a map key.
```

A workaround for a bug in another project is incomplete work too. A workaround takes both labels, with its reason under `Deliberate:` (rule 4.2) and the condition for removing it in the TODO:

```kotlin
// Deliberate: this script registers the `IncrementalModuleInfoBuildService` of the Kotlin plugin, before
// the plugin registers it, with an empty modules-info. Kotlin/JS incremental compilation is not compatible
// with isolated projects (KT-80311). ...
//
// TODO(KT-80311): Remove this registration when JetBrains fixes the issue.
```

**6.2** A TODO is written in this format:

```kotlin
// TODO(gradle/xdl#123): Support a record as a map key.
// TODO: Support a record as a map key.
```

- `TODO` in capital letters.
- The reference of the issue for the missing work, in parentheses. It has the `org/repo#123` form, such as `gradle/gradle#456`, or is the id of an issue in another tracker, such as `KT-80311`. Cite the issue when there is one; opening one is optional.
- A colon and a short description of what is missing, written as a sentence, with a capital letter first and a period at the end.
- No other marker: no `FIXME`, `XXX` or `HACK`.

The description may go on with a sentence that starts with "Today", for the present behavior. That sentence may end in the consequence that the user sees, which is why the work is wanted. The code does not show that consequence, and rule 2.2 does not bar it.

With one format, technical debt is easier to measure and to address. An item with an issue is linked to the place where it can be discussed and planned.

```kotlin
// Bad: another marker, and no sentence.
// FIXME records as map keys

// Good: the format.
// TODO(gradle/xdl#123): Support a record as a map key.
```

**6.3** Put a TODO at the code it is about. Each place where the work is done has its own TODO, also when several places share one piece of work. An issue, when there is one, links them. A defect that breaks the contract of another member is the exception. Its TODO is in the doc comment of that member, and the code to change points at it (the next paragraphs).

A TODO about the contract of a member, a behavior that its callers see and that is to change, goes in its doc comment. In a user-facing API or schema, it is a line comment on the line above the doc comment or the XDL doc comment instead. The doc comment or the XDL doc comment below the TODO states the present behavior, which is the contract today (rule 23.2). A TODO about the implementation goes in the body, at the code to change. The writer of a call reads the doc comment of the member, and the maintainer who changes the code reads the body. The command line of a program is the contract of its `main`. A behavior that its user sees and that is to change is stated in the doc comment of `main`. When the fix is elsewhere, the TODO goes at the fix, and `main` points at it. In a doc comment, a TODO is a paragraph of its own, as `Deliberate:` is (rule 4.2). It comes before the block tags, such as `@throws`, since KDoc reads the text after a tag as part of that tag. When the member is an override, the TODO goes in a doc comment of its own, whose summary states how the override narrows the contract today (rule 22.2).

Sometimes the work could be done at several places, such as two members of one file, and none is chosen. The TODO then goes in the doc comment of the member whose contract the defect breaks, and not at each possible place. A defect can be in a private helper and show in the output of a public member of the same file. The TODO then goes in the doc comment of the public member, and the helper points at it. When the defects of several private helpers show in one public member, its doc comment holds one TODO paragraph for each defect. Each helper points at its paragraph. When the public member is a pair of overloads, each overload that shows a defect carries its own TODO. Each helper then points at the overload it serves. A private member can plan the behavior that the defect breaks, while the public member passes its result on unchanged. The TODO then goes in the doc comment of that private member, since the defect breaks its contract. Several readers can take a defect from one function, and the fix could change the function or each reader. The TODO then goes in that function's doc comment, and the readers point at it. A TODO of a defect at one branch of a long function may sit at that branch, when the doc comment states the present behavior and points at it. When the defect is in the callers and breaks the contract of a callee in another module, the TODO goes at each call. A TODO at a test that asserts the present behavior says how the test changes when the work is done. A TODO goes at a test only when the change to the test is certain. A TODO for a test that does not exist yet goes at the top of the body of the test class that would hold it. A TODO for a case of a data-driven test, added as an entry of its inputs, goes at the declaration of those inputs. A TODO that turns a test into a test of another case stays at that test.

```kotlin
// Good: a TODO about the contract, a behavior that the callers see, in the doc comment.
/**
 * One past the highest manifest version under [dir], or 1 when there is none.
 *
 * TODO: Stop wrapping past `Int.MAX_VALUE`. Today a highest version of `Int.MAX_VALUE` gives
 * `Int.MIN_VALUE`, so every later manifest has a name that the version pattern does not match.
 */
fun nextVersion(dir: File): Int = latestVersion(dir) + 1

// Good: a TODO about the implementation, in the body, at the code to change.
// ...
//
// TODO: Stop cutting a version outside `Int`'s range. Today `intOrNull` cuts an integer outside `Int`'s range
// to its low 32 bits. With a `FORMAT_VERSION` of 9, `4294967305` and `-4294967287` pass the gate, and the gate
// reports `4294967306` as version 10.
val version = json.objOrNull()?.get(UniverseKeys.FORMAT_VERSION)?.intOrNull()
```

**6.4** Commented-out code is deleted, since Git keeps the history. Work that is still to do is a TODO (rule 6.1).

```kotlin
// Bad: commented-out code.
// val tokens = ArrayList<Token>()
val tokens = TokenListBuilder(source.length / ESTIMATED_CHARS_PER_TOKEN)

// Good: the old line is deleted, and Git keeps it.
val tokens = TokenListBuilder(source.length / ESTIMATED_CHARS_PER_TOKEN)
```

### 7. A comment is true, or it is deleted

The purpose of a comment is to remove confusion, never to cause it.

**7.1** A comment that is ambiguous, incomplete, out of date or wrong is worse than no comment. So is a reference that the reader cannot follow (rule 10.1). Correct such a comment, or delete it.

When you change a comment, rewrite it for the intent rather than patch its words. The old comment is a claim, not a source. Check each of its statements against the code and the spec before you keep it. Follow each reference it cites before you cite it. A wrong statement copied into a better sentence is still wrong. When the reason of a comment is false, the comment states what the code does, where the code does not show it (rule 2.1). It gives a new reason only when the code or a spec states it, such as the experimental declaration an opt-in is for. A behavior that only the false reason justified is a defect. Rule 6.1 says whether it gets a TODO. When its fix is a choice, between keeping the behavior with a reason and changing it, the comment states the behavior with no reason. When the reason of a choice is neither recorded nor checkable, the comment states the choice and that its reason is not recorded. That note goes where the reason would go. It is in the body for a detail of the implementation, and in the doc comment for the contract.

```kotlin
// Bad: the reason is wrong, since the constructor of `PropTestConfig` is not marked experimental.
@OptIn(ExperimentalKotest::class) // The constructor of `PropTestConfig` is marked experimental.

// Good: the reason, checked against the code it is about.
@OptIn(ExperimentalKotest::class) // The constructor of `PropTestConfig` takes the experimental `LabelsReporter`.
```

**7.2** Use an absolute (every, never, always, nothing) only where the code guarantees it; otherwise state the condition under which it holds. A comment that says code is not reached is an absolute too. An absolute is false at its first exception, and the reader takes it to hold everywhere.

```kotlin
// Bad: an absolute that the code does not guarantee.
// Nothing truncates anywhere, since the accessors are strict.

// Good: the condition under which it holds, and the exception.
// No accessor truncates a fractional literal, since the accessors are strict. `intOrNull` cuts a `Num` outside
// `Int`'s range to its low 32 bits.
```

### 8. Give each fact one home

A fact that is in two comments is wrong in one of them sooner or later. The reader who finds it at one place cannot know whether the other place agrees.

**8.1** A fact is written once, at its home. Every other place refers to the home ("see [home]"), with at most the clause the reader needs there (rule 8.2).

The home is the declaration whose code makes the fact true:

- for an invariant about some state, the field that holds the state;
- for a contract or a reason, the function that implements it;
- for a design that several declarations of one file share, the type that owns them, else the file comment (rule 21.2);
- for the definition of a term, the spec section that defines it, else the doc comment of the declaration that carries the concept. That declaration is a type, or when the concept has no type, the field, constant or function nearest to it;
- for a rule of the XDL languages, the spec that defines it (the root `README.md`, or a spec in `docs/specs/`), also where code enforces it. Its home is the spec also when another item of this list fits it. The declaration that enforces it cites the section;
- for the encoding of a format or a protocol that one declaration implements, that declaration. The meaning of a field that another module fills is the next item. When the side that writes the format is a test or a script, which main sources may not name (rule 10.3), the reader in main sources is the home, and the writer points at it;
- for the meaning of a field of a data model that another module fills, the spec section that defines it. The field's doc comment points at it with one clause;
- for a fact that a consumer outside the module depends on, the declaration it uses, as its contract (rule 10.3);
- for a rule that two modules keep in step, the module that the other depends on, and the dependent module points at it. When neither depends on the other, the home is a module that both depend on, such as `:xdl-conventions`, and both point at it. When one side is a user-facing API or schema, only the other side names the declaration that keeps the rule (rule 23.2). A copy of a declaration of another module says so on its type, with a link to the original, and each member that differs states the difference;
- for what a module is for, when no declaration holds it, the README of the module. No comment restates it, so no comment points at it. For every other fact but the user-facing contract of rule 8.3, the README points at the comments, and so do the instructions for agents;
- for why a module has a dependency, a comment at that dependency in its build script. It says what the module takes from the dependency, not which other modules use it. A reason that several dependencies of one block of the build script share is written once, above the block;
- for a design decision that spans several files, or an explanation about several files, a spec section. It is written when there is none, in a new spec under `docs/specs/` if needed. A decision about one declaration has its home at that declaration, in its `Deliberate:` (rule 4.2).

For a rule that two modules keep in step, a `Deliberate:` can rule out a module that both depend on. An example is a program that depends on no other module of the repository. Each side then names the declaration that keeps the rule on the other side, and only that declaration (rule 10.3). With the two names, a maintainer who changes one side finds the other. The side whose output the other reads, such as a server whose payload a client reads, states the rule in full. The other side names it as the authority.

A byte-identical copy of a file carries the comment of the file it copies.

A configuration file that a tool reads by itself, such as `.gitignore`, states its reasons in full and not what the tool does (rule 2.4). It states them also when another file states the same.

When private code makes true a fact that the users of a public declaration depend on, the home is the public declaration. Its users read the fact there. The private code points at it.

The spec of a format or a protocol is not a second home, also when it states the format in prose. It holds what someone who does not read the code needs, such as a wire format with its example. It points at the declaration for a rule the code enforces.

No single declaration makes some facts true, such as an invariant that several functions keep together. Such a fact is given a home: the type's doc comment, or a function extracted to hold it (rule 1.1). Before you write a why, search for it; when it is already written, point at it.

A sentence that only says that a member follows a pattern of its module is left out. The member that departs from the pattern says how it departs. For example, nine quick fixes read the code and the payload of a diagnostic, and one reads its message. Only that fix says what it reads. The nine do not each say "It reads the code and the payload of the diagnostic, and never its message". The repeated sentence puts one fact at many homes, and the reader does not find the member that differs among them.

```kotlin
// Bad: the same fact at the field and at two functions that read it.
class PathNode(
    ...
    /** ... Nothing merges the cells on a read, since the composition closes a node's cells over every nearer head. */
    val cells: Map<String, DefaultsCell>,
)
/**
 * The farthest live cursor of a frame; the composition closes its cells over every nearer head, so they are
 * complete.
 */
private fun farthest(frame: Any?): PathNode?
/**
 * The cells of the current body: the farthest cursor's, which the composition closes over every nearer head, so a read
 * merges nothing.
 */
private fun currentScopeDefaults(): Map<String, DefaultsCell>

// Good: the fact at its home, pointers at the functions that read it.
class PathNode(
    ...
    /** ... Nothing merges the cells on a read, since the composition closes a node's cells over every nearer head. */
    val cells: Map<String, DefaultsCell>,
)
/** The farthest live cursor of a frame, whose cells are complete; see [PathNode.cells]. */
private fun farthest(frame: Any?): PathNode?
/** The cells of the current body, by reference; see [PathNode.cells]. */
private fun currentScopeDefaults(): Map<String, DefaultsCell>
```

**8.2** Point at the home with at most one clause. The pointer replaces the fact. A fact written in full and followed by "see [home]" is at two homes. A pointer sentence holds the pointer and at most one clause. That clause says what the fact is about at that place, not why it holds. It has no "because", "since" or "so that". The reason stays at the home. A clause that gives the reason copies a part of the fact, and the copy can then differ from the home. A comment whose only fact is the pointer is only the pointer, such as `` // See `X`. `` or `/** See [X]. */`. It stays only when the place it points at holds a fact the reader needs at this one.

A comment may give an example of a rule in a few words, naming a case and the declaration where it is explained. It does not restate the fact of that declaration, as long as it names the case and does not explain it. The explanation stays at the declaration.

```kotlin
// Bad: the fact in full at a function that reads it, with the pointer added.
/**
 * The farthest live cursor of a frame; the composition closes its cells over every nearer head, so they are complete;
 * see [PathNode.cells].
 */
private fun farthest(frame: Any?): PathNode?

// Good: the pointer, with the clause the reader needs at this place.
/** The farthest live cursor of a frame, whose cells are complete; see [PathNode.cells]. */
private fun farthest(frame: Any?): PathNode?
```

**8.3** A user document, such as the README of a program people run or a skill, is written for its user. It is not a second home. It states the user-facing contract the code implements, in full. Its user runs the program or reads the skill, and does not read the source. A test asserts that the two agree wherever the comparison is mechanical, such as a usage text shown in a README. Until the test exists, a TODO at the usage text asks for it. A doc comment of a user-facing API, and an XDL doc comment of a user-facing schema, are written for their user in the same way. They are not a second home either (rule 23.2). When such a doc comment states a rule whose home is a spec, that spec names the declaration that states the rule for users.

```kotlin
// Good: the usage text is in the code, and a test asserts that the README shows it.
/**
 * The command line, which the program prints on standard error for a usage error. A test asserts that the user
 * documentation shows it verbatim.
 */
internal const val USAGE =
    "usage:\n" +
        ...
```

### 9. In a test, say what an input stands for and what the test asserts

**9.1** In a test, a comment says what an input stands for ("a server older than the marker") and what the test asserts about it. The rule that produces the expectation is the main source's. The test points at it and does not restate it (rule 8.1). The reader of a test looks for the case each input stands for. A rule restated in the test can come to differ from its home. A comment may name the property of its input that the rule reads, such as "pending before the `}`", when the input does not show it. It does not give the rule's conclusion as a reason. It may give the assertion as the consequence of that property, as in ", so its close makes no query", when it restates no rule. Here, this check comes before rule 2.2. A value of a fixture that the code under test never reads is described by what the code reads. A description of the value would give it a role that the test does not give it. A test may say why it is written as it is, when the reason is a fact of the main source. It points at that fact, with at most the clause the reader needs (rule 8.2), and gives no conclusion of the rule under test. A reason that only a test states moves to the main-source declaration it explains, and the test points at it. A test comment does not restate the test's name, the scenario's name, the assertion below it, or the name of the variable it labels. It says what an input stands for, or what the test asserts, only where the input, the assertion and those names do not show it.

```kotlin
// Bad: the test restates the rule of `Json.formatOf`.
// A marker that is absent, not the first key, or not opening with a digit reads as null.
Json.formatOf("{\n  \"blockName\": \"webApp\"\n}").shouldBeNull()
Json.formatOf("{\"blockName\": \"x\", \"format\": 1}").shouldBeNull()

// Good: the situation each input stands for, and a pointer at the rule.
// See `Json.formatOf`.
Json.formatOf("{\n  \"blockName\": \"webApp\"\n}").shouldBeNull()    // a server older than the marker
Json.formatOf("{\"blockName\": \"x\", \"format\": 1}").shouldBeNull() // the marker not first
...
```

### 10. Use only references that the reader can follow

**10.1** A reference the reader cannot follow is noise at best, and misleading at worst. Examples are a milestone name, a plan code, a dated decision, and a section number with no document. Use only these forms:

- a spec by its path from the repository root plus a section, such as `docs/specs/presets-spec.md` §17.5 or `platforms/dsl/docs/xdl/gradle-scripting-language.md` §9;
- only the path of a spec, when the comment is about the whole document, not a section of it;
- an external standard by its name, plus a section where there is one, such as RFC 8259 §7, JLS 6.4.2 or JEP 467;
- a paper by its authors and its year, or by a stable URL;
- a URL of an external document that no other form can name, when the URL is stable. Examples are a versioned manual page and a link to a fixed commit. A file of this repository is cited by its path, never by a URL;
- an issue in any tracker, such as `gradle/gradle#22850` or `KT-80311`;
- a file or a declaration of a third-party project, as a code span with the project named, where the project's behavior is the reason for the design. An example is LSP4IJ's `LSPIJUtils.toPosition`. A statement of a third-party product's behavior, given as the reason for a design, stays. It names the product, such as IntelliJ, and never the plugin of this repository for that product (rule 10.3). A statement of a behavior that the product documents takes no note. A claim about a behavior that only running the product shows, such as what an optimizer does with the code, is a measurement (rule 4.3);
- a file of a sibling repository, as a code span with the repository named, where its behavior is the reason for the design. The file is given by its path in that repository, such as `build-logic/dependency-modules/src/main/kotlin/gradlebuild.dependency-modules.gradle.kts` of gradle/gradle. A path that starts with `platforms/dsl/` is gradle/gradle's, and a project of gradle/gradle is written by its name with no colon, such as `xdl-runtime`, with no repository named (`docs/specs/xdl-distribution.md` lists the names);
- in a skill example or a skill's README, a file of a skill by its path from the skill's directory, as a code span, such as `reference/defaults.md`. A skill is installed apart from the repository, where a path from the repository root does not resolve. A file of another skill is given with the name of that skill;
- a link in a doc comment, such as `[SchemaRegistry]` in KDoc or `{@link SchemaRegistry}` in Javadoc;
- a doc reference in an XDL doc comment of a `.xdls` file, such as `[Settings]` or `[Settings.plugins]` (`docs/specs/xdls-doc-references.md` §2). The language server resolves it, and the generator translates it into a link of the generated Java;
- a declaration a link cannot reach, as a code span. Such declarations include a private function of another file and a local function inside a test class. Examples are `` `formatReal` in `Json.kt` `` and `` `shape` in `DocMarkdownSpansSpec.kt` ``. The file name is given when the bare name is not enough to search for. From a file of another module, the citation gives its module, such as `` `SortTier` in `:xdl-lsp-core` ``, and its file name too when the bare name is not enough to search for, such as `` `formatReal` in `Json.kt` of `:xdl-json` ``;
- a region of the same file, by its name in quotes, such as the region "Path of an omitted property";
- a document of the repository that is neither a spec nor a README, by its path as a code span. It is cited for what only it holds, and never when it is a consumer of the commented code (rule 10.3). An example is a skill file that a script compares with a copy of it, `agents/skills/xdl-lang/skills/xdl-authoring/reference/examples/traits-extensions.xdls`. A heading in quotes or a name inside the document is added where it helps.

A spec is cited by its path, and never only by its file name, also when no other spec has that file name. The path shows where the spec is, and gives every citation of a spec one form. The path of the root `README.md` is `README.md`. Another file in the citing file's directory is cited by its name, and any other file by its path from the repository root, except the file of a declaration that a code span cites (the bullet above). A test resource of the module is cited by its path under its resources root, such as `eval-scenarios/closed.yaml` in a test of `:xdl-eval`. A file named by its role, such as a module's build script, is cited by its path too, not as "its build script".

A section is cited by its number, or by its heading in quotes where the spec has no numbers, such as `` `README.md`, "Names And Keywords" ``. An unnumbered heading inside a numbered section is cited after the section's number, in quotes, such as `docs/specs/visual-editor-edits.md` §7.3, "Removing". A citation names the section only, and never an item, a step, a row or a label inside it, except in a step heading of rule 1.2. The comment says in its own words what it takes from the section.

The root `README.md`, the language spec, is the only README that is cited. A test or a build script that reads a README names it by its path. For the command line of a program, see rule 23.3. The instructions for agents are never cited for a fact or a reason. They point at the comments (rule 8.1), and the comment is the home. A plan, a research or in-progress document, or an archive file is not cited either. A decision of one that still holds is stated in the comment.

Within one comment, a spec named once covers the section numbers that follow. A spec named in the doc comment of a function covers the step headings of rule 1.2 in its body too. After `docs/specs/composable-defaults-spec.md` §7.2, a later `§7.2` or `§8` in the same comment can be written without the path.

```kotlin
// Bad: a plan code and a bare section, which the reader cannot follow.
// The composition poisons only the conflicting leaf of a map value; see B9.2 and §6.4.

// Bad: a spec cited only by its file name.
// The composition poisons only the conflicting leaf of a map value; see `composable-defaults-spec.md` §6.4.

// Good: the reference can be followed, and the spec is cited by its path.
// The composition poisons only the conflicting leaf of a map value; see `docs/specs/composable-defaults-spec.md` §6.4.
```

**10.2** Write a name as a code span, or as a link in a doc comment. A link resolves only in a doc comment, and as a doc reference in an XDL doc comment of a `.xdls` file. In an XDL doc comment of a `.xdl` file, a name is a code span. In a line comment, a name is a code span, `` `SchemaRegistry` ``, which the reader searches for. Three places are the exceptions: a region marker (rule 25), the message of a `@Deprecated` annotation (rule 20.3), and an Emacs Lisp comment, as the end of this check says. A `[Name]` there looks like a link and is not one. A name is any string that appears verbatim in code, a build script, a file or a path. It can be a declaration, a package, a file, a task, a configuration or a plugin id. It can also be a dependency accessor such as `gradleApi()`, a coordinate such as `kotlin-stdlib`, or an attribute value. A term of the XDL languages, such as root, trait or closed, is plain prose when it names the concept. It is a code span when it is the keyword as written, such as the `closed` modifier or a `root` declaration. A spec path is a code span too, with its section after the span, such as `` `docs/specs/presets-spec.md` §14 ``. A product, a project or a repository named as a proper noun, such as Gradle, javac, JSpecify or gradle/gradle, is plain prose. In an Emacs Lisp comment, a name is quoted as Emacs quotes it, `` `name' ``, and a sentence ends with two spaces, as the docstrings do.

```kotlin
// Bad: a link in a `//` comment, and a name as plain prose.
// [PathContainment] confines a path of a universe file to the build tree, and MultiverseRead applies it.

// Good: the names are code spans.
// `PathContainment` confines a path of a universe file to the build tree, and `MultiverseRead` applies it.
```

**10.3** Do not name a consumer or a test of the code. A comment never names a consumer in another module, also where the consumer is the reason for the design. A feature that another module builds, named with no declaration, such as the hover of a property, is a consumer too. Nor does it name a consumer that is a skill, a script or a workflow, or a test resource of another module, such as a scenario file. Nor does it name a test of another module or repository that checks the same case at another layer. It states the case and points at the spec section. When no spec section states the case, the comment states it with no pointer. A consumer can change while the code it uses does not. A comment that names the consumer then becomes wrong, and no diff of the code shows it. The fact that a consumer depends on is stated as the contract of the declaration it uses. A reason that holds without the name of the consumer is stated there too. The consumer points at the declaration (rule 8.1). The rejected alternative of a `Deliberate:` (rule 4.2) can be a place in a consumer. The comment then names that place by its role, such as "not in the tests of the parser module".

Inside its module, a consumer other than a test is named only where it is the reason for the design. A role that a spec defines for a protocol, such as the server or a client, is not a consumer, and a comment may name it. Naming the declaration that keeps a rule on the other side of two modules (rule 8.1) is not naming a consumer either. A program of the main sources whose only caller is a test harness of its module may name the harness's other runner, as the other side of a rule kept in step. A file that the commented code copies, such as an icon, is its source and not a consumer. The copy cites it by its path.

Main sources name no test, including a test of their own module. A benchmark source set, such as `src/jmh/`, counts as test sources. A test is not part of the contract, and the test points at the declaration it reads (rule 9). A test resource may name a test of its module that asserts what the resource cannot. A test may name another test of its module that asserts a case it leaves out. A reason in general words names no test, and is allowed. An example is a declaration that is `internal` "so that the tests of this module can read it". The benchmark or the test that measured a figure may still be named, as the method of the measurement (rule 4.3). A skill example names no test that reads it. It may say in general words that the repository tests it.

```kotlin
// Bad: the declaration, in `xdl-runtime`, names a module that uses it.
/**
 * The path, in a jar or a resources directory, under which the codegen task of `xdl-plugins` packs the
 * schemas and configurations, and [ClasspathSchemaLoader] reads them.
 */
const val PACKED_ROOT: String = "META-INF/xdl"

// Good: the declaration states its contract.
/**
 * The path, in a jar or a resources directory, under which [ClasspathSchemaLoader] reads the packed schemas and
 * configurations.
 */
const val PACKED_ROOT: String = "META-INF/xdl"

// Good: the codegen task, in `xdl-plugins`, which depends on `xdl-runtime`, points at the declaration.
// The task packs the schemas where the loader of `xdl-runtime` reads them; see `PACKED_ROOT` in `xdl-runtime`.
val packed = File(resourcesDir, "$PACKED_ROOT/${schema.documentName}")
```

## How to write a sentence

### 11. Give a sentence one topic and at most 25 words

Someone who is holding the code in mind reads a comment.

**11.1** A sentence has one topic. A sentence that carries a fact, its reason and its consequence makes the reader hold all three before any of them is understood.

Brief means few facts, not dense sentences. A sentence holds a fact and at most one of its reason or its consequence, as a clause with "because", "since", "so" or "so that". A fact with both its reason and its consequence is two sentences. The consequence is often not needed (rule 2.2).

```kotlin
// Bad: over 40 words, and three topics joined by "and" and a colon.
// A `[default]` slot is a quotation of rules (`docs/specs/defaults-as-typed-data.md` §3.2), and an op record on a
// slot is an error, since the op algebra has no meaning over a rule: a fold would build a composed list of rules
// that no consumer can render.

// Good: one sentence for each fact, with at most one reason, and the rejected alternative in a paragraph of its own.
// A `[default]` slot is a quotation of rules (`docs/specs/defaults-as-typed-data.md` §3.2). An op record on a
// slot is an error, since the op algebra has no meaning over a rule.
//
// Deliberate: the evaluator does not fold such a record. A fold would build a composed list of rules that no
// consumer can render.
```

**11.2** A sentence has at most 25 words. Count the words separated by spaces. A code span counts as one word, and each item of a list is a sentence of its own. A label such as `TODO:` or `Deliberate:` is not counted. Cut every word that adds nothing. A sentence that no split fits is a sign that the comment says too much (rule 2.1). A long sentence makes the reader hold its start in mind until its end. ASD-STE100 sets the same limit for a descriptive sentence. The section "How the rules apply" gives when a sentence may have 26 to 30 words.

```kotlin
// Bad: one topic, in a sentence of 48 words.
/**
 * ...
 *
 * The producer writes every member path under the root build's `.gradle/xdl/`. It writes a selector root or a config
 * path outside the root build's directory when the build puts a directory outside it, such as an included build, a
 * project directory, a build directory, the `schemasDir` or the `outputDir` of the `xdlCodegen` task, or a relocated
 * `main` resources directory.
 *
 * ...
 */

// Good: the cases as a list, each item a sentence of its own.
/**
 * ...
 *
 * The producer writes every member path under the root build's `.gradle/xdl/`. It writes a selector root or a config
 * path outside the root build's directory when the build puts a directory outside it, such as:
 *
 * - an included build;
 * - a project directory or a build directory;
 * - the `schemasDir` or the `outputDir` of the `xdlCodegen` task;
 * - a relocated `main` resources directory.
 *
 * ...
 */
```

### 12. Name the actor, and give a thing only the verbs of what it does

**12.1** Give a thing only the verbs of what it does. A thing is a type, a function, a value, a module, a file, or a program such as javac or Gradle. A thing can be the subject of a sentence, in the active voice and the present tense, when the verb names what the thing does. Examples are "the registry rejects a duplicate name", "the parser returns a token index" and "the cache holds the last parse". These are the verbs the code itself uses.

A thing is never the subject of a verb of perception, cognition, intention or judgment. These verbs are see, notice, find out, know, learn, understand, remember, forget, want, need and try. So are decide, avoid, rely on, expect, assume, care, guess, believe, hope and tell apart. Such a verb names a state in a mind, where the reader is looking for an effect in the program. The test is whether the verb names an effect in the program or a state in a mind. "The registry cannot see the collision" is a state in a mind; the effect is "config's descriptor is never in the cell". Replace the verb with the effect. For "need" and "expect", the effect can be "accepts only `}`", "requires a lock" or "is given no name". "Need not" names a state in a mind too, as in "the mention need not be the winning one". Write "is not always", or the effect, such as "does not parse it". A verb that names a search or a computation stays: "the fold finds the poison". A figurative verb, such as "ride", is replaced too (rule 13.4).

```kotlin
// Bad: things with human acts of mind.
// This cache avoids a second parse.
// The plugin knows the schemas of its dependencies.
// The registry tries its own package first, then each imported package, when it resolves a single-part name.

// Good: what the thing does, or what is true of it.
// With this cache, the parser runs once per text.
// The plugin has the schemas of its dependencies on its runtime classpath.
// The registry resolves a single-part name in its own package first, then in each imported package.
```

**12.2** Use the passive voice only when the actor is unknown or does not matter: "the file is read once". When the actor is known, name it. A person who acts outside the code, such as an author, a user or a maintainer, is a known actor too. Name them, as in "a user installs the client apart from the server". Name an actor that is the code under the comment as the reader knows it, by its role, such as "the parser" or "this loop". When the role is not clear, name it by its name, in a code span. In a doc comment or an XDL doc comment, the documented element is the actor "it", or the implied subject of a sentence that starts with its verb (rule 18). When "it" would read as another noun, the element is named by its role, such as "this function". A passive with a "by" phrase names the actor, and is still written in the active voice: "`foldList` folds it", not "it is folded by `foldList`". When the active form would need a verb that rule 12.1 bars, such as "expects", state the fact the verb stands for. For example, write "the parser reports the error at the head" for "the error is expected at the head". A participle that describes a state, as an adjective does, is not the passive voice, as in "the method is deprecated" or "the cast is unchecked". Neither is a participle that describes a value, such as "the rules, sorted by name" or "the body, indented one level". The active voice is the clearest form, as in a technical manual.

```kotlin
// Bad: the actors are known, and the passive voice hides them.
// The universe files are written, and then the manifest that lists their addresses is written.

// Good: the actors are named.
// `UniverseFiles` writes the universe files, and then `ManifestWriter` writes the manifest that lists their addresses.
```

### 13. Use plain words

**13.1** Use everyday words: "use", not "utilize"; "so", not "consequently"; "for example", not "e.g."; "that is", not "i.e.". The correct name of a thing is not jargon. The terms of the XDL languages (root, trait, preset), of Gradle (provider, settings) and of programming (classloader, cache) are allowed. A design named after its authors, such as a Pratt parser or a Wadler/Leijen pretty printer, is a term of programming, not a reference.

Write "only X", not "X alone". Write "when" or "after", not "once", as a conjunction. Write "the only X", not "the one X". Repeat the noun rather than write "the one", "a ... one" or "this one" for it: "differs from the directory `:data-fixtures` reads", not "from the one `:data-fixtures` reads".

The reader understands an everyday word on the first reading. Each replaced form is a learned word, a Latin abbreviation, or a form with two readings, such as "once" or "X alone".

```kotlin
// Bad: a learned word, a Latin abbreviation, "alone" after a noun, and "the one X".
// `longOrNull` reads a fractional literal, e.g. `1.5`, as absent, since it utilizes a `Num` alone.
// `enterContainer` is the one function that bounds the nesting depth.

// Good: everyday words.
// `longOrNull` reads a fractional literal, for example `1.5`, as absent, since it reads only a `Num`.
// `enterContainer` is the only function that bounds the nesting depth.
```

**13.2** Write an abbreviation in full at its first use, unless it is listed. The listed abbreviations are JVM, JDK, JS, JSON, API, SPI, AST, IDE, CI, CLI, LSP, URL, URI, UTF-8, UTF-16, ABI, JMH, JFR, stdin, stdout and stderr. They are written as they are, without the words they stand for. So are the names of languages, such as XDL, YAML and CSS, and of standards, such as RFC, JLS, JEP and SHA-256. So is a unit symbol after a number, such as MB, ms or us. Write any other abbreviation in full at its first use in each comment, such as "the configuration cache (CC)". After that, the abbreviation can be used in the same comment. An abbreviation that is the name of a declaration is code, in a code span (rule 10.2). The reader knows the listed abbreviations. Another one can be new to the reader, and its first use in full gives its meaning.

```kotlin
// Bad: abbreviations that are not in the list, and are not written in full.
// Kotlin/JS IC is not IP-clean (KT-80311). JS IC is off build-wide.

// Good: IC written in full at its first use, then abbreviated, and IP-clean in plain words.
// Kotlin/JS incremental compilation (IC) is not compatible with isolated projects (KT-80311). JS IC is off
// build-wide.
```

**13.3** Use American spelling, such as "behavior", "color", "organize" and "analyze". With one spelling for each word, a search for the word finds every use of it.

```kotlin
// Bad: British spelling.
// Commas are optional here, to match the behaviour of the configuration language.

// Good: American spelling.
// Commas are optional here, to match the behavior of the configuration language.
```

**13.4** Say the plain fact instead of a stock figure of speech. Write "the test depends on it", not "it is load-bearing", and "with no extra work", not "for free". Write "in the implementation", not "under the hood", and "the test asserts the exact value", not "the test pins it". Give a program a plain action verb (use, read, write, return, build, reject), not a figure (ride, beat, float, land on, answer to). Write "costs nothing", not "pays nothing". For a call, write "calls X" or "X evaluates it", not "goes through X" or "goes to X". A word that a spec defines as a term, such as poison, floor or seal, is not a figure. State a fact; do not coin it into a slogan, unless the slogan is the spec's phrase, quoted. A figure leaves the reader to translate it into the fact, and two readers can translate it into two facts.

```kotlin
// Bad: figures of speech.
// The error lands on the invocation. The lower lock would beat config's.

// Good: the plain facts.
// The evaluator reports the error at the invocation. The lower lock would take precedence over config's.
```

**13.5** Write the word, not a symbol that stands for it. Write "to" or "becomes", not "→"; "contains", not "⊇"; "about", not "≈". Write a range in words, never in interval or `..` notation: "columns 5 to 11", "from offset 60 to offset 63". Say in words an end that the range excludes, such as "before offset 64". This does not apply inside a code span, such as a predicate quoted as code. The § of a section reference is part of the reference (rule 10.1). A symbol has several readings, and "→" can stand for "to", "becomes", "maps to" or "implies". A reader of `[5, 11)` or `5..11` has to recall which ends the notation includes. A menu path is written with `|` between its items, as IntelliJ writes it, in plain text, such as Settings | Languages & Frameworks, and it is not split across lines.

```kotlin
// Bad: symbols for words.
// A reserved name, or one that ends in `_`, → the name + `_`: `for` → `for_`, `for_` → `for__`.

// Good: the words.
// A reserved name, or a name that ends in `_`, gets one more `_`. For example, `for` becomes `for_`, and `for_`
// becomes `for__`.
```

### 14. Do not emphasize, by vocabulary or by typography

**14.1** Do not emphasize by vocabulary. Cut a word that only adds emphasis, such as "exactly", "the very" or "genuinely". Such a word is one whose removal leaves the same thing named and the same fact stated. "Own" after a possessive, "whole", and a reflexive such as "itself" are kept for a contrast the comment states. Examples are "its own cells, not the enclosing scope's" and "the whole file, not only its header". Without one, cut them when the removal test above holds. "Its own result" is "its result", "the whole value" is "the value", and "the line of the property itself" is "the line of the property". In a term, such as a whole number, "whole" is not emphasis. "Exact" is not emphasis where it means equality, as against a partial or approximate match, as in "asserts the exact list of tokens". Write "is not an X", not "is no X", which stresses, as in "this is no ordinary map". "There is no X" and "no X is" state a fact and are kept. A word of emphasis makes the reader look for a contrast, and with none stated, the reader looks for one that is not there.

```kotlin
// Bad: words that only add emphasis.
// The dump reads exactly this fold. Nothing merges its own result.

// Good: the facts, with the contrast in words.
// The dump reads this fold and no other. Nothing merges its result.
```

**14.2** Do not emphasize by typography either: no capital letters, bold or italics for emphasis, such as "the FIRST match" or "the **first** match". Give the contrast in words, such as "the first match, not the last". A capital or a bold word marks the word and not the contrast, which the reader then has to find.

```kotlin
// Bad: emphasis by capitals and by bold.
// The dump reads ONE fold. **Nothing** merges its result.

// Good: the contrast in words.
// The dump reads this fold and no other. Nothing merges its result.
```

### 15. Use no dash, and no colon between two clauses

**15.1** Do not use an em-dash (U+2014) or an en-dash (U+2013), and do not use ` -- ` or ` - ` in their place. A hyphen is only for compound words, such as "user-facing". A dash has many uses, and the reader has to find which one it has. Replace a dash with what fits its use:

- before a list: a colon; before an explanation: a new sentence, or "because";
- around an aside: parentheses or commas, or a sentence of its own when the aside is long;
- before a consequence or an added thought: a new sentence;
- before a contrast: "but", or a semicolon;
- in a range: "to" or "and", such as "steps 4 and 5".

A heading of a document, a name or a message, quoted verbatim, keeps its dashes and symbols, as a code span does.

```kotlin
// Bad: a dash on each side of an aside.
// The fold takes a clean cell — one with no poison — in index order.

// Good: commas around the aside.
// The fold takes a clean cell, one with no poison, in index order.
```

**15.2** Do not join two clauses with a colon. A colon introduces a list, a quotation or a code span. It does not join two clauses; a period or "because" does. A semicolon stands only before a contrast (rule 15.1) or a pointer, as in "; see `X`" (rule 8.2). The clauses on both sides of it are one sentence (rule 11). Between two clauses, a colon does not say whether the second is a reason, a consequence or a case. A label with no verb may introduce a bulleted or numbered list ("Its cases:", "Out of scope:"). A sentence with a verb may also end in a colon before a bulleted list, or introduce a list that runs on in the same sentence ("The failures include ..."). A case followed by its explanation ("No cell and no op record: the literal is a scalar.") is two clauses too. Write the case as a sentence, or as a clause with "when" or "without". For example, a comment on code that is not reached says "Not reached, since ...", and not "Not reached: ..." (rule 7.2). The labels `Deliberate:` (rule 4.2) and `TODO:` (rule 6.2) take a colon. So does the label of a list item, a name such as "- Law 1: ...". A label and its item are not two clauses. In a list item too, a case with its explanation is written as a sentence. In a summary, or in the first sentence of the file comment of rule 21.2, a colon may also stand before an apposition. An apposition is a noun phrase that names the same thing again. An apposition may list the cases of the element, as in "A value: a literal, a list, a map or a block." An example is "A project component of the settings plugin classpath: a build whose plugin this build applies." In the body, use a comma or a sentence.

```kotlin
// Bad: a colon that joins two clauses.
// The fold takes a clean cell in index order: it reads the window by reach.

// Good: two sentences.
// The fold takes a clean cell in index order. It reads the window by reach.
```

### 16. Use one term per concept, and point at its definition

**16.1** Use one term for each concept, and use the same term everywhere. Do not change the term for variety, and do not use one term for two concepts. The reader takes a second term for a second concept. When a concept already has a term in the code or in the specs, use that term. When the specs give one word to two concepts, keep the word for the concept of the spec that defines the word. Name the other concept in plain words until the specs are corrected. A name in the code that uses a term of a spec for another concept is renamed (rule 1.1), since its reader takes it for the concept of the spec. A writer searches the doc comments for a term before coining one. A module uses the terms of the modules it depends on, and defines none of them again. When it coins a term close to an inherited one, its definition names the difference. The name of the XDL languages is written XDL in prose, and the two languages are the schema language and the configuration language. `xdl` and `xdls` are written only as file extensions or code. A module of this repository is written "a module of this repository", or as its path, such as `:xdl-json`.

Be careful with close concepts. For example, a root has a declared name (`JavaLibrary`) and a block name (`javaLib`). These are two concepts, so "the name of the root" is not clear enough.

```kotlin
// Bad: "name" stands for the two names of a root.
// A top-level body names a root by its name, not by its name in the schema.

// Good: one term for each concept.
// A top-level body names a root by its block name, such as `javaLib`, not by its declared name, `JavaLibrary`.
```

**16.2** Point at the definition of a term at its first use. A term is defined at its home (rule 8.1). A doc comment that uses a term whose home is a declaration links that declaration at its first use in the doc comment. A line comment can have no pointer when the doc comment of its enclosing declaration links the term. A doc comment of a member can have none when the doc comment of the main type of its file links the term. Otherwise it names the declaration once, as a code span: "escapes the build tree (see `PathContainment`)". A term that a spec defines, or that no declaration carries, takes the spec section that defines it as its pointer. The terms of the XDL languages that the root `README.md` defines, such as root, record, trait, extension and preset, take no pointer, since the reader knows them (see "Terms"). At the link, the reader reaches the definition from the first use of the term. A YAML file has no doc comment, so a term's pointer is given there once, at its first use in the file.

```kotlin
// Bad: "build tree" is used with no link, and could be read as Gradle's build tree.
/**
 * The selector [json], or null after a warning when its root escapes the build tree. It throws on a gap in
 * its structure.
 * ...
 */
private fun decodeSelector(address: String, buildDir: File, json: Json, warn: (String) -> Unit): Selector? {
    ...
    // A root must stay inside the build tree, since a consumer of the universe scans and reads the directory it names.

// Good: the doc comment links the declaration that defines the term, and the `//` comment in the body has
// no pointer.
/**
 * The selector [json], or null after a warning when its root escapes the build tree ([PathContainment]). It throws
 * on a gap in its structure.
 * ...
 */
private fun decodeSelector(address: String, buildDir: File, json: Json, warn: (String) -> Unit): Selector? {
    ...
    // A root must stay inside the build tree, since a consumer of the universe scans and reads the directory it names.
```

## Doc comments

### 17. A doc comment stays on its declaration

**17.1** Nothing stands between a doc comment and the declaration it documents: not a blank line, not a line comment. The annotations of the declaration follow the doc comment directly. A comment that would come between them goes in the body, on the annotation's line, or above the doc comment (rules 5.2, 6.3 and 23.2). The reader takes a doc comment as the description of the declaration below it. Anything between the two separates them, and a comment there reads as a part of the description.

```kotlin
// Bad: a blank line between the doc comment and its class.
/**
 * The failure of [Json.parse]. The message names the offset in the text at which the parser found the failure. A
 * consumer that reports the failure has no other location to give.
 */

class JsonParseException(message: String) : RuntimeException(message)

// Good: the class follows its doc comment directly.
/**
 * The failure of [Json.parse]. The message names the offset in the text at which the parser found the failure. A
 * consumer that reports the failure has no other location to give.
 */
class JsonParseException(message: String) : RuntimeException(message)
```

### 18. The summary names the element, or what it does

**18.1** The summary of a doc comment or an XDL doc comment has the documented element as its implied subject. That element is a thing (rule 12.1). An element that is something has a noun phrase for its summary: a type, a value, a property, a function with a result. Its summary is never a verb phrase such as "Returns ..." or "Checks ...". A function with an effect and no result does something. Its summary is the verb of what it does, in the third person: "Registers ...".

The summary names the element as the thing it is or gives, so the summary reads as that thing in the IDE and in lists. "Returns ..." would repeat one verb at the start of nearly every summary (rule 2.1).

- For a Boolean, use a "Whether ..." clause.
- For a function with an effect and no result, give the verb of what it does. Do not turn the verb into a noun. "The rebuild of the cursors", "The entry of a body into the chain" and "Registration of the transform" are such nouns. They are harder to read than "Rebuilds the cursors".
- For a function with a result and an effect, name the result in the summary. Give the effect in a second sentence, which has the element as its implied subject too. It starts with the verb of the effect, in the third person, as for a function with no result. The second sentence is left out when the verb of the function's name already names the effect. Examples are `parse`, `read` and `consume`, for a function that moves past its input. It is also left out when the effect is the same for every function that takes a given argument, and the doc comment of that argument's type states it. It is also left out when a body of a few lines beside the declaration shows the effect. In that case, the second sentence stays when it names what a caller must know, such as a configuration that the function creates.

The sentences after the summary describe what the element does, under rule 12.1. A precondition on the calling thread is one of them, a sentence after the summary: "It runs on the writer." It is not a label before the summary, such as "On the writer:", since the summary is the first sentence.

```kotlin
// Bad: verb phrases for things, a noun for an action.
/** Returns the nearest enclosing facade assignable to [facadeType], if any. */
/** Checks whether the extension is applicable to [scope]. */
/** Registration of the schema transform on [dependencies]. */
/** Returns the cell for [key], and stores an empty one when there is none. */
fun cellFor(key: String): Cell

// Good: noun phrases for things, a verb for an action. The sentences after each summary are left out here.
/** The nearest enclosing facade assignable to [facadeType], if any. */
/** Whether the extension is applicable to [scope]. */
/** Registers the schema transform on [dependencies]. */
/** The cell for [key]. Stores an empty cell for [key] when there is none. */
fun cellFor(key: String): Cell
```

### 19. Use markup only for code and for structure

**19.1** In a doc comment, use markup only for code and for structure. This markup is code spans (`` `x` `` in KDoc, `{@code x}` in Javadoc), links, lists, `<p>` between the paragraphs of a Javadoc, and bold for a heading. A code block is allowed too, for an example of several lines, as a fenced block in KDoc or as `<pre>{@code …}</pre>` in Javadoc. The fence of a KDoc block names the language, such as `kotlin`, `schema` or `configuration`. The example is code, so the comment rules do not apply inside it. An example that names code of this repository stays true (rule 7.1). A heading is a paragraph of its own, with an empty line before and after it. A bold phrase at the start of a paragraph is not a heading. Rule 14.2 excludes bold or italics for emphasis. The reader reads a doc comment in the source as well as in the IDE. In the source, any other markup is noise. An XDL doc comment, which is Markdown, uses the same markup in Markdown form, and its links are doc references (rule 10.1).

```kotlin
// Bad: a bold phrase at the start of a paragraph, which is not a heading.
/**
 * The JSON codec of the repository: a value, its parser [parse] and its writer [render]. ...
 *
 * **Byte determinism.** The text of [render] depends only on the value:
 * ...
 */

// Good: the heading is a paragraph of its own.
/**
 * The JSON codec of the repository: a value, its parser [parse] and its writer [render]. ...
 *
 * **Byte determinism**
 *
 * The text of [render] depends only on the value:
 *
 * - [render] writes the fields of an [Obj] in the order of its entries;
 * - ...
 */
```

### 20. Use no tag but `@throws`, `@deprecated`, `{@inheritDoc}` and `@since`

**20.1** Do not use `@param` or `@return` tags, in any doc comment. What they would say is put in the prose, and only when it is not clear from the name and the type. Refer to a parameter by name: `[name]` in KDoc, `{@code name}` in Javadoc. Describe a function parameter in the doc comment of the function, since Dokka and the IDE do not show a doc comment on the parameter. Rule 22.1 says where a property of a primary constructor is described. A parameter of a primary constructor that is not a property is described in the doc comment of the class. The Kotlin coding conventions give the same rule in "Documentation comments": "Generally, avoid using @param and @return tags." Such a tag often repeats the name and the type, which is noise (rule 2.1).

Besides `@throws` (rule 20.2) and the `{@code}` and `{@link}` markup of rules 10.1 and 19, three tags are used:

- `@deprecated`, in a Javadoc, beside the `@Deprecated` annotation. In Kotlin, the arguments of the `@Deprecated` annotation hold its text.
- `{@inheritDoc}`, only in a Javadoc, in an override that narrows the contract of the member it overrides (rule 22.2). It puts the text of that member before the narrowing.
- `@since`, only when the first release that has the declaration is known.

No other tag is used, such as `@see`, `@property`, `@constructor`, `@receiver`, `@sample` or `@author`. A pointer is prose, "see [X]", or a link in parentheses after the words it is about (rule 8.1). What another tag holds has a place already: a pointer in the prose, a property in its doc comment, an author in Git.

```kotlin
// Bad: the tags hold what the prose can say, and `@return` repeats the type.
/**
 * The value of the JSON text.
 *
 * @param text the JSON text, whose grammar is RFC 8259's with no extension.
 * @return the value.
 * @throws JsonParseException when [text] is not a JSON text.
 */
fun parse(text: String): Json

// Good: the parameter is named in the prose.
/**
 * The value of the JSON text [text], whose grammar is RFC 8259's with no extension.
 *
 * @throws JsonParseException when [text] is not a JSON text.
 */
fun parse(text: String): Json
```

**20.2** Use a `@throws` tag for each exception that is part of the contract of the function. The tag stays also when a body of a few lines shows the exception. Here, this check comes before rule 2.1. Such an exception signals a condition that the caller can cause or must handle. Examples of such a condition are invalid input, a wrong state and a missing file. An exception from a called function counts too, when it is meant to reach the caller. A failed precondition on an argument is a condition the caller causes, also when it is a bug of the caller, and it gets a `@throws`. A failed precondition of a called function counts too, when the failing value comes from an argument. A cast or a `!!` that fails on an argument outside the accepted values is a failed precondition too, and gets a `@throws`. An exception that is only a sign of a bug, such as `error("unreachable")` or a failed `check` of an internal invariant, does not count. Neither does an exception that is caught in the function. In the tag, give the condition, starting with "when", after the platform where one is named. The signature does not give that condition, and in Kotlin not even the type. A function that throws at every call, such as one whose result type is `Nothing`, has the tag too, since the signature does not give the type. The tag says "at every call" in place of a condition. An internal function whose result type is `Nothing` has the tag also when the type of its exception is private to its file. For several cases of the condition of one exception, a Java doc comment gives one `@throws` tag per case. A KDoc lists the cases under one tag, one item per case. Dokka keeps only the last `@throws` tag of an exception type. For a Java checked exception, the tag is required too. In common code compiled for several platforms, a tag names the platform when only one of them throws the exception. An example is "on the JVM, when [caret] is past the end of [text]". The `throws` clause has the type, but not the condition. Each function whose contract holds the exception has a `@throws` of its own, also when several functions share the condition. A tag is part of each contract, not a fact with one home (rule 8.1). A private function has no `@throws` of its own. A function that calls it gives the tag when the exception reaches its own caller. A Gradle task action states, in `@throws`, the exceptions by which the task fails, although only Gradle calls it.

```kotlin
// Bad: the exception of the contract has no tag, and a sign of a bug has one.
/**
 * The value of the JSON text [text].
 *
 * @throws IllegalStateException when an internal invariant of the parser does not hold.
 */
fun parse(text: String): Json

// Good: the exception of the contract, with its condition.
/**
 * The value of the JSON text [text].
 *
 * @throws JsonParseException when [text] is not a JSON text.
 */
fun parse(text: String): Json
```

**20.3** A deprecation names what to use instead, and why. In Kotlin, the `message` of `@Deprecated` names the replacement and gives the reason. Its `replaceWith` gives the replacement when the change is mechanical. The message is plain text, and its names are not code spans. In Java, the `@deprecated` tag holds the same text, beside the annotation. A planned removal is a TODO (rules 6.1 and 6.2), with its issue when there is one, not a date in the message. A user who meets the deprecation reads this text to learn what to change, and why.

```kotlin
// Bad: no replacement, no reason, and a date.
@Deprecated("Deprecated, and removed after March 2027.")
fun shortOrNull(): Short? = longOrNull()?.toShort()

// Good: the replacement and the reason. The change of type is not mechanical, so there is no `replaceWith`.
@Deprecated("Use longOrNull, since shortOrNull cuts a Num outside Short's range to its low 16 bits.")
fun shortOrNull(): Short? = longOrNull()?.toShort()
```

### 21. Document the role of a type and of a file

**21.1** Every top-level type has a doc comment: classes, interfaces, objects, enums and type aliases. The role of a type in the design is in no line of its code, except where its name and supertypes say it.

- Private types are included.
- Test classes are included.
- A nested type used outside the type that contains it has a doc comment, unless the next item applies. A case of a sealed type whose doc comment describes the case has none (rule 21.3). Another nested type may have one.
- Outside a user-facing API (rule 23.1), a type whose name and supertypes say its whole role, nested or top-level, has no doc comment. Examples are `data object Null : Json` and `data class FloatLiteral(val value: Double, …) : LiteralValue`, cases of a sealed type. Nor has a type whose name, supertypes and annotations say its whole role. An example is one of a set of fixtures whose region or enclosing doc comment states the role they share.
- The generated Java is an exception (rule 24).
- A convention plugin (a precompiled script plugin, a `.gradle.kts` file under `buildSrc/src/main/kotlin`) is a type too (rule 21.2).

```kotlin
// Bad: a private type with no doc comment.
private class ClientFailure(val summary: String, val detail: String?) : RuntimeException(summary)

// Good: the role of the private type, and its interactions.
/**
 * A failure of the exchange that the client reports when the server answers nothing
 * ([Validator.executeCommand]). It carries the `(summary, detail)` pair [Validator.fail] prints, so
 * that the client reports it like a refusal of the server.
 *
 * Deliberate: [Validator.executeCommand] throws it and does not return it, so that no caller of the exchange
 * returns a result type.
 */
private class ClientFailure(val summary: String, val detail: String?) : RuntimeException(summary)
```

**21.2** Give a convention plugin and a file with no type a file comment. A convention plugin has a file comment in place of a doc comment. It is a line comment at the top of the file, before the imports and the `plugins {}` block. The first sentence of the file comment is a noun phrase, such as "The conventions of a plain-JVM Kotlin module" (rule 18).

A Kotlin or Java file with no type, a grammar, a query and a script have their role in a file comment, as a convention plugin does. Without it, the role of the file is written nowhere. An example is a Kotlin file of top-level functions or properties. A YAML scenario file has a file comment when its name does not say its topic. One whose name says its topic has, at most, a pointer at its spec section, such as `` # See `README.md`, "Union Types". `` (rule 8.2). When no spec section states its rule, the pointer is at the declaration that is the home of the rule. Either comment may also keep a paragraph that states why the fixture has a shape that no spec section states. A configuration file states its reasons as rule 8.1 says. A file whose top-level types and functions share a role that no type owns has that role in a file comment too. Each type keeps a doc comment of its own (rule 21.1). The file comment is after the `package` line when there is one, and before the imports. KDoc has no doc comment for a file. A file whose only declaration, apart from its private helpers, is one function or property has no file comment. The doc comment of that declaration is the role of the file. A program's main file, whose other non-private declarations exist for its tests, counts as such a file. A module's build script, or the script of a standalone build whose README is about that build, has no file comment for its role, which is in the README. A comment at its top about something else, such as a `Deliberate:`, is not a file comment. The script of a build whose README is not about the build, such as `buildSrc` or the root build, has its role in a file comment. A CI workflow has its role in a file comment too. The comment of one of its jobs or steps may open with a noun phrase that names what it checks or builds, as a file comment does, when the phrase says more than its `name:`.

```kotlin
// Good: the file comment of a convention plugin, before the `plugins {}` block.
// The conventions of a plain-JVM Kotlin module. A multiplatform module applies `xdl.kotlin-multiplatform-module`
// instead.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

// Good: the file comment of a file of top-level functions, after the `package` line.
package xdl.text

// The character-level sweep of a source for its `//` comments, and its merge with a lexer's tokens. Together they
// give the surface tokenization of a source. The string skipping of the sweep is public, for the character-level
// scans of raw source in other modules.
```

**21.3** Give a type's role and its interactions, not its uses or its members. In the doc comment of a type, give:

- the role of the type: what it is for, and in which part of the system it is used;
- its interactions in the design: what makes it, what it is made for, and what is passed between them.

For a test class, the role is the behavior that is checked. Its summary names that behavior, not "Tests of X". Its doc comment names the behavior once, and points at the rule that produces it instead of explaining it (rule 9). It lists no tests and no step of the fixtures, which the code shows. The interactions are with the code under test and with the fixtures. For a convention plugin, the interactions include the kind of module that applies the plugin, not a list of the modules.

Do not list the places or the modules that use the type (rule 10.3). The IDE finds them, and a list becomes wrong when a use is added. Say "other modules" or "the modules that depend on this one", with what they use the type for. Give the reason a declaration is public in the same words.

Do not list the members, and do not explain the implementation. Both are visible in the code (rule 2.1). The steps of an algorithm are part of the implementation. They are given in the function, as functions or headings (rule 1.2), and not as a list in the doc comment of its type. The doc comment may name the parts that define the concept the type carries. For a scope, these are the package, the imports and the enclosing declaration. It does not list fields that do not define the role of the type. Why the code is not idiomatic can be given (rule 4.1).

The doc comment of a sealed type may name its cases, since they are part of its role. It does not list them when the list is long or grows often. When the cases have doc comments (rule 21.1), the doc comment of the sealed type names them and does not describe them. The doc comment of the type describes a case that has no doc comment of its own, unless the case's name says its role. A sealed type or an enum can have a long list, or one that grows often. Then a case or a constant whose name does not say its role has a doc comment of its own instead.

```kotlin
// Bad: the members are listed.
/** Session state: the parse result, the registry and the schema index. */
internal class SchemaArtifacts(...)

// Good: the role and the interactions are given.
/**
 * The result of the last schema text of a playground session, which the session keeps while that text is
 * unchanged. Each request of the session gets it from [schemaArtifacts].
 */
internal class SchemaArtifacts(...)
```

### 22. Document a member outside a user-facing API only for what its declaration does not say

**22.1** Outside a user-facing API, a function or property has a doc comment when its contract holds what its name and types do not say. Examples are a precondition, a unit, an order, when a value is absent, an effect, or an exception of the contract. For a private function, an exception is not a reason for a doc comment (rule 20.2). Without the doc comment, the reader finds such a fact only by reading the body. A function or property also has a doc comment when the reason it exists is written nowhere else. Otherwise it has none. The reader reads a body of a few lines with its declaration. The declaration has no doc comment for a fact that such a body shows, such as an absent value in `(this as? Str)?.value`. A reason that several members share is written once, and the others point at it (rule 8.1). A doc comment that only repeats the name and the types is noise (rule 2.1). A local declaration has a comment under this rule as a member does, but a line comment, not a doc comment, since its callers are in the same body. This holds also for a fixture declared in the lambda of a test class, a local `val` or `fun`, and for a class local to that lambda, which is not a top-level type of rule 21.1. A JUnit test method takes a line comment inside its body, not a doc comment (rule 26.3).

Some constants only name the parts of one layout, such as the slots of a packed array. Such a constant has no doc comment when the declaration of the layout names it and says what each part holds. A group of declarations, such as the two fields of a start and end pair, shares no doc comment (rule 25). Each has its own when its name and type do not say what it holds. That doc comment describes only that declaration. A doc comment of a type that describes the properties of its primary constructor moves to those properties when they stand on lines of their own. A doc comment on such a property is the doc comment of that property, and stays. A property written on the constructor's line has no room for one without a change to the code. Its description then stays in the doc comment of the type. A declaration does not take a doc comment because a sibling has one. A sentence moved onto a property is deleted when it only restates the property's name and type. The doc comment of the type keeps a fact about several properties together. Examples are an invariant between two of them (rule 8.1), and a summary that names the parts which define the concept (rule 21.3). A statement of where the range of a node starts or ends stays in the doc comment of the node's type. It stays there also when its `loc` and `endLoc` are properties of the constructor.

```kotlin
// Bad: the doc comment repeats the name and the types.
/** The roots with the block name [blockName]. */
fun rootsWithBlockName(blockName: String): List<ResolvedRoot>

// Good: the doc comment gives an order, which the types do not say.
/** The roots that declare [blockName], in declaration order. */
fun rootsWithBlockName(blockName: String): List<ResolvedRoot>
```

**22.2** An override with no doc comment inherits the doc comment of the member it overrides, in KDoc as in Javadoc. Outside a user-facing API, an override has no doc comment of its own, unless it narrows that contract. A copy of the inherited contract would put the fact at two homes (rule 8.1).

```kotlin
// Bad: the override repeats the doc comment of `LanguageClient.logMessage`.
/** The log message notification, which the server sends to ask the client to log a message. */
override fun logMessage(params: MessageParams?) {}

// Good: the overrides have no doc comment, and what they share is in the doc comment of `NoopClient`.
override fun publishDiagnostics(params: PublishDiagnosticsParams?) {}
override fun showMessage(params: MessageParams?) {}
...
override fun logMessage(params: MessageParams?) {}
```

A `toString` whose form a consumer reads, such as the dumper of a golden test, narrows the contract of `Any.toString`. Its doc comment states the form, and that the form is stable. The stated form is its contract, so it stays also when a body of a few lines shows it. Here, this check comes before rules 2.1 and 22.1. It names no consumer, and the consumer points at the `toString` (rule 8.1). Any other `toString` has no doc comment, not even a note that it is for debugging.

```kotlin
// Bad: the doc comment names its consumer, a test of another module.
/** The step as `name:Scope`, such as `dep:Dep`, which `GoldenResolutionDumper` in `:xdl-defaults` writes. */
override fun toString(): String = "$name:${scope.qname.last}"

// Good: the doc comment states the form, and that it is stable.
/** The step as `name:Scope`, such as `dep:Dep`. Its form is stable. */
override fun toString(): String = "$name:${scope.qname.last}"

// Good: the consumer, in `:xdl-defaults`, points at the `toString`.
// Each step reads as `Step.toString` in `:xdl-eval` writes it.
val qualifiedPrefix: String = path.steps.joinToString(".") { it.toString() } + "."
```

### 23. Document a user-facing API, schema or command line for its users

The user of a user-facing API or schema reads its documentation, not its code.

**23.1** In a user-facing API, every public member has a doc comment: methods, properties, constructors, enum constants and annotation elements. A short summary is enough (rule 18). As in rule 2.1, when almost everything is clear from the name and the type, give what is not clear. Examples are an order, a unit, when a value can be absent, or when it is available. When everything is clear from the name and the type, the doc comment is still required. Look first for what the signature does not show: what the type matches, who writes or calls the member, and when. Name who writes or calls it by its role, such as Gradle or the plugin author (rule 10.3). For example, a reaction whose `T` is `ExtensionFacade` runs at every activated extension that has a generated facade. The Java compiler writes `BindReactions`, not the plugin author. Here, this requirement comes before rules 1.1 and 2.1. An override in a user-facing API inherits its doc comment (rule 22.2), and has one of its own only when it narrows the contract.

These APIs are user-facing, and no other:

- `xdl-api` of gradle/gradle (package `org.gradle.api.xdl`), except its `internal` package;
- the Java code that `xdl-plugins` generates, which plugin authors read in their reactions;
- the task and extension types that `xdl-plugins` registers, which users configure in their build scripts.

The only user-facing schema is the Gradle bootstrap schema, `settings-bootstrap.xdls` in `xdl-runtime`, which the users of Gradle XDL read in their editor. In it, every declaration and every property has an XDL doc comment.

The modules `:xdl-json` and `:xdl-lsp-manifest`, which this repository publishes, are not user-facing. Their users are modules of this repository and projects of gradle/gradle, maintained with them.

```java
// Bad: a member of a user-facing API with no doc comment.
List<?> ancestors();

// Good: a short summary, with the order, which the type does not say.
/** All enclosing facades, nearest first. */
List<?> ancestors();
```

**23.2** Give the contract itself in the doc comment or the XDL doc comment, and no reference to a spec, which its user cannot open. A term that only a spec defines is defined in the doc comment where it is first used, or replaced by its plain meaning. This holds also when the contract is long, and for a rule whose home is a spec (rule 8.3). For example, the labels of `ConfigurationNode.resolvedBranch()` are given in its Javadoc. A reason that only maintainers need, such as a `Deliberate:` about the implementation, goes in the code that implements it, not in the doc comment or the XDL doc comment. For a declaration with no body, it goes in a line comment on the line above that comment (rules 5.2 and 6.3). A user of a published jar cannot open a file in this repository. A user-facing doc names a plugin, a file or a tool that its user writes or applies, as part of its contract. That is not naming a consumer (rule 10.3).

```java
// Bad: the doc comment refers to a document that the user of the jar cannot open.
/** The label of the branch this node's value resolved to, in the vocabulary of the language spec. */
String resolvedBranch();

// Good: the contract itself.
/**
 * The label of the branch this node's value resolved to, when code reads the node as a union. This
 * vocabulary is the contract of every implementation, since code that reads a union value may switch
 * on it. ...
 *
 * <ul>
 *   <li>A record: its simple name ({@code "FileSink"}). An alias of the record does not change
 *       it. With {@code type AR = R}, the branch {@code AR} reports {@code "R"}, because a
 *       transparent alias of a record resolves to the record.</li>
 *   ...
 * </ul>
 * ...
 */
String resolvedBranch();
```

**23.3** Point at the usage text for the command line of a program. A program's command line has users too, but its user reads its usage text and its README, not its source. Its contract is given there, in full: the verbs, the options, the output and the exit codes. A comment about the command line points at the usage text in the code, such as `USAGE`, not at the README. The usage text is in the code, as the comment is, and the README is written for the user (rule 8.3). The doc comment of `main` holds what a maintainer needs, why the contract is shaped as it is. It does not state again what the usage text says, also where the usage text says it less precisely. A fact of the contract that the usage text does not hold, such as an exit code, is stated in the doc comment of `main`. So is a fact that only a caller of `main` sees, such as the exit code of an exception that escapes `main`. A program with no usage text has its command line, its options and its exit codes in the doc comment of `main`.

```kotlin
// Bad: the comment points at the README for the contract of the command line.
/**
 * Runs the `xdl-lsp-client` program. The README of this module documents the verbs, the output and the
 * exit codes for the program's users.
 */
fun main(args: Array<String>)

// Good: the comment points at the usage text, and holds why the contract is shaped as it is.
/**
 * Runs the `xdl-lsp-client` program, whose command line is [USAGE]. ...
 *
 * Deliberate: [Validator] omits `processId` and sends no `shutdown` or `exit`. The server then stays
 * warm for the next run, which is the client contract that `SocketServer` in `:xdl-lsp` serves.
 * ...
 */
fun main(args: Array<String>)
```

### 24. Take a generated Java doc comment from its schema

**24.1** The generated Java is an exception to rules 21.1, 21.3, 22.2, 23.1 and 23.2. A generated type or member has a doc comment when its schema declaration has an XDL doc comment. It also has one when its Java name is escaped or mapped. The generator writes that doc comment. It holds the XDL doc comment, when there is one, escaped for Java and with its references translated. To change that text, change the schema. The rules of an XDL doc comment (section "How the rules apply") apply to the XDL doc comment that the generated doc comment comes from, when that comment is in scope. The rules of a doc comment apply to the fixed text of the generator. The short lines of the doc comment for an escaped or mapped Java name, such as ``/// xdl property `for`.`` or ``/// xdl symbol `reject-all`.``, are kept. They contain the name in the schema, which is not visible in the Java code. Their first word, `xdl`, is an exception to rule 16.1. A generated member with no schema declaration, such as `toString()`, `from` or the nested `Impl$` class, can have a fixed doc comment from the generator. The lines for an escaped or mapped name also come from the generator.

```schema
record Reserved {
  /// The platform that the build targets, such as `jvm`.
  for: String
  for_: String
  ...
  ordinary: String
}
```

```java
public interface Reserved extends Facade {
    /// The platform that the build targets, such as `jvm`.
    ///
    /// xdl property `for`.
    Provider<String> for_();

    /// xdl property `for_`.
    Provider<String> for__();

    ...

    Provider<String> ordinary();
    ...
}
```

## Structure of a file

### 25. Put sections in the code

**25.1** When a file has sections, put them in the code first, so that no separator comment is needed:

- In a test class, a section of tests is a Kotest `context("...")` block. The name of the section is then in the test tree of the IDE and in the test reports. The tests of the section can be run together.
- In other code, including the helpers of a test class, a file with sections often has more than one job. Split it into files, or put the helpers of a section in a nested `object`.

When the sections stay in one file, mark each section with a custom folding region. Then the section can be folded and found in the IDE (in IntelliJ, with Navigate | Custom Folding). In an editor that does not fold them, the markers still read as the names of the sections. In a YAML file, such as a test scenario file, a section is marked with `# region <name>` and `# endregion`. In a CI workflow, a job is a section, and no region marks it. In a language with no line comment, such as CSS, a section is marked with `/* region <name> */` and `/* endregion */`, and the comment under the marker is a block comment of its own. In an Emacs Lisp file, a section is a `;;;` heading, a name and nothing more, as Emacs's conventions have it. A region marker is indented as the items it groups, such as the scenarios under a `cases:` key. The region marker is a name and nothing more, with no code span. The name of a region follows rule 10.3, and names no consumer.

A region whose name says what it holds has no comment (rule 2.1). Nor has a region named after a heading of a spec. The file comment, or the doc comment of the type that holds the region, cites that section (rule 10.1). Otherwise what the section is for goes in a line comment right under the region marker, at its indentation, followed by an empty line. It says what the name does not, such as why the members are together, and does not open with "The functions of this region". A file such as a `.gitignore` or a `.gitattributes` has no folding convention. In such a file, a comment above a group of lines that says why they are there is a line comment about those lines, not a separator comment.

In a YAML scenario file, a region holds only a group of scenarios, and a scenario on the file's own topic stays outside any region. A group with scenarios in `valid:` and in `invalid:` gets a region in each list, under the same name. The comment of each region describes only the scenarios of its list. Regions do not nest. The comment of a region may be a noun phrase for what the inputs stand for (rule 9), such as "Keys that parse, though no key type accepts them." A comment under a `- name:` line says what neither the scenario's name nor its input shows. It is about its scenario, or about a group smaller than the region when it gives the group's extent (rule 26.3). Such a comment is not a separator comment.

```kotlin
// Good: the name of the region says what the section is for.
// region Cursor helpers
private fun peek(): Int = ...
private fun advance(): Int = ...
// endregion

// Good: what the section is for, in a comment under the marker.
// region Facts about a kind
// `ParserImpl` and `lexTokens` both read a kind through these functions, so that the two split the keywords the
// same way.

/** Whether [kind] is one of the ten structural keywords (`README.md`, "Names And Keywords"). ... */
internal fun isStructuralKeyword(kind: TokenKind): Boolean = ...
...
// endregion
```

No other form of separator comment is used. A comment that heads a group of declarations is a separator comment too. It becomes a region, with its name in the marker and, when the name does not say it, its purpose under the marker. A doc comment on the first of several declarations that describes them all is a separator comment too. Its fact goes to the declaration that makes it true (rule 8.1), or to a region. A separator comment over a fixture that the tests after it share becomes a line comment on that fixture (rule 22.1). Inside a function, the step headings of rule 1.2 are not separator comments.

### 26. Lay out the lines of a comment

**26.1** A comment that is not a doc comment is a line comment, such as `//` or `#`. A block comment, `/* … */`, is used only where the language has no line comment, such as CSS. In Java, it is also the argument label of rule 1.1. In Kotlin, a call to a Java method may label its arguments with `/* name = */`, since a Java method takes no named argument. Each line of a line comment is marked as a comment, also when a diff or a search result shows that line only.

```kotlin
// Bad: a block comment, where the language has a line comment.
/* The link stands for macOS's `/var`, a link to `/private/var`. */
Files.createSymbolicLink(alias, real)

// Good: a line comment.
// The link stands for macOS's `/var`, a link to `/private/var`.
Files.createSymbolicLink(alias, real)
```

**26.2** A comment line is at most 120 characters long, indentation included. The length of a line with a trailing comment includes its code. A longer sentence is wrapped onto the next line of the same comment. The wrap does not split a code span. Nor does it split a heading, the name of a scenario or a region, or the text of a message, cited in quotes. A search for such a text does not find it when a line break splits it. A wrap may fall between a file and its heading or its §. A code span or a URL that does not fit in the room left goes on a line of its own. That line may exceed 120 characters when the span or the URL is too long to fit. The continuation lines of a KDoc or a Javadoc start with ` * `, the star under the first star of `/**`. A KDoc or a Javadoc of more than one line opens with `/**` and closes with ` */`, each on a line of its own. The continuation of a wrapped tag or list item may indent further, to align with its text. An editor wraps a line longer than its window, or hides the end of the line past the edge of the window. Either way, the reader loses the shape of the comment.

```kotlin
// Bad: a comment line of 208 characters, indentation included.
        // A root must stay inside the build tree, since a consumer of the universe scans and reads the directory it names. When this function returns null, `decode` keeps the other selectors of the universe.

// Good: the sentence is wrapped onto the next line of the same comment.
        // A root must stay inside the build tree, since a consumer of the universe scans and reads the directory it
        // names. When this function returns null, `decode` keeps the other selectors of the universe.
```

**26.3** A comment goes on the line above the code it is about. Rules 5.2, 6.3 and 23.2 put some comments about a declaration on the line above its doc comment. A trailing comment holds one clause about its own line, not about the lines after it. It says what its line does not show. Its line follows rule 26.2, code included. Deleting or moving a trailing comment also removes the spaces that aligned it. The trailing reason of a suppression holds one clause too, about the declaration that its annotation covers (rule 5.2). A reader reads a trailing comment with its line, and takes it to be about that line only. A comment about a test, or about a Kotest `context` block, goes on the first lines inside its body. This holds for a JUnit test method too, with a line comment and no doc comment. A comment at the top of a `context` body that is about its first test only goes in that test's body. The reader takes a comment at the top of a `context` body to be about the whole block. In a YAML scenario file, a comment about a scenario goes under its `- name:` line, in the same way. In Kotlin as in YAML, a comment about a test or a scenario and the next few goes where a comment about the first of them goes. It gives their extent, such as "in this test and the next two" or "in this scenario and the next three". A YAML comment names another scenario of its file by its name, in quotes and verbatim. In a CI workflow, a step's `name:` is its heading, and no comment numbers the steps. A comment refers to another step by its `id`, as a code span, so a step that a comment refers to has an `id`. A comment about one step goes above that step. The comment of a job holds only what is about the job or about several of its steps.

```kotlin
// Bad: a trailing comment about the next line.
Json.formatOf("{\"format\": \"1\"}").shouldBeNull() // the next line is an older server's `list-scripts`
Json.formatOf("[\"settings.gradle.xdl\"]").shouldBeNull()

// Good: a trailing comment is one clause about its own line.
Json.formatOf("{\"format\": \"1\"}").shouldBeNull()
Json.formatOf("[\"settings.gradle.xdl\"]").shouldBeNull() // an older server's `list-scripts`
```
