# Visual editor: UX requirements (DRAFT)

The requirements and recommendations that the owner gave for the clients of the visual editor:

- the Visual tab of the IntelliJ plugin (`editors/intellij/plugin`, Compose and Jewel);
- the Visual pane of the web playground (`js/playground-app`).

The model that the clients render is `visual-editor-model.md`. The edits that they ask for are
`visual-editor-edits.md`, which also records the planner rules listed under §8.

Each item is marked **done** or **open**. A **done** item is built and tested. Where the item is
visual, the owner has also checked its looks in the test IDE, unless the item says that it is not yet
checked. An **open** item is asked for and not built yet.

## 1. Principles

- **Display names first.** A row, a menu item or a preview names a thing by its display name (the
  docs' `# heading`). The code name is secondary. **done**
- **Code is shown as code.** A code name is set in the editor's monospace font, when it is shown
  beside a display name and when it is the title because there is no display name. **done**
- **Icon-only buttons.** Row actions are icon buttons with a tooltip, with no text labels. A label
  beside an icon breaks the style. **done**
- **Idiomatic platform UI.** The tab uses the platform's own controls and patterns (toolbar, popup
  menus, find bar, diff panel, undo manager). It uses only public APIs, never `@ApiStatus.Internal`
  ones. **done**
- **No silent data loss.** An edit that deletes what is written in the file says so and asks first.
  An edit that only leaves properties needing a value applies at once, since nothing is lost.
  **done**

## 2. Layout

- **Layouts:** "Text", "Text and Visual Editor" and "Visual Editor". The user switches them from the
  editor toolbar (not from tabs), as for the preview of the Markdown editor. Text is the default.
  **done**
- **Side by side** and a **vertical split** option, and a **compact layout** when the Visual side is
  narrow. **done**
- **A minimum width** for the Visual editor: 420 px, enough for the buttons of a selected row. The
  divider of the split stops there. When the window is narrower still (only the Visual editor, in a
  narrow window), the tree keeps that width and is clipped at the right. It does not squeeze its
  controls until a range hint covers a value. **done**
- **No duplicate tab.** The `.xdl` file opens as one composite editor, and the platform's plain text
  editor is hidden. A restored tab from an old session can need closing and reopening. **done**
- **Floating "Open in Visual Editor" button**, shown only in the plain Text layout and never while
  the Visual side shows. **done** The plugin shows it in a narrower case: only in a plain text editor
  of an `.xdl` file outside the composite, which the IDE can open when it restores the tabs of an
  earlier session (`XdlFloatingToolbarProvider`). The Text layout of the composite has no button,
  since it has the platform's layout switcher. Whether the Text layout of the composite should show
  the button too is an open question for the team.
- **The Visual editor action toggles** (Alt+Shift+V, the editor popup, Tools | XDL). From Text, it
  shows the Visual editor in the layout that it last had (Text and Visual Editor, or Visual Editor;
  remembered). While the Visual editor shows, the action goes back to Text, and its name says so
  ("Hide Visual Editor"). **done** When the action shows the Visual editor, the Visual editor takes
  the keyboard focus at once: on its selected row, else on the tree. When the action goes back to
  Text, the text takes the focus the same way. **done**, not yet checked in the test IDE
- **Caret sync.** In the split layout, selecting a row moves the text caret to the row's written text
  and scrolls the text to it, also when the caret is already in that text. Moving the caret selects
  the row under it, opens the containers around the row and scrolls the tree to it. **done**
  - An applied edit also moves the caret, in every layout, so that the user sees what the Visual
    editor put in the file. The caret goes to the first non-blank character of the first text that
    the edit wrote, and the text scrolls to it.
  - A property added on its own line is inserted as a newline and its indent, at the end of the line
    before. The written text then starts one line above the property, and its first non-blank
    character is the first character of the property.
  - After a plan that only deletes, the caret goes where the deletion was.
  - The selection does not follow this caret move. The row of the edited value stays where the user
    is (§4).
  - Both clients: the plugin's `EditFollow.caretAfter` (tested by `EditFollowTest`), and the web
    pane's `writtenAfter` (tested by `VisualTreeSpec`). The web pane also marks the written text
    until the mark of a selected row replaces it.

  **done**, not yet checked in the test IDE
- **Schema edits show at once.** An edit of a `.xdls` schema, in an editor or on disk, refreshes
  every open Visual editor. The refresh comes after the server has rebuilt the universe and
  evaluated the file again. A new manifest from a Gradle sync refreshes them too. So does an edit of
  a defaults host or a plugin descriptor that reaches the file. The server tells the client when to
  refresh (`xdl/editorModelChanged`, `visual-editor-model.md` §12). Changed rows flash, as for an
  edit of the file itself. A row flashes only when what it shows changed:
  - An element added or removed before others in a list shifts them by one. They are the same
    elements, so neither they nor anything in them flash.
  - An edit above a rule written in the file can move the rule without a change to it. A value that
    such a default or preset sets does not flash, since the value and its source are the same. A
    source is compared without its offsets.

  **done** `ModelRows.changedIds` in `:xdl-editor-presentation` does not meet the last rule today.
  It compares a source with its offsets, so every value that a moved rule or preset sets flashes
  (the `TODO` there).
