package org.xdl.ide;

import com.intellij.application.options.CodeStyle;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import org.jetbrains.annotations.NotNull;

/**
 * The line width of the IDE for a file: the right margin of its code style, which the editor shows as its guide. The
 * plugin sends it with the two requests whose answer the server lays out, Reformat Code and an edit of the Visual
 * editor. The text of the answer then wraps at that guide.
 */
public final class LineWidth {

    /**
     * The {@code FormattingOptions} property from which the server reads the width, a copy of
     * {@code XdlTextDocumentService.LINE_WIDTH_OPTION} in {@code :xdl-lsp}.
     */
    public static final String FORMATTING_OPTION = "xdl.lineWidth";

    private LineWidth() {}

    public static int of(@NotNull PsiFile file) {
        return CodeStyle.getSettings(file).getRightMargin(file.getLanguage());
    }

    /** The project's default width, for a file with no PSI. */
    public static int of(@NotNull Project project) {
        return CodeStyle.getSettings(project).getRightMargin(null);
    }
}
