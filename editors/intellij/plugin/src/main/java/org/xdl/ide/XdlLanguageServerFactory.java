package org.xdl.ide;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.client.features.LSPWorkspaceFolderFeature;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.settings.contributors.LanguageServerSettingsContributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The factory of the {@code xdl-lsp} server, which the {@code <server>} element of {@code plugin.xml} names. LSP4IJ
 * creates the parts of the server with it: a connection provider for each project, which starts the server process,
 * and the settings contributor, the client features and the language client of the plugin.
 */
public final class XdlLanguageServerFactory implements LanguageServerFactory {

    /** The {@code id} of the {@code <server>} element in {@code plugin.xml}, by which LSP4IJ finds the server. */
    public static final String SERVER_ID = "xdl";

    /** The {@code <notificationGroup id>} in {@code plugin.xml}. */
    public static final String NOTIFICATION_GROUP = "XDL";

    @Override
    public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
        return new XdlServerConnectionProvider(project);
    }

    @Override
    public @NotNull LSPClientFeatures createClientFeatures() {
        return new XdlClientFeatures()
            .setCompletionFeature(new XdlCompletionFeature())
            .setFormattingFeature(new XdlFormattingFeature())
            .setWorkspaceFolderFeature(new LSPWorkspaceFolderFeature() {
                @Override
                protected WorkspaceFolderStrategy createStrategy() {
                    return new XdlWorkspaceFolderStrategy();
                }
            });
    }

    @Override
    public @NotNull LanguageClientImpl createLanguageClient(@NotNull Project project) {
        return new XdlLanguageClient(project);
    }

    @Override
    public @Nullable LanguageServerSettingsContributor createLanguageServerSettingsContributor() {
        return new XdlSettingsContributor();
    }
}
