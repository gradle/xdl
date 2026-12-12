package org.xdl.ide;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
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

    /** The params of {@link #editorModelChanged}: {@code { "uri": "<document uri>" }}. */
    public static final class EditorModelChangedParams {
        public String uri;
    }
}
