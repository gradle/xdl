package org.xdl.ide;

import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.xdl.ide.XdlServerDiscovery.Choice;
import org.xdl.ide.XdlServerDiscovery.Source;
import org.xdl.ide.XdlServerFeatures.Feature;
import org.xdl.ide.XdlServerFeatures.Origin;
import org.xdl.ide.XdlServerFeatures.Report;
import org.xdl.ide.XdlServerFeatures.Status;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * The reading of the announcement of the server's features, the gates of the plugin, and the version of a Gradle home
 * ({@link XdlServerFeatures}). The tests assert the message and the report of each gate for each server, by the rules
 * of {@code docs/specs/intellij-lsp4ij-plugin.md} §4.13.
 */
public class XdlServerFeaturesTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private static final Path HOME = Path.of("/g");

    private static final Origin SETTING = new Origin(new Choice(Source.SETTING, Path.of("/opt/xdl/bin/xdl-lsp"), false, null), null);

    private static final Origin GRADLE_HOME = new Origin(new Choice(Source.GRADLE_HOME, HOME.resolve("tools/bin/xdl-lsp"), false, HOME), "9.10.0");

    private static final Origin UNREAD_GRADLE_HOME = new Origin(new Choice(Source.GRADLE_HOME, HOME.resolve("tools/bin/xdl-lsp"), false, HOME), null);

    private static final Origin WRAPPER = new Origin(new Choice(Source.GRADLE_WRAPPER, HOME.resolve("tools/bin/xdl-lsp"), false, HOME), "9.9.0");

    private static final Origin BUNDLED_FOR_GRADLE_WITHOUT_TOOLS = new Origin(new Choice(Source.BUNDLED, null, true, null), null);

    /** The bundled server of a project that is untrusted, has no Gradle build, or has a wrapper that failed. */
    private static final Origin BUNDLED = new Origin(new Choice(Source.BUNDLED, null, false, null), null);

    private static final int PLANNER = Feature.EDIT_PLANNER.version;

    private static final int CLASS_REF = Feature.CLASS_REF.version;

    private static final int MODEL_CHANGED = Feature.EDITOR_MODEL_CHANGED.version;

    private static Object experimental(String features) {
        return JsonParser.parseString("{\"xdl\": {\"features\": " + features + "}}");
    }

    @Test
    public void theAnnouncementIsEveryEntryUnderXdlFeatures() {
        assertEquals(Map.of("editPlanner", new JsonPrimitive(1), "classRef", new JsonPrimitive(2), "other", new JsonPrimitive("x")),
            XdlServerFeatures.announced(experimental("{\"editPlanner\": 1, \"classRef\": 2, \"other\": \"x\"}")));
        assertEquals(Map.of(), XdlServerFeatures.announced(null));
        assertEquals(Map.of(), XdlServerFeatures.announced(JsonParser.parseString("{\"other\": {\"features\": {\"editPlanner\": 1}}}")));
        assertEquals(Map.of(), XdlServerFeatures.announced(JsonParser.parseString("{\"xdl\": [1]}")));
    }

    @Test
    public void aFeatureIsServedOnlyAtTheVersionOfThePlugin() {
        assertEquals(Status.SERVED, XdlServerFeatures.status(experimental("{\"editPlanner\": " + PLANNER + "}"), Feature.EDIT_PLANNER));
        assertEquals(Status.ABSENT, XdlServerFeatures.status(experimental("{}"), Feature.EDIT_PLANNER));
        assertEquals(Status.ABSENT, XdlServerFeatures.status(null, Feature.EDIT_PLANNER));
        assertEquals(Status.OLDER, XdlServerFeatures.status(experimental("{\"classRef\": " + (CLASS_REF - 1) + "}"), Feature.CLASS_REF));
        assertEquals(Status.NEWER,
            XdlServerFeatures.status(experimental("{\"editorModelChanged\": " + (MODEL_CHANGED + 1) + "}"), Feature.EDITOR_MODEL_CHANGED));
    }

    @Test
    public void aVersionIsANumberWithAnIntegerValueInTheRangeOfInt() {
        assertEquals(Status.SERVED, XdlServerFeatures.status(experimental("{\"editPlanner\": " + PLANNER + ".0}"), Feature.EDIT_PLANNER));
        // A fraction, two numbers outside the range of `int` and entries of other kinds. The low 32 bits of the first
        // number are the version that the plugin reads.
        for (String value : List.of(PLANNER + ".5", String.valueOf(PLANNER + (1L << 32)), "1e400", "\"" + PLANNER + "\"",
                "true", "null", "{}")) {
            assertEquals(value, Status.UNREADABLE,
                XdlServerFeatures.status(experimental("{\"editPlanner\": " + value + "}"), Feature.EDIT_PLANNER));
        }
        assertEquals("The XDL language server of Gradle 9.9.0 announces the Visual editor with the version " + PLANNER
                + ".5, which is not a version that this plugin reads. Use a Gradle with XDL support that serves version "
                + PLANNER + " of it.",
            XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, experimental("{\"editPlanner\": " + PLANNER + ".5}"), WRAPPER));
        assertEquals("The XDL language server /opt/xdl/bin/xdl-lsp announces class-name completion in a ClassRef value "
                + "with the version " + (CLASS_REF + (1L << 32)) + ", which is not a version that this plugin reads. Name a "
                + "server that serves it under Settings | Advanced Settings | XDL | Language server program, or clear the "
                + "setting to use the server of the project's Gradle.",
            XdlServerFeatures.unsupported(Feature.CLASS_REF, experimental("{\"classRef\": " + (CLASS_REF + (1L << 32)) + "}"), SETTING));
        assertEquals("The XDL language server of Gradle 9.10.0 announces the refresh of the Visual editor after a change "
                + "to another file with the version \"" + MODEL_CHANGED + "\", which is not a version that this plugin "
                + "reads. Use a Gradle with XDL support that serves version " + MODEL_CHANGED + " of it.",
            XdlServerFeatures.unsupported(Feature.EDITOR_MODEL_CHANGED,
                experimental("{\"editorModelChanged\": \"" + MODEL_CHANGED + "\"}"), GRADLE_HOME));
    }

    @Test
    public void theVisualEditorGate() {
        Object served = experimental("{\"editPlanner\": " + PLANNER + "}");
        assertNull(XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, served, GRADLE_HOME));
        assertNull(XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, served, BUNDLED));

        Object absent = experimental("{}");
        assertEquals("The XDL language server of Gradle 9.10.0 does not serve the Visual editor. A newer Gradle with XDL "
                + "support serves it.",
            XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, absent, GRADLE_HOME));
        assertEquals("The XDL language server of Gradle 9.9.0 does not serve the Visual editor. A newer Gradle with XDL "
                + "support serves it.",
            XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, null, WRAPPER));
        assertEquals("The XDL language server /opt/xdl/bin/xdl-lsp does not serve the Visual editor. Name a server that "
                + "serves it under Settings | Advanced Settings | XDL | Language server program, or clear the setting to "
                + "use the server of the project's Gradle.",
            XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, absent, SETTING));
        assertEquals("The XDL language server that the plugin bundles does not serve the Visual editor. Reinstall the "
                + "XDL plugin from a complete distribution zip.",
            XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, absent, BUNDLED));
        assertEquals("The XDL language server that the plugin bundles does not serve the Visual editor. Reinstall the "
                + "XDL plugin from a complete distribution zip.",
            XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, absent, BUNDLED_FOR_GRADLE_WITHOUT_TOOLS));
        assertEquals("The XDL language server of the Gradle at /g does not serve the Visual editor. A newer Gradle with "
                + "XDL support serves it.",
            XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, absent, UNREAD_GRADLE_HOME));

        assertEquals("The XDL language server of Gradle 9.9.0 serves the Visual editor in version " + (PLANNER - 1)
                + ", and this plugin reads version " + PLANNER + ". A newer Gradle with XDL support serves it.",
            XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, experimental("{\"editPlanner\": " + (PLANNER - 1) + "}"), WRAPPER));
        assertEquals("The XDL language server of the Gradle at /g serves the Visual editor in version " + (PLANNER + 1)
                + ", and this plugin reads version " + PLANNER + ". Update the XDL plugin.",
            XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, experimental("{\"editPlanner\": " + (PLANNER + 1) + "}"),
                UNREAD_GRADLE_HOME));
        assertEquals("The XDL language server /opt/xdl/bin/xdl-lsp serves the Visual editor in version " + (PLANNER + 1)
                + ", and this plugin reads version " + PLANNER + ". Update the XDL plugin.",
            XdlServerFeatures.unsupported(Feature.EDIT_PLANNER, experimental("{\"editPlanner\": " + (PLANNER + 1) + "}"), SETTING));
    }

    @Test
    public void theClassNameGate() {
        assertNull(XdlServerFeatures.unsupported(Feature.CLASS_REF, experimental("{\"classRef\": " + CLASS_REF + "}"), GRADLE_HOME));

        Object absent = experimental("{\"editPlanner\": 1, \"editorModelChanged\": 1}");
        assertEquals("The Gradle of this project has no XDL tools, so the plugin runs the language server that it bundles. "
                + "That server does not serve class-name completion in a ClassRef value. The server of a Gradle "
                + "distribution with XDL support serves it.",
            XdlServerFeatures.unsupported(Feature.CLASS_REF, absent, BUNDLED_FOR_GRADLE_WITHOUT_TOOLS));
        assertEquals("The XDL language server that the plugin bundles does not serve class-name completion in a ClassRef "
                + "value. The server of a Gradle distribution with XDL support serves it.",
            XdlServerFeatures.unsupported(Feature.CLASS_REF, absent, BUNDLED));
        assertEquals("The XDL language server of Gradle 9.10.0 does not serve class-name completion in a ClassRef value. "
                + "A newer Gradle with XDL support serves it.",
            XdlServerFeatures.unsupported(Feature.CLASS_REF, absent, GRADLE_HOME));
        assertEquals("The XDL language server of Gradle 9.9.0 does not serve class-name completion in a ClassRef value. "
                + "A newer Gradle with XDL support serves it.",
            XdlServerFeatures.unsupported(Feature.CLASS_REF, absent, WRAPPER));
        assertEquals("The XDL language server of the Gradle at /g does not serve class-name completion in a ClassRef "
                + "value. A newer Gradle with XDL support serves it.",
            XdlServerFeatures.unsupported(Feature.CLASS_REF, absent, UNREAD_GRADLE_HOME));
        assertEquals("The XDL language server /opt/xdl/bin/xdl-lsp does not serve class-name completion in a ClassRef "
                + "value. Name a server that serves it under Settings | Advanced Settings | XDL | Language server "
                + "program, or clear the setting to use the server of the project's Gradle.",
            XdlServerFeatures.unsupported(Feature.CLASS_REF, absent, SETTING));
        assertEquals("The XDL language server of Gradle 9.9.0 serves class-name completion in a ClassRef value in "
                + "version " + (CLASS_REF + 1) + ", and this plugin reads version " + CLASS_REF + ". Update the XDL plugin.",
            XdlServerFeatures.unsupported(Feature.CLASS_REF, experimental("{\"classRef\": " + (CLASS_REF + 1) + "}"), WRAPPER));
        assertEquals("The XDL language server of Gradle 9.9.0 serves class-name completion in a ClassRef value in "
                + "version " + (CLASS_REF - 1) + ", and this plugin reads version " + CLASS_REF + ". A newer Gradle with XDL "
                + "support serves it.",
            XdlServerFeatures.unsupported(Feature.CLASS_REF, experimental("{\"classRef\": " + (CLASS_REF - 1) + "}"), WRAPPER));

        assertEquals(Report.NOTICE, XdlServerFeatures.report(Feature.CLASS_REF, BUNDLED_FOR_GRADLE_WITHOUT_TOOLS));
        assertEquals(Report.NOTICE, XdlServerFeatures.report(Feature.CLASS_REF, GRADLE_HOME));
        assertEquals(Report.NOTICE, XdlServerFeatures.report(Feature.CLASS_REF, SETTING));
        assertEquals(Report.LOG, XdlServerFeatures.report(Feature.CLASS_REF, BUNDLED));
    }

    @Test
    public void theLiveRefreshGate() {
        assertNull(XdlServerFeatures.unsupported(Feature.EDITOR_MODEL_CHANGED,
            experimental("{\"editorModelChanged\": " + MODEL_CHANGED + "}"), SETTING));
        assertEquals("The XDL language server of Gradle 9.10.0 does not serve the refresh of the Visual editor after a "
                + "change to another file. A newer Gradle with XDL support serves it.",
            XdlServerFeatures.unsupported(Feature.EDITOR_MODEL_CHANGED, experimental("{\"editPlanner\": 1}"), GRADLE_HOME));
        assertEquals("The XDL language server /opt/xdl/bin/xdl-lsp serves the refresh of the Visual editor after a "
                + "change to another file in version " + (MODEL_CHANGED + 1) + ", and this plugin reads version "
                + MODEL_CHANGED + ". Update the XDL plugin.",
            XdlServerFeatures.unsupported(Feature.EDITOR_MODEL_CHANGED,
                experimental("{\"editorModelChanged\": " + (MODEL_CHANGED + 1) + "}"), SETTING));
        Object absent = experimental("{\"editPlanner\": 1}");
        assertEquals("The XDL language server of Gradle 9.9.0 serves the refresh of the Visual editor after a change to "
                + "another file in version " + (MODEL_CHANGED - 1) + ", and this plugin reads version " + MODEL_CHANGED
                + ". A newer Gradle with XDL support serves it.",
            XdlServerFeatures.unsupported(Feature.EDITOR_MODEL_CHANGED,
                experimental("{\"editorModelChanged\": " + (MODEL_CHANGED - 1) + "}"), WRAPPER));
        assertEquals("The XDL language server of the Gradle at /g does not serve the refresh of the Visual editor after a "
                + "change to another file. A newer Gradle with XDL support serves it.",
            XdlServerFeatures.unsupported(Feature.EDITOR_MODEL_CHANGED, absent, UNREAD_GRADLE_HOME));
        assertEquals("The XDL language server /opt/xdl/bin/xdl-lsp does not serve the refresh of the Visual editor after "
                + "a change to another file. Name a server that serves it under Settings | Advanced Settings | XDL | "
                + "Language server program, or clear the setting to use the server of the project's Gradle.",
            XdlServerFeatures.unsupported(Feature.EDITOR_MODEL_CHANGED, absent, SETTING));
        assertEquals("The XDL language server that the plugin bundles does not serve the refresh of the Visual editor "
                + "after a change to another file. Reinstall the XDL plugin from a complete distribution zip.",
            XdlServerFeatures.unsupported(Feature.EDITOR_MODEL_CHANGED, absent, BUNDLED_FOR_GRADLE_WITHOUT_TOOLS));
        for (Origin origin : new Origin[] {SETTING, GRADLE_HOME, WRAPPER, BUNDLED_FOR_GRADLE_WITHOUT_TOOLS, BUNDLED}) {
            assertEquals(Report.LOG, XdlServerFeatures.report(Feature.EDITOR_MODEL_CHANGED, origin));
            assertEquals(Report.LOG, XdlServerFeatures.report(Feature.EDIT_PLANNER, origin));
        }
    }

    @Test
    public void theGradleVersionIsTheReceiptOfTheBaseServicesJar() throws IOException {
        Path home = temp.newFolder("gradle-home").toPath();
        Path lib = Files.createDirectories(home.resolve("lib"));
        assertNull(XdlServerFeatures.gradleVersion(home));
        // The jar of another module, whose name starts with the name of the base-services jar.
        jar(lib.resolve("gradle-base-services-groovy-9.10.0.jar"), "versionNumber=9.10.0-groovy\n");
        assertNull(XdlServerFeatures.gradleVersion(home));
        // The receipt of a milestone, whose `versionNumber` is not its `baseVersion`.
        jar(lib.resolve("gradle-base-services-9.10.0.jar"), "baseVersion=9.10.0\nversionNumber=9.10.0-milestone-1\n");
        assertEquals("9.10.0-milestone-1", XdlServerFeatures.gradleVersion(home));
        assertNull(XdlServerFeatures.gradleVersion(temp.newFolder("no-lib").toPath()));
        assertNull(XdlServerFeatures.gradleVersion(null));

        Choice wrapper = new Choice(Source.GRADLE_WRAPPER, home.resolve("tools/bin/xdl-lsp"), false, home);
        assertEquals("9.10.0-milestone-1", Origin.of(wrapper).gradleVersion());
    }

    /** Writes the jar {@code jar}, which holds only the build receipt {@code receipt}. */
    private static void jar(Path jar, String receipt) throws IOException {
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("org/gradle/build-receipt.properties"));
            zip.write(receipt.getBytes(StandardCharsets.ISO_8859_1));
            zip.closeEntry();
        }
    }
}
