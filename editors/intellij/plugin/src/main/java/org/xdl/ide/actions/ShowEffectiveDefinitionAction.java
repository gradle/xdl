package org.xdl.ide.actions;

import com.intellij.openapi.editor.Editor;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The action that runs {@code xdl.showEffectiveDefinition [uri]}, which renders the effective definition of the
 * file.
 */
public final class ShowEffectiveDefinitionAction extends XdlServerCommandAction {

    @Override
    protected @NotNull String commandId() {
        return "xdl.showEffectiveDefinition";
    }

    @Override
    protected @NotNull List<Object> arguments(@NotNull String uri, @NotNull Editor editor) {
        return List.of(uri);
    }
}
