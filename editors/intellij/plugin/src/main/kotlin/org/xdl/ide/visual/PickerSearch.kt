package org.xdl.ide.visual

import org.jetbrains.jewel.foundation.search.SpeedSearchMatcher

/**
 * The rules of typing in a picker menu (`docs/specs/visual-editor-ux.md` §3a), which [PickerMenu] applies. [filter]
 * gives the items that stay for the typed text, in their order, and the item to select. [type] gives the typed text
 * after a key.
 *
 * An item matches by the name that it shows, or by its code name, also when the menu hides the code name. The match is
 * that of Jewel's `SpeedSearchMatcher`, which accepts a prefix, the starts of words and camel humps, in any case. An
 * item that matches only by its code name stays with no highlight. [filter] selects such an item only when no enabled
 * item matches by the name it shows.
 */
internal object PickerSearch {

    /** A line of a picker menu, before filtering. */
    sealed interface Entry<out T>

    /**
     * A choice. [text] is the name that the menu shows for it, its code name when it has no display name. [codeName]
     * is a second name that the typed text can match. [current] is whether the choice is the value picked now. A
     * choice that is not [enabled] shows and filters as the others do, but [filter] does not select it, and the user
     * cannot pick it.
     */
    data class Item<out T>(
        val value: T, val text: String, val codeName: String? = null, val current: Boolean = false, val enabled: Boolean = true,
    ) : Entry<T>

    /** A divider between two sections of the menu. */
    data object Divider : Entry<Nothing>

    /** A line of a filtered menu. */
    sealed interface Line<out T>

    /** An item that stays, with the ranges of [Item.text] the query matched (none for a code-name match). */
    data class Match<out T>(val item: Item<T>, val ranges: List<IntRange>) : Line<T>

    /** A divider between two sections that each keep an item. */
    data object Rule : Line<Nothing>

    /**
     * A filtered menu. [selected] is the index in [items] of the item to select, or null when no enabled item stays.
     * [query] is the typed text.
     */
    data class Filtered<out T>(val lines: List<Line<T>>, val selected: Int?, val query: String) {
        val items: List<Match<T>> get() = lines.filterIsInstance<Match<T>>()

        /**
         * The number of enabled items before the selected item, or null when no item is selected. It is the number
         * of focus moves from the first focusable item to the selected item, since a disabled item takes no focus.
         */
        val stepsTo: Int? get() = selected?.let { s -> items.take(s).count { it.item.enabled } }

        /** Whether some text is typed and no item matches it. */
        val noMatch: Boolean get() = query.isNotEmpty() && lines.none { it is Match<*> }
    }

    /**
     * [entries] filtered by [query], with the item to select, which is always an enabled item. With no query, every
     * item stays, and the selected item is the current one, or the first when none is current. With a query, the
     * selected item is the first whose shown name matches from its start. Without such an item, it is the first whose
     * shown name matches, and then the first that matches only by its code name.
     */
    fun <T> filter(entries: List<Entry<T>>, query: String): Filtered<T> {
        val matcher = query.takeIf { it.isNotEmpty() }?.let { SpeedSearchMatcher.patternMatcher(it) }
        // The sections between the dividers. Each section holds the matches that it keeps, each with its rank.
        val sections = mutableListOf(mutableListOf<Pair<Match<T>, Int>>())
        for (entry in entries) {
            when (entry) {
                is Divider -> sections += mutableListOf<Pair<Match<T>, Int>>()
                is Item -> {
                    if (matcher == null) {
                        sections.last() += Match(entry, emptyList()) to if (entry.current) RANK_CURRENT else RANK_OTHER
                        continue
                    }
                    val shown = matcher.ranges(entry.text)
                    when {
                        shown != null -> sections.last() += Match(entry, shown) to if (shown.first().first == 0) RANK_PREFIX else RANK_SHOWN
                        entry.codeName?.let { matcher.ranges(it) } != null -> sections.last() += Match(entry, emptyList()) to RANK_CODE_NAME
                    }
                }
            }
        }
        val kept = sections.filter { it.isNotEmpty() }
        val lines = buildList {
            kept.forEachIndexed { i, section ->
                if (i > 0) add(Rule)
                section.forEach { add(it.first) }
            }
        }
        val matches = kept.flatten()
        // The selected item has the lowest rank among the enabled items, and is the first of those of that rank.
        val selected = matches.indices.filter { matches[it].first.item.enabled }.minByOrNull { matches[it].second }
        return Filtered(lines, selected, query)
    }

    private fun SpeedSearchMatcher.ranges(text: String): List<IntRange>? =
        (matches(text) as? SpeedSearchMatcher.MatchResult.Match)?.ranges

    // region Selection ranks
    private const val RANK_CURRENT = 0
    private const val RANK_PREFIX = 1
    private const val RANK_SHOWN = 2
    private const val RANK_CODE_NAME = 3
    private const val RANK_OTHER = 4
    // endregion

    /** A key a picker menu's search reads. */
    sealed interface Typed {
        /** A character typed. */
        data class Text(val char: Char) : Typed
        data object Backspace : Typed
        data object Escape : Typed
    }

    /**
     * The query after [typed], or null when the key is not a key of the search, and the menu handles it. These keys
     * are not keys of the search:
     *
     * - a key with Ctrl, Alt or Meta ([modified]);
     * - Escape or Backspace with an empty query, where Escape closes the menu;
     * - a space with an empty query, which picks the selected item;
     * - a control character;
     * - the undefined character, which a key with no character reports, such as an arrow or Shift.
     */
    fun type(query: String, typed: Typed, modified: Boolean): String? = when {
        modified -> null
        typed is Typed.Escape -> query.takeIf { it.isNotEmpty() }?.let { "" }
        typed is Typed.Backspace -> query.takeIf { it.isNotEmpty() }?.dropLast(1)
        typed is Typed.Text && (typed.char.isISOControl() || !typed.char.isDefined() || (typed.char.isWhitespace() && query.isEmpty())) -> null
        typed is Typed.Text -> query + typed.char
        else -> null
    }

    /** Whether [char], typed on a closed dropdown, opens its menu with [char] as the query. */
    fun opensWith(char: Char?, modified: Boolean): Boolean = !modified && char != null && char.isLetterOrDigit()
}