- **Jump to Source** (the platform's Cmd+Down) from a row opens the text at what is written in the
  file. It keeps the split layout and focuses the text. **Back** returns to the row. **done**

- **Empty file.** An empty file (no top-level body, comments aside) shows "This file is empty." in
  place of a message. Under it are the roots that the file can start with, then its root presets
  under "Presets". Each choice shows its display name, the code name that the file will contain, and
  the first paragraph of its docs. The code name is always shown, since the page has no toolbar to
  turn code names on. The first choice takes the focus. A click, or Enter or Space on the focused
  choice, writes the file's first body (`app {}`) through `switchRoot` or `applyPreset`
  (`visual-editor-edits.md` §6.2). The plugin applies the edit at once, since nothing is dropped. The
  edit is one undo step, and the tree then shows the root with its required properties missing. A
  file with no root for another reason (several bodies, an unknown block name) keeps the message
  "This file defines no root yet.", because its text has to be fixed first. **done**, not yet checked
  in the test IDE

## 3. Toolbar

- **Undo and Redo** buttons, enabled in step with the IDE's history. Their tooltips show the action
  name without the menu mnemonic marker. **done**
- **Undo while a field has focus** first undoes the uncommitted typing of the field, then the file.
  Redo puts the typing back. Gap: Edit | Undo from the menu bar still reaches the field, since only
  an internal API could change that. **done**
- **Filter** as an icon dropdown, not a row of radio buttons. **done**
- **Find** (Cmd+F, or typing in the tree): a find bar with highlights, a match count, and next and
  previous. It searches titles, code names, values and, while docs are shown, docs. **done**
- **Show code names** toggle: off by default and remembered. It shows each code name in monospace
  beside its display name, in rows and in pickers. It never shows one beside an editable key (a
  preset's or an entry's), since the key's field already shows that code. **done**
- **Show documentation** toggle: on by default and remembered. Off, it hides the docs lines under
  rows and in the pickers. The tooltip keeps them. **done**

## 3a. Keyboard and focus

- **The tree takes back a lost focus**, so that Up and Down keep working, also after the toggle of a
  double-click and after a remove and its undo. When the rows change while the tree or a row holds
  the keyboard focus, and a frame later neither holds it, the tree takes the focus. A field being
  typed into, or the text editor, keeps its focus. Every focus change of the tree and of a row is
  written to the timing trace (§12, `focus: …`), so that a report can say where the focus went.
  **done**, not yet checked in the test IDE. The root cause of the loss is not confirmed, and the
  guard is defensive.
- **Every row is a focus stop**, immediately before its own controls in the tab order. Tab goes to
  the row, then to its controls, then to the next row. The open/close arrow is not a focus stop,
  since it would show no focus. Left and Right on the row open and close it. A row selects itself
  when it or one of its controls takes the focus. **done**
- **Arrows on a row** move as in the platform's trees. Up and Down go to the row above or below. Left
  closes the row or goes to its parent. Right opens the row or goes to its first child. Home and End
  go to the first and the last row. The row moved to takes the focus and scrolls into view. **done**
- **Up and Down inside a control** (a field, a picker, a checkbox) also move to the row above or
  below, and the focus goes to that row. The control keeps its other keys. A field is one line, so
  nothing is lost. The only exception is a field whose suggestion list is open (§5, class names). It
  keeps Up and Down to move through the list. **done**
- **Delete or Backspace on a focused row** performs the delete of the row. This holds for the row
  itself and not for a control in it: Backspace in a field keeps deleting text. The delete applies
  at once with no confirmation, since the platform's undo reverts it. The delete is the action that
  the row's buttons offer, as follows:
  - A removable item (a list element, a map entry, a container op in a rule body, a rule, a preset)
    sends the remove that its buttons offer (`removeElement`, `removeOp`, `removeRule`,
    `removePreset`).
  - Any other row with something of its own in the document sends its `reset` (a property written in
    this document) or its `deactivate` (an extension that this document activates).
  - A row that offers none of these does nothing. Such rows are an unwritten property, an extension
    that a default activates, an item in a restricted container, and a row under an inactive
    extension, under an unset record or under an item not written in this document.

  After a remove, by key or by its button, the next of the container's live items takes the place of
  the removed item. It takes the selection and the row focus, else the container takes them. Delete
  pressed again then goes on down the list. The planner names that item as the plan's `select`
  (`visual-editor-edits.md` §1). `PlannerInvariantsSpec` checks it over the scenario corpus. The
  plugin focuses the item when the model with the change arrives (`EditFollow.focusesResultRow`). A
  reset or a deactivate leaves the row in the tree, and its focus with it.
- **Enter on a focused row** depends on the row:
  - A collapsed row opens and an open row closes, and the row keeps the focus. This is for a record
    value, an active extension, a container with items, a rule, a preset and an op: every row that
    the arrow and a double-click toggle.
  - On an editable row, the focus goes into the row's control, so that the user can type at once. A
    value field has its text selected. A map entry's key field or a preset's name field has the
    caret after the text. The control can also be a branch picker, a dropdown or a checkbox.
  - On a missing or unset row, the focus goes to the control that adds the row. That control is a
    record's "Add" button, or a container's "Add element" or "Add entry" ("Add rule" or "Add preset"
    for a rule slot). It is also the "Override" of a non-scalar inherited value, or the checkbox of
    an available extension. The field of an unset scalar is what sets it, so Enter goes into the
    field.

  On a missing or unset row, the control that adds the row comes before the toggle, so that Enter on
  a missing record or container reaches its add control. An unset record and an available extension
  have a read-only view under their rows (`visual-editor-model.md` §10 and §13). Enter on such a row
  adds the row, and Right or a click on the arrow opens the view. When the row is read-only, Enter
  only toggles it.

  Esc inside a control returns the focus to the row, as Up and Down do. This holds when the control
  does not take the Esc itself, since the cancel of a draft and the close of a suggestion list come
  first. The toggle of a double-click asks for the focus of the row again after the toggle, so that
  the keys keep working.

  The decisions of the Delete and Enter keys are `NodeEdits.deleteAction` and
  `NodeEdits.enterAction`. Both clients: the web pane reads them from `:xdl-editor-presentation`
  for the keys that `VisualKeys.rowKey` maps, and the plugin from its own copy of `NodeEdits` (§9).
  **done**, not yet
  checked in the test IDE (its looks and its focus moves)
- **Typing a letter or digit** on a row starts a search with it, as the speed search of a platform
  tree does. Esc closes the find bar and returns the focus to the row. **done**
- **The completion shortcut** completes in the focused text field. The shortcut is the IDE's Code
  Completion action as the user's keymap binds it, Ctrl+Space by default. A field with suggestions
  (§5, class names) opens its list for the text that it holds, the file's own value included, also
  after Esc. Any other field does nothing. In no field does the shortcut type its character. IntelliJ
  plugin only: the web pane has no suggestion list, since it has no class index. **done**
- **Go to Declaration** navigates from the selected row as the text editor's Go to Declaration does
  on that row's name. It runs from the platform's Cmd+B or Ctrl+B as the user's keymap binds it, and
  the entry of the Navigate menu, while a Visual tab has the focus. The row has no button for it,
  since the button would only repeat the shortcut. A context menu on the rows, with this action as
  one of its entries, is a future improvement (§10).
  - For a name written in this file, a client with a server asks the server
    (`textDocument/definition`) at the name, or for a rule at its head, and opens its answer, as the
    text editor does with the caret there. The name can be a property, an extension, the
    root, a typed record head, a rule head, a preset invocation or a preset entry. The answer is the
    property's declaration in the schema, the extension's, the record's, what the head resolves to,
    or the preset's entry. With no answer, nothing happens, as in the text.
  - A row not written in this file goes to its schema declaration (the model's `declaredAt`,
    `visual-editor-model.md` §3). Such a row is an inherited, unset or missing property, or an
    available extension.
  - An inherited element or entry has no `declaredAt`, so it goes to where its value comes from.

  The jump is a navigation, so Back returns to the row. A jump within the file opens the text half,
  as Jump to Source does. The start position of the jump for a row is `NodeNavigation`. The web
  pane reads it from `:xdl-editor-presentation`, and the plugin from its own copy (§9).

  The web pane handles F12 and Ctrl+B or Cmd+B on a focused row, as far as a page with no server
  can. It marks the declaration that the model carries (`declaredAt`, else the source of the value;
  `NodeNavigation.knownDeclaration`) in the pane that holds its document, and scrolls it into view.
  That pane is the schema pane for a schema declaration, and the configuration pane for a rule or a
  preset in it. A written name is not sent to a server (`textDocument/definition`), and there is no
  Back. **done**

## 4. Rows

- **Names written in this file** use the IDE's "modified" file-status color. **done**
- **An error shows once**, under the row it belongs to. That row is the deepest node whose written
  range holds the error. A node's diagnostics hold every error in its range, so the diagnostics of
  its ancestors repeat it. The root's hold none, and neither do an extension's outside a rule body
  (`visual-editor-model.md` §3).
  - When that row is hidden in a collapsed container, the error shows under the nearest visible
    ancestor instead, and only there.
  - A row with one error shows its text. A row with several errors (a collapsed container with errors
    inside) shows their count, `3 errors`.
  - An edit's refusal shows under the row that the edit was made on.
  - The row whose red line shows something also carries the platform's red error icon. This holds
    for that row only, read-only, compact or not. The icon is in the trailing slot that the warning
    triangle takes, and both can show, the error first. Its tooltip has the row's errors: the text
    of the single error, or the count that the red line shows and then each error under it, or the
    refusal.
  - A container whose errors are on rows shown under it carries none of this.

  **done**
- **Source column:** an icon and its label together, or neither (schema default, a plugin,
  settings, project or init default, composed, preset, an activation made elsewhere). A default of
  another layer has its label alone. The compact layout shows only the icon of a source that has
  one (§11). A value that a preset gives reads only "preset". The tooltip says which preset. A
  conflict, a missing value and an unset value take a state icon before the value, and not a
  source. A removed item takes a state icon too, and keeps the source that added it. **done**
- **Kind icons** for presets, extensions, lists and maps, beside the name. **done**
- **Tooltip:** first the row's title in bold, since the row can cut it short. Then the path and the
  type, the docs, and where the value comes from. **done**
- **Docs as Markdown.** A doc comment is CommonMark. The tooltip, a row's docs (the summary and the
  docs in full) and the summary of a menu item render it with the platform's Jewel Markdown, styled
  by the IDE's theme.
  - While a find query matches a node's docs, they show as plain text with the matches highlighted,
    since the matches are offsets into the raw text.
  - A summary that is not one paragraph (a list, a heading) is plain text too.
  - A summary opens the docs in full when the docs go on past it (the summary then ends in " …"),
    and when it is cut off at its third line. One paragraph wrapped over several comment lines is
    not more than its summary.
  - Only web links open, and only from the docs in full. The click on a link does not also fold the
    docs.
  - A doc reference (`[Name]`) shows as written.

  **done**
