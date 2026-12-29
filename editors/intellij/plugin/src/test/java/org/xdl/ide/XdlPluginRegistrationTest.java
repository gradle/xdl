package org.xdl.ide;

import com.google.gson.JsonParser;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.openapi.util.Disposer;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import org.eclipse.lsp4j.jsonrpc.services.ServiceEndpoints;

/**
 * The registration of the plugin in a headless IDE with LSP4IJ, the jars that it bundles under {@code lib/server},
 * and the announcement of the bundled server. One test starts that server for its answer to {@code initialize}. No
 * test serves a project with it, which requires a project with real files. A maintainer runs the server by hand in
 * {@code runIde}.
 */
public class XdlPluginRegistrationTest extends BasePlatformTestCase {

    /** The id of the plugin, which {@code editors/intellij/plugin/build.gradle.kts} sets. */
    private static final String PLUGIN_ID = "org.xdl.ide";

    /** The service file by which the server finds a server extension on its classpath. */
    private static final String SERVER_EXTENSION_SERVICE = "META-INF/services/xdl.lsp.extension.ServerExtension";

    /** The editor type id of the composite editor of a configuration file. */
    private static final String VISUAL_EDITOR_TYPE_ID = "xdl-visual-editor";

    public void testServerIsRegistered() {
        LanguageServerDefinition definition = LanguageServersRegistry.getInstance()
            .getServerDefinition(XdlLanguageServerFactory.SERVER_ID);
        assertNotNull("LSP4IJ knows no server 'xdl' — is plugin.xml's <server> intact?", definition);
        assertEquals("XDL Language Server", definition.getDisplayName());
    }

    public void testTheBundledServerCarriesExactlyTheEditorAndPlannerExtensions() throws java.io.IOException {
        // See `docs/specs/intellij-lsp4ij-plugin.md` §4.2.
        java.nio.file.Path serverLib = serverLib();
        java.util.Set<String> jars = fileNames(serverLib);
        versionedJar(jars, "xdl-lsp");
        java.util.List<String> extensions = new java.util.ArrayList<>();
        for (String jar : jars) {
            extensions.addAll(serverExtensionsOf(serverLib.resolve(jar)));
        }
        java.util.Collections.sort(extensions);
        assertEquals(
            java.util.List.of("xdl.lsp.editor.EditorServerExtension", "xdl.lsp.planner.PlannerServerExtension"),
            extensions);
    }

