package org.xdl.ide;

import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import org.eclipse.lsp4j.ServerCapabilities;
import org.jetbrains.annotations.NotNull;

/**
 * The client features of the XDL server. They record the announcement of the server's features in the project's
 * {@link XdlServerState} when LSP4IJ sets the capabilities of the server. LSP4IJ 0.21.0 sets them from the answer to
 * {@code initialize}, before it sends {@code initialized} ({@code LanguageServerWrapper} in LSP4IJ).
 */
final class XdlClientFeatures extends LSPClientFeatures {

    @Override
    public void setServerCapabilities(@NotNull ServerCapabilities serverCapabilities) {
        super.setServerCapabilities(serverCapabilities);
        XdlServerState.of(getProject()).initialized(serverCapabilities.getExperimental());
    }
}