- **Selection** switches at once. Only the highlight of a change fades. A row is selected when the
  focus enters one of its fields. After an edit, the selection follows only an item that appears or
  moves (an add, a move), and after a remove it goes to the item that takes the removed item's place
  (§3a). The edit of a value leaves the selection where the user is, since the user can have moved on
  while the value committed. Side by side, the caret that an applied edit shifts does not select a
  row. Only the user's caret does. **done**
- **Lists:** items are bullets, not indexes. The editor of a scalar item follows its bullet
  directly. A record element is titled by the display name of its record (else by its code name),
  after the bullet. **done**
- **Maps:** entries carry the bullet. A `:` is centered between the key and the value. **done**
- **Containers** show "empty" when written or given empty, else their count ("3 items", "2 entries",
  "1 rule", "2 presets"). **done**
- **Nesting guides**, as the editor's indent guides: a vertical line under the triangle of each
  expanded row, centered on it and starting just under it, the top level included. Collapsed rows
  have none. **done**
- **Defaults and presets slots** sort after the other properties. **done**
- **Rules:** a defaults rule is titled by its own display name, else by the display name of what its
  head targets, else by its head as written. A preset is titled by its key. A preset with a display
  name (its docs' `# heading`) shows the name read-only on a line of its own above the key, drawn as
  the title of a record. The fold arrow is on that line, and the key field is under the title text.
  The value column says what the preset is for ("for Java application"). The tooltip has the head as
  written. **done** The two clients differ today: the IntelliJ plugin's copy titles a preset by its
  key, while `ModelRows.title` takes the preset's display name first, then its key. The difference
  shows on a read-only preset row, in speed search and in labels. Which title is the design is an
  open question for the team.
- **Inactive extensions:** an available extension shows its schema read-only until it is activated.
  **done**
- **Unset records:** a record property not written in this document (not set, or missing) shows
  the schema of the record read-only, the same way, one level deep. Its "Add" is the way in. The
  depth limit is a requirement, since a record may contain its own type (`visual-editor-model.md`
  §13). Every row under it is read-only and says so on hover: "Add the record to edit" in the
  plugin, `ModelRows.UNSET_RECORD_NOTE` in the web pane. Both clients, through
  `ModelRows.insideUnsetRecord`: the web pane that of `:xdl-editor-presentation`, which it reads
  through `readOnlyNotes`, and the plugin its own copy (§9). **done**, not yet checked in the test
  IDE
- **Required, not missing, before the record exists.** These read-only views are those of an unset
  record and of an available extension. In them, a required property that the record or extension
  will need reads "required" in the info color, with the not-set icon. It does not read "missing" in
  red with the error icon, and the Problems filter leaves it out. Nothing is wrong until the record
  is added. The record's own row keeps its state, so a required record that is not written still
  reads "missing". Both clients, through `ModelRows.schemaOnly` and `required`: the web pane those
  of `:xdl-editor-presentation`, and the plugin its own copies (§9). **done**, not yet checked in the
  test IDE
- **Warnings:** a row that the toolchain warns about shows a yellow triangle beside its source
  label. Its tooltip has the message (without its code), and a one-line fix where one is obvious.
  The Problems filter keeps such rows. The editor uses only existing warnings and their
  infrastructure, and adds no warning kinds of its own. The warnings are those of the evaluation,
  such as `W-COMPOSE-NONEMPTY-EMPTY-SEED`, and the document's own defaults warnings, such as
  `W-DEFAULT-REDUNDANT`, `W-COMPOSE-NOOP-REMOVE`, `W-DEFAULT-CONFLICT` and `W-PRESET-INTERPOSITION`.
  Each shows on the innermost row whose written range holds it, and is not repeated on the parents
  of that row (`visual-editor-model.md` §11). **done**

  A fix is found by the code that ends a warning's message (`ModelRows.WARNING_FIXES` in
  `:xdl-editor-presentation`). Today the fix of `W-DEFAULT-CONFLICT` never shows. The message of a
  conflict ends in a detail in parentheses and holds no code, and the model keeps only a warning's
  message. How a conflict warning gets its fix is an open question for the team. The conflict
  messages could carry their code, which the rule of `DiagnosticCodes` in `:xdl-eval` excludes and which
  changes goldens. The model could carry each warning's code, a change of the wire form of
  `Node.warnings`. Or the fix could go.
- **A field's text is the user's until the user gives it up** (the shared `FieldState`, and
  `FieldStore` in the IntelliJ plugin). A text field is in one of four phases:
  - *Idle*: the field shows the file's value and takes each new value as it arrives, focused or not.
    A list's rows are its positions. When an element is added before this one, the row shows the
    element now before this one, and the field shows that element's value.
  - *Typing*: the text differs from what was last committed.
  - *Sent*: the text is committed and sent as an edit, and the server has not answered yet.
  - *Refused*: the server refused the edit.

  In the typing, sent and refused phases, the field keeps its text whatever the file or the model
  shows. A refresh never replaces what the user typed. A refused value stays in the field, with the
  refusal under its row, until the user types, leaves the field, or drops the text with Esc, an
  undo or a redo. When the user types, the text is the user's again, and the next commit clears the
  refusal. When the user leaves the field, the file's value shows again, and the refusal goes.

  The drafts belong to the editor, not to the rows. A draft survives when its row leaves the
  composition. It follows its node through the editor's own edits that change node ids
  (`FieldKeys`). Such an edit adds, removes or moves an element before it, renames a key, or makes
  the row of a new item the written node. A value typed into the field of a new map entry while the
  entry is written is kept. Ids that an edit from elsewhere changes (the text editor, an undo) are
  not followed, since no field is being typed into then.

  `FieldKeys.translate` does not meet this rule today in three cases, each a `TODO` there. A draft
  under a rule or an op keeps its old id after an operation on rules or on ops shifts or removes
  that rule or op, since those ids are positions too. The drafts of a removed preset, and of a
  removed map entry under a key that is not an integer, are kept. A removal of a map entry under an
  integer key reads as the removal of a list element, which moves a sibling's draft to the id of
  another entry.

  A refusal of an operation that is not a field's (a removal, a move, a preset) shows under its row
  until the next operation on that node. Both clients: the phases and the key translation are the
  shared `FieldState` and `FieldKeys` (`:xdl-editor-presentation`). The web pane holds its drafts in
  `FieldDrafts` (tested by `FieldDraftsSpec`), and the plugin in `FieldStore`. **done**
- **A sent key shows until the model has it.** A set value shows its literal until a model carries
  it (`pending`). The same way, a renamed key shows the key sent, so that the slider of a key does
  not go back to the old key between the edit and the refresh. A pending item that is not sent (one
  left at the container from an earlier attempt) stays pending when a refusal reaches it. A refusal
  never drops it. Some container edits meet errors: a key that the map has, a key that its type
  rejects, and a map or list written in the file with a duplicate key or a rejected element.
  `container-errors.yaml` and the plugin's `NewItemsTest` assert their results. The web pane's
  `NewEntries` keeps the item too. It drops the item on an edit to its container or to anything
  above it (`FieldDraftsSpec`). **done**
- **One control per scalar, wherever it is entered** (`ScalarControl`). These render the same
  `Control` the same way: the value of a property or an element, the key of a map entry, and a part
  of a new item. A Bool is a checkbox, a set is its dropdown, a number is its field with a range
  hint or a slider, and text is its field with suggestions. For example, a Bool map value is a checkbox on the
  pending row too, and a refined Int key gets its slider. **done**
