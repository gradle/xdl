package xdl.lsp

import xdl.lsp.protocol.Command

/**
 * The commands that a completion item may ask the client to run after its edit. They are actions of the editor, and
 * not commands of `workspace/executeCommand`. A server does not list them in its `executeCommandProvider` capability,
 * since the server does not run them.
 *
 * A client that does not implement a command does not run it, and the item's edit still applies. The author then
 * types what the popup would have offered. `editor.action.triggerSuggest` is an action of VS Code. LSP4IJ runs it too
 * (redhat-developer/lsp4ij#79), and so does lsp-mode (`lsp--default-action-handlers`). Neovim's client has no handler
 * for it, and warns once and runs nothing (`Client:exec_cmd`). Eglot never runs the command of a completion item
 * (`eglot-completion-at-point`).
 */
object ClientCommands {

    /** The command that re-opens the completion popup at the caret. */
    const val TRIGGER_SUGGEST: String = "editor.action.triggerSuggest"

    /**
     * The [TRIGGER_SUGGEST] command, titled [title]: what the popup re-opens for, such as the value of a union-typed
     * property or the segment after a package segment.
     */
    fun triggerSuggest(title: String = "Suggest value"): Command = Command(title, TRIGGER_SUGGEST)
}
