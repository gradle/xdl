package org.xdl.ide.actions;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The action that runs {@code xdl.explainValue [uri, line, character]} at the caret. {@code line} and
 * {@code character} are zero-based. {@code character} is the offset in the line, as in LSP, and not the column of
 * the editor, which expands tabs.
 */
public final class ExplainValueAction extends XdlServerCommandAction {

    @Override
    protected @NotNull String commandId() {
        return "xdl.explainValue";
    }

    @Override
    protected @NotNull List<Object> arguments(@NotNull String uri, @NotNull Editor editor) {
        Document document = editor.getDocument();
        int offset = editor.getCaretModel().getOffset();
        int line = document.getLineNumber(offset);
        int character = offset - document.getLineStartOffset(line);
        return List.of(uri, line, character);
    }
}