- **A pending item is written as its parts are typed.** Every field of a pending row commits on the
  pause in typing, as any field does. An entry is then written as soon as its key is in, and a preset
  as soon as it is named. The typing continues in the field of the written row. A pending Bool value
  reads `false`, the value that it carries. A preset's pending row renders its head as the row of a
  written preset does ("for Java library", with the head and what it resolves to in the tooltip). Its
  name field reads "preset name" until it is typed into. The name commits on the pause in typing, as
  any field does, not only on Enter. The key field of the written preset then takes the focus, with
  the name typed so far, and further typing renames the preset. The row of a map entry and the row of
  a preset are identified by their place, not by their key, so a rename keeps the key field and its
  focus. **done** Under a filter or a search, `ModelRows.filtered` in `:xdl-editor-presentation`
  does not meet this today. It identifies such a row by its node's id, which a rename changes (the
  `TODO` there).
- **The ops of a rule-body container are its items.**
  - The container row offers only "Add op", with its own icon and not the icon of the item add. Items
    are added under each op, which has the add slot.
  - "Add op" is a menu of the ops that the container can take (`visual-editor-edits.md` §8.3b).
  - Each op row offers Move up, Move down and Remove. The moved or added op is selected and brought
    into view, as a moved element is.
  - The payload items of an op are edited as those of a list or a map.

  Both clients. In the web pane, "Add op" and "Change head" are menus on the row's buttons. **done**
- **A restricted container is read-only and says so.** A `restrict` of a lower layer can seal a list
  or a map (`visual-editor-model.md` §6, `restriction`). Such a container shows no add slot, and no
  remove, move, own or reset. Its fields are disabled, down through everything under it. Its count
  reads "1 item, restricted". The tooltip of the value has the restriction in full, "restricted by
  settings default (settings.gradle.xdl)". Nothing that this document adds to the container takes
  effect, so there is nothing to refuse. Both clients, through `ModelRows.restrictionNotes`: the
  web pane that of `:xdl-editor-presentation`, which it reads through `readOnlyNotes`, and the
  plugin its own copy (§9). The web pane disables every control under such a row and says why on
  hover. It does the same under an inactive extension, and under a list element or map entry not
  written in this document. **done**
- **Number and symbol fields take only the characters of a literal** (`FieldInput`). An `Int` field
  takes digits, a `Float` field digits and one point, and a symbol field the characters of a symbol
  (`A` to `Z`, `a` to `z`, `0` to `9`, `_`, `.` and `-`; the `:` is not shown). No field then sends
  a character that its literal cannot hold. When the type rejects the value of a property (a
  refinement that it fails, a wrong type), the value is still written to the file. The row shows the
  rejection as its own diagnostic, and the editor does not hold the value back. The planner refuses
  such a value of a list element, a map entry or a map key, and the row shows the refusal
  (`visual-editor-edits.md` §2). **done** The field of a union's scalar branch that refines a
  primitive does not meet this rule today, in either client. `FieldInput.kindOf` reads only the
  branch label, and the model carries no base for a scalar branch (`Control.Union.Branch`), so the
  field of a branch `Port` that refines `Int` takes letters. The planner then refuses a text that is
  not one value, such as `8a0`, under the row. The web pane's `TODO`s are at `unionControl` and
  `newEntryRow` in `VisualPane`, for the value of a union and for the value of a new map entry.

## 5. Value controls

- **Strings and symbols are shown as their text:** a string without its quotes, and a symbol without
  its `:`. This holds wherever a value is shown and not written: text fields, set dropdowns and their
  menus, map keys, read-only values and find. The type says which of the two the value is. The editor
  writes the quotes and the `:` back. **done**
- **An empty field says why.** A text or number field with no value shows a faint "not set"
  ("missing" for a required property), so that it does not read as an empty value. **done**
- **One width for every value control.** A dropdown, a number field, and a number field with its
  slider each take the width of a text field in all. The slider takes what its field leaves. In the
  compact layout, that width is what the row leaves after room for the two action buttons of a
  selected row and the source icon. It is never less than the compact width. The fields then use the
  space that the labels of the source column gave up. Controls side by side shrink with it. The
  branch picker of a union and its scalar value share the width half and half. The key of a map
  entry keeps its proportion to the value. **done**
- **Controls never push the buttons of their row out.** In either layout, the value controls of a row
  shrink to leave room for the row's own action buttons (the move, add and remove of a list item).
  The room is kept whether the row is selected or not, so nothing moves when a row is selected.
  **done**
- **Sliders** have no step marks, since the marks hang below the bar and lift it off the center line
  of the field. The bar is centered on the field. The value snaps to a whole number on release.
  **done**
- **Bounded numbers** without a slider show their range as a hint inside the field, faint at its
  right end (`1–65535`). The range is then always visible, and a narrow row never wraps it. **done**
- **Long and multi-line strings** expand into a multi-line editor, as the platform's expandable text
  fields do.
  - A string field shows an expand button inside its right end while it has the focus. It also shows
    the button while it shows less than the whole text, that is, when the text is wider than the
    field or has line breaks.
  - The button and Shift+Enter open a text area laid over the field, at least as wide, with a
    collapse button in its corner.
  - In the text area, Enter starts a new line. The collapse button, Shift+Enter, Ctrl+Enter,
    Cmd+Enter and a click outside close it with the text applied. Esc closes it with the text
    dropped.
  - The button is not a focus stop. In the one-line field, a line break shows as `⏎`.
  - Symbols, keys and numbers do not expand.
  - A raw string (`r"…"`) stays raw when it is edited, while its text holds no `"`. Any other string
    is written with escapes (`\n`), on one line.

  Both clients. The expand button of the web pane is in the right end of the field. Shift+Enter opens
  a text area in the place of the field, with its collapse button. In it, Enter starts a line,
  Shift+Enter, Ctrl+Enter, Cmd+Enter or leaving it applies the text, and Esc drops it. A line break
  reads `⏎` in the one-line field (`LineBreaks`). **done**
- **Choices** use a button and a menu. A missing value reads "Choose…", never the first choice.
  **done**
- **Class names.** A symbol field whose slot names a JVM class (`classRef`, `visual-editor-model.md`
  §5.1) shows a list of classes under it while the user types. Such slots are the
  `implementationClass` and the `reactions` elements of a plugin descriptor.
  - The list has the classes of the IDE's class index that can go in the slot. Each shows its simple
    name, with its package beside it.
  - The platform's camel-hump matcher matches them: the simple name, and the qualified name when a
    dot is typed. The best match is first, and the list has at most 50 classes.
  - Up and Down move through the list, and Enter picks. A click picks too.
  - The completion shortcut (§3a) opens the list without typing. It lists the matches of the value of
    the field as it is. In an empty field, it lists the classes of the slot where the slot names a
    supertype, and nothing where it does not.
  - A pick writes `:` and the qualified name of the class, and commits it.
  - Esc closes the list until the text changes or the completion shortcut is pressed. Leaving the
    field closes it.
  - While the list is open, the field keeps Up and Down (§3a), and the pause in typing does not
    commit. The typing is a search, committed by a pick, Enter or leaving the field.

  The rule for which classes are offered is the code editor's (`intellij-lsp4ij-plugin.md` §4.9). The
  list has the inheritors of the slot's supertype that Java source can name, and only top-level ones
  for `implementationClass`. It is empty while the IDE indexes. IntelliJ plugin only, only with the
  Java plugin installed, and only with a server whose model has class fields
  (`visual-editor-model.md` §5.1), such as the server of a Gradle distribution with XDL support.
  Without either, the field is a plain text field. **done**
- **The same control wherever a value is.** A property, a list element, the value of a map entry and
  the key of a map entry each take the control that their type takes: the dropdown of a set, a number
  field with its range hint or slider, or a text field. The dropdown of a key offers only the members
  that no other entry uses. "+" on a map whose keys are all taken is disabled. A new key is the first
  free member, or for a bounded integer the first free number in its range. **done**
