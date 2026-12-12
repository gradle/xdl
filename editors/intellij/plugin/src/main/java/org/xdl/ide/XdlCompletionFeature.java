package org.xdl.ide;

import com.intellij.codeInsight.completion.CompletionResultSet;
import com.intellij.codeInsight.completion.PrioritizedLookupElement;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementBuilder;
import com.redhat.devtools.lsp4ij.client.features.LSPCompletionFeature;
import com.redhat.devtools.lsp4ij.features.completion.CompletionPrefix;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.InsertReplaceEdit;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.xdl.ide.classref.ClassRefCompletion;
import org.xdl.ide.classref.ClassRef;

/**
 * LSP4IJ's completion, with the class-name marker of the server ({@code docs/specs/intellij-lsp4ij-plugin.md}
 * §4.9) and the acceptance of a symbol literal (§4.6).
 *
 * <p>At a {@code ClassRef} slot, the server sends a marker item in place of the classes of the slot. This class
 * drops the marker. While the server serves {@code classRef} at the version of the plugin (§4.13),
 * {@link ClassRefCompletion} adds the classes of the slot from the index of the IDE.
 *
 * <p>This class decorates an item that writes a symbol literal, so that IntelliJ accepts it as a symbol
 * ({@link SymbolLiterals}). LSP4IJ adds every other item unchanged.
 */
public final class XdlCompletionFeature extends LSPCompletionFeature {

    @Override
    public @Nullable LookupElement createLookupElement(@NotNull CompletionItem item, @NotNull LSPCompletionContext context) {
        // LSP4IJ passes an item to `addLookupItem` only when the item has a lookup element. The marker gets a
        // plain one, which `addLookupItem` drops.
        if (ClassRefCompletion.markedSlot(item) != null) return LookupElementBuilder.create(item.getLabel());
        return super.createLookupElement(item, context);
    }

    @Override
    public void addLookupItem(@NotNull LSPCompletionContext context,
                              @NotNull CompletionPrefix completionPrefix,
                              @NotNull CompletionResultSet result,
                              @NotNull LookupElement lookupItem,
                              int priority,
                              @NotNull CompletionItem item) {
        ClassRef slot = ClassRefCompletion.markedSlot(item);
        if (slot != null) {
            if (XdlServerState.of(getProject()).serves(XdlServerFeatures.Feature.CLASS_REF)) {
                ClassRefCompletion.addClasses(context.getParameters(), result, item, slot);
            }
        } else if (SymbolLiterals.isSymbol(insertedText(item))) {
            addSymbolItem(context, completionPrefix, result, lookupItem, priority, item);
        } else {
            super.addLookupItem(context, completionPrefix, result, lookupItem, priority, item);
        }
    }

    /**
     * Adds {@code lookupItem} for {@code item}, an item that writes a symbol literal, such as {@code :api} or a
     * member of a {@code Symbol} set. It matches the item as LSP4IJ matches every item, against the text that the
     * item's edit replaces, else against the prefix of the platform. It adds the item decorated as a symbol
     * ({@link SymbolLiterals#symbolItem}).
     *
     * <p>Deliberate: this method does not call {@code super.addLookupItem}. LSP4IJ's method casts the element to
     * its own class, and the cast fails for the decorated element.
     */
    private void addSymbolItem(@NotNull LSPCompletionContext context,
                               @NotNull CompletionPrefix completionPrefix,
                               @NotNull CompletionResultSet result,
                               @NotNull LookupElement lookupItem,
                               int priority,
                               @NotNull CompletionItem item) {
        Range range = editRange(item);
        String prefix = range != null ? completionPrefix.getPrefixFor(range, item) : null;
        CompletionResultSet sink = prefix != null ? result.withPrefixMatcher(prefix) : result.withPrefixMatcher(result.getPrefixMatcher());
        if (!getClientFeatures().isCaseSensitive(context.getParameters().getOriginalFile())) sink = sink.caseInsensitive();
        sink.addElement(PrioritizedLookupElement.withPriority(SymbolLiterals.symbolItem(lookupItem), priority));
    }

    /**
     * The range that the edit of {@code item} replaces up to the caret, or null when it has no edit. For an
     * insert-replace edit, it is the insert range, as LSP4IJ reads it.
     */
    private static @Nullable Range editRange(@NotNull CompletionItem item) {
        Either<TextEdit, InsertReplaceEdit> edit = item.getTextEdit();
        if (edit == null) return null;
        return edit.isLeft() ? edit.getLeft().getRange() : edit.getRight().getInsert();
    }

    private static @Nullable String insertedText(@NotNull CompletionItem item) {
        Either<TextEdit, InsertReplaceEdit> edit = item.getTextEdit();
        if (edit != null) return edit.isLeft() ? edit.getLeft().getNewText() : edit.getRight().getNewText();
        return item.getInsertText() != null ? item.getInsertText() : item.getLabel();
    }
}
