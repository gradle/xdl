package org.xdl.ide;

import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The order in which the plugin looks for the server of a project, and the Gradle home of the server that it chooses.
 * The tests run against fake wrapper scripts in a temporary directory, with no IDE and no network. The order is
 * {@link XdlServerDiscovery}'s, and the reading of a wrapper and the cache of its answers are
 * {@link GradleToolsQuery}'s.
 */
public class XdlServerDiscoveryTest {

    // TODO: Test the Windows paths, `gradlew.bat` through `cmd.exe` and the program `bin/xdl-lsp.bat`. Today every fake
    // wrapper is a POSIX shell script.

    private static final String JAVA_HOME = "/the ide/jbr";

    private static final String DISTRIBUTION_URL = "https\\://services.gradle.org/distributions/gradle-9.10.0-bin.zip";

    private static final String NO_TOOLS =
        "Cannot print the tools path: the Gradle installation in '/opt/gradle 9' has no 'tools' directory.";

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private Path dir;

    private Path runs;

    @Before
    public void setUp() throws IOException {
        dir = Files.createDirectories(temporary.getRoot().toPath().resolve("a space"));
        runs = dir.resolve("wrapper runs");
    }

    @Test
    public void theSettingWinsOverTheProjectsGradle() throws Exception {
        Path setting = executable(dir.resolve("xdl head/bin/xdl-lsp"), "#!/bin/sh\n");
        Path project = wrapper(dir.resolve("project"), printing(tools(dir.resolve("printed home"))));
        XdlServerDiscovery.Choice choice = discovery().choose(new XdlServerDiscovery.Inputs(
            setting.toString(), List.of(new LinkedGradleBuilds.Build(project, gradleHomeWithTools())), project, true));
        assertEquals(XdlServerDiscovery.Source.SETTING, choice.source());
        assertEquals(setting, choice.program());
        assertEquals(0, wrapperRuns());
    }

