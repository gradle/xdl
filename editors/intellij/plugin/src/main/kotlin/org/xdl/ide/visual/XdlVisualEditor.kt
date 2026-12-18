// Jewel's `ProvideMarkdownStyling`, which this file calls, is `@ExperimentalJewelApi`.
@file:OptIn(org.jetbrains.jewel.foundation.ExperimentalJewelApi::class)

package org.xdl.ide.visual

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.command.CommandEvent
import com.intellij.openapi.command.CommandListener
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.undo.DocumentReference
import com.intellij.openapi.command.undo.DocumentReferenceManager
import com.intellij.openapi.command.undo.DocumentReferenceProvider
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.fileEditor.ex.IdeDocumentHistory
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.util.text.TextWithMnemonic
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.pom.Navigatable
import com.intellij.util.Alarm
import com.intellij.util.ui.JBUI
import com.redhat.devtools.lsp4ij.LSPIJUtils
import java.awt.BorderLayout
import java.awt.Dimension
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.JPanel
import kotlinx.coroutines.flow.MutableSharedFlow
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.jetbrains.jewel.bridge.JewelComposePanel
import org.jetbrains.jewel.intui.markdown.bridge.ProvideMarkdownStyling
import xdl.editor.model.EditorModel
import xdl.editor.model.RootChoice

/**
 * The Visual tab of an `.xdl` file: the editor model of the server (`xdl.editorModel`) as a tree. The text of the
 * document is the only state of the file. The tab refreshes after the document changes, and changes the document
 * only with text edits ([EditPlanClient]).
 *
 * It is a [DocumentReferenceProvider] because it is not a text editor. IntelliJ's undo manager gets the document of
 * this editor from it, and Ctrl+Z here then undoes the last change to the file, from either view.
 */
