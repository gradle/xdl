package xdl.editor.model

/**
 * The names and the versions of the two features of the visual editor that a server announces at `initialize`
 * (`docs/specs/language-server.md` §7.1). The extension that serves a feature announces it, and a client gates its
 * part of the editor on it. The authority is this object, and `EDIT_PLANNER` and `EDIT_PLANNER_VERSION` in `Main.kt`
 * of `:xdl-lsp-client` mirror the first feature as values.
 *
 * Deliberate: the constants are in this module, and not beside the commands in the module of each extension. A client
 * that cannot depend on that module then reads them (§7.5).
 */
object EditorFeatures {

    const val EDIT_PLANNER = "editPlanner"

    /**
     * The version of [EDIT_PLANNER], which covers the planner's commands and the wire forms of the model, the ops and
     * the plans (`docs/specs/language-server.md` §7.3). It rises only with a change that breaks a client of the feature
     * (§7.4).
     */
    const val EDIT_PLANNER_VERSION = 1

    const val EDITOR_MODEL_CHANGED = "editorModelChanged"

    /**
     * The version of [EDITOR_MODEL_CHANGED], which covers the notification `xdl/editorModelChanged`, its params and its
     * option (`docs/specs/language-server.md` §7.3). It rises only with a change that breaks a client of the feature
     * (§7.4).
     */
    const val EDITOR_MODEL_CHANGED_VERSION = 1
}