    @Test
    public void aSettingThatNamesNoFileFailsTheStartWithTheFix() {
        String missing = dir.resolve("no such/xdl-lsp").toString();
        try {
            discovery().choose(new XdlServerDiscovery.Inputs(missing, List.of(), dir, true));
            fail("a missing program started");
        } catch (CannotStartProcessException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(missing));
            assertTrue(e.getMessage(), e.getMessage().contains("Settings | Advanced Settings | XDL"));
        }
    }

    @Test
    public void aLinkedGradleHomeWithToolsGivesItsServer() throws Exception {
        Path home = gradleHomeWithTools();
        Path project = wrapper(dir.resolve("project"), printing(tools(dir.resolve("printed home"))));
        XdlServerDiscovery.Choice choice = discovery().choose(new XdlServerDiscovery.Inputs(
            null, List.of(new LinkedGradleBuilds.Build(project, home)), project, true));
        assertEquals(XdlServerDiscovery.Source.GRADLE_HOME, choice.source());
        assertEquals(home.resolve("tools/bin/xdl-lsp"), choice.program());
        assertEquals(0, wrapperRuns());
    }

    @Test
    public void aLinkedGradleHomeWithoutToolsFallsBackAndSaysSo() throws Exception {
        Path home = dir.resolve("gradle home");
        Files.createDirectories(home.resolve("lib"));
        Path project = wrapper(dir.resolve("project"), printing(tools(dir.resolve("printed home"))));
        XdlServerDiscovery.Choice choice = discovery().choose(new XdlServerDiscovery.Inputs(
            "  ", List.of(new LinkedGradleBuilds.Build(project, home)), project, true));
        assertBundled(choice, true);
        assertEquals(0, wrapperRuns());
    }

    @Test
    public void aLinkedGradleHomeWhoseServerIsNotExecutableAsksTheWrapperWhichSetsThePermission() throws Exception {
        Path home = dir.resolve("wrapper dists/gradle-9.10.0");
        Path script = Files.createDirectories(home.resolve("tools/bin")).resolve("xdl-lsp");
        Files.writeString(script, "#!/bin/sh\n");
        Files.setPosixFilePermissions(script, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        Path project = wrapper(dir.resolve("project"), "chmod u+x '" + script + "'\n" + printing(home.resolve("tools")));
        XdlServerDiscovery.Choice choice = discovery().choose(new XdlServerDiscovery.Inputs(
            null, List.of(new LinkedGradleBuilds.Build(project, home)), project, true));
        assertEquals(XdlServerDiscovery.Source.GRADLE_WRAPPER, choice.source());
        assertEquals(script, choice.program());
        assertEquals(home, choice.gradleHome());
        assertEquals(1, wrapperRuns());
    }

    @Test
    public void aServerThatStaysNotExecutableFallsBackAndSaysSo() throws Exception {
        Path home = dir.resolve("wrapper dists/gradle-9.10.0");
        Path script = Files.createDirectories(home.resolve("tools/bin")).resolve("xdl-lsp");
        Files.writeString(script, "#!/bin/sh\n");
        Files.setPosixFilePermissions(script, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        Path project = wrapper(dir.resolve("project"), printing(home.resolve("tools")));
        assertBundled(discovery().choose(new XdlServerDiscovery.Inputs(
            null, List.of(new LinkedGradleBuilds.Build(project, home)), project, true)), true);
    }

    @Test
    public void aWrapperOfAnotherGradleDoesNotStandInForAServerThatIsNotExecutable() throws Exception {
        Path home = dir.resolve("local/gradle-9.10.0");
        Path script = Files.createDirectories(home.resolve("tools/bin")).resolve("xdl-lsp");
        Files.writeString(script, "#!/bin/sh\n");
        Files.setPosixFilePermissions(script, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        Path project = wrapper(dir.resolve("project"), printing(tools(dir.resolve("wrapper dists/gradle-9.9.0"))));
        assertBundled(discovery().choose(new XdlServerDiscovery.Inputs(
            null, List.of(new LinkedGradleBuilds.Build(project, home)), project, true)), true);
    }

    @Test
    public void withoutALinkedBuildTheProjectsWrapperPrintsTheToolsDirectory() throws Exception {
        Path tools = tools(dir.resolve("wrapper dists/gradle-9.10.0"));
        Path project = wrapper(dir.resolve("project"), printing(tools));
        XdlServerDiscovery.Choice choice = discovery().choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true));
        assertEquals(XdlServerDiscovery.Source.GRADLE_WRAPPER, choice.source());
        assertEquals(tools.resolve("bin/xdl-lsp"), choice.program());
        assertEquals(List.of(JAVA_HOME), Files.readAllLines(runs));
    }

    @Test
    public void aLinkedBuildWithoutAHomeAsksItsOwnWrapper() throws Exception {
        Path tools = tools(dir.resolve("wrapper dists/gradle-9.10.0"));
        Path project = Files.createDirectories(dir.resolve("project"));
        Path build = wrapper(project.resolve("the build"), printing(tools));
        XdlServerDiscovery.Choice choice = discovery().choose(new XdlServerDiscovery.Inputs(
            null, List.of(new LinkedGradleBuilds.Build(build, null)), project, true));
        assertEquals(XdlServerDiscovery.Source.GRADLE_WRAPPER, choice.source());
        assertEquals(tools.resolve("bin/xdl-lsp"), choice.program());
    }

    @Test
    public void aGradleWithoutToolsFallsBackAndSaysSo() throws Exception {
        Path project = wrapper(dir.resolve("project"), failing(NO_TOOLS));
        assertBundled(discovery().choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true)), true);
    }

    @Test
    public void aWrapperThatFailsOtherwiseIsAskedAgainAtTheNextStart() throws Exception {
        XdlServerDiscovery discovery = discovery();
        Path project = wrapper(dir.resolve("project"), "echo 'Could not resolve the distribution' >&2\nexit 2\n");
        assertBundled(discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true)), false);
        assertBundled(discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true)), false);
        assertEquals(2, wrapperRuns());
    }

    @Test
    public void theWrapperIsTheNearestAtOrAboveTheRoot() throws Exception {
        Path tools = tools(dir.resolve("wrapper dists/gradle-9.10.0"));
        Path build = wrapper(dir.resolve("build"), printing(tools));
        Path project = Files.createDirectories(build.resolve("sub project/src"));
        XdlServerDiscovery.Choice choice = discovery().choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true));
        assertEquals(tools.resolve("bin/xdl-lsp"), choice.program());
    }

    @Test
    public void aRelativePrintedPathFallsBackAndSaysSo() throws Exception {
        // The printed path names a directory with a server, relative to the wrapper's directory.
        tools(dir.resolve("project/tools"));
        Path project = wrapper(dir.resolve("project"), "echo tools\n");
        assertBundled(discovery().choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true)), true);
    }

    @Test
    public void anOlderGradleFallsBackAndSaysSo() throws Exception {
        Path project = wrapper(dir.resolve("project"), failing("Unknown command-line option '--print-tools-path'."));
        assertBundled(discovery().choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true)), true);
    }

    @Test
    public void aPrintedDirectoryWithoutTheServerFallsBackAndSaysSo() throws Exception {
        Path printed = Files.createDirectories(dir.resolve("gradle home/tools"));
        Path project = wrapper(dir.resolve("project"), printing(printed));
        assertBundled(discovery().choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true)), true);
    }

    @Test
    public void anUntrustedProjectRunsNoProgramOfItsBuild() throws Exception {
        Path project = wrapper(dir.resolve("project"), printing(tools(dir.resolve("printed home"))));
        XdlServerDiscovery.Choice choice = discovery().choose(new XdlServerDiscovery.Inputs(
            null, List.of(new LinkedGradleBuilds.Build(project, gradleHomeWithTools())), project, false));
        assertBundled(choice, false);
        assertEquals(0, wrapperRuns());
    }

    @Test
    public void aProjectWithoutGradleTakesTheBundledServerSilently() throws Exception {
        Path project = Files.createDirectories(dir.resolve("project"));
        assertBundled(discovery().choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true)), false);
    }

    @Test
    public void theAnswerOfAWrapperIsKeptForItsDistributionUrl() throws Exception {
        XdlServerDiscovery discovery = discovery();
        Path tools = tools(dir.resolve("wrapper dists/gradle-9.10.0"));
        Path first = wrapper(dir.resolve("first"), printing(tools));
        Path second = wrapper(dir.resolve("second"), printing(tools));
        Path other = wrapper(dir.resolve("other"), failing(NO_TOOLS),
            "https\\://services.gradle.org/distributions/gradle-9.9.0-bin.zip");
        assertEquals(tools.resolve("bin/xdl-lsp"), discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), first, true)).program());
        assertEquals(tools.resolve("bin/xdl-lsp"), discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), second, true)).program());
        assertEquals(1, wrapperRuns());
        assertBundled(discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), other, true)), true);
        assertBundled(discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), other, true)), true);
        assertEquals(2, wrapperRuns());
    }

    @Test
    public void aBuildWithoutPropertiesOrWithARelativeUrlIsKeptForItsWrapper() throws Exception {
        XdlServerDiscovery discovery = discovery();
        Path tools = tools(dir.resolve("wrapper dists/gradle-9.10.0"));
        Path first = wrapper(dir.resolve("first"), printing(tools), "../dists/gradle-9.10.0-bin.zip");
        Path second = wrapper(dir.resolve("second"), printing(tools), "../dists/gradle-9.10.0-bin.zip");
        Path bare = wrapper(dir.resolve("bare"), printing(tools), null);
        for (Path root : List.of(first, second, bare, first, second, bare)) {
            assertEquals(tools.resolve("bin/xdl-lsp"), discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), root, true)).program());
        }
        assertEquals(3, wrapperRuns());
    }

    @Test
    public void aKeptProgramThatVanishedRunsTheWrapperAgain() throws Exception {
        XdlServerDiscovery discovery = discovery();
        Path tools = tools(dir.resolve("wrapper dists/gradle-9.10.0"));
        Path project = wrapper(dir.resolve("project"), printing(tools));
        assertEquals(tools.resolve("bin/xdl-lsp"), discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true)).program());
        Files.delete(tools.resolve("bin/xdl-lsp"));
        assertBundled(discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true)), true);
        assertEquals(2, wrapperRuns());
    }

    @Test
    public void twoStartsAtOnceShareOneRunOfTheWrapper() throws Exception {
        XdlServerDiscovery discovery = discovery();
        Path tools = tools(dir.resolve("wrapper dists/gradle-9.10.0"));
        // The sleep keeps the first run going while the other start asks.
        Path first = wrapper(dir.resolve("first"), "sleep 1\n" + printing(tools));
        Path second = wrapper(dir.resolve("second"), "sleep 1\n" + printing(tools));
        java.util.concurrent.CompletableFuture<XdlServerDiscovery.Choice> other = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), second, true));
            } catch (CannotStartProcessException e) {
                throw new IllegalStateException(e);
            }
        });
        assertEquals(tools.resolve("bin/xdl-lsp"), discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), first, true)).program());
        assertEquals(tools.resolve("bin/xdl-lsp"), other.get().program());
        assertEquals(1, wrapperRuns());
    }

    @Test
    public void aWrapperThatDoesNotAnswerInTimeIsAskedAgainAtTheNextStart() throws Exception {
        XdlServerDiscovery discovery = new XdlServerDiscovery(
            new GradleToolsQuery(() -> Map.of("JAVA_HOME", JAVA_HOME), Duration.ofMillis(300), false), false);
        Path project = wrapper(dir.resolve("project"), "sleep 30\n");
        assertBundled(discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true)), false);
        assertBundled(discovery.choose(new XdlServerDiscovery.Inputs(null, List.of(), project, true)), false);
        assertEquals(2, wrapperRuns());
    }

    @Test
    public void theServerOfAGradleNamesItsGradleHomeAndNoOtherServerDoes() throws Exception {
        Path home = gradleHomeWithTools();
        Path project = Files.createDirectories(dir.resolve("project"));
        assertEquals(home, discovery().choose(new XdlServerDiscovery.Inputs(
            null, List.of(new LinkedGradleBuilds.Build(project, home)), project, true)).gradleHome());

        Path printedHome = dir.resolve("wrapper dists/gradle-9.10.0");
        Path wrapped = wrapper(dir.resolve("wrapped"), printing(tools(printedHome.resolve(XdlServerDiscovery.TOOLS_DIR))));
        assertEquals(printedHome, discovery().choose(new XdlServerDiscovery.Inputs(null, List.of(), wrapped, true)).gradleHome());

        Path setting = executable(dir.resolve("xdl head/bin/xdl-lsp"), "#!/bin/sh\n");
        assertNull(discovery().choose(new XdlServerDiscovery.Inputs(setting.toString(), List.of(), project, true)).gradleHome());
        // The bundled server, in an untrusted project.
        assertNull(discovery().choose(new XdlServerDiscovery.Inputs(null, List.of(), project, false)).gradleHome());
    }

    @Test
    public void aScriptServerRunsOnTheGivenJavaWithItsJvmOptionAsOneArgument() {
        assertEquals(Map.of("JAVA_HOME", JAVA_HOME), XdlServerDiscovery.scriptEnvironment(JAVA_HOME, null));
        assertEquals(
            Map.of("JAVA_HOME", JAVA_HOME, "XDL_LSP_OPTS", "\"-Dxdl.timing.file=/the logs/xdl-timing.log\""),
            XdlServerDiscovery.scriptEnvironment(JAVA_HOME, "-Dxdl.timing.file=/the logs/xdl-timing.log"));
    }

    private XdlServerDiscovery discovery() {
        return new XdlServerDiscovery(
            new GradleToolsQuery(() -> Map.of("JAVA_HOME", JAVA_HOME), Duration.ofSeconds(30), false), false);
    }

    private static void assertBundled(XdlServerDiscovery.Choice choice, boolean gradleWithoutTools) {
        assertEquals(XdlServerDiscovery.Source.BUNDLED, choice.source());
        assertNull(choice.program());
        assertEquals(gradleWithoutTools, choice.gradleWithoutTools());
    }

    private Path gradleHomeWithTools() throws IOException {
        Path home = dir.resolve("gradle home with tools");
        tools(home.resolve(XdlServerDiscovery.TOOLS_DIR));
        return home;
    }

    private static Path tools(Path dir) throws IOException {
        executable(dir.resolve("bin/xdl-lsp"), "#!/bin/sh\n");
        return dir;
    }

    private static String printing(Path tools) {
        return "echo '" + tools + "'\n";
    }

    private static String failing(String message) {
        return "echo \"" + message + "\" >&2\nexit 1\n";
    }

    private Path wrapper(Path root, String answer) throws IOException {
        return wrapper(root, answer, DISTRIBUTION_URL);
    }

    private Path wrapper(Path root, String answer, String distributionUrl) throws IOException {
        Files.createDirectories(root.resolve("gradle/wrapper"));
        if (distributionUrl != null) {
            Files.writeString(root.resolve(GradleToolsQuery.WRAPPER_PROPERTIES), "distributionUrl=" + distributionUrl + "\n");
        }
        executable(root.resolve("gradlew"), "#!/bin/sh\n"
            + "echo \"$JAVA_HOME\" >> '" + runs + "'\n"
            + "if [ \"$1\" != --quiet ] || [ \"$2\" != --print-tools-path ]; then echo \"unexpected: $*\" >&2; exit 3; fi\n"
            + answer);
        return root;
    }

    private int wrapperRuns() throws IOException {
        return Files.exists(runs) ? Files.readAllLines(runs).size() : 0;
    }

    private static Path executable(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        Files.setPosixFilePermissions(file, Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
        return file;
    }
}
