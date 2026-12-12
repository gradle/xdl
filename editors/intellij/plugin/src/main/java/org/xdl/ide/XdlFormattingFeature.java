package org.xdl.ide;

import com.intellij.openapi.editor.Editor;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.features.LSPFormattingFeature;
import org.eclipse.lsp4j.FormattingOptions;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * LSP4IJ's formatting, with the line width of the IDE in its options ({@code docs/specs/intellij-lsp4ij-plugin.md}
 * §4.8). The {@code FormattingOptions} of LSP take extra properties, and the width is one of them
 * ({@link LineWidth#FORMATTING_OPTION}).
 */
public final class XdlFormattingFeature extends LSPFormattingFeature {

    @Override
    public @NotNull FormattingOptions getFormattingOptions(@NotNull PsiFile file, @Nullable Editor editor) {
        FormattingOptions options = super.getFormattingOptions(file, editor);
        options.putNumber(LineWidth.FORMATTING_OPTION, LineWidth.of(file));
        return options;
    }
}