- **Union in a list or map branch.** The row reads as the row of a container: the branch picker,
  then the item count, the add control, and the items below. Each item is edited as in a plain list
  or map, keys included. A switch away from the branch drops the items, as any switch does, after
  the confirmation that names them. Both clients. `NodeEdits.containerControl` is what every
  container decision reads, in `:xdl-editor-presentation` and in the plugin's own copy (§9). The
  plugin's `UnionBranchContainerTest` tests it.
- **An activation made elsewhere.** An extension that a bundle of a preset or a default activates,
  and that is not written in this file, shows:
  - its checkbox checked and disabled;
  - the activator in the source column: `preset`, with the icon of the stacked preset
    (`preset_locked`, the preset bookmark with a lock over its bottom-right corner), or the
    activation icon for the activation of a default;
  - a disabled picker with the same locked icon. It names the preset that activates the extension.
    That is the nested preset that the bundle invoked, which the cells of the activation name
    (`myDeps`), not the root preset that carries it;
  - on hover, who made the activation and where to undo it ("Activated by preset 'myDeps' through
    root preset 'stack', which this file applies. To deactivate it here, detach 'stack' at the top
    first, or change preset 'myDeps' in <document>.").

  When this file has a block written over the activation, deactivating removes the block of this
  file and the activation stays. The detach button then says that it copies the preset's values here
  and that the activation stays. The picker does not offer the preset that the bundle already
  applies (`Node.activatedBy`, `visual-editor-model.md` §6; `NodeEdits.activationNote` and
  `detachNote`). Both clients. The web pane shows the locked icon on the source label and on the
  disabled picker, with the note as their tooltip. **done**
- **Union element in a record branch.**
  - The branch picker of the element is in the name column, where the name of the record would be.
    The picker names the branch, so the name would repeat it.
  - The row carries no list marker. The open/close arrow is in the slot of the marker, aligned with
    the markers of its scalar siblings (`ModelRows.PICKER_ARROW_SHIFT`). It opens the properties of
    the record.
  - The nesting guide under the arrow indents those properties, as for a block. The rows of the
    record and the guide shift along with the arrow (`Row.shift`, `Row.levelShifts`).
  - When the element is read-only (an inherited element), the name of the branch is shown there as
    plain text, with no disabled picker. The value column does not repeat it
    (`NodeEdits.readOnlyBranchName`).
  - Everything nested under a list element not written in this document is read-only, since
    the planner refuses every edit there (`visual-editor-edits.md` §6.2). The client removes the
    element and adds a new one (§7.5). Everything nested under a map entry not written in this
    document is read-only too, although the planner writes a leaf of an inherited record entry
    through `put` (§7.6). Whether those leaves should be editable is an open question for the team
    (§6.2). The note on hover is "Inside a list element this document does not write", or the same
    for a map entry (`ModelRows.insideUnwrittenMember`).
  - The value column shows nothing of the union, except the detach button of a preset.
  - The same row serves an element of a plain container and an item of the container op of a rule.
    `UnionBranchContainerTest` tests both.

  Both clients. The web pane puts the picker (or the name of the branch) in the name column after an
  empty marker slot, and indents the rows of the record by `Row.shift` of `:xdl-editor-presentation`.
  **done**
- **Union branch picker:** a button that names the branch (or the applied preset, with the preset
  icon), and a menu of branches, each with the first paragraph of its docs. The presets of a record
  branch follow it, with the preset icon. Every branch menu reads this way, the menu that adds a
  union element to a list and the menu of a new entry included. A button that opens a menu (a
  picker, "+", a row action) looks at rest again when the menu closes. The popup of the menu takes
  the pointer from the button, so the editor ends the hover and the press of the button then.
  **done**
- **Branch picker width:** wide enough for its longest branch name, within a cap. **open**
- **The current choice of a picker on hover.** The tooltip of a closed picker shows the first
  paragraph of the docs of what the picker names, under its display name:
  - for a branch picker, the preset applied in the place of the branch, else the branch;
  - for a preset picker (that of a record value, an extension or the root), the preset applied, or
    the preset that a bundle locks in;
  - for the branch choice of a new element, the branch picked.

  There is no tooltip when that choice has no docs, and none while the menu is open, where each item
  shows its own docs. **done**, not yet checked in the test IDE
- **Root switch and root preset.** The value column of the root row holds the same `PresetPicker` as
  the row of an extension. The picker gets the root presets headed by the current root, not by
  another root (`NodeEdits.presetsOfRoot`). A preset headed by another root requires a root switch
  first. The picker has three states:
  - a preset applied: the picker shows the preset by its display name, with the preset icon, and the
    detach button beside it;
  - none applied, but some for this root: "Choose preset…";
  - none for this root: no picker.

  In every state, the row also has the pencil that opens the roots to switch to. The menu shows each
  root by its display name, code name and docs, in the same shape as the head menu of a rule. After a
  divider, it lists every root preset, so that the user can discover them. Picking a preset headed by
  another root switches the root and applies the preset in one edit. The title of the row stays the
  display name of the target root, as the row of a nested preset keeps its own title. Both clients.
  The root row of the web pane has the same three states and the same pencil menu (roots, a divider,
  every root preset). **done**
- **Presets** are applied from the pickers (union branch, root, extension, record value). The
  applied preset names the picker, which reads "Choose preset…" while none is applied. Detaching the
  preset writes out its values here. It is a button right of the picker while a preset is applied,
  not a menu item. Its icon is the bookmark of the preset struck through (the usual "off"), and it
  says that the value no longer follows the preset. **done**
- **Presets inside a preset.** In the body of a preset, a record value and an extension take the
  same picker. It offers every preset except the one being edited. A value or an activation that
  applies a preset expands as it does anywhere else: the values of the referenced preset show as
  inherited, with that preset as their source, beside what the body writes. Editing one of them
  writes it into the body of the reference (`thermals hot { upToTemperature 35 }`), and Reset takes
  it back to the bare reference. The body of a `[default]` rule offers no presets. **done**, not yet
  checked in the test IDE
- **A preset that a value only inherits** is named by its pickers, locked (the preset icon with the
  lock), and has no Detach. A build file that applies `hotAndOften`, whose definition writes
  `thermals hot { … }`, shows `thermals` as `hot` in its branch picker and its preset picker. The
  value is not this file's, so detaching would have nothing to write; picking a preset applies one
  here. A list element or map entry written as a preset's name is named the same way, since it takes
  no preset op. The model gives the preset in `invokedPreset`, apart from `presetApplied`
  (`visual-editor-model.md` §9). Both clients name it in the preset picker; the IntelliJ plugin also
  names it in the branch picker, since the web pane's branch picker names no preset. **done**, not
  yet checked in the test IDE

## 6. Adding, moving and removing

- **"+"** on the line of a container and after its last item, so that a long or collapsed container
  needs no scrolling. **done**
- **A new item** opens its containers and scrolls into view if needed. The field of a new primitive
  takes the focus. For any other new item, its row takes the focus. **done**
- **Actions apply at once, and invent as little as they can.** An action that the user triggers is
  applied whenever it can be, and not kept pending. Nothing is written that the user did not give,
  except where applying the action requires a value.
  - A new record, list or map is written empty (`{}`, `[]`, `[:]`). The required properties of a
    record show as missing, to fill in.
  - A new scalar starts with a value for the user to replace: `""` for a string, the first member of
    a set or `:name` for a symbol, `0`, `0.0` or `false`. So does a switch to a scalar branch that
    the old value cannot become.
  - The field of that value takes the focus with its text selected, so that typing replaces it and
    nothing needs selecting first.
  - The focus is taken once. The request is done when the field takes the focus, so no later model
    or rebuilt row takes the focus back from where the user moved it. The request is dropped when
    the user focuses another row before the new field arrives.

  **done**
- **Adding to a list** ("+", "Add element", "Add after") writes the element at once, after the given
  element, else at the end, with its starting value as above. A union list asks for the branch
  first, in the branch menu. The new element is an ordinary row. A union element has its branch
  picker beside its value. **done**
- **A new item that requires what nothing can stand for** is a row of its own until it is complete.
  Such parts are:
  - a class name (§5). The classes of its slot are listed at once, since a starting symbol would name
    no class;
  - the key of a map entry, since a key is the identity of the entry. Its value starts as above. For
    a union, its value requires its branch, picked in the same branch picker as for an existing
    entry. The branch can be changed until the entry is written, and the field of a scalar branch is
    beside the picker;
  - the name of a preset, after its head is picked.

  The row is drawn as the other items of the container, on a neutral grey tint that says that it is
  not written yet. The tint is drawn over the selection, since the focus of the row's field always
  selects the row. The first empty control of the row is focused: a field, or a picker where the key
  or the branch is picked. The row is written when everything it requires is entered, by Enter, a
  pick, or leaving a field with text, with the parts in any order. Until then, the row stays, partly
  entered or not. Leaving a field empty keeps it. So does the focus leaving the row, for example
  when a menu of the row or a dropdown takes the focus. The user drops it by Escape in a field, or
  by the Discard button of the row. It is also dropped in three cases:
  - An edit to its container, or to anything above it, rewrites or removes what it was to go into,
    such as a reset or an applied preset. An `add` that writes the container empty for the item, and
    an `own`, keep it, since it still has its place. Once it is sent, no edit drops it.
  - Another new item starts, since the tree holds one at a time.
  - In the web pane, its map leaves the model (`NewEntries.settle`).

  The plugin drops a new item in two more cases. It drops a sent item when the item's container
  leaves the model, and it drops the new item, sent or not, when the root switches (`ModelTree` in
  `ModelTreeView.kt`). Whether a sent item should survive these two cases is an open question for the
  team.

  When it is sent, the row shows what was entered until the item replaces it, in the same frame, so
  the tree never loses the row in between. A refused row is the user's again, with what was entered.
  **done**
- **A branch switch applies when the branch is picked.** It keeps what fits: the same-typed
  properties of a record, or a number or a text that the new branch takes. Else it starts with the
  branch's starting value as above, selected in its field. A switch from one scalar to another asks
  for no confirmation. The old value is beside the picker, so its replacement is clear, and an undo
  brings it back. A switch away from a record still confirms what it drops. No part of a switch is
  ever pending. **done**
- **Moving:** Up and Down buttons move an element, and the selection follows it. **done** Drag to
  reorder. **open**
- **Removing an item keeps its `//` comments**, since they can document a whole section. **done**
- **No button for an edit that the planner refuses.** A row offers an action only where the planner
  can make that edit in the row's state. **done**
- **Override on a record** writes only the record, with its branch where needed: a `thermals`
  inherited as `Heating` from a default becomes `thermals Heating {}`. A value whose definition
  invokes a preset becomes that preset's reference, `thermals hot {}`, so the picker still names
  `hot`, and what the definition wrote over the preset's values stays (`visual-editor-edits.md`
  §2). The row is then written here, and its leaves stay inherited, still following the defaults or
  the preset that give them; each has its own Override to pin its value. An inherited map entry
  whose value is a record has Override too. Enter on such a row goes to Override. **done**, not yet
  checked in the test IDE