class XdlVisualEditor(private val project: Project, private val file: VirtualFile) :
    UserDataHolderBase(), FileEditor, DocumentReferenceProvider {

    private val document: Document? = FileDocumentManager.getInstance().getDocument(file)
    private val state: MutableState<VisualState> = mutableStateOf(VisualState())
    /**
     * The model that the tab shows, or null while the tab has none. It is `internal` for the helper plugin of the
     * `captureScreenshots` task, which reads the rows of the tab from it.
     */
    internal val model: EditorModel? get() = state.value.model
    private val refreshAlarm = Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)
    /** The failed fetches before the first model. After [MAX_STARTUP_RETRIES], the tab shows the failure. */
    private var startupRetries = 0
    /** The new fetches since the last document change, while the model still describes an older text. */
    private var catchUpRetries = 0
    /**
     * The state of the edit flow between an operation and the model that has its result, the drafts of the fields
     * included. It is used only on the EDT.
     */
    private val flow = EditFlow()
    private val fields: FieldStore get() = flow.fields

    /** The text field that has the focus, for Undo and Redo to reach its typing. */
    private val focusedField = FocusedField()

    /** The id of the selected row, shared with the tree so that Jump to Source (Cmd+Down) can go to it. */
    private val selection: MutableState<String?> = mutableStateOf(null)

    /**
     * The Find, Find Next and Find Previous of the platform, pressed while the Visual side has the focus. The find
     * bar of the tree handles them.
     */
    private val findRequests = MutableSharedFlow<FindRequest>(extraBufferCapacity = 8)

    /**
     * The requests of [closeRows], each the ids of the rows that the tree closes.
     *
     * Deliberate: the flow replays its last request, and does not only buffer its requests, as [findRequests] does.
     * Without the replay, the flow drops a request that [closeRows] makes before the tree collects. The tree collects
     * again when the name of the root changes, and then closes the rows of the last request again.
     */
    private val closeRequests = MutableSharedFlow<Set<String>>(replay = 1)

    /**
     * Closes the rows of the tree with the ids [ids]. A request made before the tree shows a model takes effect when
     * the tree shows one; see [closeRequests]. It is `internal` for the helper plugin of the `captureScreenshots` task.
     *
     * Deliberate: the helper plugin closes the rows with this call, and not with the Left key, as a user does
     * (`docs/specs/visual-editor-ux.md` §3a). On a macOS runner that GitHub hosts, the keys closed no row in two runs.
     * In one run, no component had the keyboard focus. In the other run, the IDE window was not the active window, and
     * the tree ignored the keys.
     */
    internal fun closeRows(ids: Set<String>) {
        closeRequests.tryEmit(ids)
    }

    /** The Compose tree, which takes the focus back when an edit's preview closes. */
    private val tree: JComponent = JewelComposePanel {
        CompositionLocalProvider(LocalFocusedField provides focusedField, LocalRefusalCleared provides ::refusalCleared, LocalFieldStore provides fields, LocalProject provides project,
            LocalFocusTaken provides ::focusTaken, LocalFocusMoved provides ::focusMoved) {
            // The Markdown styling of the IDE for docs (`DocsMarkdown`), light or dark with the theme.
            ProvideMarkdownStyling(project) {
                VisualEditorPane(state.value, selection, ::edit, ::switchRoot, ::rowSelected, ::undo, ::redo, findRequests, closeRequests)
            }
        }
    }.apply {
        // The narrowest width of the split's divider. With a narrower tab, the range hint of a field would cover its
        // value.
        minimumSize = Dimension(JBUI.scale(MIN_VISUAL_WIDTH.value.toInt()), 0)
    }

    /**
     * The preview of an edit that waits for Apply, if one shows. A new preview replaces it. It is used only on the EDT.
     */
    private var preview: JBPopup? = null

    private val component: JComponent = object : JPanel(BorderLayout()), UiDataProvider {
        init { add(tree, BorderLayout.CENTER) }
        override fun uiDataSnapshot(sink: DataSink) {
            sink[CommonDataKeys.NAVIGATABLE] = navigatable()
            // The Go to Declaration of the Navigate menu for the Visual tab (`VisualGoToDeclarationAction`), provided
            // while the selected row has a declaration to go to.
            selectedNode()?.takeIf { NodeNavigation.declaration(it) != null }?.let { node -> sink[VisualGoToDeclarationAction.KEY] = Runnable { goToDeclaration(node.id) } }
        }
    }

    // region Navigation
    private fun selectedNode(): xdl.editor.model.Node? {
        val root = state.value.model?.root ?: return null
        return selection.value?.let { ModelRows.find(root, it) }
    }

    /**
     * Where Jump to Source goes from the selected row. It goes to the text tab, at what this file writes, or else to
     * the document that its value comes from. A descriptor of this file opens in its text editor, since the Visual
     * tab does not navigate.
     */
    private fun navigatable(): Navigatable? {
        val node = selectedNode() ?: return null
        val target = ModelRows.target(node) ?: return null
        return descriptor(target.document, target.offset)
    }

    /**
     * The descriptor of [offset] in [document], which is the name of the document from the server, or this file when
     * null.
     *
     * Deliberate: it is the descriptor, not a wrapper. The navigation of the platform recognizes it, and records the
     * place it leaves (the state of this tab), so that Back returns here.
     */
    private fun descriptor(document: String?, offset: Int): OpenFileDescriptor? {
        val targetFile = when (document) {
            null -> file
            // The server names a document by its file URL, and a materialized member by its path. A library
            // entry inside a jar has neither, and gets no target.
            else -> VirtualFileManager.getInstance().findFileByUrl(document) ?: LocalFileSystem.getInstance().findFileByPath(document) ?: return null
        }
        return OpenFileDescriptor(project, targetFile, offset)
    }

    /**
     * Goes to the declaration of the row of [id] (`docs/specs/visual-editor-ux.md` §3a), from where [NodeNavigation]
     * starts. For a name that this file writes, it goes where the server goes for the text editor's Go to Declaration
     * at that name. The two then give the same declaration. For another name, it goes to the declaration that the
     * model has. Nothing happens when the server returns no location, as in the text editor.
     */
    private fun goToDeclaration(id: String) {
        val root = state.value.model?.root ?: return
        val node = ModelRows.find(root, id) ?: return
        when (val from = NodeNavigation.declaration(node)) {
            null -> return
            is NodeNavigation.Declaration.At -> descriptor(from.location.document, from.location.range.start)?.let(::navigate)
            is NodeNavigation.Declaration.AtName -> {
                val doc = document ?: return
                // The model can describe an older text. An offset past the end of the document names nothing.
                if (from.offset > doc.textLength) return
                val position = LSPIJUtils.toPosition(from.offset, doc)
                DefinitionClient.definition(project, file, position).thenAccept { location ->
                    if (location == null) return@thenAccept
                    ApplicationManager.getApplication().invokeLater({
                        val target = LSPIJUtils.findResourceFor(location.uri) ?: return@invokeLater
                        navigate(OpenFileDescriptor(project, target, location.range.start.line, location.range.start.character))
                    }, { project.isDisposed })
                }
            }
        }
    }

    /**
     * Opens [descriptor] as a navigation, so that Back returns to the row of this tab. A place in this file opens in
     * the text half ([XdlSplitEditor.navigateTo]).
     */
    private fun navigate(descriptor: OpenFileDescriptor) {
        CommandProcessor.getInstance().executeCommand(project, {
            IdeDocumentHistory.getInstance(project).includeCurrentCommandAsNavigation()
            descriptor.navigate(true)
        }, "Go to Declaration", null)
    }
    // endregion

    init {
        // The Find of the platform (Cmd+F or Ctrl+F) works on an editor from the data context, and this tab is not
        // one. The tab binds the same shortcuts to actions local to its component. The key dispatcher runs them
        // before the global actions while the focus is inside the component. The shortcuts come from the actions of
        // the platform, so that the keymap of the user applies. In the text half, the shortcuts stay the editor's.
        registerFind(IdeActions.ACTION_FIND, FindRequest.OPEN)
        registerFind(IdeActions.ACTION_FIND_NEXT, FindRequest.NEXT)
        registerFind(IdeActions.ACTION_FIND_PREVIOUS, FindRequest.PREVIOUS)
        // The tab binds Go to Declaration (Cmd+B or Ctrl+B, from the keymap of the user) on the selected row in the
        // same way. The action of the platform requires a text editor and does nothing here.
        ActionManager.getInstance().getAction(IdeActions.ACTION_GOTO_DECLARATION)?.shortcutSet?.let { shortcuts ->
            DumbAwareAction.create { selection.value?.let(::goToDeclaration) }.registerCustomShortcutSet(shortcuts, component, this)
        }
        document?.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                VisualTiming.mark("document.changed")
                flow.documentChanged()
                catchUpRetries = 0
                scheduleRefresh(REFRESH_DELAY_MS)
            }
        }, this)
        // A change elsewhere can change the model with no change to this document. Examples are a schema edit, a
        // Gradle sync, and an edit of a defaults host. The server then evaluates this file again and sends
        // `xdl/editorModelChanged`, on which `VisualEditors` refreshes this editor.
        project.service<VisualEditors>().register({ LSPIJUtils.toUri(file).toASCIIString() }, this) { scheduleRefresh(0) }
        scheduleRefresh(0)
        // Undo and Redo pressed anywhere in this tab, a text field included, reach this editor. Actions registered on
        // the component come before the actions of the keymap.
        //
        // Deliberate: the Undo and Redo of the platform are not used here. They would reach the Compose text undo of a
        // focused text field, since its `ComposeUndoManagerProvider` comes first. That undo does nothing when the
        // field has no history. Otherwise it undoes the text of the field, values that the file put into it
        // included, and not the file.
        val actions = ActionManager.getInstance()
        DumbAwareAction.create { undo() }.registerCustomShortcutSet(actions.getAction(IdeActions.ACTION_UNDO).shortcutSet, component, this)
        DumbAwareAction.create { redo() }.registerCustomShortcutSet(actions.getAction(IdeActions.ACTION_REDO).shortcutSet, component, this)
        // The completion shortcut, from the keymap of the user, completes in the focused field. The Code Completion of
        // the platform requires an editor and does nothing here. The key would then reach the field and type its
        // character, such as a space for Ctrl+Space. This action consumes the key, and its typed character too.
        object : DumbAwareAction() {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) { e.presentation.isEnabled = focusedField.current != null }
            override fun actionPerformed(e: AnActionEvent) { focusedField.current?.complete() }
        }.registerCustomShortcutSet(actions.getAction(IdeActions.ACTION_CODE_COMPLETION).shortcutSet, component, this)
        // The names of Undo and Redo follow the history of the IDE. Each change to the history, from either side or
        // from the Edit menu, ends a command or an undo-transparent action.
        project.messageBus.connect(this).subscribe(CommandListener.TOPIC, object : CommandListener {
            override fun commandFinished(event: CommandEvent) = invokeUndoRefresh()
            override fun undoTransparentActionFinished() = invokeUndoRefresh()
        })
        invokeUndoRefresh()
    }

    private fun registerFind(actionId: String, request: FindRequest) {
        val shortcuts = ActionManager.getInstance().getAction(actionId)?.shortcutSet ?: return
        DumbAwareAction.create { findRequests.tryEmit(request) }.registerCustomShortcutSet(shortcuts, component, this)
    }

    // region Model refresh
    private fun scheduleRefresh(delayMs: Int) {
        // A fetch can finish after the editor closed, and the alarm is then disposed with the editor.
        if (refreshAlarm.isDisposed) return
        refreshAlarm.cancelAllRequests()
        refreshAlarm.addRequest(::refresh, delayMs)
    }

    private fun refresh() {
        if (project.isDisposed || !file.isValid) return
        VisualTiming.mark("fetch.sent")
        EditorModelFetcher.fetch(project, file).thenAccept { result ->
            ApplicationManager.getApplication().invokeLater({
                VisualTiming.mark("fetch.answered")
                val current = state.value
                state.value = when (result) {
                    is EditorModelFetcher.Result.Model -> modelArrived(result.model, current).also { invokeUndoRefresh() }
                    // Before the first model, the tab reads a failure as the server not yet having the file that it
                    // was started for. It does not show the failure as a problem. The fetch is tried again shortly.
                    is EditorModelFetcher.Result.Failed ->
                        if (current.model == null && startupRetries++ < MAX_STARTUP_RETRIES) current.also { scheduleRefresh(NO_SERVER_RETRY_MS) }
                        else current.copy(problem = result.message, loading = false)
                    // No XDL server serves the file yet, for example while it starts. The fetch is tried again shortly.
                    EditorModelFetcher.Result.NoServer -> current.also { scheduleRefresh(NO_SERVER_RETRY_MS) }
                    // Deliberate: the tab does not fetch again shortly, as it does with no server, since the
                    // capabilities of the server that runs do not change. See `docs/specs/intellij-lsp4ij-plugin.md`
                    // §4.13.
                    is EditorModelFetcher.Result.Unsupported -> current.copy(unsupported = result.message, loading = false)
                }
            }, { project.isDisposed })
        }
    }

    /**
     * The state after [model] arrived. The server answers for the text that it last received, which can be behind the
     * document by a keystroke or an edit just applied. The tab shows a model of an older text with the values just
     * sent over it, and fetches the model again until it is current. Only a current model drops the pending values
     * and releases the deferred edits, so that no value goes back and forth meanwhile ([EditFlow.modelArrived]).
     */
    private fun modelArrived(model: xdl.editor.model.EditorModel, previous: VisualState): VisualState {
        val current = document == null || model.textSha == PlannedEdits.sha256(document.text)
        VisualTiming.mark(if (current) "model.current" else "model.stale retry=$catchUpRetries")
        // The tab fetches a model of an older text again `MAX_CATCH_UP_RETRIES` times. After that, it reads the
        // server as not describing this text, for example because it does not parse, and drops the waiting operations.
        val gaveUp = !current && catchUpRetries++ >= MAX_CATCH_UP_RETRIES
        if (!current && !gaveUp) scheduleRefresh(CATCH_UP_RETRY_MS)
        val arrival = flow.modelArrived(model, previous, current, gaveUp)
        // `edit` sends each deferred operation in a later event. An undo in between cancels them, since `flow` keeps
        // them until then.
        if (arrival.resend.isNotEmpty()) ApplicationManager.getApplication().invokeLater({ flow.takeResend().forEach(::edit) }, { project.isDisposed })
        return arrival.state
    }
    // endregion

    // region Edits
    /**
     * Plans [op] in the server, and applies the plan as one named undo step. It drops a plan for a text that has
     * changed since, and fetches the model again. A refusal shows at the control of the node.
     */
    private fun edit(op: EditPlanClient.Op) {
        val doc = document ?: return
        val sha = state.value.textSha ?: return
        val (next, decision) = flow.sending(op, state.value)
        state.value = next
        val generation = when (decision) {
            EditFlow.Next.Deferred -> { VisualTiming.mark("deferred ${op.kind} ${op.node}"); return }
            is EditFlow.Next.Send -> decision.generation
        }
        VisualTiming.start("edit ${op.kind} ${op.node}")
        EditPlanClient.plan(project, file, sha, op).thenAccept { result ->
            ApplicationManager.getApplication().invokeLater({
                VisualTiming.mark("plan.answered")
                // The answer is dropped when an undo cancelled the operation while the server planned it.
                if (!flow.answered(op, generation)) return@invokeLater
                result.fold(
                    onSuccess = { plan ->
                        // An edit that drops what the file writes shows the change and both lists before it is
                        // applied, as a root switch does (`EditPreview.needed`). It can be a branch switch, a new
                        // head of a rule, or a preset applied. A plan for an older text is not previewed, since
                        // `applyPlanned` finds it stale.
                        val before = doc.text
                        if (EditPreview.needed(plan) && PlannedEdits.sha256(before) == plan.textSha) {
                            val names = state.value.model?.root?.let { root -> ModelRows.find(root, op.node) }
                                ?.let { node -> ModelRows.displayNames(node, plan.dropped) } ?: plan.dropped
                            val after = PlannedEdits.applyTo(before, plan.edits)
                            val removed = EditPreview.removed(plan.dropped, names, plan.retyped)
                            showPreview(EditPreviewPopup(project, file, before, after, removed, plan.addedLabels.ifEmpty { plan.added }, plan.label)) { applyPlanned(op, doc, plan) }
                            return@fold
                        }
                        applyPlanned(op, doc, plan)
                    },
                    onFailure = {
                        // The text of the server changed after the model was built. The edit is sent again when the
                        // model is current.
                        if (responseError(it)?.code == ResponseErrorCode.ContentModified.value) { flow.stale(op); scheduleRefresh(0) }
                        else state.value = flow.refused(op, refusalMessage(it), state.value)
                    },
                )
            }, { project.isDisposed })
        }
    }

    /** Applies the [plan] of [op] as one undo step, and follows it in the tree. A stale plan is planned again. */
    private fun applyPlanned(op: EditPlanClient.Op, doc: Document, plan: EditPlanClient.Plan) {
        when (applyingEdit { EditPlanClient.apply(project, doc, plan, groupId = "xdl.visual:${op.node}") }) {
            is EditPlanClient.Outcome.Applied -> {
                VisualTiming.mark("applied")
                EditFollow.caretAfter(plan.edits)?.let(::moveCaretToOffset)
                val applied = flow.applied(op, plan, state.value)
                state.value = applied.state
                applied.select?.let { selection.value = it }
                // The tab fetches the model at once, not after the typing pause that the document listener waits for.
                scheduleRefresh(0)
            }
            EditPlanClient.Outcome.Stale -> { VisualTiming.mark("plan.stale"); flow.stale(op); scheduleRefresh(0) }
        }
    }

    /**
     * Shows [popup] in place of any preview still open, and runs [onApply] when it is applied. When it closes, applied
     * or not, the tree takes the focus back, so that the keys go on working there.
     */
    private fun showPreview(popup: EditPreviewPopup, onApply: () -> Unit) {
        preview?.cancel()
        var shown: JBPopup? = null
        shown = popup.show(tree, onApply = { if (!project.isDisposed) onApply() }, onClosed = {
            if (preview === shown) preview = null
            focusTree()
        })
        preview = shown
    }

    /**
     * Gives the tree the keyboard focus, so that the keys work there at once. It is called after a preview closes, and
     * when the Visual editor action shows this editor (`docs/specs/visual-editor-ux.md` §2). The tree keeps its focus
     * inside the panel, on the selected row or else on the tree.
     */
    fun focusTree() {
        // The panel takes the focus first, and then the tree inside it, since Compose gives the keys only to a node it
        // focused.
        IdeFocusManager.getInstance(project).requestFocus(tree, true).doWhenDone { findRequests.tryEmit(FindRequest.FOCUS) }
    }

    /**
     * Plans a switch to [choice], previews it, and applies it only when the user confirms it. It is always previewed,
     * since unlike the other operations it can drop much of the document.
     */
    private fun switchRoot(choice: RootChoice) {
        val doc = document ?: return
        val sha = state.value.textSha ?: return
        EditPlanClient.plan(project, file, sha, EditPlanClient.Op("switchRoot", "", root = choice.spelling)).thenAccept { result ->
            ApplicationManager.getApplication().invokeLater({
                result.fold(
                    onSuccess = { plan ->
                        val before = doc.text
                        if (PlannedEdits.sha256(before) != plan.textSha) { scheduleRefresh(0); return@fold }
                        val after = PlannedEdits.applyTo(before, plan.edits)
                        val popup = EditPreviewPopup(project, file, before, after, EditPreview.removed(plan.dropped, droppedNames(plan.dropped), plan.retyped), plan.addedLabels.ifEmpty { plan.added }, "Switch to ${choice.displayName ?: choice.rootName}", applyText = "Switch")
                        showPreview(popup) {
                            // The tab fetches the model again at once, after the plan is applied or found stale.
                            applyingEdit { EditPlanClient.apply(project, doc, plan, groupId = "xdl.visual:root") }
                            scheduleRefresh(0)
                        }
                    },
                    onFailure = { state.value = state.value.copy(refusals = state.value.refusals + ("" to refusalMessage(it))) },
                )
            }, { project.isDisposed })
        }
    }

    private fun droppedNames(dropped: List<String>): List<String> =
        state.value.model?.root?.let { ModelRows.displayNames(it, dropped) } ?: dropped

    /** Records that the user focused the row of [id] or one of its controls; see [VisualState.focusMovedTo]. */
    private fun focusMoved(id: String) {
        state.value = state.value.focusMovedTo(id)
    }

    /** Records that a focus request was met; see [VisualState.focusTaken]. */
    private fun focusTaken(id: String) {
        state.value = state.value.focusTaken(id)
    }

    /** Removes the refusal at the row of [nodeId], after its field dropped or replaced the refused text. */
    private fun refusalCleared(nodeId: String) {
        state.value = flow.refusalCleared(nodeId, state.value)
    }

    private fun responseError(t: Throwable): ResponseError? =
        generateSequence(t) { it.cause }.filterIsInstance<ResponseErrorException>().firstOrNull()?.responseError

    private fun refusalMessage(t: Throwable): String {
        responseError(t)?.message?.let { return it }
        // A failure on the way, not a refusal of the server, such as a threading assertion. It is shown at the row as
        // a refusal is, and logged with its stack, which the row cannot show.
        com.intellij.openapi.diagnostic.Logger.getInstance(XdlVisualEditor::class.java).warn("Visual editor edit failed", t)
        return generateSequence(t) { it.cause }.last().let { it.message ?: it.toString() }
    }
    // endregion

    // region Undo and redo
    private fun invokeUndoRefresh() {
        ApplicationManager.getApplication().invokeLater({ withUndoState() }, { project.isDisposed })
    }

    /**
     * Undoes from the toolbar or the keyboard ([FieldUndo]). It cancels the typing of the focused field and the
     * operations not yet applied, if any. Otherwise it runs the undo of the platform for this file, with the same
     * history as Cmd+Z in the text side.
     */
    private fun undo() {
        val manager = UndoManager.getInstance(project)
        val field = focusedField.current
        when (FieldUndo.undo(field?.typing == true, hasPending(), manager.isUndoAvailable(this))) {
            FieldUndo.Step.CANCEL_PENDING -> { cancelPending(); field?.discard() }
            FieldUndo.Step.FILE -> { field?.followFile(); deferHistoryStep { manager.undo(this) } }
            FieldUndo.Step.RESTORE_TYPING, FieldUndo.Step.NOTHING -> {}
        }
        withUndoState()
    }

    /**
     * Runs the undo or redo [step] of the platform in a later event. The caret listener ignores the caret move of
     * the step, as it ignores the caret move of an applied plan.
     *
     * Deliberate: the step does not run inside the Compose pointer event that clicked the toolbar. The step can
     * show a confirmation dialog, restores the layout of the split editor and moves the caret. Each of these
     * enters the composition of this tab again. Run inside that event, they can freeze the IDE on an undo from the
     * toolbar.
     */
    private fun deferHistoryStep(step: () -> Unit) {
        ApplicationManager.getApplication().invokeLater({
            if (project.isDisposed) return@invokeLater
            applyingEdit(step)
            withUndoState()
        }, ModalityState.stateForComponent(component))
    }

    private fun redo() {
        val manager = UndoManager.getInstance(project)
        val field = focusedField.current
        when (FieldUndo.redo(field?.typing == true, hasPending(), field?.restorable == true, manager.isRedoAvailable(this))) {
            FieldUndo.Step.RESTORE_TYPING -> field?.restore()
            FieldUndo.Step.FILE -> { field?.followFile(); deferHistoryStep { manager.redo(this) } }
            FieldUndo.Step.CANCEL_PENDING, FieldUndo.Step.NOTHING -> {}
        }
        withUndoState()
    }

    private fun hasPending(): Boolean = flow.hasPending()

    /** Drops the operations that are not yet in the file; see [EditFlow.cancelPending]. */
    private fun cancelPending() {
        state.value = flow.cancelPending(state.value)
    }

    /**
     * Refreshes the undo and redo names of the toolbar. It is called each time the document or the history may have
     * changed. The names are menu texts with a mnemonic marker (`_Undo …`), which is removed for the tooltip.
     */
    private fun withUndoState() {
        val manager = UndoManager.getInstance(project)
        state.value = state.value.copy(
            undo = if (manager.isUndoAvailable(this)) withoutMnemonic(manager.getUndoActionNameAndDescription(this).first) else null,
            redo = if (manager.isRedoAvailable(this)) withoutMnemonic(manager.getRedoActionNameAndDescription(this).first) else null,
        )
    }

    private fun withoutMnemonic(text: String): String = TextWithMnemonic.parse(text).text
    // endregion

    // region Caret and layout
    private var split: XdlSplitEditor? = null
    /** Whether the tree moves the caret now, so that the caret listener ignores the move. */
    private var movingCaret = false

    /**
     * Whether a planned edit is written to the document now. The caret listener then does not take the caret move of
     * the edit for a move of the user.
     */
    private var editingDocument = false

    private fun <T> applyingEdit(apply: () -> T): T {
        editingDocument = true
        try {
            return apply()
        } finally {
            editingDocument = false
        }
    }

    /** The text half of the composite, set when the composite attaches this editor. */
    private lateinit var text: TextEditor

    internal fun attach(editor: XdlSplitEditor) {
        split = editor
        text = editor.textEditor
        // In the side-by-side layout, the row follows the caret.
        text.editor.caretModel.addCaretListener(object : CaretListener {
            override fun caretPositionChanged(event: CaretEvent) {
                val sideBySide = editor.getLayout() == TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW
                if (EditFollow.rowFollowsCaret(sideBySide, editMovedIt = movingCaret || editingDocument)) selectAtCaret()
            }
        }, this)
    }

    /**
     * Carries the place over on a switch between the Text layout and the Visual layout, as the caret or as the selected
     * row.
     */
    internal fun layoutChanged(old: TextEditorWithPreview.Layout?, new: TextEditorWithPreview.Layout?) {
        when {
            new != TextEditorWithPreview.Layout.SHOW_EDITOR && old == TextEditorWithPreview.Layout.SHOW_EDITOR -> selectAtCaret()
            new == TextEditorWithPreview.Layout.SHOW_EDITOR && old != null -> moveCaretToSelection()
        }
    }

    /**
     * Moves the caret to the row [id] picked in the tree, in the side-by-side layout. The focus stays in the tree.
     */
    private fun rowSelected(id: String) {
        if (split?.getLayout() == TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW) moveCaretTo(id)
    }

    /** Selects the row at the text caret, and brings it into view in the tree with its containers expanded. */
    private fun selectAtCaret() {
        val root = state.value.model?.root ?: return
        val node = ModelRows.nodeAt(root, text.editor.caretModel.offset) ?: return
        selection.value = node.id
        state.value = state.value.copy(reveal = flow.reveal(node.id))
    }


    private fun moveCaretToSelection() {
        selection.value?.let(::moveCaretTo)
    }

    private fun moveCaretTo(id: String) {
        val root = state.value.model?.root ?: return
        val written = ModelRows.find(root, id)?.written ?: return
        val editor = text.editor
        if (written.start > editor.document.textLength) return
        // The caret stays where it is when it is already in the assignment of the row. The text scrolls to it in both
        // cases.
        if (editor.caretModel.offset !in written.start..written.end) moveCaretToOffset(written.start) else scrollTextToCaret()
    }

    /**
     * Puts the text caret at [offset], and scrolls the text to it. [offset] is where an applied edit wrote
     * ([EditFollow.caretAfter]), or where a selected row is written. The row selection does not follow this move
     * ([EditFollow.rowFollowsCaret]). The text keeps its focus state, and the tree keeps the keyboard.
     */
    private fun moveCaretToOffset(offset: Int) {
        val editor = text.editor
        if (offset > editor.document.textLength) return
        movingCaret = true
        try {
            editor.caretModel.moveToOffset(offset)
            scrollTextToCaret()
        } finally {
            movingCaret = false
        }
    }

    private fun scrollTextToCaret() {
        text.editor.scrollingModel.scrollToCaret(ScrollType.MAKE_VISIBLE)
    }
    // endregion

    override fun getDocumentReferences(): Collection<DocumentReference> =
        listOfNotNull(document?.let { DocumentReferenceManager.getInstance().create(it) })

    override fun getComponent(): JComponent = component
    override fun getPreferredFocusedComponent(): JComponent = component
    override fun getName(): String = "Visual"
    override fun getFile(): VirtualFile = file
    /** The selected row, so that the navigation history can come back to it (Back after Jump to Source). */
    override fun getState(level: FileEditorStateLevel): FileEditorState = VisualEditorState(selection.value)

    override fun setState(state: FileEditorState) {
        if (state is VisualEditorState) selection.value = state.selected
    }
    override fun isModified(): Boolean = false
    override fun isValid(): Boolean = file.isValid && !project.isDisposed
    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}
    override fun dispose() {
        preview?.cancel()
    }

    private companion object {
        /**
         * The delay of a fetch after a keystroke, long enough not to fetch for each character, and short enough to
         * follow the typing.
         */
        const val REFRESH_DELAY_MS = 300
        const val NO_SERVER_RETRY_MS = 1000
        const val MAX_STARTUP_RETRIES = 10
        const val CATCH_UP_RETRY_MS = 100
        const val MAX_CATCH_UP_RETRIES = 20
    }
}

