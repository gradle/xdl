package org.xdl.ide;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import xdl.editor.model.EditorFeatures;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The features of the server that the plugin gates on, the reading of their announcement, and the messages of the
 * gates. The rules are {@code docs/specs/intellij-lsp4ij-plugin.md} §4.13, and the announcement is
 * {@code docs/specs/language-server.md} §7.1. This class holds no state, and {@link XdlServerState} records the start
 * and the announcement of the server that runs.
 *
 * <p>Deliberate: the plugin mirrors the keys of the announcement, and the name and the version of {@code classRef}, as
 * values. A dependency on the modules that declare them would bring the server's LSP4J into the class loader of the
 * plugin ({@code docs/specs/intellij-lsp4ij-plugin.md} §4.2).
 */
public final class XdlServerFeatures {

    /**
     * The key of the announcement in {@code capabilities.experimental}, a mirror of
     * {@code Capabilities.ANNOUNCEMENT_KEY} in {@code :xdl-lsp}, the authority.
     */
    static final String ANNOUNCEMENT_KEY = "xdl";

    /**
     * The key of the features in the announcement, a mirror of {@code Capabilities.FEATURES_KEY} in {@code :xdl-lsp}.
     */
    static final String FEATURES_KEY = "features";

    /**
     * The name of the feature of the class slots, a mirror of {@code GradleServerExtension.FEATURE} in
     * {@code xdl-lsp-extension}, the authority.
     */
    static final String CLASS_REF = "classRef";

    /**
     * The version of {@link #CLASS_REF} that the plugin reads, a mirror of
     * {@code GradleServerExtension.FEATURE_VERSION} in {@code xdl-lsp-extension}.
     */
    static final int CLASS_REF_VERSION = 1;

    private static final Pattern BASE_SERVICES_JAR = Pattern.compile("gradle-base-services-\\d.*\\.jar");

    private static final String BUILD_RECEIPT = "org/gradle/build-receipt.properties";

    private static final String VERSION_NUMBER = "versionNumber";

    private XdlServerFeatures() {}

    /** A feature of the server that the plugin gates on, with its name and the version that the plugin reads. */
    public enum Feature {
        EDIT_PLANNER(EditorFeatures.EDIT_PLANNER, EditorFeatures.EDIT_PLANNER_VERSION, "the Visual editor", true),
        EDITOR_MODEL_CHANGED(EditorFeatures.EDITOR_MODEL_CHANGED, EditorFeatures.EDITOR_MODEL_CHANGED_VERSION,
            "the refresh of the Visual editor after a change to another file", true),
        CLASS_REF(XdlServerFeatures.CLASS_REF, CLASS_REF_VERSION, "class-name completion in a ClassRef value", false);

        final String id;

        final int version;

        /** What the feature serves, in the words of the message of its gate, such as {@code the Visual editor}. */
        final String what;

        /** Whether the server that the plugin bundles serves the feature. */
        final boolean bundled;

        Feature(String id, int version, String what, boolean bundled) {
            this.id = id;
            this.version = version;
            this.what = what;
            this.bundled = bundled;
        }
    }

    /**
     * The status of a feature in an announcement: served at the version of the plugin, absent, announced at an older
     * or a newer version, or announced with a value that is no version ({@link XdlServerFeatures#version(JsonElement)}).
     */
    public enum Status { SERVED, ABSENT, OLDER, NEWER, UNREADABLE }

    /** How a gate that fails reports its message: in a balloon and in {@code idea.log}, or in {@code idea.log} only. */
    enum Report { NOTICE, LOG }

    /**
     * The server that the plugin started, as the discovery chose it, which the message of a gate names.
     * {@code gradleVersion} is the version of the Gradle home of {@code choice}, or null when there is none or the
     * plugin cannot read it ({@link XdlServerFeatures#gradleVersion(Path)}).
     */
    record Origin(@NotNull XdlServerDiscovery.Choice choice, @Nullable String gradleVersion) {