## 7. Previewing lossy edits

- **When:** every root switch, and any other edit that removes what is written in the file (a branch
  switch, a new head of a rule, a preset applied), an incompatible type included. An edit that only
  leaves properties needing values applies at once, without asking. Nothing written is lost, and the
  properties show as missing in the tree. **done**
- **How:** a non-modal `JBPopup`, titled by the label of the edit. The platform's intention preview
  is not used, since it only displays, has no Apply, and is in an implementation package. The popup
  holds the platform's diff panel, forced to the unified view and read-only, with unchanged lines
  collapsed to 2 of context. The panel uses its own diff settings place, so the other diffs of the IDE
  are not changed. With the diff, the popup shows two lists side by side:
  - "This will be removed:" or "These N will be removed:", by display name. A property whose new type
    does not take its value is marked "(incompatible type)";
  - "This will need a value:" or "These N will need values:", by display name. For a root switch,
    required properties are reported and not written.

  **done**
- **Answering:** Apply or Enter applies ("Switch" for a root switch). Cancel or Esc cancels. Nothing
  else applies, and the popup's own ok flag is not trusted. The popup stays open through clicks
  elsewhere and loss of focus, for screenshots. It shows under the pointer when the pointer is over
  the tab, else in the middle of the tab. A new preview replaces an open one. **done**
- **Looks** to be checked in the IDE (size, collapsed context, placement). **open**

## 8. Edits the planner makes for the UI

These rules are recorded in `visual-editor-edits.md`. They are listed here because the owner asked
for them as UX:

- A new map key that is a valid identifier is written bare (`foo:`, `groovy-core:`). **done**
- Removing the key that picks the branch of an anonymous union value writes the branch as the head of
  the value. A head that the keys no longer require is dropped again. **done**
- A switch keeps, as written, a value that the new type takes (a refinement whose rule the value
  meets). A value that the new type does not take is dropped and reported as an incompatible type.
  **done**
- A switch reports the properties that will need values. For a root switch, it does not write
  placeholders. **done**

## 9. Web playground

- The Visual pane matches the design of the plugin, and shares code with it through
  `:xdl-editor-presentation`. **done** The module carries the row and edit rules (`ModelRows`,
  `NodeEdits`), the field rules (`FieldState` with `FieldPhase`, `FieldInput`, `FieldKeys`) and
  `NodeNavigation`, free of any platform, with cases ported from the plugin's tests beside them. The
  web pane reads them all. The plugin takes only `FieldState`, `FieldPhase` and `FieldKeys` from the
  module. It still compiles its own copies of `ModelRows`, `NodeEdits`, `FieldInput` and
  `NodeNavigation`, and applies the rule of `NameColumn` and the text of `ModelRows.valueText` in its
  own code (`nameColumnWidth` and `valueText` in `ModelTreeView.kt`). The doc comment of each copy
  names the module's declaration. The copy of `ModelRows` differs from the module's, and each of its
  members that differs says how. The step left is to merge the two before the copies are deleted.
  **open**
- The single-page demo opens text and visual editors side by side, on the owner's sample schema.
  **done**
- Selecting a row marks the written text of the node in the configuration pane. A textarea without
  focus shows no caret. A value from a rule in the same file marks the rule, fainter. A row with
  nothing written marks nothing. **done**
- The root switch works. The pane does not rebuild while a menu is open. **done**
- Lossy edits ask first, and name what goes and what will need values. **done**
- Adding and switching follow §6:
  - List elements and branch switches apply at once, and the field of the new value is focused with
    its text selected.
  - The key of a map entry and the name of a preset wait on a pending row. A preset's name comes
    after its head, from the head menu of a rule slot, which also adds a `[default]` rule at once.
  - When the map is not written in the file (missing or not set), the map itself is written empty at
    once.
  - An edit to the container of the pending row, or to anything above it, drops the row (a reset, a
    preset applied).
  - The text of a field is the user's until the user gives it up (the draft phases of §4). A refused
    value stays with its refusal under the row, and the refusal goes when the user leaves the field.
  - Each error shows once, with the error icon and the count.
  - There is no class-name list, since the page has no class index.

  **done**
- Warning triangles are in the trailing slot after the source column, with the message and the fix on
  hover. **done**
- Ported from the plugin's tab, each marked "Both clients" where §2 to §7 describe it:
  - Enter and Delete on a focused row;
  - Go to Declaration as a mark in the schema or configuration pane;
  - the error icon and count;
  - the draft phases of a field;
  - a pending item kept past a refusal, and dropped by an edit above it;
  - rule and op rows, with their heads, targets, problems and actions, and keys renamed in place;
  - container counts;
  - a restricted container, an inactive extension and an unwritten member, read-only and saying why;
  - preset pickers with the detach button, on values and extensions;
  - the picker and the pencil of the root row, in three states;
  - an activation made elsewhere;
  - the picker of a record-branch element in the name column;
  - the list or map branch of a union as a container;
  - multi-line strings and raw strings;
  - a "Show code names" toggle;
  - flashes of only what changed.