/**
 * The view settings of the Visual tab. All open tabs share them, and follow a change at once. They are kept across
 * sessions.
 */
internal object VisualSettings {
    private const val CODE_NAMES_KEY = "xdl.visual.showCodeNames"

    private val codeNames = mutableStateOf(PropertiesComponent.getInstance().getBoolean(CODE_NAMES_KEY, false))

    /** Whether code names show beside display names, in the rows and the pickers. */
    var showCodeNames: Boolean
        get() = codeNames.value
        set(value) {
            codeNames.value = value
            PropertiesComponent.getInstance().setValue(CODE_NAMES_KEY, value, false)
        }

    private const val DOCS_KEY = "xdl.visual.showDocs"

    private val docs = mutableStateOf(PropertiesComponent.getInstance().getBoolean(DOCS_KEY, true))

    /**
     * Whether the summary of the docs of each row shows under its name. Hovering over a name shows the docs in both
     * cases.
     */
    var showDocs: Boolean
        get() = docs.value
        set(value) {
            docs.value = value
            PropertiesComponent.getInstance().setValue(DOCS_KEY, value, true)
        }
}

/**
 * The place in the Visual tab, which is the selected row. Places in one tab merge, as the caret moves of a text editor
 * do.
 */
internal data class VisualEditorState(val selected: String?) : FileEditorState {
    override fun canBeMergedWith(otherState: FileEditorState, level: FileEditorStateLevel): Boolean = otherState is VisualEditorState
}
