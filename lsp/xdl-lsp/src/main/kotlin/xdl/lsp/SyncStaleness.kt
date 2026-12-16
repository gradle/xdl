package xdl.lsp

/**
 * The notification that the manifest of the last sync may be stale, and the initialization option that turns it on
 * (`docs/specs/language-server.md` §8). A client sets the option when it offers the sync itself. With the option, the
 * server sends the notification in place of the `window/showMessage` warning of the same state.
 */
object SyncStaleness {

    /** The method of the notification, whose params are [SyncMayBeStaleParams]. */
    const val SYNC_MAY_BE_STALE = "xdl/syncMayBeStale"

    /** The boolean initialization option that turns the notification on. It is off by default. */
    const val OPTION = "syncMayBeStale"

    /** The [SyncMayBeStaleParams.reason] of an edit of a declared defaults host, such as a settings file. */
    const val HOST_EDITED = "hostEdited"

    /** The [SyncMayBeStaleParams.reason] of a plugin whose live `plugins` list differs from the manifest's. */
    const val PLUGINS_CHANGED = "pluginsChanged"
}

/** The params of [SyncStaleness.SYNC_MAY_BE_STALE]. */
class SyncMayBeStaleParams(
    /** [SyncStaleness.HOST_EDITED] or [SyncStaleness.PLUGINS_CHANGED]. */
    val reason: String,
    /** The path of the directory of the edited document, or null when the server names none. */
    val root: String?,
    /** The URI of the edited document, for [SyncStaleness.HOST_EDITED] only. */
    val uri: String?,
    /** The ids of the plugins, for [SyncStaleness.PLUGINS_CHANGED] only. */
    val plugins: List<String>?,
    /** The sentence of the warning that the notification replaces, for a client that shows it. */
    val message: String,
)
