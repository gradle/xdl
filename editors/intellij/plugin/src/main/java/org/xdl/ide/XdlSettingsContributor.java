package org.xdl.ide;

import com.redhat.devtools.lsp4ij.settings.contributors.LanguageServerSettingsContributorBase;

/**
 * The settings contributor that gives the server an Initialization Options field, in the Configuration tab under
 * Settings | Languages & Frameworks | Language Servers | XDL Language Server. The field starts with every option that
 * {@code XdlLanguageServer} reads except {@code suppressReadOnlySchemaDiagnostics}, and with the options of the server
 * extensions of the visual editor and of the Gradle integration.
 *
 * <p>Some of the values differ from the defaults of the server. {@code semanticTokens} is on, since IntelliJ has no
 * other highlighting for these files. Every inlay-hint class and both provenance lenses are on.
 * {@code tooltipFormat} is plaintext, as in the server, since LSP4IJ renders the {@code MarkupContent} of a label
 * part unevenly.
 *
 * <p>Deliberate: {@code inlayHints.preserveLocations} is not a hint class, and stays {@code false}. With
 * {@code false}, the server makes a label part clickable with a {@code Command} ({@code xdl.gotoLocation}), and with
 * {@code true}, with an LSP {@code location}. LSP4IJ's {@code LSPInlayHintsProvider} (0.21.0) makes a part clickable
 * only when it has a {@code Command}, and never reads its {@code location}. With {@code true}, no inlay hint would be
 * clickable in IntelliJ.
 *
 * <p>With {@code classRefCompletion} on, a server that carries the server extension of the Gradle integration sends
 * the marker item at a {@code ClassRef} slot. {@link XdlCompletionFeature} replaces it with the classes of the index
 * of the IDE.
 *
 * <p>With {@code editorModelChanged} on, the server sends the {@code xdl/editorModelChanged} notification.
 * {@link XdlLanguageClient} handles it, and refreshes the Visual editor after a change that is not an edit of its
 * document.
 *
 * <p>With {@code syncMayBeStale} on, the server sends the {@code xdl/syncMayBeStale} notification in place of its
 * warning of a stale sync. {@link XdlLanguageClient} handles it.
 */
final class XdlSettingsContributor extends LanguageServerSettingsContributorBase {

    static final String DEFAULT_INITIALIZATION_OPTIONS = """
        {
          "semanticTokens": true,
          "eagerDiagnostics": false,
          "classRefCompletion": true,
          "editorModelChanged": true,
          "syncMayBeStale": true,
          "inlayHints": {
            "defaults": true,
            "branches": true,
            "refinements": true,
            "extensions": true,
            "composition": true,
            "preserveLocations": false,
            "tooltipFormat": "plaintext"
          },
          "provenance": {
            "codeLens": true,
            "documentLens": true
          }
        }
        """;

    XdlSettingsContributor() {
        setServerInitializationOptionsContributor(() -> DEFAULT_INITIALIZATION_OPTIONS);
    }
}
