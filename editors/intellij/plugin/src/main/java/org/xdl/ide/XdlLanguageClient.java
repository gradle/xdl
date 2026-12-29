package org.xdl.ide;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification;
import org.jetbrains.annotations.NotNull;
import org.xdl.ide.visual.VisualEditors;

/**
 * LSP4IJ's language client, with the notifications that only the XDL server sends. {@link XdlLanguageServerFactory}
 * gives LSP4IJ this class. A notification of the server requires only a method here, since LSP4J calls the
 * {@code @JsonNotification} methods of the client.
 */
public final class XdlLanguageClient extends LanguageClientImpl {

    /**
     * The method of the notification, a copy of {@code EditorCommands.EDITOR_MODEL_CHANGED} in
     * {@code :xdl-lsp-editor}, the server extension that sends it.
     */
    public static final String EDITOR_MODEL_CHANGED = "xdl/editorModelChanged";

    public XdlLanguageClient(@NotNull Project project) {
        super(project);
    }

    /**
     * Makes the open Visual editors of the document {@code params.uri} request its editor model again. The server
     * sends the notification when the model may have changed with no edit of the document
     * ({@code docs/specs/visual-editor-model.md} §12), and only when {@link XdlSettingsContributor} sets
     * {@code editorModelChanged}.
     */
    @JsonNotification(EDITOR_MODEL_CHANGED)
    public void editorModelChanged(EditorModelChangedParams params) {
        if (params != null && params.uri != null) VisualEditors.editorModelChanged(getProject(), params.uri);
    }

    /**
     * The method of the notification of a stale sync, a copy of {@code SyncStaleness.SYNC_MAY_BE_STALE} in
     * {@code :xdl-lsp}.
     */
    public static final String SYNC_MAY_BE_STALE = "xdl/syncMayBeStale";

    /**
     * Makes the IDE offer to load the changes of the build that the server names, or sync the schemas of that build
     * when the automatic sync is on ({@link XdlStaleSync}). The server sends the notification in place of its warning
     * only when {@link XdlSettingsContributor} sets {@code syncMayBeStale}. When the IDE does neither, this method
     * shows the warning of the server, {@code params.message}. It shows the warning for the first report of a manifest
     * only ({@code params.first}), as the server does without the notification.
     */
    @JsonNotification(SYNC_MAY_BE_STALE)
    public void syncMayBeStale(SyncMayBeStaleParams params) {
        if (params == null || XdlStaleSync.act(getProject(), params.root, params.uri, params.onDisk)) {
            return;
        }
        if (params.message != null && !Boolean.FALSE.equals(params.first)) {
            super.showMessage(new MessageParams(MessageType.Warning, params.message));
        }
    }

    /** The params of {@link #syncMayBeStale}, a copy of {@code SyncMayBeStaleParams} in {@code :xdl-lsp}. */
    public static final class SyncMayBeStaleParams {
        public String reason;
        public String root;
        public String uri;
        public java.util.List<String> plugins;
        /** Whether the change is on disk, or null from a server older than the field. */
        public Boolean onDisk;
        /** Whether the report is the first of its context, or null from a server older than the field. */
        public Boolean first;
        public String message;
    }

    /** The params of {@link #editorModelChanged}: {@code { "uri": "<document uri>" }}. */
    public static final class EditorModelChangedParams {
        public String uri;
    }
}
