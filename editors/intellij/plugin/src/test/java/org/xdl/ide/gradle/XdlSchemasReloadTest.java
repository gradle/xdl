package org.xdl.ide.gradle;

import com.intellij.openapi.externalSystem.autoimport.AutoImportProjectTracker;
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectNotificationAware;
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTracker;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The offer that an entry of {@link XdlSchemasReload} makes in the reload tracker of a headless IDE, by
 * {@code docs/specs/intellij-agent-integration.md} §5.3.
 */
public class XdlSchemasReloadTest extends BasePlatformTestCase {

    public void testAMarkShowsTheOfferAndOnlyTheUserStartsTheReload() {
        AutoImportProjectTracker.Companion.enableReloadInTests(getTestRootDisposable());
        AutoImportProjectTracker.Companion.enableAutoReloadInTests(getTestRootDisposable());
        List<Consumer<Boolean>> reloads = new ArrayList<>();
        XdlSchemasReload.Entry entry = new XdlSchemasReload.Entry("/the build", reloads::add);
        ExternalSystemProjectTracker tracker = ExternalSystemProjectTracker.getInstance(getProject());
        ExternalSystemProjectNotificationAware offer = ExternalSystemProjectNotificationAware.getInstance(getProject());
        tracker.register(entry, getTestRootDisposable());
        tracker.activate(entry.getProjectId());
        // The end of a Gradle sync, which brings the new entry up to date; see `XdlSchemasReload.offer`.
        entry.finished(true);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse(offer.isNotificationVisible(XdlSchemasReload.SYSTEM_ID));

        tracker.markDirty(entry.getProjectId());
        tracker.scheduleChangeProcessing();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertTrue("the IDE offers to load the changes", offer.isNotificationVisible(XdlSchemasReload.SYSTEM_ID));
        assertEquals("the mark starts no reload", 0, reloads.size());

        tracker.scheduleProjectRefresh();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("the user starts the reload", 1, reloads.size());
        reloads.get(0).accept(true);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse("the reload withdraws the offer", offer.isNotificationVisible(XdlSchemasReload.SYSTEM_ID));

        tracker.markDirty(entry.getProjectId());
        tracker.scheduleChangeProcessing();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertTrue(offer.isNotificationVisible(XdlSchemasReload.SYSTEM_ID));
        entry.finished(true);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse("a Gradle sync from elsewhere withdraws the offer", offer.isNotificationVisible(XdlSchemasReload.SYSTEM_ID));
        assertEquals(1, reloads.size());
    }
}