    public void testTheBundledServerAnnouncesTheFeaturesOfTheVisualEditorAndNoClassNames() throws Exception {
        java.nio.file.Path serverLib = serverLib();
        String classpath;
        try (java.util.stream.Stream<java.nio.file.Path> jars = java.nio.file.Files.list(serverLib)) {
            classpath = jars.map(java.nio.file.Path::toString).filter(name -> name.endsWith(".jar")).sorted()
                .collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator));
        }
        String javaExecutable = java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process server = new ProcessBuilder(javaExecutable, "-cp", classpath, "xdl.lsp.MainKt")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
        try {
            byte[] body = "{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"initialize\", \"params\": {\"processId\": null, \"capabilities\": {}}}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            java.io.OutputStream out = server.getOutputStream();
            out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
            com.google.gson.JsonObject result = response(new java.io.DataInputStream(server.getInputStream()), 1);
            Object experimental = result.getAsJsonObject("capabilities").get("experimental");
            assertEquals(XdlServerFeatures.Status.SERVED, XdlServerFeatures.status(experimental, XdlServerFeatures.Feature.EDIT_PLANNER));
            assertEquals(XdlServerFeatures.Status.SERVED, XdlServerFeatures.status(experimental, XdlServerFeatures.Feature.EDITOR_MODEL_CHANGED));
            assertEquals(XdlServerFeatures.Status.ABSENT, XdlServerFeatures.status(experimental, XdlServerFeatures.Feature.CLASS_REF));
        } finally {
            server.destroyForcibly();
            server.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    public void testTheClientHandlesTheServersEditorModelNotification() {
        LanguageServerDefinition definition = LanguageServersRegistry.getInstance()
            .getServerDefinition(XdlLanguageServerFactory.SERVER_ID);
        LanguageClientImpl client = definition.createLanguageClient(getProject());
        try {
            assertTrue(client instanceof XdlLanguageClient);
            // The methods to which LSP4J dispatches a notification; see `XdlLanguageClient`.
            assertTrue(ServiceEndpoints.getSupportedMethods(client.getClass()).containsKey(XdlLanguageClient.EDITOR_MODEL_CHANGED));
        } finally {
            Disposer.dispose(client);
        }
    }

    public void testTheBundledServerCarriesTheEditorExtension() throws java.io.IOException {
        // `:xdl-lsp-editor`, the server extension of the notification of the visual editor, and the modules of the
        // visual editor on the classpath of the server.
        java.nio.file.Path serverLib = serverLib();
        java.util.Set<String> jars = fileNames(serverLib);
        versionedJar(jars, "xdl-lsp");
        String editorExtension = versionedJar(jars, "xdl-lsp-editor");
        versionedJar(jars, "xdl-editor-core-jvm");
        versionedJar(jars, "xdl-editor-model-jvm");
        assertHasServerExtensionService(serverLib.resolve(editorExtension));
    }

    public void testTheLinkedGradleBuildsComeFromTheGradlePlugin() {
        assertTrue(LinkedGradleBuilds.EP.getExtensionList().stream()
            .anyMatch(lookup -> lookup instanceof org.xdl.ide.gradle.IdeLinkedGradleBuilds));
        // The project of the light fixture links no Gradle build.
        assertEquals(java.util.List.of(), LinkedGradleBuilds.all(getProject()));
    }

    public void testTheServerPathSettingIsRegisteredAndEmpty() {
        assertEquals("", com.intellij.openapi.options.advanced.AdvancedSettings.getString(
            XdlServerConnectionProvider.SERVER_PATH_SETTING));
    }

    public void testSchemaAndConfigFilesRouteToTheServer() {
        assertSupported("schema.xdls", true);
        assertSupported("build.gradle.xdl", true);
        assertSupported("notes.txt", false);
    }

    public void testInitializationOptionsAreSeededWithThePluginDefaults() {
        LanguageServersRegistry.getInstance(); // seeds `GlobalLanguageServerSettings` from the contributor
        LanguageServerSettings.LanguageServerDefinitionSettings settings =
            GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(XdlLanguageServerFactory.SERVER_ID);
        assertNotNull(settings);
        assertEquals(
            JsonParser.parseString(XdlSettingsContributor.DEFAULT_INITIALIZATION_OPTIONS),
            JsonParser.parseString(settings.getInitializationOptionsContent()));
    }

    public void testAutomaticSyncIsOffByDefaultAndFollowsTheSetting() {
        assertFalse(XdlAutoSync.enabled());
        XdlSettings.get().setSyncAutomatically(true);
        try {
            assertTrue(XdlAutoSync.enabled());
        } finally {
            XdlSettings.get().setSyncAutomatically(false);
        }
    }

    public void testTheLinkedBuildsAreWorkspaceFolders() {
        assertTrue(new XdlLanguageServerFactory().createClientFeatures().getWorkspaceFolderFeature().getStrategy()
            instanceof XdlWorkspaceFolderStrategy);
    }

    public void testTheSettingsPageIsRegistered() {
        assertTrue(com.intellij.openapi.options.Configurable.APPLICATION_CONFIGURABLE.getExtensionList().stream()
            .anyMatch(page -> "org.xdl.ide.settings".equals(page.id)));
    }

    public void testActionsAreRegistered() {
        ActionManager actions = ActionManager.getInstance();
        assertNotNull(actions.getAction("org.xdl.ide.ShowEffectiveDefinition"));
        assertNotNull(actions.getAction("org.xdl.ide.ExplainValue"));
        assertNotNull(actions.getAction("org.xdl.ide.OpenVisualEditor"));
        assertNotNull(actions.getAction("org.xdl.ide.SyncSchemas"));
        // The group of the corner button of a plain text editor of an `.xdl` file.
        assertNotNull(actions.getAction("org.xdl.ide.VisualEditorFloatingToolbar"));
    }

    public void testVisualEditorOpensForConfigFilesOnly() {
        assertVisualEditor("app/build.gradle.xdl", true);
        assertVisualEditor("settings.gradle.xdl", true);
        assertVisualEditor("schema.xdls", false);
        assertVisualEditor(".gradle/xdl/lsp/effective/build.effective.xdl", false);
        assertVisualEditor("notes.txt", false);
    }

    public void testConfigFilesOpenOnlyInTheComposite() {
        com.intellij.openapi.vfs.VirtualFile file = myFixture.addFileToProject("app/build.gradle.xdl", "").getVirtualFile();
        java.util.List<String> ids = com.intellij.openapi.fileEditor.ex.FileEditorProviderManager.getInstance()
            .getProviderList(getProject(), file).stream().map(com.intellij.openapi.fileEditor.FileEditorProvider::getEditorTypeId).toList();
        assertEquals(java.util.List.of(VISUAL_EDITOR_TYPE_ID), ids);
    }

    public void testTheProviderBuildsTheSplitEditor() {
        // The provider builds the composite and its component, and not only accepts the file. The test calls the
        // provider directly, because the editor manager of the light fixture opens a plain text editor whatever the
        // providers are.
        com.intellij.openapi.vfs.VirtualFile file = myFixture.addFileToProject("app/build.gradle.xdl", "").getVirtualFile();
        com.intellij.openapi.fileEditor.FileEditor editor = new org.xdl.ide.visual.XdlVisualEditorProvider().createEditor(getProject(), file);
        try {
            assertTrue(editor.getClass().getName(), editor instanceof com.intellij.openapi.fileEditor.TextEditorWithPreview);
            assertNotNull(editor.getComponent());
        } finally {
            com.intellij.openapi.util.Disposer.dispose(editor);
        }
    }

    /**
     * The directory {@code lib/server} of the plugin, from which the plugin starts its bundled server.
     *
     * <p>Deliberate: this method finds the plugin by its id, and not by a class as
     * {@code XdlServerConnectionProvider} does. In the test IDE, the classes of the plugin are on the test classpath,
     * and {@code getPluginByClass} finds no plugin for them. The IDE registers the descriptor that it loads from the
     * test sandbox, with its {@code lib/server}, under the id.
     */
    private static java.nio.file.Path serverLib() {
        com.intellij.openapi.extensions.PluginDescriptor descriptor =
            com.intellij.ide.plugins.PluginManagerCore.getPlugin(com.intellij.openapi.extensions.PluginId.getId(PLUGIN_ID));
        assertNotNull("the plugin " + PLUGIN_ID + " is not loaded", descriptor);
        return descriptor.getPluginPath().resolve("lib").resolve("server");
    }

    /**
     * The {@code result} of the response with {@code id} that the server writes on {@code in}, read past the
     * notifications, the requests and the other responses before it. It fails the test on a message with no
     * {@code Content-Length} and on an error response.
     */
    private static com.google.gson.JsonObject response(java.io.DataInputStream in, int id) throws java.io.IOException {
        while (true) {
            int length = -1;
            for (String header = headerLine(in); !header.isEmpty(); header = headerLine(in)) {
                if (header.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                    length = Integer.parseInt(header.substring("content-length:".length()).strip());
                }
            }
            assertTrue("a message of the server has no Content-Length", length >= 0);
            byte[] body = new byte[length];
            in.readFully(body);
            com.google.gson.JsonObject message =
                JsonParser.parseString(new String(body, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            if (!message.has("method") && message.has("id") && message.get("id").getAsInt() == id) {
                assertFalse("the server failed the request: " + message, message.has("error"));
                return message.getAsJsonObject("result");
            }
        }
    }

    /** The next header line on {@code in}, without its line break. It fails the test at the end of the stream. */
    private static String headerLine(java.io.DataInputStream in) throws java.io.IOException {
        StringBuilder line = new StringBuilder();
        for (int c = in.read(); c != '\n'; c = in.read()) {
            assertTrue("the server closed its standard output", c != -1);
            if (c != '\r') {
                line.append((char) c);
            }
        }
        return line.toString();
    }

    private static java.util.Set<String> fileNames(java.nio.file.Path dir) throws java.io.IOException {
        try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(dir)) {
            return files.map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.toSet());
        }
    }

    /**
     * The name of the only jar of {@code jars} that is {@code artifactName} with a version, such as
     * {@code xdl-lsp-0.1.0.jar}.
     *
     * <p>Deliberate: a pattern for the version, and not the version of the root build. The build of this plugin
     * reads no Gradle property of the root build. The tests assert which jars the plugin bundles, and not their
     * version.
     */
    private static String versionedJar(java.util.Set<String> jars, String artifactName) {
        java.util.regex.Pattern pattern =
            java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(artifactName) + "-\\d+\\.\\d+\\.\\d+\\.jar");
        java.util.List<String> matches = jars.stream().filter(name -> pattern.matcher(name).matches()).toList();
        assertEquals(jars.toString(), 1, matches.size());
        return matches.get(0);
    }

    private static java.util.List<String> serverExtensionsOf(java.nio.file.Path jarPath) throws java.io.IOException {
        if (!jarPath.getFileName().toString().endsWith(".jar")) {
            return java.util.List.of();
        }
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarPath.toFile())) {
            java.util.jar.JarEntry service = jar.getJarEntry(SERVER_EXTENSION_SERVICE);
            if (service == null) {
                return java.util.List.of();
            }
            try (java.io.InputStream in = jar.getInputStream(service)) {
                return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines()
                    .map(line -> line.replaceFirst("#.*", "").strip())
                    .filter(line -> !line.isEmpty())
                    .toList();
            }
        }
    }

    private static void assertHasServerExtensionService(java.nio.file.Path jarPath) throws java.io.IOException {
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarPath.toFile())) {
            assertNotNull(jar.getEntry(SERVER_EXTENSION_SERVICE));
        }
    }

    private void assertVisualEditor(String path, boolean expected) {
        com.intellij.openapi.vfs.VirtualFile file = myFixture.addFileToProject(path, "").getVirtualFile();
        boolean accepted = com.intellij.openapi.fileEditor.ex.FileEditorProviderManager.getInstance()
            .getProviderList(getProject(), file).stream()
            .anyMatch(provider -> VISUAL_EDITOR_TYPE_ID.equals(provider.getEditorTypeId()));
        assertEquals(path, expected, accepted);
    }

    private void assertSupported(String fileName, boolean expected) {
        PsiFile file = myFixture.addFileToProject(fileName, "");
        assertEquals(fileName, expected, LanguageServersRegistry.getInstance().isFileSupported(file));
    }
}