- Also ported from the plugin's tab:
  - docs as Markdown (§4) in a row's summary, in the docs in full, in a menu item's summary and in
    the name's tooltip. The tooltip is a hover tooltip of the page, not the browser's plain one. Web
    links in the docs in full open in a new tab;
  - "more", and the expand of a cut-off summary, as the plugin decides them (`ModelRows.hasMore` in
    `:xdl-editor-presentation`);
  - a closed picker's current choice on hover (§4, `NodeEdits.selectedChoiceDocs` /
    `shownPresetDocs` in `:xdl-editor-presentation`);
  - the start page of an empty file (§2);
  - the tree open in full: every row that can open is open on the first model and after a switch of
    the root, and a row whose id is new in a model starts open;
  - a required property before its record exists, read as text in a read-only row (§4);
  - the "Show documentation" toggle beside "Show code names", in the plugin's toolbar order. The
    browser remembers both.

  The page opens side by side, as the IDE's Text / Visual split, and `?layout=stacked`, or the
  layout of the page's preset, opens it as written (`pageLayout`). Not applicable: plain docs while a
  find query matches them, since the pane's speed search matches only names. **done**
- The icons are those of the plugin's tab, drawn as CSS masks that take the colors of the page's
  theme. The source, state and kind icons copy the files of
  `editors/intellij/plugin/src/main/resources/icons/xdl/visual`, except that `list`, `preset_locked`
  and `preset_detach` are drawn differently. The icons that the plugin takes from the IntelliJ
  platform are drawn again in the same style. **done**
- The widths of the controls are the page's CSS rules, in the region "Visual pane controls" of its
  `index.html`. In the full layout, a text field, the select of a set, a number field beside a
  slider and the key of a written map entry have the widths of §11. The others differ from §11:
  - A number field is 80 wide with or without a slider, where §11 gives a number field with no
    slider the 220 of a field.
  - The branch picker of a union and a preset picker are 180 wide, where §11 gives the picker of a
    union 220.
  - A slider is 160 wide, where §11 gives it the rest of the 220 after its number field and the gap,
    which is 130.
  - The compact widths are fixed, where §11 computes them for each row: 140 for a field and a select,
    64 for a number field, 96 for a slider, 130 for a picker and 128 for a map key, which is below
    the least key width of §11.
  - The key field of a new map entry, and the name field of a new preset, take what is left of the
    name column (the rule `.pg-vnew .pg-vnamecol .pg-vkey`), where §11 gives them the width of a map
    key.

  The reason for these widths is not recorded.
- The range of a bounded number is faint text beside its field, where §5 and §11 put it inside the
  field at its right end. The field also has the range as its tooltip. The compact layout hides the
  text, and the tooltip is then the only place the range shows (`VisualPane.numberControl`). The
  reason is not recorded.
- Deliberately not ported, and why:
  - Class-name completion and the completion shortcut (§5, §3a): a page has no class index.
  - Go to Declaration through `textDocument/definition` for a written name, and Back: a page has no
    server and no navigation history. The pane marks the model's `declaredAt` instead.
  - Jump to Source (Cmd+Down) and Back: selecting a row already marks its text (above).
  - The find bar (§3): the speed search of the pane covers typing to search. A bar with a match
    count, next and previous is a later step.
  - Undo of the uncommitted typing of a field before the file's (§3): the undo of the page is the
    native history of the configuration textarea. Esc in a field drops its typing.
  - The tree taking back a lost focus (§3a): it is a defensive guard against a loss of focus in
    Compose. The DOM tree keeps the focus on the row that it focused, and has not shown such a loss.
  - Nesting guides and the minimum width (§2, §4): layout polish that nobody asked for on the web.

## 9a. Open questions

A test asserts the current behavior of each question below, so that a change is a deliberate one.

- **A preset's container contribution applied twice.** A root preset's bundle can invoke a nested
  preset, and the config body can invoke the same preset again (`stack { deps {} }`, where `stack:
  app { deps {} }` and `deps` appends to a list). The nested preset then contributes its container
  once per invocation, and the list reads `["n", "n"]`. The double-activation rule of the language
  (`presets-spec.md` §6.2) covers only two invocations in one body. The editor does not offer the
  preset at an extension that its bundle already activates, so the GUI cannot produce this case. How
  the evaluator reads it requires a ruling of the owner. A repro is the secret gist
  `h0tk3y/5b7523c2a744a435990df5f59007e763`.
- **Detach into a container already written in the document.** `clearPreset` writes the container
  contribution of a preset as the document's own ops only into a container not yet written in the
  document. It refuses a container written over in the document, with a literal or an op
  record ("… composes elements of preset …; clearing it would take container ops"). The merge of the
  preset's ops into that text is not designed. The same holds inside a rule body.
- **An unwritten required leaf of a payload record.** Inside the container op of a rule, the
  properties of a record item are a rule body. An unwritten required property there reads `NOT_SET`,
  never `MISSING`. The composer reports no missing-property error for a contributed record, in the
  rule or in the value projected from it (`RulePayloadMatrixSpec`). It is open whether such a leaf
  should read `MISSING`, and whether the composer should report it.
- **The origin of a written-over activation.** The bundle of a root preset can make an activation
  that is written over in the document. The evaluator then reports no activation origin, and the
  model reads the layer of the applied root preset instead (`visual-editor-model.md` §6,
  `activatedBy`). A single source of truth would be for the evaluator to keep the origins on a
  written-over activation.
- **The Compose rows are not tested.** The tests of the tab cover its pure state (rows, actions,
  drafts, the edit flow, key actions). No test drives the Compose rows themselves. That would take a
  dependency for Compose UI tests, and each third-party dependency of the repository is a design
  decision, not a convenience.

**Class names in a `ClassRef` slot: open questions**

The behavior below is that of §5 and `intellij-lsp4ij-plugin.md` §4.9. The owner has not ruled on
it yet.

- **The expected supertype:** `org.gradle.api.Plugin` for `implementationClass`, and
  `org.gradle.api.xdl.Reaction` for each `reactions` element. The server extension hard-codes the
  pair for the bootstrap's `PluginDescriptor`. A way for a schema to state the supertype of a slot
  would let any `ClassRef` slot say it, and is not designed. A supertype that the project does not
  have offers any class.
- **Which classes count:** anonymous and local classes, type parameters and names with `$` are left
  out. Abstract classes and interfaces that extend the supertype are offered, though neither can be
  an implementation. To leave them out is a one-line change.
- **Nested classes:** offered for `reactions`, left out for `implementationClass`.
- **Does completion agree with the bootstrap's "a `ClassRef` is mapped, never searched for"?** The
  search is an aid to the author. What is written is still the exact name that the toolchain maps.
- **The type label:** the row of a `ClassRef` field says `Symbol`, the resolved type. The alias name
  would read better, and requires the surface type in the model.

**Bugs seen, not fixed**

- LSP4IJ logs "Range must be inside element being annotated" for a diagnostic whose range ends one
  character past the end of the document. It was seen after Enter at the end of a file. Either the
  server reports an end-of-input range past the text, or it reports a range for a text that has since
  become shorter.

## 10. Future improvements

What was asked for and is not built yet. The open questions are in §9a.

**Model and edits**

- **Test gates.** The model over every file of the eval scenario corpus, without a crash. A
  property-based test that applies random ops to the corpus, and checks that the result still parses,
  keeps every comment, and changes only the targeted path.
- **A freshness indicator** in the toolbar: the document version, the universe generation, and a
  stale state with "Refresh Schemas". A refresh on every universe change is done (§2).
