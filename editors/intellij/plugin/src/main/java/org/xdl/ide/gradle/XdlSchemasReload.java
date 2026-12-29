package org.xdl.ide.gradle;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectAware;
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectId;
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectListener;
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectReloadContext;
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTracker;
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemRefreshStatus;
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder;
import com.intellij.openapi.externalSystem.model.ProjectSystemId;
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.gradle.util.GradleConstants;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The offer of the IDE to load the changes of a linked Gradle build whose sync the server reports as stale
 * ({@code docs/specs/intellij-agent-integration.md} §5.3). It registers an entry with the reload tracker of the IDE
 * for each such build, and marks the entry as changed at a report. It starts the Gradle sync of the build when the
 * user takes the offer.
 */
@Service(Service.Level.PROJECT)
public final class XdlSchemasReload implements Disposable {

    /**
     * The system of the entries, whose name the IDE shows in the offer.
     *
     * <p>Deliberate: not the system of Gradle, {@code GradleConstants.SYSTEM_ID}. See
     * {@code docs/specs/intellij-agent-integration.md} §5.3.
     */
    public static final ProjectSystemId SYSTEM_ID = new ProjectSystemId("XDL", "XDL");

    private final Project project;

    /** The entry of each build that the server reported, by the path of {@link IdeLinkedGradleBuilds#externalPath}. */
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public XdlSchemasReload(@NotNull Project project) {
        this.project = project;
    }

    static @NotNull XdlSchemasReload of(@NotNull Project project) {
        return project.getService(XdlSchemasReload.class);
    }

    /**
     * Makes the IDE offer to load the changes of the linked build at {@code externalPath}.
     *
     * <p>Deliberate: it registers the entry of a build at the first report, and not for each linked build when the
     * project opens. The tracker counts a new entry as changed until its first reload, so the IDE would make the offer
     * before a report.
     */
    void offer(@NotNull String externalPath) {
        ExternalSystemProjectTracker tracker = ExternalSystemProjectTracker.getInstance(project);
        Entry entry = entries.computeIfAbsent(externalPath, path -> {
            Entry created = new Entry(path, done -> ExternalSystemUtil.refreshProject(
                path, new ImportSpecBuilder(project, GradleConstants.SYSTEM_ID).withCallback(done)));
            tracker.register(created, this);
            tracker.activate(created.getProjectId());
            return created;
        });
        tracker.markDirty(entry.getProjectId());
        tracker.scheduleChangeProcessing();
    }

    /** Withdraws the offer for the linked build at {@code externalPath}, whose Gradle sync ended with success. */
    void synced(@NotNull String externalPath) {
        Entry entry = entries.get(externalPath);
        if (entry != null) {
            entry.finished(true);
        }
    }

    @Override
    public void dispose() {
        entries.clear();
    }

    /**
     * An entry of the reload tracker for the schemas of one linked build, in the system {@link #SYSTEM_ID}.
     * {@code reload} starts the reload of the build, and calls its argument with whether the reload ended with success.
     */
    static final class Entry implements ExternalSystemProjectAware {

        private final ExternalSystemProjectId id;

        private final Consumer<Consumer<Boolean>> reload;

        private final List<ExternalSystemProjectListener> listeners = new CopyOnWriteArrayList<>();

        Entry(@NotNull String externalPath, @NotNull Consumer<Consumer<Boolean>> reload) {
            this.id = new ExternalSystemProjectId(SYSTEM_ID, externalPath);
            this.reload = reload;
        }

        @Override
        public @NotNull ExternalSystemProjectId getProjectId() {
            return id;
        }

        @Override
        public @NotNull Set<String> getSettingsFiles() {
            // Deliberate: no file for the IDE to watch, such as the `settings.gradle.xdl` of the build. See
            // `docs/specs/intellij-agent-integration.md` §5.3.
            return Set.of();
        }

        @Override
        public void subscribe(@NotNull ExternalSystemProjectListener listener, @NotNull Disposable parentDisposable) {
            listeners.add(listener);
            Disposer.register(parentDisposable, () -> listeners.remove(listener));
        }

        @Override
        public void reloadProject(@NotNull ExternalSystemProjectReloadContext context) {
            listeners.forEach(ExternalSystemProjectListener::onProjectReloadStart);
            reload.accept(success -> listeners.forEach(listener -> listener.onProjectReloadFinish(
                Boolean.TRUE.equals(success) ? ExternalSystemRefreshStatus.SUCCESS : ExternalSystemRefreshStatus.FAILURE)));
        }

        @Override
        public boolean isDisabledAutoReload(@NotNull ExternalSystemProjectReloadContext context) {
            // Deliberate: not the default, false. The tracker counts a mark as a change from outside the IDE, which the
            // IDE reloads with no offer under its default setting. See `docs/specs/intellij-agent-integration.md` §5.3.
            return true;
        }

        /**
         * Reports to the tracker the end of a reload of the build that this entry did not start, such as a Gradle sync
         * that the user started another way. With {@code success}, the IDE withdraws the offer.
         */
        void finished(boolean success) {
            // The tracker brings an entry up to date only when a reload of the entry starts and then finishes.
            listeners.forEach(ExternalSystemProjectListener::onProjectReloadStart);
            listeners.forEach(listener -> listener.onProjectReloadFinish(
                success ? ExternalSystemRefreshStatus.SUCCESS : ExternalSystemRefreshStatus.FAILURE));
        }
    }
}