        static @NotNull Origin of(@NotNull XdlServerDiscovery.Choice choice) {
            return new Origin(choice, XdlServerFeatures.gradleVersion(choice.gradleHome()));
        }
    }

    /**
     * The entry of each feature in the announcement in {@code experimental}, the {@code capabilities.experimental} of
     * the server, as the server sent it. It is empty when {@code experimental} holds no announcement.
     */
    static @NotNull Map<String, JsonElement> announced(@Nullable Object experimental) {
        Map<String, JsonElement> entries = new LinkedHashMap<>();
        JsonObject features = object(object(experimental instanceof JsonObject o ? o : null, ANNOUNCEMENT_KEY), FEATURES_KEY);
        if (features == null) {
            return entries;
        }
        for (Map.Entry<String, JsonElement> entry : features.entrySet()) {
            entries.put(entry.getKey(), entry.getValue());
        }
        return entries;
    }

    /**
     * The version that the announced {@code entry} gives, by the rule of {@code docs/specs/language-server.md} §7.4,
     * or null when it gives none: a fraction, a number outside the range of {@code int}, or an entry that is not a
     * number.
     */
    static @Nullable Integer version(@NotNull JsonElement entry) {
        if (!(entry instanceof JsonPrimitive primitive) || !primitive.isNumber()) {
            return null;
        }
        try {
            return primitive.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            return null;
        }
    }

    private static @Nullable JsonObject object(@Nullable JsonObject parent, @NotNull String key) {
        return parent != null && parent.get(key) instanceof JsonObject child ? child : null;
    }

    public static @NotNull Status status(@Nullable Object experimental, @NotNull Feature feature) {
        return statusIn(announced(experimental), feature);
    }

    /**
     * The status of {@code feature} among the entries {@code announced}, by the rule of
     * {@code docs/specs/language-server.md} §7.4.
     */
    static @NotNull Status statusIn(@NotNull Map<String, JsonElement> announced, @NotNull Feature feature) {
        JsonElement entry = announced.get(feature.id);
        if (entry == null) {
            return Status.ABSENT;
        }
        Integer version = version(entry);
        if (version == null) {
            return Status.UNREADABLE;
        }
        if (version == feature.version) {
            return Status.SERVED;
        }
        return version < feature.version ? Status.OLDER : Status.NEWER;
    }

    static @Nullable String unsupported(@NotNull Feature feature, @Nullable Object experimental, @Nullable Origin origin) {
        return unsupportedIn(feature, announced(experimental), origin);
    }

    /**
     * The message of the gate of {@code feature} when the entries {@code announced} do not serve it, or null when they
     * do. The message names the server of {@code origin}, and its sentences are those of
     * {@code docs/specs/intellij-lsp4ij-plugin.md} §4.13. With no {@code origin}, it names no server, and gives the
     * advice for the server of a Gradle.
     */
    static @Nullable String unsupportedIn(@NotNull Feature feature, @NotNull Map<String, JsonElement> announced,
                                          @Nullable Origin origin) {
        Status status = statusIn(announced, feature);
        if (status == Status.SERVED) {
            return null;
        }
        JsonElement served = announced.get(feature.id);
        XdlServerDiscovery.Choice choice = origin == null ? null : origin.choice();
        if (choice != null && choice.source() == XdlServerDiscovery.Source.BUNDLED && choice.gradleWithoutTools()
            && !feature.bundled && status == Status.ABSENT) {
            return "The Gradle of this project has no XDL tools, so the plugin runs the language server that it "
                + "bundles. " + statusSentence("That server", feature, status, served) + " " + advice(feature, status, origin);
        }
        return statusSentence(serverName(origin), feature, status, served) + " " + advice(feature, status, origin);
    }