- **Presets at list elements and map entries**, and Detach for a preset that gives container
  elements.
- **Items kept by name on a switch:** labeled "Kept by name", with a checkbox to drop them. The plan
  makes this decision, and the preview popup does not show it yet.
- **Reset preview:** a tooltip that says what a value becomes after Reset.

**Display names**

- A short spec for the leading-heading rule (`/// # Java version`). One reader in `:xdl-text` in place of
  the reader in `:xdl-editor-core`. Codegen keeps the heading out of the javadoc summary, so that
  doclint passes. LSP hover shows the heading as the title. The skills and the gallery are updated in
  the same change.
- Display names for the members of a `Symbol` set, which have no doc position today.

**UI**

- **Diagnostics and quick fixes on rows**: errors show on the row whose range they cover. The
  server's code actions for that range (did-you-mean, Qualify as, missing property) show as row
  actions.
- **Cascade view**: every contribution to a value in fold order, with overrides struck through, and
  removed elements and seals. It is built on `xdl.contributionsJson`.
- **Drag to reorder** the own entries of a container: list elements, and map entries where the order
  is shown.
- **A context menu on the rows**, with Go to Declaration as one of its entries. Today the action
  runs only from the shortcut and the Navigate menu (§3a).
- **More container controls:** every operation that the composition algebra offers from the file,
  not only appending. These are prepending, placing before or after an inherited element, removing,
  resetting and restricting, each from the row that it acts on.
- **Compact container edits:** after each edit, the planner rewrites the operations of a container
  to the simplest equivalent form. For example, an op record whose only op is a `seed` becomes a
  plain literal, and elements appended one edit at a time share one `append` list. A container built
  up from the GUI then has the text that an author would write. Every compaction must keep the
  result of the fold. For example, a `remove` reaches only lower layers, so it never cancels the
  file's own `append`.
- **The platform's completion popup in fields.** It was asked for, tried and set aside. The
  class-name list (§5) is the editor's own Compose list. Two ways to show the lookup of IntelliJ
  instead were tried:
  - A `TextFieldWithCompletion` laid over the field in a popup at the first keystroke. It looked
    unlike the field and moved the focus to a popup.
  - The same field embedded in the row (Compose's `SwingPanel`). It worked, but embedded Swing is
    drawn above every Compose layer. The tooltips, menus and dropdowns of Jewel (the root switch,
    the branch picker of a union) were drawn beneath it. Showing the tooltips in IntelliJ popups
    fixed only the tooltips. Laying the editor in only while the field had the focus broke the focus
    between Compose and Swing. The switch of Jewel that renders every popup in IntelliJ popups
    (`jewel.customPopupRender`) is experimental and acts on the whole IDE.

  The cheap alternative is to restyle the Compose list as the lookup (icons, matched fragments). It
  was also tried and set aside.
- **Branch picker width** that fits the longest branch name, within a cap.
- **Row actions in a "More" menu** (proposed, not decided). Each row shows its main action as a
  button (Reset, Remove, Override, Activate). A `⋮` button opens a menu with the other actions by
  name (Move up, Move down, Add after, Own this list, Switch head…). This is the idiom of IntelliJ
  for row actions. Every row then reserves two button widths in place of up to five. An overflow
  chevron (the no-wrap `»` of `ActionToolbar`) was considered and rejected, since what it hides
  depends on the width, and rows then do not line up. Moving an item from the keyboard (Alt+Shift+Up
  and Alt+Shift+Down, as in the code editor) would make up for the two clicks that a move then
  takes.
- **Copy path** in the grammar of `xdl.contributionsJson` (`dependencies.implementation[1]`).
- **Accessibility:** screen-reader names that spell out the source ("inherited from plugin
  com.acme.conventions"), and keyboard access to every row action.
- **Preview looks** checked in the IDE (size, collapsed context, placement).
- **Web pane:** a find bar. For the plugin, the rules of `:xdl-editor-presentation` in place of its
  own copies of the row rules (`ModelRows`, `NodeEdits`, `FieldInput`, `NodeNavigation`). The module
  already carries them (§9).

**Platforms and surfaces**

- **Standalone desktop host**, with the component kit split between Jewel and Material 3.
- **Agent CLI**: the planner through `xdl-lsp-client` (for example `set <file> <path> <value>`), so
  that the authoring skills make schema-aware edits. The skills must then document it in the same
  change, as for any change an author can observe.
- **Plugin compatibility:** run `verifyPlugin` across the supported IDEs, then lower `sinceBuild` as
  far as it allows.

## 11. Layout numbers

The numbers that the rules above come down to, so that the layout can be rebuilt as it is. They are
the IntelliJ plugin's, in Compose dp (`ModelTreeView.kt`, `NodeEditor.kt`). `NameColumn` in
`:xdl-editor-presentation` holds the breakpoint of the compact layout and the bounds of the name
column, in the client's unit, which the web pane reads in CSS pixels:

- **Breakpoints.** The layout is compact below 520 of tree width. The minimum tree width is 420. It
  is the minimum size of the Swing panel, so the divider of the split stops there. When the panel is
  narrower, the Compose root measures at 420 and is clipped.
- **Name column.** It fits its widest row (title, code name when shown, kind icon, indent). It is at
  least 200 (compact 120), and at most 55% of the tree (compact 45%).
- **Indent.** 16 per level. The content of a row starts at 8 + 16 × depth. The box of the open/close
  arrow is 12 wide, with its glyph centered. Nesting guides are lines 1 wide, at 8 + 16 × level + 6.
- **Name cell.** A gap of 6 follows the arrow, and comes before the kind icon, which is 16 wide. A
  list marker takes a slot of 24, then a gap of 6, before the name. The cell ends with 8 of padding.
  The web pane holds these numbers, and the indent, the row start and the arrow, in `VisualLayout`.
- **Value controls, full layout.** A field is 220. A number field beside a slider is 80, and the
  slider takes the rest of the 220, after a gap of 10. The picker and the scalar field of a union are
  220 each, 10 apart. A map key is 160.
- **Value controls, compact.** A field is the tree width less the name column and 100 kept beside the
  field (two action buttons, the source icon, gaps). It is never less than 140. A number beside a
  slider grows from 64 toward 80 with the field. A union pair takes half each of the field less 10,
  between 90 and 220. A map key keeps 160/220 of the field, between 130 and 160.
- **Per row.** Each row measures its value column. Its controls fit within that width less 12, and
  less 34 per action button that the row can show, whether the row is selected or not. A row that
  can move counts both move buttons, though the first and the last item show one, so that siblings
  line up. A field shrinks to no less than 80, a pair to no less than 40 each, and a number beside a
  slider to at most half the field.
- **Inside fields.** The range of a bounded number is the trailing text of the field, at 92% of the
  font size, faint, on one line. The placeholder of an empty field is "not set" or "missing", faint.

## 12. The timing trace

The trace measures the update pipeline, so that its cost is not guessed at. It is off unless the
debug log category `#xdl.visual.timing` is on (Help | Diagnostic Tools | Debug Log Settings).
`runIde -PxdlTiming` turns it on in the sandbox IDE.

When it is on, each edit logs its steps to idea.log as `timing#<edit> <event> +<ms since the edit>`
(`VisualTiming`). The steps are:

- the server lookup, the send and the answer of the plan;
- the write (`applied`);
- the document change;
- the send, the answer and the decode of the fetch;
- the arrival of the model (`model.current`, or `model.stale retry=<n>` when the server described
  older text);
- `frame tree=<n> rows=<m>`: the first frame drawn with the model, and the number of times that the
  tree and its rows composed since the edit.

The plugin starts the server with `-Dxdl.timing.file=<log dir>/xdl-timing.log`. The server appends
its own lines there (`xdl.lsp.Timing`): the wait for the writer per command, and the duration of each
command. For a plan, the line also has the number of full analyses that the plan ran. When the trace
is off, it changes nothing except one Boolean test per step.
