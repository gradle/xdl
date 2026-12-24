package org.xdl.ide;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The seeded Initialization Options of {@link XdlSettingsContributor}: their keys, their values, and their merge with
 * the options that a user saved. The test compares the keys with sets of its own, and not with the options that the
 * server reads. A key added to the options that the server reads fails no test.
 */
public class XdlSettingsContributorTest {

    private static final Set<String> TOP_LEVEL = Set.of("semanticTokens", "eagerDiagnostics", "editorModelChanged", "syncMayBeStale", "classRefCompletion", "inlayHints", "provenance");
    private static final Set<String> INLAY_HINTS = Set.of(
        "defaults", "branches", "refinements", "extensions", "composition", "preserveLocations", "tooltipFormat");
    private static final Set<String> PROVENANCE = Set.of("codeLens", "documentLens");

    @Test
    public void defaultsCoverExactlyTheListedOptionKeys() {
        JsonObject options = JsonParser.parseString(XdlSettingsContributor.DEFAULT_INITIALIZATION_OPTIONS).getAsJsonObject();
        assertEquals(TOP_LEVEL, options.keySet());
        assertEquals(INLAY_HINTS, options.getAsJsonObject("inlayHints").keySet());
        assertEquals(PROVENANCE, options.getAsJsonObject("provenance").keySet());
    }

    @Test
    public void defaultsFollowTheIntellijReadmeAdvice() {
        JsonObject options = JsonParser.parseString(XdlSettingsContributor.DEFAULT_INITIALIZATION_OPTIONS).getAsJsonObject();
        JsonObject inlayHints = options.getAsJsonObject("inlayHints");
        assertTrue("IDEA has no other highlighting for these files", options.get("semanticTokens").getAsBoolean());
        assertTrue("the README's inlay-hint example", inlayHints.get("defaults").getAsBoolean());
        assertFalse("LSP4IJ makes inlay-hint label parts clickable via Command only and never reads "
                + "InlayHintLabelPart.location; preserveLocations=true would silently break click-to-navigate "
                + "on every inlay hint in IntelliJ (see XdlSettingsContributor)",
            inlayHints.get("preserveLocations").getAsBoolean());
        assertEquals("plaintext", inlayHints.get("tooltipFormat").getAsString());
        assertTrue("a ClassRef slot completes the IDE's classes from the server's marker",
            options.get("classRefCompletion").getAsBoolean());
        assertTrue("the Visual editor refreshes on the server's xdl/editorModelChanged",
            options.get("editorModelChanged").getAsBoolean());
    }

    @Test
    public void savedOptionsGainTheDefaultKeysTheyLackAndKeepTheirOwnValues() {
        // Options saved before the plugin had the keys `classRefCompletion` and `editorModelChanged`.
        JsonObject saved = JsonParser.parseString("{\"semanticTokens\": false}").getAsJsonObject();
        JsonObject merged = XdlServerConnectionProvider.withDefaults(saved).getAsJsonObject();
        assertFalse(merged.get("semanticTokens").getAsBoolean());
        assertTrue(merged.get("classRefCompletion").getAsBoolean());
        assertFalse(saved.has("classRefCompletion"));
        assertTrue(merged.get("editorModelChanged").getAsBoolean());
        assertFalse(saved.has("editorModelChanged"));
    }
}