    /** The sentence on {@code server} and {@code feature}, whose entry in the announcement is {@code served}. */
    private static @NotNull String statusSentence(@NotNull String server, @NotNull Feature feature, @NotNull Status status,
                                                  @Nullable JsonElement served) {
        return switch (status) {
            case ABSENT, SERVED -> server + " does not serve " + feature.what + ".";
            case UNREADABLE -> server + " announces " + feature.what + " with the version " + served
                + ", which is not a version that this plugin reads.";
            case OLDER, NEWER -> server + " serves " + feature.what + " in version " + version(served)
                + ", and this plugin reads version " + feature.version + ".";
        };
    }

    private static @NotNull String serverName(@Nullable Origin origin) {
        if (origin == null) {
            return "The XDL language server";
        }
        XdlServerDiscovery.Choice choice = origin.choice();
        return switch (choice.source()) {
            case SETTING -> "The XDL language server " + choice.program();
            case GRADLE_HOME, GRADLE_WRAPPER -> origin.gradleVersion() != null
                ? "The XDL language server of Gradle " + origin.gradleVersion()
                : "The XDL language server of the Gradle at " + choice.gradleHome();
            case BUNDLED -> "The XDL language server that the plugin bundles";
        };
    }

    private static @NotNull String advice(@NotNull Feature feature, @NotNull Status status, @Nullable Origin origin) {
        if (status == Status.NEWER) {
            return "Update the XDL plugin.";
        }
        String gradle = status == Status.UNREADABLE
            ? "Use a Gradle with XDL support that serves version " + feature.version + " of it."
            : "A newer Gradle with XDL support serves it.";
        if (origin == null) {
            return gradle;
        }
        return switch (origin.choice().source()) {
            case GRADLE_HOME, GRADLE_WRAPPER -> gradle;
            case SETTING -> "Name a server that serves it under Settings | Advanced Settings | XDL | Language server "
                + "program, or clear the setting to use the server of the project's Gradle.";
            case BUNDLED -> feature.bundled
                ? "Reinstall the XDL plugin from a complete distribution zip."
                : "The server of a Gradle distribution with XDL support serves it.";
        };
    }

    /**
     * How the gate of {@code feature} reports its message when it fails for the server of {@code origin}
     * ({@code docs/specs/intellij-lsp4ij-plugin.md} §4.13).
     */
    static @NotNull Report report(@NotNull Feature feature, @Nullable Origin origin) {
        if (feature != Feature.CLASS_REF || origin == null) {
            return Report.LOG;
        }
        XdlServerDiscovery.Choice choice = origin.choice();
        return choice.source() == XdlServerDiscovery.Source.BUNDLED && !choice.gradleWithoutTools() ? Report.LOG : Report.NOTICE;
    }

    /**
     * The version of the Gradle at {@code gradleHome}, the {@code versionNumber} of
     * {@code org/gradle/build-receipt.properties} in its {@code lib/gradle-base-services-<version>.jar}. It is null
     * when {@code gradleHome} is null or the plugin cannot read the receipt.
     *
     * <p>Deliberate: the receipt, and not the name of the home or the {@code distributionUrl} of a build; see
     * {@code docs/specs/intellij-lsp4ij-plugin.md} §4.13.
     */
    static @Nullable String gradleVersion(@Nullable Path gradleHome) {
        if (gradleHome == null) {
            return null;
        }
        try (Stream<Path> jars = Files.list(gradleHome.resolve("lib"))) {
            Optional<Path> baseServices = jars
                .filter(jar -> BASE_SERVICES_JAR.matcher(jar.getFileName().toString()).matches())
                .findFirst();
            if (baseServices.isEmpty()) {
                return null;
            }
            try (ZipFile zip = new ZipFile(baseServices.get().toFile())) {
                ZipEntry receipt = zip.getEntry(BUILD_RECEIPT);
                if (receipt == null) {
                    return null;
                }
                Properties properties = new Properties();
                try (InputStream in = zip.getInputStream(receipt)) {
                    properties.load(in);
                }
                String version = properties.getProperty(VERSION_NUMBER);
                return version == null || version.isBlank() ? null : version.strip();
            }
        } catch (IOException e) {
            return null;
        }
    }
}
