package org.xdl.ide

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel

/**
 * The settings of the plugin that the page [XdlSettingsConfigurable] shows.
 *
 * Deliberate: it is a service of the application, and not of each project. The setting is then one value for every
 * project, as the setting of the server program is (`docs/specs/intellij-agent-integration.md` §5.5).
 */
@Service(Service.Level.APP)
@State(name = "XdlSettings", storages = [Storage("xdl.xml")])
class XdlSettings : SimplePersistentStateComponent<XdlSettings.State>(State()) {

    class State : BaseState() {
        var syncAutomatically by property(false)
    }

    /** Whether the automatic sync ([XdlAutoSync]) is on. */
    var syncAutomatically: Boolean
        get() = state.syncAutomatically
        set(value) {
            state.syncAutomatically = value
        }

    companion object {
        @JvmStatic
        fun get(): XdlSettings = ApplicationManager.getApplication().getService(XdlSettings::class.java)
    }
}

/**
 * The settings page of the plugin, which edits [XdlSettings]. The `<applicationConfigurable>` of `plugin.xml` places
 * it at Settings | Languages & Frameworks | XDL.
 */
class XdlSettingsConfigurable : BoundConfigurable("XDL") {

    override fun createPanel(): DialogPanel = panel {
        row {
            checkBox("Sync schemas automatically")
                .bindSelected(XdlSettings.get()::syncAutomatically)
                .comment(
                    "Runs xdl-gradle-sync for a Gradle build when the language server reports that a saved edit " +
                        "made the build's schemas stale. When off, the IDE offers to load the changes of the build.",
                )
        }
    }
}
